use std::{
    collections::HashMap,
    panic::{catch_unwind, AssertUnwindSafe},
    str::FromStr,
    sync::{Arc, Mutex, OnceLock},
    sync::atomic::{AtomicBool, AtomicU64, Ordering},
};

use ed25519_dalek::{Signature, VerifyingKey};
use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jlong, jstring},
    JNIEnv,
};
use serde_json::json;
use sha2::{Digest, Sha256};
use solana_address::Address;
use solana_pubkey::Pubkey;
use spr_client::{
    compile_message, ClientError, ComputeBudgetConfig, IndexerPollConfig, IndexerRpcConfig,
    ProofDataSource, ProverClient, Rpc, SignedPrivateTransaction, SolanaRpc,
    SprClient, SprIndexer, Submission, UtxoScan,
};
use spr_client::prover::tee::{SignedTeePolicy, TeeNetwork};
use spr_interface::{
    instruction::{
        fetch_tag, settlement_accounts, tag, validate_input_tree_contexts,
        validate_interface_transfers, DepositAssetKind, DepositIxData,
        InterfaceTransfer, TransactIxData, TransactOutput, TransactProof,
    },
    pda, PROGRAM_ID_PUBKEY,
};
use spr_instruction::instruction::{
    AssetDeposit, Deposit, DepositAsset, TransactInterfaceTransferAccounts,
};
use spr_keypair::{
    derivation::{ed25519_derivation_message, expand_roles},
    pubkey::PublicKey,
    shielded::ShieldedAddress,
    Curve, NullifierKey,
};
use spr_transaction::{
    asset::{AssetRegistry, Mint, SOL_MINT},
    instructions::transact::{ConfidentialTransaction, SppProofInputs},
    keys::LocalShieldedKeys,
    select_spend,
};
use zeroize::{Zeroize, Zeroizing};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Operation {
    DepositSol,
    TransferSol,
    WithdrawSol,
}

impl Operation {
    fn as_str(self) -> &'static str {
        match self {
            Self::DepositSol => "deposit_sol",
            Self::TransferSol => "transfer_sol",
            Self::WithdrawSol => "withdraw_sol",
        }
    }
}

/// Cryptographic & structural witness captured from locally constructed [`SppProofInputs`]
/// before proving, binding the compiled `Transact` V1 instruction back to the exact user-approved
/// inputs, outputs, recipient commitments, viewing key, and salt (R3).
#[derive(Clone, Debug, PartialEq, Eq)]
struct ExpectedTransactWitness {
    output_tree: [u8; 32],
    private_tx_hash: [u8; 32],
    tx_viewing_pk: [u8; 33],
    salt: [u8; 16],
    outputs: Vec<TransactOutput>,
    resolved_owner_tags: Vec<[u8; 32]>,
    nullifiers: Vec<[u8; 32]>,
}

impl ExpectedTransactWitness {
    fn zeroize_contents(&mut self) {
        self.output_tree.zeroize();
        self.private_tx_hash.zeroize();
        self.tx_viewing_pk.zeroize();
        self.salt.zeroize();
        for tag_bytes in &mut self.resolved_owner_tags {
            tag_bytes.zeroize();
        }
        self.resolved_owner_tags.clear();
        for nul in &mut self.nullifiers {
            nul.zeroize();
        }
        self.nullifiers.clear();
        for out in &mut self.outputs {
            out.utxo_hash.zeroize();
            if let Some(buf) = &mut out.data {
                buf.zeroize();
            }
        }
        self.outputs.clear();
    }
}

struct Prepared {
    operation: Operation,
    amount: u64,
    counterparty: String,
    /// Canonical 97-byte Base58 shielded recipient for TransferSol; None for public operations.
    shielded_counterparty: Option<String>,
    /// The destination exactly as the user typed it (shielded address for private transfers).
    typed_counterparty: Option<String>,
    witness: Option<ExpectedTransactWitness>,
    message: Vec<u8>,
    last_valid_block_height: u64,
}

impl Drop for Prepared {
    fn drop(&mut self) {
        // Prepared messages carry encrypted note data and should not remain in
        // freed heap pages after approval, replacement, or session close.
        self.message.zeroize();
        self.counterparty.zeroize();
        self.shielded_counterparty.zeroize();
        self.typed_counterparty.zeroize();
        if let Some(w) = &mut self.witness {
            w.zeroize_contents();
        }
        self.witness = None;
        self.amount = 0;
    }
}

struct WalletContext {
    public_key: [u8; 32],
    shielded_address: ShieldedAddress,
    nullifier: NullifierKey,
    keys: LocalShieldedKeys,
    prepared: Option<Prepared>,
}

struct WalletSession {
    context: Mutex<WalletContext>,
    closed: AtomicBool,
}

impl WalletSession {
    fn new(context: WalletContext) -> Self {
        Self { context: Mutex::new(context), closed: AtomicBool::new(false) }
    }
}

trait SessionOutput {
    fn discard(&mut self);
}

impl SessionOutput for String {
    fn discard(&mut self) { self.zeroize(); }
}
impl SessionOutput for Vec<u8> {
    fn discard(&mut self) { self.zeroize(); }
}
impl SessionOutput for bool {
    fn discard(&mut self) { *self = false; }
}
impl SessionOutput for () {
    fn discard(&mut self) {}
}

static NEXT_HANDLE: AtomicU64 = AtomicU64::new(1);
static WALLETS: OnceLock<Mutex<HashMap<i64, Arc<WalletSession>>>> = OnceLock::new();

fn wallets() -> &'static Mutex<HashMap<i64, Arc<WalletSession>>> {
    WALLETS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn lock_wallets() -> Result<std::sync::MutexGuard<'static, HashMap<i64, Arc<WalletSession>>>, String> {
    wallets().lock().map_err(|_| "privacy state unavailable".to_owned())
}

fn helius_urls(rpc_url: &str) -> Result<(String, String), String> {
    let mut url = url::Url::parse(rpc_url).map_err(|_| "Endpoint do Privacy Rings inválido".to_owned())?;
    let host = url.host_str().unwrap_or_default().to_ascii_lowercase();
    if url.scheme() != "https" || !url.username().is_empty() || url.password().is_some() || url.fragment().is_some()
        || !(host == "helius-rpc.com" || host.ends_with(".helius-rpc.com")) {
        return Err("Configure o endpoint Helius HTTPS em Ajustes → Saldo confidencial".to_owned());
    }
    let keys: Vec<_> = url.query_pairs().filter(|(key, _)| key == "api-key").collect();
    if keys.len() != 1 || keys[0].1.trim().is_empty() {
        return Err("O endpoint Helius precisa conter api-key".to_owned());
    }
    let path = url.path().trim_end_matches('/');
    if path != "" && path != "/v1/spr" {
        return Err("Endpoint do Privacy Rings inválido".to_owned());
    }
    url.set_path("/");
    let rpc = url.to_string();
    url.set_path("/v1/spr");
    Ok((rpc, url.to_string()))
}

fn make_client(rpc_url: &str) -> Result<SprClient<SolanaRpc, SprIndexer>, String> {
    let (rpc_url, service_url) = helius_urls(rpc_url)?;
    let rpc = SolanaRpc::new(rpc_url);
    let indexer = SprIndexer::new(service_url.clone());
    let prover = ProverClient::new(service_url)
        .with_signed_tee(SignedTeePolicy::for_network(TeeNetwork::Mainnet));
    Ok(SprClient::new(rpc, indexer, prover)
        .with_compute_unit_limit(spr_client::DEFAULT_TRANSACT_CU_LIMIT)
        .with_proof_data_source(ProofDataSource::Client))
}

fn scan_sol(wallet: &WalletContext, rpc_url: &str) -> Result<(u64, usize), String> {
    let (rpc_url, service_url) = helius_urls(rpc_url)?;
    let rpc = SolanaRpc::new(rpc_url);
    let indexer = SprIndexer::new(service_url);
    let slot = retry_private_read(|| rpc.get_slot()).map_err(|_| "Não foi possível consultar o slot Solana".to_owned())?;
    let config = IndexerRpcConfig {
        poll: IndexerPollConfig::new(30, 250, 1_000),
        require_slot: Some(slot),
    };
    let assets = AssetRegistry::default();
    let scan = UtxoScan::new(&wallet.keys, &assets).with_indexer_config(config);
    let result = retry_private_read(|| scan.fetch(&indexer)).map_err(privacy_sync_error)?;
    let balance = result.spendable.balances
        .get_balance(SOL_MINT)
        .map(|asset| asset.amount)
        .unwrap_or(0);
    let count = result.spendable.utxos().count();
    Ok((balance, count))
}

/// The pinned SDK's slot poll retries lag, but returns transport/429/5xx failures immediately.
/// Retry only read-only scans and slot reads; never proving, signing or transaction submission here.
fn retry_private_read<T>(read: impl FnMut() -> Result<T, ClientError>) -> Result<T, ClientError> {
    retry_private_read_with(read, std::thread::sleep)
}

fn retry_private_read_with<T>(
    mut read: impl FnMut() -> Result<T, ClientError>,
    mut pause: impl FnMut(std::time::Duration),
) -> Result<T, ClientError> {
    let mut delays = [250, 750, 1_500].into_iter();
    loop {
        match read() {
            Err(error) if matches!(&error, ClientError::IndexerUnavailable(_) | ClientError::Rpc(_)) => {
                match delays.next() {
                    Some(ms) => pause(std::time::Duration::from_millis(ms)),
                    None => return Err(error),
                }
            }
            result => return result,
        }
    }
}

/// Fixed bridge codes only: never expose a provider response, URL or API key to the UI.
fn privacy_sync_error(error: ClientError) -> String {
    match error {
        ClientError::Indexer(message) if message.starts_with("HTTP response error 401 ")
            || message.starts_with("HTTP response error 403 ") => "LW_SPR_ACCESS_DENIED",
        ClientError::UnsupportedRpcMethod(_) => "LW_SPR_UNSUPPORTED",
        ClientError::Indexer(message) if message.starts_with("HTTP response error 404 ") => "LW_SPR_UNSUPPORTED",
        ClientError::IndexerNotCaughtUp { .. } | ClientError::IndexerMinimumContextSlot { .. } => "LW_SPR_BEHIND",
        ClientError::IndexerUnavailable(_) => "LW_SPR_BUSY",
        _ => "LW_SPR_SYNC_FAILED",
    }.to_owned()
}

fn is_v1_signer(v1: &solana_message::v1::Message, index: usize) -> bool {
    index < v1.header.num_required_signatures as usize
}

fn is_v1_writable(v1: &solana_message::v1::Message, index: usize) -> bool {
    v1.is_maybe_writable(index, None)
}

fn check_ix_account(
    v1: &solana_message::v1::Message,
    ix_accounts: &[u8],
    pos: usize,
    expected_pubkey: [u8; 32],
    expect_writable: bool,
    expect_signer: bool,
    label: &str,
) -> Result<(), String> {
    let msg_idx = *ix_accounts
        .get(pos)
        .ok_or_else(|| format!("Conta obrigatória ausente na posição {pos} ({label})"))?
        as usize;
    let key = v1
        .account_keys
        .get(msg_idx)
        .ok_or_else(|| format!("Índice de conta fora do intervalo ({label})"))?;
    if key.to_bytes() != expected_pubkey {
        return Err(format!("Conta divergente na posição semântica {pos} ({label})"));
    }
    if is_v1_writable(v1, msg_idx) != expect_writable {
        return Err(format!("Permissão de escrita inválida para a conta {label}"));
    }
    if is_v1_signer(v1, msg_idx) != expect_signer {
        return Err(format!("Papel de signatário inválido para a conta {label}"));
    }
    Ok(())
}

/// Builds and validates [`ExpectedTransactWitness`] directly from the locally constructed
/// [`SppProofInputs`] before proving, verifying that every non-dummy output matches the exact
/// user-approved SOL amount and recipient/change [`ShieldedAddress`] (R3).
fn build_expected_transact_witness(
    proof_inputs: &SppProofInputs,
    wallet_shielded: &ShieldedAddress,
    operation: Operation,
    amount: u64,
    shielded_recipient: Option<&ShieldedAddress>,
) -> Result<ExpectedTransactWitness, String> {
    if proof_inputs.external_data.data_hash.is_some()
        || proof_inputs.external_data.ring_data_hash.is_some()
        || !proof_inputs.external_data.messages.is_empty()
    {
        return Err("Dados externos ou de policy ring não autorizados no Default Ring".to_owned());
    }
    let mut recipient_total: u64 = 0;
    for out in &proof_inputs.output_utxos {
        if out.is_dummy() {
            continue;
        }
        if out.asset != Mint::SOL {
            return Err("Ativo confidencial inesperado nos outputs da transação".to_owned());
        }
        if out.ring_program_id.is_some() || out.ring_data_hash.is_some() || out.data_hash.is_some() {
            return Err("Output vinculado a ring ou metadado externo não autorizado".to_owned());
        }
        let owner_addr = out
            .owner_address
            .as_ref()
            .ok_or_else(|| "Output real sem destinatário confidencial verificável".to_owned())?;
        match operation {
            Operation::TransferSol => {
                let target = shielded_recipient
                    .ok_or_else(|| "Destinatário confidencial ausente".to_owned())?;
                if target == wallet_shielded {
                    if owner_addr != wallet_shielded {
                        return Err("Auto-transferência contém output para terceiro não autorizado".to_owned());
                    }
                    if out.amount == amount {
                        recipient_total = amount;
                    }
                } else if owner_addr == target {
                    recipient_total = recipient_total
                        .checked_add(out.amount)
                        .ok_or_else(|| "Overflow ao somar outputs do destinatário".to_owned())?;
                } else if owner_addr != wallet_shielded {
                    return Err("Transferência confidencial contém output para destinatário não aprovado".to_owned());
                }
            }
            Operation::WithdrawSol => {
                if owner_addr != wallet_shielded {
                    return Err("Retirada pública contém output confidencial para terceiro não aprovado".to_owned());
                }
            }
            Operation::DepositSol => {
                return Err("Testemunha de transact inválida para depósito".to_owned());
            }
        }
    }
    if operation == Operation::TransferSol && recipient_total != amount {
        return Err("Valor confidencial destinado ao endereço blindado diverge do valor aprovado".to_owned());
    }

    let private_tx_hash = proof_inputs
        .padding_independent_private_tx_hash()
        .map_err(|_| "Não foi possível calcular o compromisso criptográfico da transação confidencial".to_owned())?;
    let nullifiers: Vec<[u8; 32]> = proof_inputs
        .input_utxos
        .iter()
        .filter(|u| !u.is_compact())
        .map(|u| u.nullifier())
        .collect();
    if nullifiers.is_empty() {
        return Err("Transação confidencial sem inputs válidos".to_owned());
    }

    Ok(ExpectedTransactWitness {
        output_tree: pda::tree(proof_inputs.output_tree_id).to_bytes(),
        private_tx_hash,
        tx_viewing_pk: proof_inputs.external_data.tx_viewing_pk,
        salt: proof_inputs.external_data.salt,
        outputs: proof_inputs.external_data.outputs.clone(),
        resolved_owner_tags: proof_inputs.external_data.resolved_owner_tags.clone(),
        nullifiers,
    })
}

/// Official SDK semantic validation of a Solana V1 Privacy Ring message (R3).
/// Decodes the exact serialized instruction via [`DepositIxData::deserialize`] or
/// [`TransactIxData::deserialize`] and verifies operation, amount, recipient, commitments,
/// and exact account positions/roles before preparation or signing.
fn validate_v1_semantics(
    v1: &solana_message::v1::Message,
    wallet_shielded: &ShieldedAddress,
    wallet_pubkey: [u8; 32],
    operation: Operation,
    amount: u64,
    counterparty: &str,
    shielded_counterparty: Option<&str>,
    expected_witness: Option<&ExpectedTransactWitness>,
) -> Result<(), String> {
    if amount == 0 {
        return Err("Valor da operação confidencial deve ser maior que zero".to_owned());
    }
    if v1.header.num_required_signatures != 1
        || v1.header.num_readonly_signed_accounts != 0
        || v1.account_keys.first().map(|key| key.to_bytes()) != Some(wallet_pubkey)
        || !is_v1_writable(v1, 0)
    {
        return Err("A mensagem não pertence ao único signatário/pagador autorizado da carteira".to_owned());
    }
    if v1.config.priority_fee.unwrap_or(0) > 1_000_000 {
        return Err("Taxa de prioridade V1 excede o teto permitido".to_owned());
    }
    if v1.instructions.len() != 1 {
        return Err("A mensagem confidencial deve conter exatamente uma instrução do Shielded Pool".to_owned());
    }
    let ix = &v1.instructions[0];
    let prog_idx = ix.program_id_index as usize;
    let prog = v1
        .account_keys
        .get(prog_idx)
        .ok_or_else(|| "Índice de programa inválido na mensagem V1".to_owned())?;
    if prog.to_bytes() != PROGRAM_ID_PUBKEY.to_bytes() || is_v1_writable(v1, prog_idx) || is_v1_signer(v1, prog_idx) {
        return Err("Instrução confidencial aponta para programa não autorizado ou gravável".to_owned());
    }

    match operation {
        Operation::DepositSol => {
            if expected_witness.is_some() || shielded_counterparty.is_some() {
                return Err("Metadados inesperados para depósito público".to_owned());
            }
            let expected_wallet_b58 = bs58::encode(wallet_pubkey).into_string();
            if counterparty != expected_wallet_b58 {
                return Err("Contraparte do depósito deve ser a própria carteira".to_owned());
            }
            let (&ix_tag, payload) = ix
                .data
                .split_first()
                .ok_or_else(|| "Dados vazios na instrução de depósito".to_owned())?;
            if ix_tag != tag::DEPOSIT {
                return Err("Discriminador inválido na instrução de depósito".to_owned());
            }
            let decoded = DepositIxData::deserialize(payload)
                .map_err(|_| "Falha ao decodificar DepositIxData canônico".to_owned())?;
            if decoded.assets != vec![DepositAssetKind::Sol] {
                return Err("Depósito deve conter exclusivamente o grupo nativo SOL".to_owned());
            }
            if decoded.deposits.len() != 1 {
                return Err("Depósito deve conter exatamente uma entrada".to_owned());
            }
            let entry = &decoded.deposits[0];
            let expected_owner = wallet_shielded
                .owner_hash()
                .map_err(|_| "Falha ao derivar owner_hash da carteira".to_owned())?;
            let expected_view_tag = wallet_shielded
                .confidential_view_tag()
                .map_err(|_| "Falha ao derivar view_tag da carteira".to_owned())?;
            if entry.asset_index != 0
                || entry.amount != amount
                || entry.owner != expected_owner
                || entry.view_tag != expected_view_tag
                || entry.memo.is_some()
            {
                return Err("Campos semânticos de DepositEntry divergem do depósito aprovado".to_owned());
            }
            if ix.accounts.len() != 5 {
                return Err("Quantidade de contas inválida na instrução de depósito SOL".to_owned());
            }
            check_ix_account(v1, &ix.accounts, 0, pda::tree(0).to_bytes(), true, false, "deposit.tree")?;
            check_ix_account(v1, &ix.accounts, 1, wallet_pubkey, true, true, "deposit.depositor")?;
            check_ix_account(v1, &ix.accounts, 2, PROGRAM_ID_PUBKEY.to_bytes(), false, false, "deposit.program")?;
            check_ix_account(v1, &ix.accounts, 3, Pubkey::default().to_bytes(), false, false, "deposit.system_program")?;
            check_ix_account(v1, &ix.accounts, 4, pda::sol_interface().to_bytes(), true, false, "deposit.sol_interface")?;
        }
        Operation::WithdrawSol | Operation::TransferSol => {
            let witness = expected_witness
                .ok_or_else(|| "Testemunha criptográfica ausente para operação confidencial".to_owned())?;
            let (&ix_tag, payload) = ix
                .data
                .split_first()
                .ok_or_else(|| "Dados vazios na instrução transact".to_owned())?;
            if ix_tag != tag::TRANSACT {
                return Err("Discriminador inválido na instrução transact".to_owned());
            }
            let decoded = TransactIxData::deserialize(payload)
                .map_err(|_| "Falha ao decodificar TransactIxData canônico".to_owned())?;
            validate_interface_transfers(&decoded.interface_transfers)
                .map_err(|_| "Interface transfers inválidos em TransactIxData".to_owned())?;
            validate_input_tree_contexts(&decoded.inputs, &decoded.tree_contexts)
                .map_err(|_| "Contextos de árvore de entrada inválidos em TransactIxData".to_owned())?;
            if decoded.proof == (TransactProof {
                a: [0u8; 32],
                b: [0u8; 128],
                c: [0u8; 32],
            }) {
                return Err("Prova Groth16 ausente ou zerada na instrução transact".to_owned());
            }
            if decoded.data_hash.is_some()
                || decoded.ring_data_hash.is_some()
                || !decoded.messages.is_empty()
            {
                return Err("Metadados externos ou de policy ring não autorizados em TransactIxData".to_owned());
            }

            // Verify cryptographic witness binding between pre-proof SppProofInputs and compiled instruction.
            if decoded.private_tx_hash != witness.private_tx_hash
                || decoded.tx_viewing_pk != witness.tx_viewing_pk
                || decoded.salt != witness.salt
            {
                return Err("Compromisso criptográfico da instrução transact diverge dos inputs aprovados".to_owned());
            }
            if decoded.inputs.len() != witness.nullifiers.len()
                || !decoded
                    .inputs
                    .iter()
                    .zip(&witness.nullifiers)
                    .all(|(inp, exp_nul)| &inp.nullifier_hash == exp_nul)
            {
                return Err("Nullifiers da instrução transact divergem dos UTXOs selecionados".to_owned());
            }
            if decoded.outputs.len() != witness.outputs.len()
                || decoded.outputs.len() != witness.resolved_owner_tags.len()
            {
                return Err("Quantidade de outputs em TransactIxData diverge da transação preparada".to_owned());
            }
            let mut resolved_tags = Vec::with_capacity(decoded.outputs.len());
            for (idx, out) in decoded.outputs.iter().enumerate() {
                let expected_out = &witness.outputs[idx];
                if out.utxo_hash != expected_out.utxo_hash || out.data != expected_out.data {
                    return Err("Compromisso de output ou nota cifrada adulterada na instrução transact".to_owned());
                }
                let tag_bytes = fetch_tag(&out.owner_tag, |acct_idx| {
                    v1.account_keys.get(acct_idx as usize).map(|k| k.to_bytes())
                })
                .map_err(|_| "OwnerTag inválido em TransactOutput".to_owned())?;
                if tag_bytes != witness.resolved_owner_tags[idx] {
                    return Err("OwnerTag resolvido diverge do destinatário preparado".to_owned());
                }
                resolved_tags.push(tag_bytes);
            }

            // Verify fixed prefix accounts, input trees, and derived nullifier PDAs in exact order.
            let num_trees = decoded.tree_contexts.len();
            let num_inputs = decoded.inputs.len();
            let min_prefix = 4usize
                .checked_add(num_trees)
                .and_then(|v| v.checked_add(num_inputs))
                .ok_or_else(|| "Overflow na contagem de contas da instrução".to_owned())?;
            if ix.accounts.len() < min_prefix {
                return Err("Lista de contas truncada na instrução transact".to_owned());
            }
            check_ix_account(v1, &ix.accounts, 0, wallet_pubkey, true, true, "transact.payer")?;
            check_ix_account(v1, &ix.accounts, 1, witness.output_tree, true, false, "transact.output_tree")?;
            check_ix_account(v1, &ix.accounts, 2, PROGRAM_ID_PUBKEY.to_bytes(), false, false, "transact.program")?;
            check_ix_account(v1, &ix.accounts, 3, Pubkey::default().to_bytes(), false, false, "transact.system_program")?;

            let mut input_tree_pubkeys = Vec::with_capacity(num_trees);
            for t in 0..num_trees {
                let pos = 4 + t;
                let msg_idx = ix.accounts[pos] as usize;
                let key = v1
                    .account_keys
                    .get(msg_idx)
                    .ok_or_else(|| "Índice de árvore de entrada inválido".to_owned())?;
                if !is_v1_writable(v1, msg_idx) || is_v1_signer(v1, msg_idx) {
                    return Err("Papel inválido na conta de árvore de entrada".to_owned());
                }
                input_tree_pubkeys.push(Pubkey::new_from_array(key.to_bytes()));
            }
            for (k, inp) in decoded.inputs.iter().enumerate() {
                let pos = 4 + num_trees + k;
                let tree_pk = input_tree_pubkeys
                    .get(inp.tree_index as usize)
                    .ok_or_else(|| "tree_index fora do intervalo das árvores declaradas".to_owned())?;
                let expected_nul_pda = pda::nullifier_pda(tree_pk, &inp.nullifier_hash).0.to_bytes();
                check_ix_account(v1, &ix.accounts, pos, expected_nul_pda, true, false, "transact.nullifier_pda")?;
            }

            let cache_accounts = decoded.circuit.cache_access().map_or(0usize, |access| {
                usize::from(access.read_bitmap != 0) + 2 * usize::from(access.writes_cache())
            });
            let settlement_slice = settlement_accounts(
                &decoded.interface_transfers,
                decoded.circuit,
                &ix.accounts,
            )
            .ok_or_else(|| "Contas de liquidação incompatíveis com TransactIxData".to_owned())?;

            // Between nullifier PDAs and settlement_slice only owner_signer accounts (limited to wallet_pubkey) may appear.
            let settlement_start = ix
                .accounts
                .len()
                .checked_sub(cache_accounts)
                .and_then(|end| end.checked_sub(settlement_slice.len()))
                .ok_or_else(|| "Layout de contas inconsistente em transact".to_owned())?;
            if settlement_start < min_prefix {
                return Err("Sobreposição inválida entre contas de protocolo e liquidação".to_owned());
            }
            for pos in min_prefix..settlement_start {
                // `owner_signers` for Default Ring ConfidentialSigner spends is `wallet_pubkey`, which
                // `compile_message` deduplicates with `payer` at message account index 0 (writable + signer).
                check_ix_account(v1, &ix.accounts, pos, wallet_pubkey, true, true, "transact.owner_signer")?;
            }

            match operation {
                Operation::WithdrawSol => {
                    if shielded_counterparty.is_some() {
                        return Err("Retirada pública não deve carregar destinatário blindado".to_owned());
                    }
                    let expected_dest = Address::from_str(counterparty)
                        .map_err(|_| "Endereço público de retirada inválido".to_owned())?;
                    if expected_dest.to_string() != counterparty {
                        return Err("Endereço público de retirada fora do formato canônico".to_owned());
                    }
                    if decoded.interface_transfers != vec![InterfaceTransfer::SolWithdrawal { amount }] {
                        return Err("Liquidação pública diverge do valor ou tipo SolWithdrawal aprovado".to_owned());
                    }
                    if settlement_slice.len() != 2 {
                        return Err("Grupo de contas de liquidação SOL inválido".to_owned());
                    }
                    check_ix_account(
                        v1,
                        settlement_slice,
                        0,
                        pda::sol_interface().to_bytes(),
                        true,
                        false,
                        "withdraw.sol_interface",
                    )?;
                    // Note: when withdrawing back to the wallet's own public address (`expected_dest == payer`),
                    // account index 0 in the V1 message is the fee payer (signer + writable). For any third-party
                    // destination, the account must be writable and non-signer.
                    let expect_dest_signer = expected_dest.to_bytes() == wallet_pubkey;
                    check_ix_account(
                        v1,
                        settlement_slice,
                        1,
                        expected_dest.to_bytes(),
                        true,
                        expect_dest_signer,
                        "withdraw.recipient",
                    )?;
                }
                Operation::TransferSol => {
                    let shielded_str = shielded_counterparty
                        .ok_or_else(|| "Identidade confidencial completa ausente na transferência".to_owned())?;
                    let parsed = ShieldedAddress::from_str(shielded_str)
                        .map_err(|_| "Identidade confidencial inválida na revisão".to_owned())?;
                    if parsed.to_string() != shielded_str {
                        return Err("Identidade confidencial fora do formato canônico".to_owned());
                    }
                    let derived_pub = parsed
                        .solana_address()
                        .map_err(|_| "Chave pública derivada inválida no endereço confidencial".to_owned())?;
                    if derived_pub.to_string() != counterparty {
                        return Err("Contraparte pública derivada diverge da identidade confidencial".to_owned());
                    }
                    if !decoded.interface_transfers.is_empty() || !settlement_slice.is_empty() {
                        return Err("Transferência confidencial não pode conter liquidações públicas".to_owned());
                    }
                    let expected_recipient_tag = parsed
                        .confidential_view_tag()
                        .map_err(|_| "Falha ao derivar view_tag do destinatário confidencial".to_owned())?;
                    if !resolved_tags.contains(&expected_recipient_tag) {
                        return Err("Outputs da transferência não contêm a tag criptográfica do destinatário aprovado".to_owned());
                    }
                }
                Operation::DepositSol => unreachable!(),
            }
        }
    }
    Ok(())
}

fn deserialize_exact_v1(bytes: &[u8]) -> Result<solana_message::v1::Message, String> {
    let (&prefix, body) = bytes
        .split_first()
        .ok_or_else(|| "Mensagem V1 vazia".to_owned())?;
    if prefix != solana_message::v1::V1_PREFIX {
        return Err("Prefixo de versão diferente de Solana V1".to_owned());
    }
    let v1 = solana_message::v1::deserialize(body)
        .map_err(|_| "Bytes da mensagem V1 malformados".to_owned())?;
    if v1.serialize().as_slice() != bytes {
        return Err("Serialização V1 não canônica ou com bytes excedentes".to_owned());
    }
    Ok(v1)
}

#[allow(clippy::too_many_arguments)]
fn save_prepared(
    wallet: &mut WalletContext,
    operation: Operation,
    amount: u64,
    counterparty: String,
    shielded_counterparty: Option<String>,
    typed_counterparty: Option<String>,
    witness: Option<ExpectedTransactWitness>,
    message: solana_message::VersionedMessage,
    last_valid_block_height: u64,
) -> Result<Vec<u8>, String> {
    let v1 = match &message {
        solana_message::VersionedMessage::V1(v1) => v1,
        _ => return Err("O SDK não produziu uma mensagem Solana V1".to_owned()),
    };
    validate_v1_semantics(
        v1,
        &wallet.shielded_address,
        wallet.public_key,
        operation,
        amount,
        &counterparty,
        shielded_counterparty.as_deref(),
        witness.as_ref(),
    )?;
    let bytes = message.serialize();
    if bytes.is_empty() || bytes.len() + 64 > 4_096 {
        return Err("A mensagem excede o limite do Default Ring".to_owned());
    }
    wallet.prepared = Some(Prepared {
        operation,
        amount,
        counterparty,
        shielded_counterparty,
        typed_counterparty,
        witness,
        message: bytes.clone(),
        last_valid_block_height,
    });
    Ok(bytes)
}

fn prepare_deposit_sol(
    wallet: &mut WalletContext,
    rpc_url: &str,
    amount: u64,
) -> Result<Vec<u8>, String> {
    if amount == 0 {
        return Err("Informe um valor maior que zero".to_owned());
    }
    let (rpc_url, _) = helius_urls(rpc_url)?;
    let rpc = SolanaRpc::new(rpc_url);

    // Match the official SDK/CLI default tree selection (tree id 0). Do not
    // confuse ProtocolConfig.next_tree_id (next creation id) with the active
    // default tree used by wallet deposits.
    let tree = pda::tree(0);
    let tree_address = Address::new_from_array(tree.to_bytes());
    let tree_account = rpc.get_account(tree_address)
        .map_err(|_| "Não foi possível verificar a árvore padrão do Default Ring".to_owned())?
        .ok_or_else(|| "A árvore padrão do Default Ring não está disponível na Mainnet".to_owned())?;
    if tree_account.owner != PROGRAM_ID_PUBKEY {
        return Err("A árvore padrão não pertence ao Shielded Pool oficial".to_owned());
    }
    let (blockhash, last_valid_block_height) = rpc.get_latest_blockhash()
        .map_err(|_| "Não foi possível obter um blockhash atual".to_owned())?;
    let instruction = Deposit {
        tree,
        depositor: Pubkey::new_from_array(wallet.public_key),
        deposits: vec![AssetDeposit {
            asset: DepositAsset::Sol,
            view_tag: wallet.shielded_address.confidential_view_tag()
                .map_err(|_| "Falha ao derivar a tag de visualização".to_owned())?,
            owner: wallet.shielded_address.owner_hash()
                .map_err(|_| "Falha ao derivar a identidade confidencial".to_owned())?,
            amount,
            memo: None,
        }],
    }.instruction().map_err(|_| "Não foi possível construir o depósito Default Ring".to_owned())?;

    // Official Solana V1 compiler from the pinned SDK. The message is returned
    // unsigned; only LockWallet custody may provide its signature.
    let payer = Address::new_from_array(wallet.public_key);
    let message = compile_message(
        &payer,
        &[instruction],
        blockhash,
        ComputeBudgetConfig::for_instruction_count(1),
    ).map_err(|_| "Não foi possível compilar a mensagem de depósito".to_owned())?;
    save_prepared(
        wallet,
        Operation::DepositSol,
        amount,
        bs58::encode(wallet.public_key).into_string(),
        None,
        None,
        None,
        message,
        last_valid_block_height,
    )
}

fn prepare_private_sol(
    wallet: &mut WalletContext,
    rpc_url: &str,
    amount: u64,
    recipient: &str,
    operation: Operation,
) -> Result<Vec<u8>, String> {
    if amount == 0 {
        return Err("Informe um valor maior que zero".to_owned());
    }
    let trimmed = recipient.trim();
    let client = make_client(rpc_url)?;
    let payer = Address::new_from_array(wallet.public_key);
    let slot = retry_private_read(|| client.rpc().get_slot())
        .map_err(|_| "Não foi possível consultar o slot Solana".to_owned())?;
    let scan_config = IndexerRpcConfig {
        poll: IndexerPollConfig::new(30, 250, 1_000),
        require_slot: Some(slot),
    };
    let assets = AssetRegistry::default();
    let scan = UtxoScan::new(&wallet.keys, &assets).with_indexer_config(scan_config);
    let spendable = retry_private_read(|| scan.fetch(client.indexer()))
        .map_err(privacy_sync_error)?
        .spendable;
    let inputs = select_spend(spendable.utxos(), SOL_MINT, amount)
        .map_err(|_| "Saldo confidencial de SOL insuficiente ou indisponível".to_owned())?;

    let mut transaction = ConfidentialTransaction::new(inputs, payer)
        .map_err(|_| "Não foi possível preparar os UTXOs para gasto".to_owned())?;
    let settlement_transfers: Vec<TransactInterfaceTransferAccounts>;
    let review_counterparty: String;
    let review_shielded: Option<String>;
    let review_typed: Option<String>;
    let parsed_shielded_recipient: Option<ShieldedAddress>;
    match operation {
        Operation::TransferSol => {
            let shielded = ShieldedAddress::from_str(trimmed)
                .map_err(|_| "Endereço confidencial de destino inválido".to_owned())?;
            let canonical = shielded.to_string();
            if canonical != trimmed {
                return Err("Endereço confidencial de destino fora do formato canônico".to_owned());
            }
            let public_address = shielded.solana_address()
                .map_err(|_| "Endereço confidencial de destino inválido".to_owned())?;
            transaction.transfer_sol(&shielded, amount)
                .map_err(|_| "Não foi possível construir a transferência confidencial".to_owned())?;
            settlement_transfers = Vec::new();
            review_counterparty = public_address.to_string();
            review_shielded = Some(canonical);
            review_typed = Some(trimmed.to_owned());
            parsed_shielded_recipient = Some(shielded);
        }
        Operation::WithdrawSol => {
            let destination = Address::from_str(trimmed)
                .map_err(|_| "Endereço Solana de destino inválido".to_owned())?;
            let canonical_dest = destination.to_string();
            if canonical_dest != trimmed {
                return Err("Endereço Solana de destino fora do formato canônico".to_owned());
            }
            let settlement = transaction.withdraw_to(SOL_MINT, amount, destination, None)
                .map_err(|_| "Não foi possível construir a retirada pública".to_owned())?;
            settlement_transfers = vec![settlement];
            review_counterparty = canonical_dest;
            review_shielded = None;
            review_typed = Some(trimmed.to_owned());
            parsed_shielded_recipient = None;
        }
        Operation::DepositSol => return Err("Operação inválida".to_owned()),
    }

    let proof_inputs = transaction.encrypt(&wallet.keys)
        .map_err(|_| "Não foi possível preparar os dados confidenciais".to_owned())?;
    let witness = build_expected_transact_witness(
        &proof_inputs,
        &wallet.shielded_address,
        operation,
        amount,
        parsed_shielded_recipient.as_ref(),
    )?;
    let signed = SignedPrivateTransaction {
        transaction: proof_inputs,
        settlement_transfers,
    };
    let unsigned = Submission::new(&signed, payer, &wallet.nullifier)
        .finish_unsigned_sync(&client)
        .map_err(|_| "O provador TEE ou o indexador Helius não concluiu a prova; nada foi assinado".to_owned())?;

    save_prepared(
        wallet,
        operation,
        amount,
        review_counterparty,
        review_shielded,
        review_typed,
        Some(witness),
        unsigned.message,
        unsigned.last_valid_block_height,
    )
}

fn prepared_review(wallet: &mut WalletContext) -> Result<String, String> {
    let prepared = wallet.prepared.as_ref().ok_or_else(|| "Nenhuma operação preparada".to_owned())?;
    let visibility = match prepared.operation {
        Operation::DepositSol => "Público: endereço, ativo e valor visíveis",
        Operation::TransferSol => "Confidencial: ativo e valor ocultos; identidade de 97 bytes verificada",
        Operation::WithdrawSol => "Retirada pública: endereço, ativo e valor visíveis",
    };
    serde_json::to_string(&json!({
        "operation": prepared.operation.as_str(),
        "amountLamports": prepared.amount,
        "counterparty": prepared.counterparty,
        "shieldedCounterparty": prepared.shielded_counterparty,
        "counterpartyTyped": prepared.typed_counterparty,
        "visibility": visibility,
        "lastValidBlockHeight": prepared.last_valid_block_height,
        "messageBytes": prepared.message.len(),
        "signable": true
    })).map_err(|_| "Não foi possível preparar a revisão".to_owned())
}

fn cancel_prepared(handle: i64) -> Result<(), String> {
    with_wallet(handle, |wallet| {
        wallet.prepared = None;
        Ok(())
    })
}

fn verify_and_consume(
    wallet: &mut WalletContext,
    message: &[u8],
    approved_hash: &[u8],
    operation: &str,
    expected_amount: u64,
    expected_counterparty: &str,
) -> bool {
    let Some(prepared) = wallet.prepared.as_ref() else { return false };
    let digest = Sha256::digest(message);
    if prepared.operation.as_str() != operation
        || prepared.amount != expected_amount
        || prepared.message.as_slice() != message
        || digest.as_slice() != approved_hash
    {
        return false;
    }
    let expected_cp = match prepared.operation {
        Operation::TransferSol => match prepared.shielded_counterparty.as_deref() {
            Some(s) => s,
            None => return false,
        },
        Operation::DepositSol | Operation::WithdrawSol => prepared.counterparty.as_str(),
    };
    if expected_cp != expected_counterparty {
        return false;
    }
    let Ok(v1) = deserialize_exact_v1(message) else {
        return false;
    };
    if validate_v1_semantics(
        &v1,
        &wallet.shielded_address,
        wallet.public_key,
        prepared.operation,
        prepared.amount,
        &prepared.counterparty,
        prepared.shielded_counterparty.as_deref(),
        prepared.witness.as_ref(),
    )
    .is_err()
    {
        return false;
    }
    wallet.prepared = None;
    true
}

fn new_wallet(public_key: [u8; 32], seed: Vec<u8>) -> Result<WalletContext, String> {
    let seed = Zeroizing::new(seed);
    if seed.len() != 64 {
        return Err("Material de derivação inválido".to_owned());
    }
    let challenge = ed25519_derivation_message(&public_key);
    let verifying_key = VerifyingKey::from_bytes(&public_key)
        .map_err(|_| "Chave pública inválida".to_owned())?;
    let signature = Signature::from_slice(seed.as_slice())
        .map_err(|_| "Material de derivação inválido".to_owned())?;
    verifying_key.verify_strict(&challenge, &signature)
        .map_err(|_| "A assinatura de derivação não pertence a esta carteira".to_owned())?;

    let (nullifier, viewing) = expand_roles(seed.as_slice(), Curve::Ed25519)
        .map_err(|_| "Não foi possível derivar as chaves do Default Ring".to_owned())?;
    let address = ShieldedAddress {
        signing_pubkey: PublicKey::from_ed25519(&public_key),
        nullifier_pubkey: nullifier.pubkey()
            .map_err(|_| "Não foi possível derivar a chave nullifier".to_owned())?,
        viewing_pubkey: viewing.pubkey(),
    };
    let keys = LocalShieldedKeys::new(address, vec![viewing], nullifier.clone())
        .map_err(|_| "Não foi possível inicializar a custódia confidencial".to_owned())?;
    Ok(WalletContext {
        public_key,
        shielded_address: address,
        nullifier,
        keys,
        prepared: None,
    })
}

fn with_wallet<T: SessionOutput>(
    handle: i64,
    f: impl FnOnce(&mut WalletContext) -> Result<T, String>,
) -> Result<T, String> {
    if handle <= 0 { return Err("Sessão de privacidade inválida".to_owned()); }
    // Clone the per-session Arc while holding the short-lived global-map lock,
    // then release it before any RPC/indexer/prover work.
    let session = lock_wallets()?.get(&handle).cloned()
        .ok_or_else(|| "Sessão de privacidade encerrada".to_owned())?;
    if session.closed.load(Ordering::Acquire) {
        return Err("Sessão de privacidade encerrada".to_owned());
    }
    let mut context = session.context.lock()
        .map_err(|_| "privacy session unavailable".to_owned())?;
    if session.closed.load(Ordering::Acquire) {
        return Err("Sessão de privacidade encerrada".to_owned());
    }
    let mut result = f(&mut context);
    if session.closed.load(Ordering::Acquire) {
        if let Ok(value) = &mut result { value.discard(); }
        return Err("Sessão de privacidade encerrada durante a operação".to_owned());
    }
    result
}

fn bytes(env: &mut JNIEnv, value: JByteArray) -> Result<Vec<u8>, String> {
    env.convert_byte_array(value).map_err(|_| "Dados binários inválidos".to_owned())
}

fn string(env: &mut JNIEnv, value: JString) -> Result<String, String> {
    env.get_string(&value).map(|s| s.into()).map_err(|_| "Texto inválido".to_owned())
}

fn throw(env: &mut JNIEnv, message: &str) {
    let safe = message.chars().take(180).collect::<String>();
    let _ = env.throw_new("java/lang/IllegalStateException", safe);
}

fn result_byte_array(env: &mut JNIEnv, result: Result<Vec<u8>, String>) -> jbyteArray {
    match result {
        Ok(mut value) => {
            let output = env.byte_array_from_slice(&value)
                .map(|a| a.into_raw())
                .unwrap_or_else(|_| std::ptr::null_mut());
            value.zeroize();
            output
        }
        Err(message) => { throw(env, &message); std::ptr::null_mut() }
    }
}

fn result_string(env: &mut JNIEnv, result: Result<String, String>) -> jstring {
    match result {
        Ok(mut value) => {
            let output = env.new_string(value.as_str())
                .map(|s| s.into_raw())
                .unwrap_or_else(|_| std::ptr::null_mut());
            value.zeroize();
            output
        }
        Err(message) => { throw(env, &message); std::ptr::null_mut() }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeDerivationMessage(
    mut env: JNIEnv, _class: JClass, public_key: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let key: [u8; 32] = bytes(&mut env, public_key)?.try_into().map_err(|_| "Chave pública inválida".to_owned())?;
        Ok(ed25519_derivation_message(&key))
    })).unwrap_or_else(|_| Err("Falha interna na derivação".to_owned()));
    result_byte_array(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeOpenWallet(
    mut env: JNIEnv, _class: JClass, public_key: JByteArray, derivation_seed: JByteArray,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let key: [u8; 32] = bytes(&mut env, public_key)?.try_into().map_err(|_| "Chave pública inválida".to_owned())?;
        let seed = bytes(&mut env, derivation_seed)?;
        let wallet = new_wallet(key, seed)?;
        let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed) as i64;
        if handle <= 0 { return Err("Não foi possível abrir a sessão confidencial".to_owned()); }
        lock_wallets()?.insert(handle, Arc::new(WalletSession::new(wallet)));
        Ok(handle)
    })).unwrap_or_else(|_| Err("Falha interna ao abrir a sessão confidencial".to_owned()));
    match result {
        Ok(handle) => handle as jlong,
        Err(message) => { throw(&mut env, &message); 0 }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeShieldedAddress(
    mut env: JNIEnv, _class: JClass, handle: jlong,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| with_wallet(handle as i64, |wallet| Ok(wallet.shielded_address.to_string()))))
        .unwrap_or_else(|_| Err("Falha ao obter o endereço confidencial".to_owned()));
    result_string(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeScanSol(
    mut env: JNIEnv, _class: JClass, handle: jlong, rpc_url: JString,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let rpc_url = string(&mut env, rpc_url)?;
        with_wallet(handle as i64, |wallet| {
            let (amount, utxos) = scan_sol(wallet, &rpc_url)?;
            serde_json::to_string(&json!({
                "asset": "SOL",
                "amountLamports": amount,
                "utxoCount": utxos
            })).map_err(|_| "Não foi possível formatar o saldo confidencial".to_owned())
        })
    })).unwrap_or_else(|_| Err("Falha ao sincronizar o saldo confidencial".to_owned()));
    result_string(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativePrepareDepositSol(
    mut env: JNIEnv, _class: JClass, handle: jlong, rpc_url: JString, amount: jlong,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let rpc_url = string(&mut env, rpc_url)?;
        let amount = u64::try_from(amount).map_err(|_| "Valor de depósito inválido".to_owned())?;
        with_wallet(handle as i64, |wallet| prepare_deposit_sol(wallet, &rpc_url, amount))
    })).unwrap_or_else(|_| Err("Falha ao preparar o depósito".to_owned()));
    result_byte_array(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativePrepareTransferSol(
    mut env: JNIEnv, _class: JClass, handle: jlong, rpc_url: JString, recipient: JString, amount: jlong,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let rpc_url = string(&mut env, rpc_url)?;
        let recipient = string(&mut env, recipient)?;
        let amount = u64::try_from(amount).map_err(|_| "Valor de transferência inválido".to_owned())?;
        with_wallet(handle as i64, |wallet| prepare_private_sol(wallet, &rpc_url, amount, &recipient, Operation::TransferSol))
    })).unwrap_or_else(|_| Err("Falha ao preparar a transferência confidencial".to_owned()));
    result_byte_array(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativePrepareWithdrawSol(
    mut env: JNIEnv, _class: JClass, handle: jlong, rpc_url: JString, recipient: JString, amount: jlong,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let rpc_url = string(&mut env, rpc_url)?;
        let recipient = string(&mut env, recipient)?;
        let amount = u64::try_from(amount).map_err(|_| "Valor de retirada inválido".to_owned())?;
        with_wallet(handle as i64, |wallet| prepare_private_sol(wallet, &rpc_url, amount, &recipient, Operation::WithdrawSol))
    })).unwrap_or_else(|_| Err("Falha ao preparar a retirada".to_owned()));
    result_byte_array(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativePreparedReview(
    mut env: JNIEnv, _class: JClass, handle: jlong,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| with_wallet(handle as i64, prepared_review)))
        .unwrap_or_else(|_| Err("Falha ao revisar a operação confidencial".to_owned()));
    result_string(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeVerifyAndConsume(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    message: JByteArray,
    hash: JByteArray,
    operation: JString,
    expected_amount: jlong,
    expected_counterparty: JString,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let message = bytes(&mut env, message)?;
        let hash = bytes(&mut env, hash)?;
        let operation = string(&mut env, operation)?;
        let amount = u64::try_from(expected_amount).map_err(|_| "Valor aprovado inválido".to_owned())?;
        let counterparty = string(&mut env, expected_counterparty)?;
        with_wallet(handle as i64, |wallet| {
            Ok(verify_and_consume(wallet, &message, &hash, &operation, amount, &counterparty))
        })
    })).unwrap_or_else(|_| Err("Falha ao validar a revisão da operação".to_owned()));
    match result {
        Ok(true) => 1,
        Ok(false) => 0,
        Err(message) => { throw(&mut env, &message); 0 }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeCancelPrepared(
    mut env: JNIEnv, _class: JClass, handle: jlong,
) {
    let result = catch_unwind(AssertUnwindSafe(|| cancel_prepared(handle as i64)))
        .unwrap_or_else(|_| Err("Falha ao cancelar a operação confidencial".to_owned()));
    if let Err(message) = result {
        throw(&mut env, &message);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lockwallet_custody_local_privacy_PrivacyRingNative_nativeCloseWallet(
    _env: JNIEnv, _class: JClass, handle: jlong,
) {
    if let Ok(mut state) = wallets().lock() {
        if let Some(session) = state.remove(&(handle as i64)) {
            // Do not wait for an in-flight network operation. It will see this
            // flag when it returns, discard its output and drop the key context.
            session.closed.store(true, Ordering::Release);
        }
    }
}


#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey as TestSigningKey};
    use spr_instruction::instruction::{Transact, TransactSolTransferAccounts};
    use spr_interface::instruction::{CircuitId, InputUtxo, OwnerTag, TreeContext};

    fn mock_indexer(replies: Vec<(u16, String)>) -> (String, std::thread::JoinHandle<Vec<String>>) {
        use std::io::{Read, Write};
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/v1/spr?api-key=fixture", listener.local_addr().unwrap());
        listener.set_nonblocking(true).unwrap();
        let server = std::thread::spawn(move || {
            let mut requests = Vec::new();
            for (status, body) in replies {
                let deadline = std::time::Instant::now() + std::time::Duration::from_secs(10);
                let mut stream = loop {
                    match listener.accept() {
                        Ok((stream, _)) => break stream,
                        Err(e) if e.kind() == std::io::ErrorKind::WouldBlock && std::time::Instant::now() < deadline =>
                            std::thread::sleep(std::time::Duration::from_millis(5)),
                        Err(e) => panic!("mock indexer did not receive its request: {e}"),
                    }
                };
                stream.set_read_timeout(Some(std::time::Duration::from_secs(3))).unwrap();
                let mut request = Vec::new();
                let mut buffer = [0u8; 4096];
                loop {
                    let count = stream.read(&mut buffer).unwrap();
                    assert!(count > 0);
                    request.extend_from_slice(&buffer[..count]);
                    let text = String::from_utf8_lossy(&request);
                    if let Some((headers, payload)) = text.split_once("\r\n\r\n") {
                        let length: usize = headers.lines().find_map(|line| {
                            let (name, value) = line.split_once(':')?;
                            name.eq_ignore_ascii_case("content-length").then(|| value.trim().parse().unwrap())
                        }).unwrap();
                        if payload.len() >= length { break; }
                    }
                }
                requests.push(String::from_utf8(request).unwrap());
                write!(stream, "HTTP/1.1 {status} Mock\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len()).unwrap();
            }
            requests
        });
        (url, server)
    }

    fn empty_indexer_page(slot: u64) -> String {
        json!({"jsonrpc":"2.0", "id":"1", "result":{
            "context":{"slot":slot,"blockTime":0}, "outputTreeId":0, "data":[], "paginationToken":null
        }}).to_string()
    }

    #[test]
    fn confidential_sync_recovers_from_rate_limiting_without_dropping_the_required_slot() {
        let (wallet, _) = fixture_wallet();
        let (url, server) = mock_indexer(vec![
            (429, "rate limited".to_owned()), (200, empty_indexer_page(100)), (200, empty_indexer_page(100)),
        ]);
        let indexer = SprIndexer::new(url);
        let assets = AssetRegistry::default();
        let scan = UtxoScan::new(&wallet.keys, &assets).with_indexer_config(IndexerRpcConfig {
            require_slot: Some(100), poll: IndexerPollConfig::new(0, 0, 0),
        });
        let result = retry_private_read_with(|| scan.fetch(&indexer), |_| {}).unwrap();
        assert_eq!(result.spendable.utxos().count(), 0);
        let requests = server.join().unwrap();
        assert_eq!(requests.len(), 3);
        assert!(requests[0].starts_with("POST /v1/spr/getShieldedTransactionsByTags?api-key=fixture "));
        assert!(requests[2].starts_with("POST /v1/spr/getEncryptedUtxosByTags?api-key=fixture "));
        assert!(requests.iter().all(|request| request.contains("\"minContextSlot\":100")));
    }

    #[test]
    fn confidential_sync_refuses_access_denied_and_stale_data_without_returning_zero() {
        let (wallet, _) = fixture_wallet();
        for (status, body, expected) in [
            (403, "provider body with api-key=secret".to_owned(), "LW_SPR_ACCESS_DENIED"),
            (200, empty_indexer_page(99), "LW_SPR_SYNC_FAILED"),
            (200, json!({"jsonrpc":"2.0","id":"1","error":{
                "code":-32016,"message":"Minimum context slot has not been reached","data":{"contextSlot":99}
            }}).to_string(), "LW_SPR_BEHIND"),
        ] {
            let (url, server) = mock_indexer(vec![(status, body)]);
            let indexer = SprIndexer::new(url);
            let assets = AssetRegistry::default();
            let scan = UtxoScan::new(&wallet.keys, &assets).with_indexer_config(IndexerRpcConfig {
                require_slot: Some(100), poll: IndexerPollConfig::new(0, 0, 0),
            });
            let error = retry_private_read_with(|| scan.fetch(&indexer), |_| {}).unwrap_err();
            let detail = format!("{error:?}");
            assert_eq!(privacy_sync_error(error), expected, "{detail}");
            assert_eq!(server.join().unwrap().len(), 1);
        }
    }

    #[test]
    fn confidential_sync_retries_only_transient_reads_and_has_a_fixed_budget() {
        let mut reads = 0;
        let mut waits = Vec::new();
        let result: Result<(), _> = retry_private_read_with(|| {
            reads += 1;
            Err(ClientError::IndexerUnavailable("offline".to_owned()))
        }, |delay| waits.push(delay.as_millis()));
        assert!(result.is_err());
        assert_eq!(reads, 4);
        assert_eq!(waits, [250, 750, 1_500]);
    }

    #[test]
    fn confidential_slot_read_recovers_before_capturing_the_scans_minimum_slot() {
        let mut reads = 0;
        let slot = retry_private_read_with(|| {
            reads += 1;
            if reads < 3 { Err(ClientError::Rpc("get_slot: transport error".to_owned())) }
            else { Ok(123u64) }
        }, |_| {}).unwrap();
        assert_eq!(slot, 123);
        assert_eq!(reads, 3);
    }

    #[test]
    fn confidential_urls_keep_rpc_and_service_paths_separate() {
        let rpc = "https://mainnet.helius-rpc.com/?api-key=a%2Bb";
        let service = "https://mainnet.helius-rpc.com/v1/spr?api-key=a%2Bb";
        assert_eq!(helius_urls(rpc).unwrap(), (rpc.to_owned(), service.to_owned()));
        assert_eq!(helius_urls(service).unwrap(), (rpc.to_owned(), service.to_owned()));
        for bad in [
            "https://user:pass@mainnet.helius-rpc.com/?api-key=x",
            "https://mainnet.helius-rpc.com/?api-key=x#fragment",
            "https://mainnet.helius-rpc.com/?api-key=x&api-key=y",
            "https://mainnet.helius-rpc.com/other?api-key=x",
        ] { assert!(helius_urls(bad).is_err()); }
    }

    fn fixture_wallet_with_seed(seed_byte: u8) -> (WalletContext, [u8; 32]) {
        let signing = TestSigningKey::from_bytes(&[seed_byte; 32]);
        let public_key = signing.verifying_key().to_bytes();
        let derivation_message = ed25519_derivation_message(&public_key);
        let signature = signing.sign(&derivation_message).to_bytes().to_vec();
        (new_wallet(public_key, signature).expect("valid TSPP derivation"), public_key)
    }

    fn fixture_wallet() -> (WalletContext, [u8; 32]) {
        fixture_wallet_with_seed(7u8)
    }

    fn build_valid_deposit_v1(wallet: &WalletContext, amount: u64, memo: Option<Vec<u8>>) -> solana_message::VersionedMessage {
        let ix = Deposit {
            tree: pda::tree(0),
            depositor: Pubkey::new_from_array(wallet.public_key),
            deposits: vec![AssetDeposit {
                asset: DepositAsset::Sol,
                view_tag: wallet.shielded_address.confidential_view_tag().unwrap(),
                owner: wallet.shielded_address.owner_hash().unwrap(),
                amount,
                memo,
            }],
        }
        .instruction()
        .unwrap();
        let payer = Address::new_from_array(wallet.public_key);
        compile_message(
            &payer,
            &[ix],
            solana_hash::Hash::new_from_array([5u8; 32]),
            ComputeBudgetConfig::for_instruction_count(1),
        )
        .unwrap()
    }

    fn build_transact_fixture(
        wallet: &WalletContext,
        interface_transfers: Vec<InterfaceTransfer>,
        interface_accounts: Vec<TransactInterfaceTransferAccounts>,
        recipient_tag: [u8; 32],
    ) -> (solana_message::VersionedMessage, ExpectedTransactWitness) {
        let nul = [0x33u8; 32];
        let utxo_hash = [0x44u8; 32];
        let private_tx_hash = [0x55u8; 32];
        let tx_viewing_pk = [0x66u8; 33];
        let salt = [0x77u8; 16];
        let dummy_tag = [0x99u8; 32];
        let outputs = vec![
            TransactOutput {
                utxo_hash,
                owner_tag: OwnerTag::Inline(recipient_tag),
                data: Some(vec![1, 2, 3, 4]),
            },
            TransactOutput {
                utxo_hash: [0x45u8; 32],
                owner_tag: OwnerTag::Inline(dummy_tag),
                data: Some(vec![5, 6, 7, 8]),
            },
        ];
        let ix_data = TransactIxData {
            expiry_unix_ts: u64::MAX,
            tx_viewing_pk,
            salt,
            interface_transfers,
            data_hash: None,
            ring_data_hash: None,
            outputs: outputs.clone(),
            messages: Vec::new(),
            private_tx_hash,
            circuit: CircuitId::ConfidentialSigner(1, 2, spr_interface::N_PUBLIC_SLOTS as u8),
            proof: TransactProof {
                a: [1u8; 32],
                b: [2u8; 128],
                c: [3u8; 32],
            },
            inputs: vec![InputUtxo {
                nullifier_hash: nul,
                tree_index: 0,
            }],
            tree_contexts: vec![TreeContext {
                utxo_tree_root_index: 0,
                nullifier_tree_root_index: 0,
            }],
        };
        let ix = Transact {
            payer: Pubkey::new_from_array(wallet.public_key),
            input_trees: vec![pda::tree(0)],
            output_tree: pda::tree(0),
            owner_signers: vec![Pubkey::new_from_array(wallet.public_key)],
            interface_transfer_accounts: interface_accounts,
            data: ix_data,
        }
        .instruction();
        let payer = Address::new_from_array(wallet.public_key);
        let msg = compile_message(
            &payer,
            &[ix],
            solana_hash::Hash::new_from_array([8u8; 32]),
            ComputeBudgetConfig::for_instruction_count(1),
        )
        .unwrap();
        let witness = ExpectedTransactWitness {
            output_tree: pda::tree(0).to_bytes(),
            private_tx_hash,
            tx_viewing_pk,
            salt,
            outputs,
            resolved_owner_tags: vec![recipient_tag, dummy_tag],
            nullifiers: vec![nul],
        };
        (msg, witness)
    }

    #[test]
    fn derives_a_shielded_identity_from_the_wallet_domain_signature() {
        let (wallet, public_key) = fixture_wallet();
        assert_eq!(
            wallet.shielded_address.solana_address().expect("owner address").to_bytes(),
            public_key
        );
        assert_ne!(wallet.shielded_address.viewing_pubkey.as_bytes(), &[0u8; 33]);
        assert_ne!(wallet.shielded_address.nullifier_pubkey, [0u8; 32]);
    }

    #[test]
    fn refuses_a_derivation_signature_from_another_wallet() {
        let signing = TestSigningKey::from_bytes(&[9u8; 32]);
        let public_key = signing.verifying_key().to_bytes();
        let other = TestSigningKey::from_bytes(&[10u8; 32]);
        let message = ed25519_derivation_message(&public_key);
        let signature = other.sign(&message).to_bytes().to_vec();
        assert!(new_wallet(public_key, signature).is_err());
    }

    #[test]
    fn r3_deposit_rejects_amount_smuggled_in_memo_and_account_role_tampering() {
        let (mut wallet, pk) = fixture_wallet();
        let counterparty = bs58::encode(pk).into_string();
        let approved_amount = 250_000_000u64;

        // 1. Valid canonical deposit passes save_prepared and single-use verify_and_consume.
        let valid_msg = build_valid_deposit_v1(&wallet, approved_amount, None);
        let bytes = save_prepared(
            &mut wallet,
            Operation::DepositSol,
            approved_amount,
            counterparty.clone(),
            None,
            None,
            None,
            valid_msg,
            120,
        )
        .expect("valid deposit");
        let digest = Sha256::digest(&bytes);
        // Mismatched Kotlin metadata (wrong amount or wrong counterparty or wrong op) rejected without consuming!
        assert!(!verify_and_consume(&mut wallet, &bytes, &digest, "deposit_sol", approved_amount + 1, &counterparty));
        assert!(!verify_and_consume(&mut wallet, &bytes, &digest, "deposit_sol", approved_amount, "11111111111111111111111111111111"));
        assert!(!verify_and_consume(&mut wallet, &bytes, &digest, "withdraw_sol", approved_amount, &counterparty));
        assert!(wallet.prepared.is_some());
        // Exact match succeeds once and rejects replay.
        assert!(verify_and_consume(&mut wallet, &bytes, &digest, "deposit_sol", approved_amount, &counterparty));
        assert!(wallet.prepared.is_none());
        assert!(!verify_and_consume(&mut wallet, &bytes, &digest, "deposit_sol", approved_amount, &counterparty));

        // 2. Adversarial deposit: real amount is 900_000_000, while approved_amount LE bytes are smuggled in memo!
        let smuggled = build_valid_deposit_v1(
            &wallet,
            900_000_000,
            Some(approved_amount.to_le_bytes().to_vec()),
        );
        let solana_message::VersionedMessage::V1(smuggled_v1) = &smuggled else { panic!("expected v1") };
        assert!(validate_v1_semantics(
            smuggled_v1,
            &wallet.shielded_address,
            pk,
            Operation::DepositSol,
            approved_amount,
            &counterparty,
            None,
            None,
        )
        .is_err());

        // 3. Swapping account positions (tree vs sol_interface, both writable) must fail closed!
        let mut swapped_v1 = match build_valid_deposit_v1(&wallet, approved_amount, None) {
            solana_message::VersionedMessage::V1(m) => m,
            _ => panic!("expected v1"),
        };
        swapped_v1.instructions[0].accounts.swap(0, 4);
        assert!(validate_v1_semantics(
            &swapped_v1,
            &wallet.shielded_address,
            pk,
            Operation::DepositSol,
            approved_amount,
            &counterparty,
            None,
            None,
        )
        .is_err());
    }

    #[test]
    fn r3_withdraw_and_transfer_enforce_exact_settlement_commitments_and_recipient_binding() {
        let (mut wallet, pk) = fixture_wallet();
        let (recipient_wallet, _) = fixture_wallet_with_seed(21u8);
        let dest_pub = Pubkey::new_from_array([42u8; 32]);
        let wrong_dest = Pubkey::new_from_array([43u8; 32]);
        let amount = 150_000_000u64;

        // 1. Valid WithdrawSol passes, while wrong amount, wrong destination, swapped accounts, or SolDeposit leg fail.
        let own_tag = wallet.shielded_address.confidential_view_tag().unwrap();
        let (withdraw_msg, withdraw_witness) = build_transact_fixture(
            &wallet,
            vec![InterfaceTransfer::SolWithdrawal { amount }],
            vec![TransactInterfaceTransferAccounts::Sol(TransactSolTransferAccounts {
                recipient: dest_pub,
            })],
            own_tag,
        );
        let dest_b58 = Address::new_from_array(dest_pub.to_bytes()).to_string();
        let wrong_b58 = Address::new_from_array(wrong_dest.to_bytes()).to_string();
        let solana_message::VersionedMessage::V1(withdraw_v1) = &withdraw_msg else { panic!("v1") };

        assert!(validate_v1_semantics(
            withdraw_v1,
            &wallet.shielded_address,
            pk,
            Operation::WithdrawSol,
            amount,
            &dest_b58,
            None,
            Some(&withdraw_witness),
        )
        .is_ok());
        // Wrong approved amount or wrong destination rejected!
        assert!(validate_v1_semantics(
            withdraw_v1,
            &wallet.shielded_address,
            pk,
            Operation::WithdrawSol,
            amount + 1,
            &dest_b58,
            None,
            Some(&withdraw_witness),
        )
        .is_err());
        assert!(validate_v1_semantics(
            withdraw_v1,
            &wallet.shielded_address,
            pk,
            Operation::WithdrawSol,
            amount,
            &wrong_b58,
            None,
            Some(&withdraw_witness),
        )
        .is_err());

        // Swapping the two writable settlement accounts (sol_interface vs recipient) MUST be rejected!
        let mut swapped_settlement = withdraw_v1.clone();
        let acc_len = swapped_settlement.instructions[0].accounts.len();
        swapped_settlement.instructions[0].accounts.swap(acc_len - 2, acc_len - 1);
        assert!(validate_v1_semantics(
            &swapped_settlement,
            &wallet.shielded_address,
            pk,
            Operation::WithdrawSol,
            amount,
            &dest_b58,
            None,
            Some(&withdraw_witness),
        )
        .is_err());

        // 2. Valid TransferSol bound to recipient_wallet.shielded_address passes; modifying shielded recipient or commitments fails!
        let rec_shielded_str = recipient_wallet.shielded_address.to_string();
        let rec_pub_str = recipient_wallet.shielded_address.solana_address().unwrap().to_string();
        let rec_tag = recipient_wallet.shielded_address.confidential_view_tag().unwrap();
        let (transfer_msg, transfer_witness) = build_transact_fixture(
            &wallet,
            Vec::new(),
            Vec::new(),
            rec_tag,
        );
        let transfer_bytes = save_prepared(
            &mut wallet,
            Operation::TransferSol,
            amount,
            rec_pub_str.clone(),
            Some(rec_shielded_str.clone()),
            Some(rec_shielded_str.clone()),
            Some(transfer_witness.clone()),
            transfer_msg.clone(),
            200,
        )
        .expect("valid transfer_sol");

        // Trying to verify_and_consume with a different shielded recipient fails closed!
        let other_shielded_str = wallet.shielded_address.to_string();
        let transfer_digest = Sha256::digest(&transfer_bytes);
        assert!(!verify_and_consume(
            &mut wallet,
            &transfer_bytes,
            &transfer_digest,
            "transfer_sol",
            amount,
            &other_shielded_str,
        ));
        assert!(wallet.prepared.is_some());

        // Tampering with private_tx_hash witness or output commitment fails closed!
        let solana_message::VersionedMessage::V1(transfer_v1) = &transfer_msg else { panic!("v1") };
        let mut tampered_witness = transfer_witness.clone();
        tampered_witness.private_tx_hash[0] ^= 0xff;
        assert!(validate_v1_semantics(
            transfer_v1,
            &wallet.shielded_address,
            pk,
            Operation::TransferSol,
            amount,
            &rec_pub_str,
            Some(&rec_shielded_str),
            Some(&tampered_witness),
        )
        .is_err());

        // Consuming with exact approved parameters succeeds once.
        assert!(verify_and_consume(
            &mut wallet,
            &transfer_bytes,
            &transfer_digest,
            "transfer_sol",
            amount,
            &rec_shielded_str,
        ));
        assert!(wallet.prepared.is_none());
    }

    #[test]
    fn cancel_prepared_discards_the_operation() {
        let (mut wallet, pk) = fixture_wallet();
        let counterparty = bs58::encode(pk).into_string();
        let msg = build_valid_deposit_v1(&wallet, 500_000_000, None);
        save_prepared(
            &mut wallet,
            Operation::DepositSol,
            500_000_000,
            counterparty,
            None,
            None,
            None,
            msg,
            100,
        )
        .expect("save deposit");
        let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed) as i64;
        lock_wallets().expect("wallet map").insert(handle, Arc::new(WalletSession::new(wallet)));
        cancel_prepared(handle).expect("cancel");
        with_wallet(handle, |wallet| {
            assert!(wallet.prepared.is_none());
            Ok(())
        })
        .expect("session remains active");
        lock_wallets().expect("wallet map").remove(&handle);
    }
}
