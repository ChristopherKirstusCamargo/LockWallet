#!/usr/bin/env python3
"""Independent oracle for the LWLE v2 local envelope (ADR 0024).

Shares no code with the Kotlin implementation. Primitives: libsodium Argon2id (PyNaCl), HKDF-SHA-256 written
out from RFC 5869 with hmac/hashlib, AES-256-GCM from pycryptodome, struct for the layout. Material and public
keys come from the already-verified lwle-v1.json vectors (themselves produced by independent BIP-39/SLIP-10 oracles).

Usage:  python generate_lwle_v2.py <vectors-dir>      (reads lwle-v1.json, writes lwle-v2.json; deterministic)
"""
import hashlib, hmac, json, pathlib, random, struct, sys

from Crypto.Cipher import AES
import nacl.pwhash.argon2id as sodium_argon2id

vectors = pathlib.Path(sys.argv[1]).resolve()
v1 = json.load(open(vectors / "lwle-v1.json"))
rng = random.Random(0x5C0DE52026)
rb = lambda n: bytes(rng.getrandbits(8) for _ in range(n))

PIN = "480917"  # TEST_ONLY public fixture PIN
WRAP_INFO = b"LockWallet/LWLE/v2/pin-wrap\x00"


def hkdf_sha256(ikm, salt, info, length):
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    out, t, i = b"", b"", 1
    while len(out) < length:
        t = hmac.new(prk, t + info + bytes([i]), hashlib.sha256).digest()
        out += t
        i += 1
    return out[:length]


def gcm(key, nonce, aad, pt):
    c = AES.new(key, AES.MODE_GCM, nonce=nonce, mac_len=16)
    c.update(aad)
    ct, tag = c.encrypt_and_digest(pt)
    return ct + tag


def header(c, **kw):
    f = {**dict(version=2, suite=1, schema=2, kdf_alg=1, kek_gen=1, flags=0, mlen=len(c["material"]), mem=c["mem"],
                iters=c["iters"], lanes=1, kind=c["kind"], profile=c["profile"], account=c["account"], mode=c["mode"]), **kw}
    return (b"LWLE" + bytes([f["version"], f["suite"]]) + c["vault_id"] + c["material_id"] +
            bytes([f["kind"], f["schema"], f["profile"]]) + struct.pack(">I", f["account"]) + c["pub"] +
            bytes([f["kdf_alg"]]) + struct.pack(">I", f["mem"]) + bytes([f["iters"], f["lanes"]]) +
            c["pin_salt"] + c["wrap_salt"] + c["alias_id"] + bytes([f["kek_gen"], f["mode"], f["flags"]]) +
            struct.pack(">H", f["mlen"]))


def envelope(c, h=None):
    h = h or header(c)
    wrap = hkdf_sha256(c["master"], c["wrap_salt"], WRAP_INFO + hashlib.sha256(h).digest(), 32)
    seed_ct = gcm(c["dek"], c["seed_nonce"], b"lock-local-seed-v2\x00" + h, c["material"])
    dek_pin = gcm(wrap, c["dekpin_nonce"], b"lock-local-pin-v2\x00" + h, c["dek"])
    blob = gcm(c["kek"], c["hw_iv"], b"lock-local-hw-v2\x00" + h, dek_pin)
    return (h + c["seed_nonce"] + struct.pack(">I", len(seed_ct)) + seed_ct + c["dekpin_nonce"] + c["hw_iv"] +
            struct.pack(">H", len(blob)) + blob), wrap


positive = []
plan = [("LWLE2-12W-STRONG", 0, 65536, 3, 1), ("LWLE2-24W-MIN", 1, 19456, 2, 1), ("LWLE2-KEYPAIR-M32", 2, 32768, 4, 1),
        # H-02: a rotated vault writes kek_gen 0x02; the oracle must produce one such envelope (same suite, new generation).
        ("LWLE2-12W-GEN2", 0, 65536, 3, 2)]
for cid, src, mem, iters, gen in plan:
    s = v1["positive"][src]
    c = dict(vault_id=rb(16), material_id=rb(16), kind=int(s["kind"]), profile=int(s["profile"]), account=int(s["account"]),
             pub=bytes.fromhex(s["pub"]), pin_salt=rb(16), wrap_salt=rb(16), alias_id=rb(16), mode=int(s["auth"]),
             material=bytes.fromhex(s["material"]), dek=rb(32), seed_nonce=rb(12), dekpin_nonce=rb(12), hw_iv=rb(12), kek=rb(32),
             mem=mem, iters=iters)
    c["master"] = sodium_argon2id.kdf(32, PIN.encode("ascii"), c["pin_salt"], opslimit=iters, memlimit=mem * 1024)
    env, wrap = envelope(c, header(c, kek_gen=gen))
    assert len(env) == len(c["material"]) + 259
    positive.append({"id": cid, "pin": PIN, "memory_kib": mem, "iterations": iters, "parallelism": 1, "kek_gen": gen,
                     **{k: (v.hex() if isinstance(v, bytes) else v) for k, v in c.items() if k not in ("mem", "iters")},
                     "pin_wrap": wrap.hex(), "envelope_hex": env.hex()})

c0 = {k: (bytes.fromhex(v) if isinstance(v, str) and k in ("vault_id", "material_id", "pub", "pin_salt", "wrap_salt", "alias_id", "material",
                                                           "dek", "seed_nonce", "dekpin_nonce", "hw_iv", "kek", "master") else v)
      for k, v in positive[0].items()}
c0["mem"], c0["iters"] = c0["memory_kib"], c0["iterations"]
good = bytes.fromhex(positive[0]["envelope_hex"])
mlen = len(c0["material"])
negative = []
def N(i, err, data): negative.append({"id": i, "expected_error": err, "envelope_hex": data.hex()})
H = lambda **kw: envelope(c0, header(c0, **kw))[0]
N("LWLE2-NEG-EMPTY", "BAD_SIZE", b"")
N("LWLE2-NEG-TRUNC-1", "BAD_SIZE", good[:-1])
N("LWLE2-NEG-TRAILING-1", "LENGTH_MISMATCH", good + b"\x00")
N("LWLE2-NEG-MAGIC", "BAD_MAGIC", b"LWLX" + good[4:])
N("LWLE2-NEG-VERSION-3", "UNSUPPORTED_VERSION", good[:4] + b"\x03" + good[5:])
N("LWLE2-NEG-VERSION-0", "UNSUPPORTED_VERSION", good[:4] + b"\x00" + good[5:])
N("LWLE2-NEG-SUITE", "BAD_SUITE", H(suite=2))
N("LWLE2-NEG-SCHEMA-1", "BAD_SCHEMA", H(schema=1))
N("LWLE2-NEG-KIND", "BAD_MATERIAL_KIND", H(kind=3))
N("LWLE2-NEG-PROFILE-0", "BAD_DERIVATION_PROFILE", H(profile=0))
N("LWLE2-NEG-ACCOUNT-2^31", "BAD_ACCOUNT_INDEX", H(account=0x80000000))
N("LWLE2-NEG-KDF-ALG", "BAD_KDF_PROFILE", H(kdf_alg=2))
N("LWLE2-NEG-KDF-MEM-LOW", "BAD_KDF_PROFILE", H(mem=19455))
N("LWLE2-NEG-KDF-MEM-HIGH", "BAD_KDF_PROFILE", H(mem=131073))
N("LWLE2-NEG-KDF-MEM-HUGE", "BAD_KDF_PROFILE", H(mem=0xFFFFFFFF))
N("LWLE2-NEG-KDF-ITER-1", "BAD_KDF_PROFILE", H(iters=1))
N("LWLE2-NEG-KDF-ITER-11", "BAD_KDF_PROFILE", H(iters=11))
N("LWLE2-NEG-KDF-LANES-0", "BAD_KDF_PROFILE", H(lanes=0))
N("LWLE2-NEG-KDF-LANES-5", "BAD_KDF_PROFILE", H(lanes=5))
N("LWLE2-NEG-KEKGEN-0", "BAD_KEK_GENERATION", H(kek_gen=0))
N("LWLE2-NEG-KEKGEN-3", "BAD_KEK_GENERATION", H(kek_gen=3))  # H-02: 0x02 is now a valid (rotated) generation
N("LWLE2-NEG-AUTH-0", "BAD_AUTH_MODE", H(mode=0))
N("LWLE2-NEG-AUTH-3", "BAD_AUTH_MODE", H(mode=3))
N("LWLE2-NEG-FLAGS", "UNKNOWN_FLAGS", H(flags=1))
N("LWLE2-NEG-MLEN-17", "BAD_MATERIAL_LENGTH", H(mlen=17))
N("LWLE2-NEG-MLEN-MISMATCH", "LENGTH_MISMATCH", H(mlen=20))
bad = bytearray(good); bad[149:153] = struct.pack(">I", 31); N("LWLE2-NEG-SEEDCT-LEN", "LENGTH_MISMATCH", bytes(bad))
bad = bytearray(good); bad[len(good) - 66:len(good) - 64] = struct.pack(">H", 63); N("LWLE2-NEG-HWCT-LEN", "LENGTH_MISMATCH", bytes(bad))

out = {"meta": {"id": "LW-LWLE-V2", "purpose": "Local envelope LWLE v2 (ADR 0024): positive envelopes (a software KEK stands in for "
                "the Android Keystore key) and structural negatives; Argon2id cost is authenticated in the header",
                "source": "Independent Python struct + libsodium Argon2id + RFC 5869 HKDF-SHA-256 (hmac) + pycryptodome AES-GCM",
                "generator": "tools/oracle/generate_lwle_v2.py", "generated": "2026-12-06"},
       "positive": positive, "negative": negative}
with open(vectors / "lwle-v2.json", "w", encoding="utf-8") as f:
    json.dump(out, f, indent=2)
print("ok lwle-v2", len(positive), len(negative))
