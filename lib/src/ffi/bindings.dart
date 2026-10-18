/// Raw Dart FFI bindings for `libquietly_crypto.so`.
///
/// Hand-written typed wrappers for the C ABI (TASK-005 decision 2 — no
/// codegen, ~35 functions, stable surface). This file holds *only* the
/// mechanical bindings; semantics, buffers, and session-handle ownership live
/// in `native.dart` / `crypto_isolate.dart`. Prototypes mirror
/// `quietly-crypto/dist/libquietly_crypto.h` exactly (TASK-004 artifact).
library;

import 'dart:ffi';
import 'dart:io';

/// Loads the crypto shared library at runtime (FFI consumption contract,
/// `quietly-crypto/ffi/README.md`).
///
/// On Android the library ships in `jniLibs` and the bare soname resolves.
/// Host tests point `FFI_LIBRARY` at a locally built `.so` (see
/// `tool/fetch_ffi.sh` and `test/ffi_crypto_roundtrip_test.dart`); the
/// override is never set in a shipped app.
DynamicLibrary loadQuietlyLibrary() {
  final override = Platform.environment['FFI_LIBRARY'];
  if (override != null && override.isNotEmpty) {
    return DynamicLibrary.open(override);
  }
  return DynamicLibrary.open('libquietly_crypto.so');
}

/// All exports bound once. The library never panics across the FFI boundary
/// and every function returns an explicit error, so failures are values.
///
/// Buffer conventions (ffi/README.md): caller-owned; functions write into
/// caller-provided buffers and return 0 on success / −1 on error.
/// Predicates (`quietly_identity_verify`, `quietly_bundle_verify`,
/// `quietly_pow_verify`) return 1/0.
final class QuietlyNative {
  QuietlyNative._(this._lib) {
    _versionFunc = _lib.lookupFunction<VersionNative, VersionDart>(
      'quietly_version',
    );
    _randomBytes = _lib.lookupFunction<RandomBytesNative, RandomBytesDart>(
      'quietly_random_bytes',
    );
    _identityKeypairGenerate = _lib
        .lookupFunction<KeypairGenerateNative, KeypairGenerateDart>(
          'quietly_identity_keypair_generate',
        );
    _identitySign = _lib.lookupFunction<IdentitySignNative, IdentitySignDart>(
      'quietly_identity_sign',
    );
    _identityVerify = _lib
        .lookupFunction<IdentityVerifyNative, IdentityVerifyDart>(
          'quietly_identity_verify',
        );
    _prekeyGenerate = _lib
        .lookupFunction<PrekeyGenerateNative, PrekeyGenerateDart>(
          'quietly_prekey_generate',
        );
    _x25519 = _lib.lookupFunction<X25519Native, X25519Dart>('quietly_x25519');
    _hkdf = _lib.lookupFunction<HkdfNative, HkdfDart>('quietly_hkdf_sha256');
    _argon2id = _lib.lookupFunction<Argon2idNative, Argon2idDart>(
      'quietly_argon2id',
    );
    _aeadSeal = _lib.lookupFunction<AeadSealNative, AeadSealDart>(
      'quietly_aead_seal',
    );
    _aeadOpen = _lib.lookupFunction<AeadOpenNative, AeadOpenDart>(
      'quietly_aead_open',
    );
    _aeadSealRandom = _lib
        .lookupFunction<AeadSealRandomNative, AeadSealRandomDart>(
          'quietly_aead_seal_random',
        );
    _aeadOpenRandom = _lib
        .lookupFunction<AeadOpenRandomNative, AeadOpenRandomDart>(
          'quietly_aead_open_random',
        );
    _sessionInitiate = _lib
        .lookupFunction<SessionInitiateNative, SessionInitiateDart>(
          'quietly_session_initiate',
        );
    _sessionRespond = _lib
        .lookupFunction<SessionRespondNative, SessionRespondDart>(
          'quietly_session_respond',
        );
    _sessionEncrypt = _lib
        .lookupFunction<SessionEncryptNative, SessionEncryptDart>(
          'quietly_session_encrypt',
        );
    _sessionDecrypt = _lib
        .lookupFunction<SessionDecryptNative, SessionDecryptDart>(
          'quietly_session_decrypt',
        );
    _sessionFree = _lib.lookupFunction<SessionFreeNative, SessionFreeDart>(
      'quietly_session_free',
    );
    _sessionExport = _lib
        .lookupFunction<SessionExportNative, SessionExportDart>(
          'quietly_session_export',
        );
    _sessionImport = _lib
        .lookupFunction<SessionImportNative, SessionImportDart>(
          'quietly_session_import',
        );
    _sessionPeerIdentity = _lib
        .lookupFunction<SessionPeerIdentityNative, SessionPeerIdentityDart>(
          'quietly_session_peer_identity',
        );
    _sessionExportMaxBytes = _lib
        .lookupFunction<SessionExportMaxNative, SessionExportMaxDart>(
          'quietly_session_export_max_bytes',
        );
    _bundleVerify = _lib.lookupFunction<BundleVerifyNative, BundleVerifyDart>(
      'quietly_bundle_verify',
    );
    _identityBindingSign = _lib
        .lookupFunction<BindingSignNative, BindingSignDart>(
          'quietly_identity_binding_sign',
        );
    _signedPrekeySign = _lib
        .lookupFunction<SignedPrekeySignNative, SignedPrekeySignDart>(
          'quietly_signed_prekey_sign',
        );
    _sealSender = _lib.lookupFunction<SealSenderNative, SealSenderDart>(
      'quietly_seal_sender',
    );
    _openSender = _lib.lookupFunction<OpenSenderNative, OpenSenderDart>(
      'quietly_open_sender',
    );
    _safetyNumber = _lib.lookupFunction<SafetyNumberNative, SafetyNumberDart>(
      'quietly_safety_number',
    );
    _padPayload = _lib.lookupFunction<PadPayloadNative, PadPayloadDart>(
      'quietly_pad_payload',
    );
    _unpadPayload = _lib.lookupFunction<UnpadPayloadNative, UnpadPayloadDart>(
      'quietly_unpad_payload',
    );
    _authNonce = _lib.lookupFunction<AuthNonceNative, AuthNonceDart>(
      'quietly_auth_nonce',
    );
    _authBodyHash = _lib.lookupFunction<AuthBodyHashNative, AuthBodyHashDart>(
      'quietly_auth_body_hash',
    );
    _authCanonical = _lib
        .lookupFunction<AuthCanonicalNative, AuthCanonicalDart>(
          'quietly_auth_canonical_string',
        );
    _authSignRequest = _lib
        .lookupFunction<AuthSignRequestNative, AuthSignRequestDart>(
          'quietly_auth_sign_request',
        );
    _powSolve = _lib.lookupFunction<PowSolveNative, PowSolveDart>(
      'quietly_pow_solve',
    );
    _powVerify = _lib.lookupFunction<PowVerifyNative, PowVerifyDart>(
      'quietly_pow_verify',
    );
  }

  factory QuietlyNative([DynamicLibrary? lib]) =>
      QuietlyNative._(lib ?? loadQuietlyLibrary());

  final DynamicLibrary _lib;

  late final VersionDart _versionFunc;
  late final RandomBytesDart _randomBytes;
  late final KeypairGenerateDart _identityKeypairGenerate;
  late final IdentitySignDart _identitySign;
  late final IdentityVerifyDart _identityVerify;
  late final PrekeyGenerateDart _prekeyGenerate;
  late final X25519Dart _x25519;
  late final HkdfDart _hkdf;
  late final Argon2idDart _argon2id;
  late final AeadSealDart _aeadSeal;
  late final AeadOpenDart _aeadOpen;
  late final AeadSealRandomDart _aeadSealRandom;
  late final AeadOpenRandomDart _aeadOpenRandom;
  late final SessionInitiateDart _sessionInitiate;
  late final SessionRespondDart _sessionRespond;
  late final SessionEncryptDart _sessionEncrypt;
  late final SessionDecryptDart _sessionDecrypt;
  late final SessionFreeDart _sessionFree;
  late final SessionExportDart _sessionExport;
  late final SessionImportDart _sessionImport;
  late final SessionPeerIdentityDart _sessionPeerIdentity;
  late final SessionExportMaxDart _sessionExportMaxBytes;
  late final BundleVerifyDart _bundleVerify;
  late final BindingSignDart _identityBindingSign;
  late final SignedPrekeySignDart _signedPrekeySign;
  late final SealSenderDart _sealSender;
  late final OpenSenderDart _openSender;
  late final SafetyNumberDart _safetyNumber;
  late final PadPayloadDart _padPayload;
  late final UnpadPayloadDart _unpadPayload;
  late final AuthNonceDart _authNonce;
  late final AuthBodyHashDart _authBodyHash;
  late final AuthCanonicalDart _authCanonical;
  late final AuthSignRequestDart _authSignRequest;
  late final PowSolveDart _powSolve;
  late final PowVerifyDart _powVerify;

  /// Static string; do not free. Read NUL-terminated ASCII (no package:ffi
  /// `Utf8` — outside the approved dependency policy).
  String version() {
    final p = _versionFunc();
    final sb = StringBuffer();
    for (var i = 0; i < 64; i++) {
      final b = p[i];
      if (b == 0) break;
      sb.writeCharCode(b);
    }
    return sb.toString();
  }

  /// CSPRNG fill (`crypto/rand` on the Go side, PROTOCOL §3.1). Must stay off
  /// the UI thread? No — cheap and safe; but the isolate owns the keys, so the
  /// engine routes randomness requests there too.
  int randomBytes(Pointer<Uint8> out, int n) => _randomBytes(out, n);

  // --- primitives -----------------------------------------------------------

  bool identityKeypairGenerate(Pointer<Uint8> pub32, Pointer<Uint8> priv64) =>
      _identityKeypairGenerate(pub32, priv64) == 0;

  /// Ed25519 sign [msg] into 64 bytes.
  bool identitySign(
    Pointer<Uint8> sig64,
    Pointer<Uint8> priv64,
    Pointer<Uint8> msg,
    int msgLen,
  ) => _identitySign(sig64, priv64, msg, msgLen) == 0;

  /// 1 = valid, 0 = invalid.
  bool identityVerify(
    Pointer<Uint8> pub32,
    Pointer<Uint8> msg,
    int msgLen,
    Pointer<Uint8> sig64,
  ) => _identityVerify(pub32, msg, msgLen, sig64) == 1;

  bool prekeyGenerate(Pointer<Uint8> pub32, Pointer<Uint8> priv32) =>
      _prekeyGenerate(pub32, priv32) == 0;

  bool x25519(
    Pointer<Uint8> shared32,
    Pointer<Uint8> priv32,
    Pointer<Uint8> pub32,
  ) => _x25519(shared32, priv32, pub32) == 0;

  bool hkdfSha256(
    Pointer<Uint8> out,
    int outLen,
    Pointer<Uint8> ikm,
    int ikmLen,
    Pointer<Uint8> salt,
    int saltLen,
    Pointer<Uint8> info,
    int infoLen,
  ) => _hkdf(out, outLen, ikm, ikmLen, salt, saltLen, info, infoLen) == 0;

  bool argon2id(
    Pointer<Uint8> out,
    int outLen,
    Pointer<Uint8> password,
    int passwordLen,
    Pointer<Uint8> salt,
    int saltLen,
    int time,
    int memory,
    int threads,
  ) =>
      _argon2id(
        out,
        outLen,
        password,
        passwordLen,
        salt,
        saltLen,
        time,
        memory,
        threads,
      ) ==
      0;

  bool aeadSeal(
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
    Pointer<Uint8> key32,
    Pointer<Uint8> nonce24,
    Pointer<Uint8> plaintext,
    int plaintextLen,
    Pointer<Uint8> aad,
    int aadLen,
  ) =>
      _aeadSeal(
        out,
        outCap,
        outLen,
        key32,
        nonce24,
        plaintext,
        plaintextLen,
        aad,
        aadLen,
      ) ==
      0;

  bool aeadOpen(
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
    Pointer<Uint8> key32,
    Pointer<Uint8> nonce24,
    Pointer<Uint8> ciphertext,
    int ciphertextLen,
    Pointer<Uint8> aad,
    int aadLen,
  ) =>
      _aeadOpen(
        out,
        outCap,
        outLen,
        key32,
        nonce24,
        ciphertext,
        ciphertextLen,
        aad,
        aadLen,
      ) ==
      0;

  bool aeadSealRandom(
    Pointer<Uint8> key32,
    Pointer<Uint8> plaintext,
    int plaintextLen,
    Pointer<Uint8> aad,
    int aadLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _aeadSealRandom(
        key32,
        plaintext,
        plaintextLen,
        aad,
        aadLen,
        out,
        outCap,
        outLen,
      ) ==
      0;

  bool aeadOpenRandom(
    Pointer<Uint8> key32,
    Pointer<Uint8> sealed,
    int sealedLen,
    Pointer<Uint8> aad,
    int aadLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _aeadOpenRandom(
        key32,
        sealed,
        sealedLen,
        aad,
        aadLen,
        out,
        outCap,
        outLen,
      ) ==
      0;

  // --- sessions -------------------------------------------------------------

  /// 0 → failure (never a valid handle). `out` gets the full initial message.
  int sessionInitiate(
    Pointer<Uint8> ikDHPriv,
    Pointer<Uint8> ikDHPub,
    Pointer<Uint8> ikSigPub,
    Pointer<Uint8> ikSigPriv,
    Pointer<Uint8> bIKDH,
    Pointer<Uint8> bIKSig,
    Pointer<Uint8> bBinding,
    int bSPKID,
    Pointer<Uint8> bSPK,
    Pointer<Uint8> bSPKSig,
    int bOTPKID,
    Pointer<Uint8> bOTPK,
    Pointer<Uint8> plaintext,
    int plaintextLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _sessionInitiate(
    ikDHPriv,
    ikDHPub,
    ikSigPub,
    ikSigPriv,
    bIKDH,
    bIKSig,
    bBinding,
    bSPKID,
    bSPK,
    bSPKSig,
    bOTPKID,
    bOTPK,
    plaintext,
    plaintextLen,
    out,
    outCap,
    outLen,
  );

  /// 0 → failure. `out` gets the first plaintext.
  int sessionRespond(
    Pointer<Uint8> ikDHPriv,
    Pointer<Uint8> ikDHPub,
    Pointer<Uint8> ikSigPub,
    Pointer<Uint8> ikSigPriv,
    Pointer<Uint8> spkPriv,
    Pointer<Uint8> spkPub,
    Pointer<Uint8> otpkPriv,
    Pointer<Uint8> otpkPub,
    Pointer<Uint8> initial,
    int initialLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _sessionRespond(
    ikDHPriv,
    ikDHPub,
    ikSigPub,
    ikSigPriv,
    spkPriv,
    spkPub,
    otpkPriv,
    otpkPub,
    initial,
    initialLen,
    out,
    outCap,
    outLen,
  );

  /// Encrypt → full normal-message wire bytes.
  bool sessionEncrypt(
    int handle,
    Pointer<Uint8> plaintext,
    int plaintextLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _sessionEncrypt(handle, plaintext, plaintextLen, out, outCap, outLen) ==
      0;

  /// Decrypt a normal-message wire frame → plaintext.
  bool sessionDecrypt(
    int handle,
    Pointer<Uint8> msg,
    int msgLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _sessionDecrypt(handle, msg, msgLen, out, outCap, outLen) == 0;

  /// Safe to call twice (Go-side zeroize+remove).
  void sessionFree(int handle) => _sessionFree(handle);

  bool sessionExport(
    int handle,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _sessionExport(handle, out, outCap, outLen) == 0;

  /// 0 → validation failure (blob corruption). Fresh independent handle else.
  int sessionImport(Pointer<Uint8> blob, int blobLen) =>
      _sessionImport(blob, blobLen);

  bool sessionPeerIdentity(
    int handle,
    Pointer<Uint8> outIKDh32,
    Pointer<Uint8> outIKSig32,
  ) => _sessionPeerIdentity(handle, outIKDh32, outIKSig32) == 0;

  int sessionExportMaxBytes() => _sessionExportMaxBytes();

  /// 1 = bundle signatures valid, 0 = invalid.
  bool bundleVerify(
    Pointer<Uint8> ikSig,
    Pointer<Uint8> ikDH,
    Pointer<Uint8> binding,
    int spkID,
    Pointer<Uint8> spk,
    Pointer<Uint8> spkSig,
  ) => _bundleVerify(ikSig, ikDH, binding, spkID, spk, spkSig) == 1;

  bool identityBindingSign(
    Pointer<Uint8> sigPriv,
    Pointer<Uint8> dhPub,
    Pointer<Uint8> out,
  ) => _identityBindingSign(sigPriv, dhPub, out) == 0;

  bool signedPrekeySign(
    Pointer<Uint8> sigPriv,
    int spkID,
    Pointer<Uint8> spkPub,
    Pointer<Uint8> out,
  ) => _signedPrekeySign(sigPriv, spkID, spkPub, out) == 0;

  /// Seal a ratchet message for a recipient device.
  bool sealSender(
    Pointer<Uint8> senderIKDHPriv,
    Pointer<Uint8> recipientUserID,
    int recipientDeviceID,
    Pointer<Uint8> recipientIKDH,
    Pointer<Uint8> senderUserID,
    int senderDeviceID,
    int sessionType,
    int msgType,
    Pointer<Uint8> inner,
    int innerLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _sealSender(
        senderIKDHPriv,
        recipientUserID,
        recipientDeviceID,
        recipientIKDH,
        senderUserID,
        senderDeviceID,
        sessionType,
        msgType,
        inner,
        innerLen,
        out,
        outCap,
        outLen,
      ) ==
      0;

  /// Open a sealed blob. Out: sender UUID (16 B), sender device (u16), session
  /// type, msg type, inner bytes.
  bool openSender(
    Pointer<Uint8> recipientIKDHPriv,
    Pointer<Uint8> recipientUserID,
    int recipientDeviceID,
    Pointer<Uint8> blob,
    int blobLen,
    Pointer<Uint8> outSenderUserID,
    Pointer<Uint16> outSenderDeviceID,
    Pointer<Uint8> outSessionType,
    Pointer<Uint8> outMsgType,
    Pointer<Uint8> outInner,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _openSender(
        recipientIKDHPriv,
        recipientUserID,
        recipientDeviceID,
        blob,
        blobLen,
        outSenderUserID,
        outSenderDeviceID,
        outSessionType,
        outMsgType,
        outInner,
        outCap,
        outLen,
      ) ==
      0;

  /// Combined, order-independent ASCII safety number of both parties.
  bool safetyNumber(
    Pointer<Uint8> userIdA,
    Pointer<Uint8> ikDhA,
    Pointer<Uint8> ikSigA,
    Pointer<Uint8> userIdB,
    Pointer<Uint8> ikDhB,
    Pointer<Uint8> ikSigB,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _safetyNumber(
        userIdA,
        ikDhA,
        ikSigA,
        userIdB,
        ikDhB,
        ikSigB,
        out,
        outCap,
        outLen,
      ) ==
      0;

  /// Pad app content to a §16 bucket: kind 0 = normal (172 B), 1 = initial
  /// (276 B). Padded bytes land in `out`.
  bool padPayload(
    Pointer<Uint8> plaintext,
    int plaintextLen,
    int kind,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _padPayload(plaintext, plaintextLen, kind, out, outCap, outLen) == 0;

  /// Reverse `padPayload`; fails closed on any malformed frame.
  bool unpadPayload(
    Pointer<Uint8> padded,
    int paddedLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) => _unpadPayload(padded, paddedLen, out, outCap, outLen) == 0;

  // --- request authentication (§5) and PoW (§4) -----------------------------

  /// Fresh base64url nonce for `X-Quietly-Nonce`.
  bool authNonce(Pointer<Uint8> out, int outCap, Pointer<Int32> outLen) =>
      _authNonce(out, outCap, outLen) == 0;

  /// `SHA-256(body)` as 64 lowercase hex chars (no outLen written).
  bool authBodyHash(
    Pointer<Uint8> body,
    int bodyLen,
    Pointer<Uint8> out64Hex,
  ) => _authBodyHash(body, bodyLen, out64Hex) == 0;

  /// §5.1 canonical request string.
  bool authCanonical(
    Pointer<Uint8> method,
    int methodLen,
    Pointer<Uint8> path,
    int pathLen,
    int timestampMS,
    Pointer<Uint8> nonce,
    int nonceLen,
    Pointer<Uint8> body,
    int bodyLen,
    Pointer<Uint8> out,
    int outCap,
    Pointer<Int32> outLen,
  ) =>
      _authCanonical(
        method,
        methodLen,
        path,
        pathLen,
        timestampMS,
        nonce,
        nonceLen,
        body,
        bodyLen,
        out,
        outCap,
        outLen,
      ) ==
      0;

  /// Ed25519 signature over the canonical string.
  bool authSignRequest(
    Pointer<Uint8> sigPriv64,
    Pointer<Uint8> method,
    int methodLen,
    Pointer<Uint8> path,
    int pathLen,
    int timestampMS,
    Pointer<Uint8> nonce,
    int nonceLen,
    Pointer<Uint8> body,
    int bodyLen,
    Pointer<Uint8> out64,
  ) =>
      _authSignRequest(
        sigPriv64,
        method,
        methodLen,
        path,
        pathLen,
        timestampMS,
        nonce,
        nonceLen,
        body,
        bodyLen,
        out64,
      ) ==
      0;

  /// Solve §4 proof of work into `outNonce`. 0 = solved, −1 = invalid args.
  bool powSolve(
    Pointer<Uint8> username,
    int usernameLen,
    int timestampMS,
    int difficulty,
    Pointer<Uint64> outNonce,
  ) => _powSolve(username, usernameLen, timestampMS, difficulty, outNonce) == 0;

  /// 1 = valid proof, 0 = invalid.
  bool powVerify(
    Pointer<Uint8> username,
    int usernameLen,
    int timestampMS,
    int nonce,
    int difficulty,
  ) => _powVerify(username, usernameLen, timestampMS, nonce, difficulty) == 1;
}

/// ——— C typedefs (mirror the generated header exactly) ———

// `quietly_version` returns a static `char*`. `Utf8` lives in package:ffi,
// which is outside the approved dependency policy (TASK-005 decision 5) — read
// the NUL-terminated bytes ourselves instead.
typedef VersionNative = Pointer<Uint8> Function();
typedef VersionDart = Pointer<Uint8> Function();

typedef RandomBytesNative = Int32 Function(Pointer<Uint8> out, Int32 n);
typedef RandomBytesDart = int Function(Pointer<Uint8> out, int n);

typedef KeypairGenerateNative =
    Int32 Function(Pointer<Uint8> pub32, Pointer<Uint8> priv64);
typedef KeypairGenerateDart =
    int Function(Pointer<Uint8> pub32, Pointer<Uint8> priv64);

typedef IdentitySignNative =
    Int32 Function(
      Pointer<Uint8> sig64,
      Pointer<Uint8> priv64,
      Pointer<Uint8> msg,
      Int32 msgLen,
    );
typedef IdentitySignDart =
    int Function(
      Pointer<Uint8> sig64,
      Pointer<Uint8> priv64,
      Pointer<Uint8> msg,
      int msgLen,
    );

typedef IdentityVerifyNative =
    Int32 Function(
      Pointer<Uint8> pub32,
      Pointer<Uint8> msg,
      Int32 msgLen,
      Pointer<Uint8> sig64,
    );
typedef IdentityVerifyDart =
    int Function(
      Pointer<Uint8> pub32,
      Pointer<Uint8> msg,
      int msgLen,
      Pointer<Uint8> sig64,
    );

typedef PrekeyGenerateNative =
    Int32 Function(Pointer<Uint8> pub32, Pointer<Uint8> priv32);
typedef PrekeyGenerateDart =
    int Function(Pointer<Uint8> pub32, Pointer<Uint8> priv32);

typedef X25519Native =
    Int32 Function(
      Pointer<Uint8> shared32,
      Pointer<Uint8> priv32,
      Pointer<Uint8> pub32,
    );
typedef X25519Dart =
    int Function(
      Pointer<Uint8> shared32,
      Pointer<Uint8> priv32,
      Pointer<Uint8> pub32,
    );

typedef HkdfNative =
    Int32 Function(
      Pointer<Uint8> out,
      Int32 outLen,
      Pointer<Uint8> ikm,
      Int32 ikmLen,
      Pointer<Uint8> salt,
      Int32 saltLen,
      Pointer<Uint8> info,
      Int32 infoLen,
    );
typedef HkdfDart =
    int Function(
      Pointer<Uint8> out,
      int outLen,
      Pointer<Uint8> ikm,
      int ikmLen,
      Pointer<Uint8> salt,
      int saltLen,
      Pointer<Uint8> info,
      int infoLen,
    );

typedef Argon2idNative =
    Int32 Function(
      Pointer<Uint8> out,
      Int32 outLen,
      Pointer<Uint8> password,
      Int32 passwordLen,
      Pointer<Uint8> salt,
      Int32 saltLen,
      Uint32 time,
      Uint32 memory,
      Uint8 threads,
    );
typedef Argon2idDart =
    int Function(
      Pointer<Uint8> out,
      int outLen,
      Pointer<Uint8> password,
      int passwordLen,
      Pointer<Uint8> salt,
      int saltLen,
      int time,
      int memory,
      int threads,
    );

typedef AeadSealNative =
    Int32 Function(
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
      Pointer<Uint8> key32,
      Pointer<Uint8> nonce24,
      Pointer<Uint8> plaintext,
      Int32 plaintextLen,
      Pointer<Uint8> aad,
      Int32 aadLen,
    );
typedef AeadSealDart =
    int Function(
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
      Pointer<Uint8> key32,
      Pointer<Uint8> nonce24,
      Pointer<Uint8> plaintext,
      int plaintextLen,
      Pointer<Uint8> aad,
      int aadLen,
    );

typedef AeadOpenNative =
    Int32 Function(
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
      Pointer<Uint8> key32,
      Pointer<Uint8> nonce24,
      Pointer<Uint8> ciphertext,
      Int32 ciphertextLen,
      Pointer<Uint8> aad,
      Int32 aadLen,
    );
typedef AeadOpenDart =
    int Function(
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
      Pointer<Uint8> key32,
      Pointer<Uint8> nonce24,
      Pointer<Uint8> ciphertext,
      int ciphertextLen,
      Pointer<Uint8> aad,
      int aadLen,
    );

typedef AeadSealRandomNative =
    Int32 Function(
      Pointer<Uint8> key32,
      Pointer<Uint8> plaintext,
      Int32 plaintextLen,
      Pointer<Uint8> aad,
      Int32 aadLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef AeadSealRandomDart =
    int Function(
      Pointer<Uint8> key32,
      Pointer<Uint8> plaintext,
      int plaintextLen,
      Pointer<Uint8> aad,
      int aadLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef AeadOpenRandomNative =
    Int32 Function(
      Pointer<Uint8> key32,
      Pointer<Uint8> sealed,
      Int32 sealedLen,
      Pointer<Uint8> aad,
      Int32 aadLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef AeadOpenRandomDart =
    int Function(
      Pointer<Uint8> key32,
      Pointer<Uint8> sealed,
      int sealedLen,
      Pointer<Uint8> aad,
      int aadLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionInitiateNative =
    Uint64 Function(
      Pointer<Uint8> ikDHPriv,
      Pointer<Uint8> ikDHPub,
      Pointer<Uint8> ikSigPub,
      Pointer<Uint8> ikSigPriv,
      Pointer<Uint8> bIKDH,
      Pointer<Uint8> bIKSig,
      Pointer<Uint8> bBinding,
      Uint32 bSPKID,
      Pointer<Uint8> bSPK,
      Pointer<Uint8> bSPKSig,
      Uint32 bOTPKID,
      Pointer<Uint8> bOTPK,
      Pointer<Uint8> plaintext,
      Int32 plaintextLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SessionInitiateDart =
    int Function(
      Pointer<Uint8> ikDHPriv,
      Pointer<Uint8> ikDHPub,
      Pointer<Uint8> ikSigPub,
      Pointer<Uint8> ikSigPriv,
      Pointer<Uint8> bIKDH,
      Pointer<Uint8> bIKSig,
      Pointer<Uint8> bBinding,
      int bSPKID,
      Pointer<Uint8> bSPK,
      Pointer<Uint8> bSPKSig,
      int bOTPKID,
      Pointer<Uint8> bOTPK,
      Pointer<Uint8> plaintext,
      int plaintextLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionRespondNative =
    Uint64 Function(
      Pointer<Uint8> ikDHPriv,
      Pointer<Uint8> ikDHPub,
      Pointer<Uint8> ikSigPub,
      Pointer<Uint8> ikSigPriv,
      Pointer<Uint8> spkPriv,
      Pointer<Uint8> spkPub,
      Pointer<Uint8> otpkPriv,
      Pointer<Uint8> otpkPub,
      Pointer<Uint8> initial,
      Int32 initialLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SessionRespondDart =
    int Function(
      Pointer<Uint8> ikDHPriv,
      Pointer<Uint8> ikDHPub,
      Pointer<Uint8> ikSigPub,
      Pointer<Uint8> ikSigPriv,
      Pointer<Uint8> spkPriv,
      Pointer<Uint8> spkPub,
      Pointer<Uint8> otpkPriv,
      Pointer<Uint8> otpkPub,
      Pointer<Uint8> initial,
      int initialLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionEncryptNative =
    Int32 Function(
      Uint64 handle,
      Pointer<Uint8> plaintext,
      Int32 plaintextLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SessionEncryptDart =
    int Function(
      int handle,
      Pointer<Uint8> plaintext,
      int plaintextLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionDecryptNative =
    Int32 Function(
      Uint64 handle,
      Pointer<Uint8> msg,
      Int32 msgLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SessionDecryptDart =
    int Function(
      int handle,
      Pointer<Uint8> msg,
      int msgLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionFreeNative = Void Function(Uint64 handle);
typedef SessionFreeDart = void Function(int handle);

typedef SessionExportNative =
    Int32 Function(
      Uint64 handle,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SessionExportDart =
    int Function(
      int handle,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SessionImportNative =
    Uint64 Function(Pointer<Uint8> blob, Int32 blobLen);
typedef SessionImportDart = int Function(Pointer<Uint8> blob, int blobLen);

typedef SessionPeerIdentityNative =
    Int32 Function(
      Uint64 handle,
      Pointer<Uint8> outIKDH32,
      Pointer<Uint8> outIKSig32,
    );
typedef SessionPeerIdentityDart =
    int Function(
      int handle,
      Pointer<Uint8> outIKDH32,
      Pointer<Uint8> outIKSig32,
    );

typedef SessionExportMaxNative = Int32 Function();
typedef SessionExportMaxDart = int Function();

typedef BundleVerifyNative =
    Int32 Function(
      Pointer<Uint8> ikSig,
      Pointer<Uint8> ikDH,
      Pointer<Uint8> binding,
      Uint32 spkID,
      Pointer<Uint8> spk,
      Pointer<Uint8> spkSig,
    );
typedef BundleVerifyDart =
    int Function(
      Pointer<Uint8> ikSig,
      Pointer<Uint8> ikDH,
      Pointer<Uint8> binding,
      int spkID,
      Pointer<Uint8> spk,
      Pointer<Uint8> spkSig,
    );

typedef BindingSignNative =
    Int32 Function(
      Pointer<Uint8> sigPriv,
      Pointer<Uint8> dhPub,
      Pointer<Uint8> out,
    );
typedef BindingSignDart =
    int Function(
      Pointer<Uint8> sigPriv,
      Pointer<Uint8> dhPub,
      Pointer<Uint8> out,
    );

typedef SignedPrekeySignNative =
    Int32 Function(
      Pointer<Uint8> sigPriv,
      Uint32 spkID,
      Pointer<Uint8> spkPub,
      Pointer<Uint8> out,
    );
typedef SignedPrekeySignDart =
    int Function(
      Pointer<Uint8> sigPriv,
      int spkID,
      Pointer<Uint8> spkPub,
      Pointer<Uint8> out,
    );

typedef SealSenderNative =
    Int32 Function(
      Pointer<Uint8> senderIKDHPriv,
      Pointer<Uint8> recipientUserID,
      Uint16 recipientDeviceID,
      Pointer<Uint8> recipientIKDH,
      Pointer<Uint8> senderUserID,
      Uint16 senderDeviceID,
      Uint8 sessionType,
      Uint8 msgType,
      Pointer<Uint8> inner,
      Int32 innerLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SealSenderDart =
    int Function(
      Pointer<Uint8> senderIKDHPriv,
      Pointer<Uint8> recipientUserID,
      int recipientDeviceID,
      Pointer<Uint8> recipientIKDH,
      Pointer<Uint8> senderUserID,
      int senderDeviceID,
      int sessionType,
      int msgType,
      Pointer<Uint8> inner,
      int innerLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef OpenSenderNative =
    Int32 Function(
      Pointer<Uint8> recipientIKDHPriv,
      Pointer<Uint8> recipientUserID,
      Uint16 recipientDeviceID,
      Pointer<Uint8> blob,
      Int32 blobLen,
      Pointer<Uint8> outSenderUserID,
      Pointer<Uint16> outSenderDeviceID,
      Pointer<Uint8> outSessionType,
      Pointer<Uint8> outMsgType,
      Pointer<Uint8> outInner,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef OpenSenderDart =
    int Function(
      Pointer<Uint8> recipientIKDHPriv,
      Pointer<Uint8> recipientUserID,
      int recipientDeviceID,
      Pointer<Uint8> blob,
      int blobLen,
      Pointer<Uint8> outSenderUserID,
      Pointer<Uint16> outSenderDeviceID,
      Pointer<Uint8> outSessionType,
      Pointer<Uint8> outMsgType,
      Pointer<Uint8> outInner,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef SafetyNumberNative =
    Int32 Function(
      Pointer<Uint8> userIdA,
      Pointer<Uint8> ikDhA,
      Pointer<Uint8> ikSigA,
      Pointer<Uint8> userIdB,
      Pointer<Uint8> ikDhB,
      Pointer<Uint8> ikSigB,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef SafetyNumberDart =
    int Function(
      Pointer<Uint8> userIdA,
      Pointer<Uint8> ikDhA,
      Pointer<Uint8> ikSigA,
      Pointer<Uint8> userIdB,
      Pointer<Uint8> ikDhB,
      Pointer<Uint8> ikSigB,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef PadPayloadNative =
    Int32 Function(
      Pointer<Uint8> plaintext,
      Int32 plaintextLen,
      Int32 kind,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef PadPayloadDart =
    int Function(
      Pointer<Uint8> plaintext,
      int plaintextLen,
      int kind,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef UnpadPayloadNative =
    Int32 Function(
      Pointer<Uint8> padded,
      Int32 paddedLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef UnpadPayloadDart =
    int Function(
      Pointer<Uint8> padded,
      int paddedLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef AuthNonceNative =
    Int32 Function(Pointer<Uint8> out, Int32 outCap, Pointer<Int32> outLen);
typedef AuthNonceDart =
    int Function(Pointer<Uint8> out, int outCap, Pointer<Int32> outLen);

typedef AuthBodyHashNative =
    Int32 Function(Pointer<Uint8> body, Int32 bodyLen, Pointer<Uint8> out);
typedef AuthBodyHashDart =
    int Function(Pointer<Uint8> body, int bodyLen, Pointer<Uint8> out);

typedef AuthCanonicalNative =
    Int32 Function(
      Pointer<Uint8> method,
      Int32 methodLen,
      Pointer<Uint8> path,
      Int32 pathLen,
      Int64 timestampMS,
      Pointer<Uint8> nonce,
      Int32 nonceLen,
      Pointer<Uint8> body,
      Int32 bodyLen,
      Pointer<Uint8> out,
      Int32 outCap,
      Pointer<Int32> outLen,
    );
typedef AuthCanonicalDart =
    int Function(
      Pointer<Uint8> method,
      int methodLen,
      Pointer<Uint8> path,
      int pathLen,
      int timestampMS,
      Pointer<Uint8> nonce,
      int nonceLen,
      Pointer<Uint8> body,
      int bodyLen,
      Pointer<Uint8> out,
      int outCap,
      Pointer<Int32> outLen,
    );

typedef AuthSignRequestNative =
    Int32 Function(
      Pointer<Uint8> sigPriv64,
      Pointer<Uint8> method,
      Int32 methodLen,
      Pointer<Uint8> path,
      Int32 pathLen,
      Int64 timestampMS,
      Pointer<Uint8> nonce,
      Int32 nonceLen,
      Pointer<Uint8> body,
      Int32 bodyLen,
      Pointer<Uint8> out64,
    );
typedef AuthSignRequestDart =
    int Function(
      Pointer<Uint8> sigPriv64,
      Pointer<Uint8> method,
      int methodLen,
      Pointer<Uint8> path,
      int pathLen,
      int timestampMS,
      Pointer<Uint8> nonce,
      int nonceLen,
      Pointer<Uint8> body,
      int bodyLen,
      Pointer<Uint8> out64,
    );

typedef PowSolveNative =
    Int32 Function(
      Pointer<Uint8> username,
      Int32 usernameLen,
      Int64 timestampMS,
      Int32 difficulty,
      Pointer<Uint64> outNonce,
    );
typedef PowSolveDart =
    int Function(
      Pointer<Uint8> username,
      int usernameLen,
      int timestampMS,
      int difficulty,
      Pointer<Uint64> outNonce,
    );

typedef PowVerifyNative =
    Int32 Function(
      Pointer<Uint8> username,
      Int32 usernameLen,
      Int64 timestampMS,
      Uint64 nonce,
      Int32 difficulty,
    );
typedef PowVerifyDart =
    int Function(
      Pointer<Uint8> username,
      int usernameLen,
      int timestampMS,
      int nonce,
      int difficulty,
    );
