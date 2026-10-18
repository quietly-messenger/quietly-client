/// Documented sizes / wire constants (PROTOCOL.md §9/§10/§15/§16, FFI
/// library docs). Every buffer in `native.dart` is sized from this file.
library;

/// §16.1 padding buckets; `sealed_blob_max` (§15) equals the largest bucket.
const int sealedBlobMax = 64 << 10; // 65536
const int normalSealedOverhead = 172;
const int initialSealedOverhead = 276;

/// App content cap for the composer: `b` ≤ 4096 B (§6) plus json overhead
/// for reply/forward fields; 16 KiB gives ~11 KiB of headroom.
const int contentJsonCap = 16 << 10; // 16384

/// Fixed §10.2 sealed-payload prefix (v1 || sender 16 || device 2 ||
/// sessionType 1 || group 16 || msgType 1 || inner_len 4).
const int sealedPayloadPrefixSize = 41;

/// Fixed sealed-blob prefix: 0x01 || E_pub(32) || nonce(24).
const int sealedBlobPrefixSize = 57;

/// §9.2 ratchet headers.
const int normalMessageHeaderSize = 40;
const int initialMessageHeaderSize = 104;

/// §9.2 initial message fixed section (version || type || IK 64 ||
/// EK 32 || spk_id 4 || otpk_id 4) before the 40-byte ratchet header.
const int initialMessageFixedPrefix = 106;

/// Session/flags on the sealed payload (§10.2).
const int sessionTypePairwise = 0x00;
const int msgTypeInitial = 0x01;
const int msgTypeNormal = 0x02;

/// `quietly_pad_payload` kind: the §16.1 overhead class the message will be
/// carried in (ffi/padding.go: 0 = normal, 172 B; 1 = initial, 276 B).
const int padKindNormal = 0;
const int padKindInitial = 1;

/// Base sizes (§3 primitives).
const int key32Bytes = 32;
const int key16Bytes = 16; // UUID
const int sig64Bytes = 64; // Ed25519
const int nonce24Bytes = 24; // XChaCha20-Poly1305
const int tag16Bytes = 16; // AEAD tag

/// Hard machine-check for content composition: a composed content frame
/// smaller than this cannot land on a 64 KiB bucket (composer caps are far
/// lower — keep callers honest when parsing foreign content).
int maxComposeContentBytes() => sealedBlobMax - initialSealedOverhead - 4;
