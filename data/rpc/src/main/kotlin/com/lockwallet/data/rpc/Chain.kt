package com.lockwallet.data.rpc

import com.lockwallet.core.solana.MalformedException
import com.lockwallet.core.solana.Pda
import com.lockwallet.core.solana.ProgramIds
import com.lockwallet.core.solana.SolanaPublicKey
import com.lockwallet.core.solana.analyzer.AnalysisContext
import com.lockwallet.core.solana.analyzer.MintFacts
import com.lockwallet.core.solana.analyzer.Op
import com.lockwallet.core.solana.analyzer.TokenAccountFacts
import com.lockwallet.core.solana.state.MintState
import com.lockwallet.core.solana.state.StakeAccountState
import com.lockwallet.core.solana.state.StakeLifecycle
import com.lockwallet.core.solana.state.StakeState
import com.lockwallet.core.solana.state.TokenAccountState
import com.lockwallet.core.solana.state.TokenPolicy
import com.lockwallet.core.solana.state.TokenState

/** A token account owned by the wallet, with its mint facts and the Token-2022 default-deny verdict. */
data class TokenHolding(
    val account: SolanaPublicKey,
    val state: TokenAccountState,
    val mint: MintState?,
    val verdict: TokenPolicy.Verdict,
    val name: String?,
    val symbol: String?,
    val isAta: Boolean,
) {
    val program: SolanaPublicKey get() = state.program
    val decimals: Int get() = mint?.decimals ?: 0
    /** Sendable only with parsed mint, allowed policy, not frozen. Metadata never authorises anything (spec §14.3). */
    val sendable: Boolean get() = mint != null && verdict.allowed && !state.frozen && state.amount > 0
    val closable: Boolean get() = verdict.allowed && !state.frozen && (state.amount == 0L || state.isNative) && state.closeAuthority.let { it == null || it == state.owner }
    fun accountFacts() = TokenAccountFacts(account, program, state.mint, state.owner, state.amount, state.delegate != null, state.frozen)
    fun mintFacts() = mint?.let { MintFacts(state.mint, program, it.decimals, verdict, it.freezeAuthority != null) }
}

/** [rewardsChecked]: getInflationReward for the last epoch answered (so a null [lastReward] means "no reward", not "unknown"). */
data class StakeView(val address: SolanaPublicKey, val lamports: Long, val state: StakeAccountState, val lifecycle: StakeLifecycle, val seed: String?, val lastReward: InflationReward?,
    val rewardsChecked: Boolean = false) {
    /** Actions only for accounts this wallet fully controls (never touch authorities — spec §23.2). */
    fun controlledBy(w: SolanaPublicKey) = state.staker == w && state.withdrawer == w
}

/** Result of a chain state read indicating whether two independent RPCs cross-checked it. */
data class VerifiedRead<out T>(val value: T, val crossChecked: Boolean)

/** Read-only chain queries for the UI. Every value comes from the RPC; nothing is invented. Blocking. */
class ChainReader(private val net: NetworkManager) {
    fun balance(owner: SolanaPublicKey): Long = net.withFallback { it.getBalance(owner) }
    fun rentExempt(size: Long): Long = net.withFallback { it.getMinimumBalanceForRentExemption(size) }
    fun account(k: SolanaPublicKey): AccountData? = net.withFallback { it.getAccountInfo(k) }

    /**
     * Cross-checks balance across primary and independent secondary RPCs when available.
     * Rethrows active state divergence or genesis mismatch (fails closed); falls back with
     * [VerifiedRead.crossChecked] = false only when the secondary endpoint is unavailable.
     */
    fun balanceVerified(owner: SolanaPublicKey): VerifiedRead<Long> {
        try {
            return VerifiedRead(net.getBalanceVerified(owner), crossChecked = true)
        } catch (e: RpcException) {
            if (e.kind == RpcException.Kind.MALFORMED || e.kind == RpcException.Kind.WRONG_NETWORK) throw e
        }
        return VerifiedRead(balance(owner), crossChecked = false)
    }

    /**
     * Cross-checks account info across primary and independent secondary RPCs when available.
     * Rethrows active state divergence or genesis mismatch (fails closed); falls back with
     * [VerifiedRead.crossChecked] = false only when the secondary endpoint is unavailable.
     */
    fun accountVerified(k: SolanaPublicKey): VerifiedRead<AccountData?> {
        try {
            return VerifiedRead(net.getAccountInfoVerified(k), crossChecked = true)
        } catch (e: RpcException) {
            if (e.kind == RpcException.Kind.MALFORMED || e.kind == RpcException.Kind.WRONG_NETWORK) throw e
        }
        return VerifiedRead(account(k), crossChecked = false)
    }
    fun epoch(): EpochInfo = net.withFallback { it.getEpochInfo() }
    fun validators(): List<ValidatorInfo> = net.withFallback { it.getVoteAccounts() }

    /**
     * M-20 (TOCTOU): rebuilds the [AnalysisContext] for exactly the operations in [ops], reading the
     * current on-chain state immediately before signing — never reusing the prepare-time copy.
     * Only the facts the analyzer's context checks need are fetched, and only when an op needs
     * them: token accounts + mints for token ops, the validator map for stake delegation. SOL-only
     * transactions read nothing and return an empty context.
     *
     * Trust bar mirrors prepare time: token accounts come from [accountVerified] (dual-RPC when
     * available), mints from [NetworkManager.getMultipleAccountsVerified] — a one-node fallback is
     * not enough for the mint-policy decision, so disagreement or an unavailable secondary fails
     * closed (throws [RpcException] and the caller must refuse to sign). An account that no longer
     * exists is omitted, which makes the analyzer block for a source/close account
     * (`TOKEN_UNVERIFIED_CONTEXT`); a destination omitted the same way is skipped by the analyzer,
     * exactly as at prepare time when its ATA did not exist yet. Unparseable account/mint bytes fail
     * closed as [RpcException.Kind.MALFORMED] instead of being silently treated as "unknown".
     */
    fun freshContextFor(ops: List<Op>): AnalysisContext {
        val tokenAddrs = linkedSetOf<SolanaPublicKey>()
        val mints = linkedSetOf<SolanaPublicKey>()
        var needsValidators = false
        for (op in ops) when (op) {
            is Op.TokenTransfer -> { tokenAddrs += op.source; tokenAddrs += op.dest; mints += op.mint }
            is Op.TokenClose -> tokenAddrs += op.account
            is Op.CreateAta -> mints += op.mint
            is Op.StakeDelegate -> needsValidators = true
            else -> {}
        }
        if (tokenAddrs.isEmpty() && mints.isEmpty() && !needsValidators) return AnalysisContext()
        val states = HashMap<SolanaPublicKey, TokenAccountState>()
        val accounts = HashMap<SolanaPublicKey, TokenAccountFacts>()
        for (addr in tokenAddrs) {
            val acc = accountVerified(addr).value ?: continue
            // An existing account owned by another program is not a token account at all: omit it
            // (the analyzer then blocks for a source/close account, as for an absent one) instead
            // of feeding non-token bytes to the parser.
            if (acc.owner !in ProgramIds.TOKEN_PROGRAMS) continue
            val st = try { TokenState.parseAccount(acc.owner, acc.data) } catch (_: MalformedException) {
                throw RpcException(RpcException.Kind.MALFORMED, "conta de token ilegível")
            }
            states[addr] = st
            accounts[addr] = TokenAccountFacts(addr, st.program, st.mint, st.owner, st.amount, st.delegate != null, st.frozen)
        }
        val mintFacts = HashMap<SolanaPublicKey, MintFacts>()
        if (mints.isNotEmpty()) {
            val verified = net.getMultipleAccountsVerified(mints.toList())
            // The mint verdict is judged with the extensions of a payer-owned account of that mint,
            // exactly as prepare time judges it with the source holding — never with a third party's
            // destination account, whose extensions must not decide whether the payer's token can move.
            val payerExts = HashMap<SolanaPublicKey, List<Int>>()
            for (op in ops) when (op) {
                is Op.TokenTransfer -> states[op.source]?.let { payerExts[op.mint] = it.extensions }
                is Op.TokenClose -> states[op.account]?.let { payerExts[it.mint] = it.extensions }
                else -> {}
            }
            verified.forEachIndexed { i, acc ->
                val key = mints.elementAt(i)
                val m = acc?.takeIf { it.owner in ProgramIds.TOKEN_PROGRAMS }?.let { a ->
                    try { TokenState.parseMint(a.owner, a.data) } catch (_: MalformedException) {
                        throw RpcException(RpcException.Kind.MALFORMED, "mint ilegível")
                    }
                } ?: return@forEachIndexed // missing/unparseable mint stays absent: the analyzer blocks it
                mintFacts[key] = MintFacts(key, m.program, m.decimals,
                    TokenPolicy.judge(m.extensions, payerExts[key] ?: emptyList()), m.freezeAuthority != null)
            }
        }
        val validators = if (needsValidators) validators().associate { it.vote to it.delinquent } else null
        return AnalysisContext(accounts, mintFacts, validators)
    }
    fun minimumDelegation(): Long = net.withFallback { it.getStakeMinimumDelegation() }
    fun history(owner: SolanaPublicKey, limit: Int = 20): List<SignatureInfo> = net.withFallback { it.getSignaturesForAddress(owner, limit) }
    fun detail(sig: String): TransactionDetail? = net.withFallback { it.getTransaction(sig) }

    /** Network fee of the message these instructions compile to (fee does not depend on amounts). Null = unknown. */
    fun fee(payer: SolanaPublicKey, ixs: List<com.lockwallet.core.solana.tx.Instruction>): Long? = net.withFallback { c ->
        val bh = c.getLatestBlockhash()
        c.getFeeForMessage(com.lockwallet.core.solana.tx.LegacyMessage.compile(payer, bh.blockhash, ixs).serialize())
    }

    fun tokens(owner: SolanaPublicKey): List<TokenHolding> {
        val accounts = ProgramIds.TOKEN_PROGRAMS.flatMap { p ->
            net.withFallback { it.getTokenAccountsByOwner(owner, p) }.mapNotNull { a ->
                if (a.owner != p) return@mapNotNull null
                try { a.address to TokenState.parseAccount(p, a.data) } catch (_: MalformedException) { null }
            }
        }.filter { it.second.owner == owner }
        val mintKeys = accounts.map { it.second.mint }.distinct()
        val mints = HashMap<SolanaPublicKey, MintState?>()
        mintKeys.chunked(100).forEach { chunk ->
            // Mint extensions decide whether a token can be sent. A one-node fallback is not enough
            // for this security decision; if independent RPCs disagree or one is unavailable, fail closed.
            val verified = runCatching { net.getMultipleAccountsVerified(chunk) }.getOrNull()
            if (verified == null) {
                chunk.forEach { mints[it] = null }
            } else {
                verified.forEachIndexed { i, a ->
                    mints[chunk[i]] = a?.takeIf { it.owner in ProgramIds.TOKEN_PROGRAMS }?.let { acc ->
                        try { TokenState.parseMint(acc.owner, acc.data) } catch (_: MalformedException) { null }
                    }
                }
            }
        }
        // Legacy metadata (Metaplex PDA); Token-2022 metadata only when stored in the mint itself.
        val legacyMints = mintKeys.filter { mints[it]?.program == ProgramIds.SPL_TOKEN_LEGACY }
        val metaplex = HashMap<SolanaPublicKey, Pair<String, String>>()
        legacyMints.chunked(100).forEach { chunk ->
            val pdas = chunk.map { Pda.metaplexMetadata(it) }
            try {
                net.withFallback { it.getMultipleAccounts(pdas) }.forEachIndexed { i, a ->
                    if (a != null && a.owner == ProgramIds.METAPLEX_METADATA) {
                        try { TokenState.parseMetaplex(a.data, chunk[i])?.let { m -> metaplex[chunk[i]] = m.name to m.symbol } } catch (_: MalformedException) {}
                    }
                }
            } catch (_: RpcException) { /* metadata is optional decoration */ }
        }
        return accounts.map { (addr, st) ->
            val m = mints[st.mint]
            val verdict = when {
                m == null -> TokenPolicy.Verdict(false, listOf("mint ilegível ou ausente"))
                m.program != st.program -> TokenPolicy.Verdict(false, listOf("programa da mint diverge da conta"))
                else -> TokenPolicy.judge(m.extensions, st.extensions)
            }
            val inMint = m?.metadata?.takeIf { m.metadataPointer == st.mint }
            val (name, symbol) = inMint?.let { it.name to it.symbol } ?: metaplex[st.mint] ?: (null to null)
            TokenHolding(addr, st, m, verdict, name?.ifBlank { null }, symbol?.ifBlank { null }, Pda.associatedTokenAddress(owner, st.mint, st.program) == addr)
        }.sortedWith(compareByDescending<TokenHolding> { it.state.amount > 0 }.thenBy { it.symbol ?: it.state.mint.toBase58() })
    }

    companion object {
        /**
         * Deterministic stake seeds scanned from chain. Must cover every seed [nextStakeSeed]
         * can hand out (0 until 64): with fewer seeds, accounts at seed ≥ 16 were invisible and
         * unmanageable whenever getProgramAccounts was unavailable (M-52). 64 keys still fit one
         * getMultipleAccounts call (≤ 100 keys, batched by 10).
         */
        const val STAKE_SEEDS = 64
        fun stakeSeed(i: Int) = "stake:$i"
        fun stakeAddress(owner: SolanaPublicKey, i: Int) = Pda.createWithSeed(owner, stakeSeed(i), ProgramIds.STAKE)
    }

    /** Stake accounts from the wallet's deterministic seeds plus (best effort) any other with this withdrawer. */
    fun stakes(owner: SolanaPublicKey): Pair<List<StakeView>, EpochInfo> {
        val ep = epoch()
        val seeded = (0 until STAKE_SEEDS).map { stakeAddress(owner, it) }
        val found = LinkedHashMap<SolanaPublicKey, Pair<AccountData, String?>>()
        net.withFallback { it.getMultipleAccounts(seeded) }.forEachIndexed { i, a -> if (a != null) found[seeded[i]] = a to stakeSeed(i) }
        try { net.withFallback { it.getStakeAccountsByWithdrawer(ProgramIds.STAKE, owner) }.forEach { if (it.address !in found) found[it.address] = it to null } }
        catch (_: RpcException) { /* some public RPCs disable getProgramAccounts */ }
        val views = found.values.mapNotNull { (a, seed) ->
            if (a.owner != ProgramIds.STAKE) return@mapNotNull null
            val st = try { StakeState.parse(a.data) } catch (_: MalformedException) { return@mapNotNull null }
            StakeView(a.address, a.lamports, st, StakeState.lifecycle(st, ep.epoch), seed, null)
        }
        val rewards: List<InflationReward?>? = if (ep.epoch > 0 && views.isNotEmpty()) try {
            net.withFallback { it.getInflationReward(views.map { v -> v.address }, ep.epoch - 1) }
        } catch (_: RpcException) { null } else null
        return views.mapIndexed { i, v -> v.copy(lastReward = rewards?.getOrNull(i), rewardsChecked = rewards != null) } to ep
    }

    /** First seed index with no account yet and an address OFF the Ed25519 curve (for a new stake account /
     *  split destination). The Solana runtime rejects createAccountWithSeed whose derived address is a valid
     *  curve point (V-07 STKC — measured for ~50% of owners in the 5.5.0/5.6.0 campaigns), so such an index
     *  can never hold an account and is skipped instead of being returned forever. */
    fun nextStakeSeed(owner: SolanaPublicKey): Int {
        val candidates = (0 until STAKE_SEEDS * 4)
            .map { i -> i to stakeAddress(owner, i) }
            .filterNot { (_, addr) -> com.lockwallet.core.solana.Ed25519Curve.isOnCurve(addr.toByteArray()) }
        val used = candidates.map { it.second }.chunked(100).flatMap { c -> net.withFallback { it.getMultipleAccounts(c) } }
        return candidates.getOrNull(used.indexOfFirst { it == null })?.first
            ?: throw RpcException(RpcException.Kind.MALFORMED, "no free stake seed")
    }
}
