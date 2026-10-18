/// Typed high-level ops over the C ABI + the reused buffer pool
/// (TASK-005 decision 2).
///
/// - All out-buffers are sized from documented constants
///   (`native_constants.dart`) and allocated **once per pool**, reused across
///   every call — never per-call allocation in hot paths. Every read into
///   Dart is a self-owned copy, so the next call may overwrite the buffer.
/// - Every session-mutating op returns a fresh exported blob in its record;
///   the caller persists it (FFI client contract, `ffi/README.md`).
/// - Stateless about sessions: handle caching lives in `crypto_isolate.dart`.
///
/// A note on aliasing: variable-output functions always get the same native
/// buffer for input and output. `quietly-crypto` copies inputs into Go memory
/// before writing outputs, so the alias is safe by the FFI's documented
/// behavior — and it avoids a second allocation per call.
library;

import 'dart:ffi';
import 'dart:typed_data';

import 'bindings.dart';
import 'libc.dart';
import 'native_constants.dart';

/// Long-lived scratch buffers for one process. `export` capacity comes from
/// `quietly_session_export_max_bytes()` (FFI contract).
final class FfiBuffers {
  FfiBuffers(this.lib) {
    exportMax = lib.sessionExportMaxBytes();
    content = NativeBuffer(contentJsonCap);
    padded = NativeBuffer(sealedBlobMax);
    wire = NativeBuffer(sealedBlobMax);
    sealed = NativeBuffer(sealedBlobMax);
    inner = NativeBuffer(sealedBlobMax);
    plain = NativeBuffer(sealedBlobMax);
    export = NativeBuffer(exportMax);
  }

  final QuietlyNative lib;
  late final int exportMax;
  late final NativeBuffer content;
  late final NativeBuffer padded;
  late final NativeBuffer wire;
  late final NativeBuffer sealed;
  late final NativeBuffer inner;
  late final NativeBuffer plain;
  late final NativeBuffer export;

  void dispose() {
    for (final b in [content, padded, wire, sealed, inner, plain, export]) {
      b.dispose();
    }
  }
}

/// A caller-owned native byte buffer with a persistent `int* outLen` cell
/// (all variable-output functions write their length through one).
final class NativeBuffer {
  NativeBuffer(this.cap) {
    p = LibCAllocator.instance.allocateZeroed(cap > 0 ? cap : 1);
    final cell = LibCAllocator.instance.allocateZeroed(4);
    outLen = Pointer<Int32>.fromAddress(cell.address);
  }

  final int cap;
  late final Pointer<Uint8> p;
  late final Pointer<Int32> outLen;
  int len = 0;

  int get declaredLen => outLen.value;

  void writeFrom(Uint8List bytes, {required String op}) {
    if (bytes.length > cap) {
      throw StateError('$op: ${bytes.length} B exceeds buffer cap $cap');
    }
    if (bytes.isNotEmpty) {
      p.asTypedList(bytes.length).setAll(0, bytes);
    }
    len = bytes.length;
  }

  /// Self-owned Dart copy of the buffer's declared tail.
  Uint8List read([int? n]) => ffiToBytes(p, n ?? len);

  void dispose() {
    LibCAllocator.instance.free(p);
    LibCAllocator.instance.free(outLen);
  }
}

/// ——— plain data records ———

/// Device identity bytes (PROTOCOL §2): X25519 DH pair + Ed25519 signing pair.
final class IdentityKeypairs {
  IdentityKeypairs({
    required this.dhPub,
    required this.dhPriv,
    required this.sigPub,
    required this.sigPriv,
  });

  final Uint8List dhPub; // 32
  final Uint8List dhPriv; // 32
  final Uint8List sigPub; // 32
  final Uint8List sigPriv; // 64
}

/// An X25519 prekey pair (signed prekey or one-time prekey).
final class PrekeyKeypair {
  PrekeyKeypair({required this.pub, required this.priv});

  final Uint8List pub; // 32
  final Uint8List priv; // 32
}

/// What [NativeOps.sessionInitiate] produced.
final class InitiateResult {
  InitiateResult({required this.handle, required this.initialWire});

  final int handle;

  /// Full initial message (§9.2), ready to seal.
  final Uint8List initialWire;
}

/// What [NativeOps.sessionRespond] produced.
final class RespondResult {
  RespondResult({
    required this.handle,
    required this.paddedPlain,
    required this.peerIkDh,
    required this.peerIkSig,
  });

  final int handle;

  /// The initiator's first plaintext (still padded — unpad after).
  final Uint8List paddedPlain;
  final Uint8List peerIkDh; // 32
  final Uint8List peerIkSig; // 32
}

/// Claims from [NativeOps.openSealedSender] (§10.2 sealed payload).
final class OpenedEnvelope {
  OpenedEnvelope({
    required this.senderUserId,
    required this.senderDeviceId,
    required this.sessionType,
    required this.msgType,
    required this.inner,
  });

  final Uint8List senderUserId; // 16 raw UUID bytes
  final int senderDeviceId;
  final int sessionType;
  final int msgType;

  /// Inner ratchet message (§9.2 wire bytes) for decrypt/respond.
  final Uint8List inner;
}

/// —— ops ——

final class NativeOps {
  NativeOps({QuietlyNative? native})
    : lib = native ?? QuietlyNative(),
      buffers = FfiBuffers(native ?? QuietlyNative());

  final QuietlyNative lib;
  final FfiBuffers buffers;

  // ———— randomness & key generation (cold paths, arena-freed) ————

  Uint8List randomBytes(int n) {
    if (n < 0 || n > 65536) throw ArgumentError.value(n, 'n');
    final p = LibCAllocator.instance.allocateZeroed(n > 0 ? n : 1);
    try {
      if (lib.randomBytes(p, n) != 0) {
        throw StateError('quietly_random_bytes failed');
      }
      return ffiToBytes(p, n);
    } finally {
      LibCAllocator.instance.free(p);
    }
  }

  IdentityKeypairs generateIdentityKeys() {
    final arena = FfiArena();
    IdentityKeypairs? out;
    arena.run((a) {
      final dhPub = a.alloc(32, zeroed: true);
      final dhPriv = a.alloc(32, zeroed: true);
      final sigPub = a.alloc(32, zeroed: true);
      final sigPriv = a.alloc(64, zeroed: true);
      if (!lib.prekeyGenerate(dhPub, dhPriv)) {
        throw StateError('prekey_generate failed');
      }
      if (!lib.identityKeypairGenerate(sigPub, sigPriv)) {
        throw StateError('identity_keypair_generate failed');
      }
      out = IdentityKeypairs(
        dhPub: ffiToBytes(dhPub, 32),
        dhPriv: ffiToBytes(dhPriv, 32),
        sigPub: ffiToBytes(sigPub, 32),
        sigPriv: ffiToBytes(sigPriv, 64),
      );
    });
    final value = out;

    if (value == null) {
      throw StateError('generateIdentityKeys produced no result');
    }

    return value;
  }

  PrekeyKeypair generatePrekey() {
    final arena = FfiArena();
    PrekeyKeypair? out;
    arena.run((a) {
      final pub = a.alloc(32, zeroed: true);
      final priv = a.alloc(32, zeroed: true);
      if (!lib.prekeyGenerate(pub, priv)) {
        throw StateError('prekey_generate failed');
      }
      out = PrekeyKeypair(pub: ffiToBytes(pub, 32), priv: ffiToBytes(priv, 32));
    });
    final value = out;

    if (value == null) throw StateError('generatePrekey produced no result');

    return value;
  }

  /// `quietly/1 identity-binding` signature (64 B).
  Uint8List signIdentityBinding(Uint8List ikSigPriv64, Uint8List ikDhPub32) {
    final arena = FfiArena();
    Uint8List? out;
    arena.run((a) {
      final sig = a.alloc(sig64Bytes, zeroed: true);
      if (!lib.identityBindingSign(
        bytesToFfi(ikSigPriv64, arena),
        bytesToFfi(ikDhPub32, arena),
        sig,
      )) {
        throw StateError('identity_binding_sign failed');
      }
      out = ffiToBytes(sig, sig64Bytes);
    });
    final value = out;

    if (value == null) {
      throw StateError('signIdentityBinding produced no result');
    }

    return value;
  }

  /// `quietly/1 signed-prekey` signature over (id_be32 || spk_pub) (64 B).
  Uint8List signSignedPrekey(
    Uint8List ikSigPriv64,
    int spkId,
    Uint8List spkPub32,
  ) {
    final arena = FfiArena();
    Uint8List? out;
    arena.run((a) {
      final sig = a.alloc(sig64Bytes, zeroed: true);
      if (!lib.signedPrekeySign(
        bytesToFfi(ikSigPriv64, arena),
        spkId,
        bytesToFfi(spkPub32, arena),
        sig,
      )) {
        throw StateError('signed_prekey_sign failed');
      }
      out = ffiToBytes(sig, sig64Bytes);
    });
    final value = out;

    if (value == null) throw StateError('signSignedPrekey produced no result');

    return value;
  }

  /// Bundle signature verification (PROTOCOL §7.2.1 must-verify-before-use).
  bool verifyBundle({
    required Uint8List identityKeySig,
    required Uint8List identityKeyDh,
    required Uint8List identityBinding,
    required int signedPrekeyId,
    required Uint8List signedPrekey,
    required Uint8List signedPrekeySig,
  }) {
    final arena = FfiArena();
    var ok = false;
    arena.run((a) {
      ok = lib.bundleVerify(
        bytesToFfi(identityKeySig, arena),
        bytesToFfi(identityKeyDh, arena),
        bytesToFfi(identityBinding, arena),
        signedPrekeyId,
        bytesToFfi(signedPrekey, arena),
        bytesToFfi(signedPrekeySig, arena),
      );
    });
    return ok;
  }

  // ———— padding (applies to every payload, TASK-001 decision A) ————

  /// Pad app content to a bucket: `kind` = 1 initial (276 B overhead), 0
  /// normal (172 B). Returns a copy; the pool buffer is reused.
  Uint8List padContent(Uint8List bytes, {required int kind}) {
    final b = buffers.wire; // input is copyIn()ed by Go before output writes
    b.writeFrom(bytes, op: 'pad_content_in');
    if (!lib.padPayload(b.p, bytes.length, kind, b.p, b.cap, b.outLen)) {
      throw StateError('pad_payload failed (len=${bytes.length}, kind=$kind)');
    }
    return b.read(b.declaredLen);
  }

  /// Reverse pad; fails closed natively (§16.1). `pool` must be ≥ padded size.
  Uint8List unpadContent(Uint8List bytes, {required NativeBuffer pool}) {
    pool.writeFrom(bytes, op: 'unpad_in');
    if (!lib.unpadPayload(
      pool.p,
      bytes.length,
      pool.p,
      pool.cap,
      pool.outLen,
    )) {
      throw StateError('unpad_payload failed');
    }
    return pool.read(pool.declaredLen);
  }

  // ———— sessions (handles are the isolate's property; the ops are pure) ————

  /// Establish as initiator. Plaintext must already be padded with kind=1.
  /// Returns the handle and the full initial wire message.
  InitiateResult sessionInitiate({
    required IdentityKeypairs own,
    required Uint8List peerIkDh,
    required Uint8List peerIkSig,
    required Uint8List peerBinding,
    required int peerSignedPrekeyId,
    required Uint8List peerSignedPrekey,
    required Uint8List peerSignedPrekeySig,
    required int peerOtpkId, // 0 = none used
    required Uint8List? peerOtpk,
    required Uint8List paddedPlain,
  }) {
    final arena = FfiArena();
    final b = buffers.wire;
    InitiateResult? out;
    try {
      if (paddedPlain.length > b.cap) {
        throw StateError('padded plaintext too large for wire buffer');
      }
      final handlePointer = _nullableBytes(peerOtpk, arena);
      arena.run((_) {
        final handle = lib.sessionInitiate(
          bytesToFfi(own.dhPriv, arena),
          bytesToFfi(own.dhPub, arena),
          bytesToFfi(own.sigPub, arena),
          bytesToFfi(own.sigPriv, arena),
          bytesToFfi(peerIkDh, arena),
          bytesToFfi(peerIkSig, arena),
          bytesToFfi(peerBinding, arena),
          peerSignedPrekeyId,
          bytesToFfi(peerSignedPrekey, arena),
          bytesToFfi(peerSignedPrekeySig, arena),
          peerOtpkId,
          handlePointer,
          bytesToFfi(paddedPlain, arena),
          paddedPlain.length,
          b.p,
          b.cap,
          b.outLen,
        );
        if (handle == 0) {
          throw StateError('session_initiate failed');
        }
        out = InitiateResult(
          handle: handle,
          initialWire: b.read(b.declaredLen),
        );
      });
    } finally {
      arena.freeAll();
    }
    final value = out;

    if (value == null) throw StateError('sessionInitiate produced no result');

    return value;
  }

  Pointer<Uint8> _nullableBytes(Uint8List? bytes, FfiArena a) =>
      bytes == null ? Pointer.fromAddress(0) : bytesToFfi(bytes, a);

  /// Establish as responder from an initial message. Plaintext out is padded;
  /// peer identity keys come back for TOFU pinning (§7.2).
  RespondResult sessionRespond({
    required IdentityKeypairs own,
    required Uint8List signedPrekeyPriv,
    required Uint8List signedPrekeyPub,
    required Uint8List? otpkPriv,
    required Uint8List? otpkPub,
    required Uint8List initialMessage,
  }) {
    final arena = FfiArena();
    final b = buffers.plain;
    final ik = NativeBuffer(key32Bytes);
    final sig = NativeBuffer(key32Bytes);
    RespondResult? out;
    try {
      arena.run((_) {
        if (initialMessage.length > b.cap) {
          throw StateError('initial message too large');
        }
        final handle = lib.sessionRespond(
          bytesToFfi(own.dhPriv, arena),
          bytesToFfi(own.dhPub, arena),
          bytesToFfi(own.sigPub, arena),
          bytesToFfi(own.sigPriv, arena),
          bytesToFfi(signedPrekeyPriv, arena),
          bytesToFfi(signedPrekeyPub, arena),
          _nullableBytes(otpkPriv, arena),
          _nullableBytes(otpkPub, arena),
          bytesToFfi(initialMessage, arena),
          initialMessage.length,
          b.p,
          b.cap,
          b.outLen,
        );
        if (handle == 0) {
          throw StateError('session_respond failed');
        }
        if (!lib.sessionPeerIdentity(handle, ik.p, sig.p)) {
          lib.sessionFree(handle);
          throw StateError('session_peer_identity failed');
        }
        out = RespondResult(
          handle: handle,
          paddedPlain: b.read(b.declaredLen),
          peerIkDh: ik.read(key32Bytes),
          peerIkSig: sig.read(key32Bytes),
        );
      });
    } finally {
      arena.freeAll();
      ik.dispose();
      sig.dispose();
    }
    final value = out;

    if (value == null) throw StateError('sessionRespond produced no result');

    return value;
  }

  /// Encrypt → full normal-message wire bytes. Plaintext pre-padded (kind 0).
  Uint8List sessionEncrypt({
    required int handle,
    required Uint8List paddedPlain,
  }) {
    final b = buffers.wire;
    b.writeFrom(paddedPlain, op: 'encrypt_in');
    if (!lib.sessionEncrypt(
      handle,
      b.p,
      paddedPlain.length,
      b.p,
      b.cap,
      b.outLen,
    )) {
      throw StateError('session_encrypt failed');
    }
    return b.read(b.declaredLen);
  }

  /// Decrypt a normal-message wire frame → padded plaintext.
  Uint8List sessionDecrypt({
    required int handle,
    required Uint8List wireBytes,
  }) {
    final b = buffers.plain;
    b.writeFrom(wireBytes, op: 'decrypt_in');
    if (!lib.sessionDecrypt(
      handle,
      b.p,
      wireBytes.length,
      b.p,
      b.cap,
      b.outLen,
    )) {
      throw StateError('session_decrypt failed');
    }
    return b.read(b.declaredLen);
  }

  /// Export a session → opaque blob (self-owned Dart copy).
  Uint8List exportSession(int handle) {
    final b = buffers.export;
    if (!lib.sessionExport(handle, b.p, b.cap, b.outLen)) {
      throw StateError('session_export failed');
    }
    return b.read(b.declaredLen);
  }

  /// Import an exported blob → new handle; 0 = corruption (do not retry).
  int importSession(Uint8List blob) {
    final arena = FfiArena();
    var handle = 0;
    arena.run((a) {
      handle = lib.sessionImport(bytesToFfi(blob, a), blob.length);
    });
    return handle;
  }

  /// Peer identity keys of an existing session (either role).
  (Uint8List, Uint8List) sessionPeerIdentity(int handle) {
    final ik = NativeBuffer(key32Bytes);
    final sig = NativeBuffer(key32Bytes);
    try {
      if (!lib.sessionPeerIdentity(handle, ik.p, sig.p)) {
        throw StateError('session_peer_identity failed');
      }
      return (ik.read(key32Bytes), sig.read(key32Bytes));
    } finally {
      ik.dispose();
      sig.dispose();
    }
  }

  void freeSession(int handle) => lib.sessionFree(handle);

  // ———— sealed sender (§10) ————

  /// Seal a ratchet message for a recipient device.
  Uint8List sealSender({
    required Uint8List ownIdentityDhPriv,
    required Uint8List recipientUserId, // 16 B
    required int recipientDeviceId,
    required Uint8List recipientIkDh,
    required Uint8List senderUserId, // 16 B
    required int senderDeviceId,
    required int sessionType,
    required int msgType,
    required Uint8List inner,
  }) {
    final arena = FfiArena();
    final b = buffers.sealed;
    Uint8List? out;
    try {
      if (inner.length > b.cap) {
        throw StateError('inner too large for seal buffer');
      }
      arena.run((_) {
        if (!lib.sealSender(
          bytesToFfi(ownIdentityDhPriv, arena),
          bytesToFfi(recipientUserId, arena),
          recipientDeviceId,
          bytesToFfi(recipientIkDh, arena),
          bytesToFfi(senderUserId, arena),
          senderDeviceId,
          sessionType,
          msgType,
          bytesToFfi(inner, arena),
          inner.length,
          b.p,
          b.cap,
          b.outLen,
        )) {
          throw StateError('seal_sender failed');
        }
        out = b.read(b.declaredLen);
      });
    } finally {
      arena.freeAll();
    }
    final value = out;

    if (value == null) throw StateError('sealSender produced no result');

    return value;
  }

  /// Open a sealed blob → sender claims (§10.2) + inner ratchet message.
  OpenedEnvelope openSealedSender({
    required Uint8List ownIdentityDhPriv,
    required Uint8List ownUserId, // 16 B
    required int ownDeviceId,
    required Uint8List sealedBytes,
  }) {
    final arena = FfiArena();
    final b = buffers.inner;
    final senderId = NativeBuffer(key16Bytes);
    final devId = LibCAllocator.instance.allocateZeroed(2);
    final stp = LibCAllocator.instance.allocateZeroed(1);
    final mtp = LibCAllocator.instance.allocateZeroed(1);
    OpenedEnvelope? out;
    try {
      arena.run((_) {
        final devPtr = Pointer<Uint16>.fromAddress(devId.address);
        final stPtr = Pointer<Uint8>.fromAddress(stp.address);
        final mtPtr = Pointer<Uint8>.fromAddress(mtp.address);
        if (!lib.openSender(
          bytesToFfi(ownIdentityDhPriv, arena),
          bytesToFfi(ownUserId, arena),
          ownDeviceId,
          bytesToFfi(sealedBytes, arena),
          sealedBytes.length,
          senderId.p,
          devPtr,
          stPtr,
          mtPtr,
          b.p,
          b.cap,
          b.outLen,
        )) {
          throw StateError('open_sender failed');
        }
        out = OpenedEnvelope(
          senderUserId: senderId.read(key16Bytes),
          senderDeviceId: devPtr.value,
          sessionType: stPtr.value,
          msgType: mtPtr.value,
          inner: b.read(b.declaredLen),
        );
      });
    } finally {
      arena.freeAll();
      senderId.dispose();
      LibCAllocator.instance.free(devId);
      LibCAllocator.instance.free(stp);
      LibCAllocator.instance.free(mtp);
    }
    final value = out;

    if (value == null) throw StateError('openSealedSender produced no result');

    return value;
  }

  // ———— safety numbers & hashing ————

  /// Combined ASCII safety number (12 groups of 5 digits, order-free).
  String safetyNumber({
    required Uint8List userIdA,
    required Uint8List ikDhA,
    required Uint8List ikSigA,
    required Uint8List userIdB,
    required Uint8List ikDhB,
    required Uint8List ikSigB,
  }) {
    final arena = FfiArena();
    final buf = NativeBuffer(128);
    String? out;
    try {
      arena.run((_) {
        if (!lib.safetyNumber(
          bytesToFfi(userIdA, arena),
          bytesToFfi(ikDhA, arena),
          bytesToFfi(ikSigA, arena),
          bytesToFfi(userIdB, arena),
          bytesToFfi(ikDhB, arena),
          bytesToFfi(ikSigB, arena),
          buf.p,
          buf.cap,
          buf.outLen,
        )) {
          throw StateError('quietly_safety_number failed');
        }
        out = String.fromCharCodes(buf.read(buf.declaredLen));
      });
    } finally {
      buf.dispose();
      arena.freeAll();
    }
    final value = out;

    if (value == null) throw StateError('safetyNumber produced no result');

    return value;
  }

  /// SHA-256 over an arbitrary preimage, hex. Shared primitive used for the
  /// §9.5 fingerprint composition (§4.5 QR fingerprints) and §5.1 body hash.
  String bodySha256Hex(Uint8List bytes) {
    final arena = FfiArena();
    String? out;
    arena.run((a) {
      final hex = a.alloc(65, zeroed: true);
      final src = bytes.isEmpty
          ? a.alloc(1, zeroed: true)
          : bytesToFfi(bytes, a);
      if (!lib.authBodyHash(src, bytes.length, hex)) {
        throw StateError('auth_body_hash failed');
      }
      final sb = StringBuffer();
      for (var i = 0; i < 64; i++) {
        final c = hex[i];
        if (c == 0) break;
        sb.writeCharCode(c);
      }
      out = sb.toString();
    });
    final value = out;

    if (value == null) throw StateError('bodySha256Hex produced no result');

    return value;
  }

  /// Fresh base64url nonce for `X-Quietly-Nonce` (§5.2).
  Uint8List authNonce() {
    final arena = FfiArena();
    Uint8List? out;
    arena.run((a) {
      final buf = a.alloc(64, zeroed: true);
      final lenCell = a.alloc(4);
      final lenInt = Pointer<Int32>.fromAddress(lenCell.address);
      if (!lib.authNonce(buf, 64, lenInt)) {
        throw StateError('auth_nonce failed');
      }
      out = ffiToBytes(buf, lenInt.value);
    });
    final value = out;

    if (value == null) throw StateError('authNonce produced no result');

    return value;
  }

  /// Ed25519 signature over the §5.1 canonical request string.
  Uint8List signHttpRequest({
    required Uint8List ikSigPriv64,
    required String method,
    required String path,
    required int timestampMs,
    required String nonceBase64Url,
    required Uint8List body,
  }) {
    final arena = FfiArena();
    Uint8List? out;
    arena.run((a) {
      Pointer<Uint8> putAscii(String s) {
        final bytes = s.codeUnits; // ASCII by contract (method/path/nonce)
        final p = a.alloc(bytes.length, zeroed: true);
        if (bytes.isNotEmpty) p.asTypedList(bytes.length).setAll(0, bytes);
        return p;
      }

      final sig = a.alloc(sig64Bytes, zeroed: true);
      final ok = lib.authSignRequest(
        bytesToFfi(ikSigPriv64, a),
        putAscii(method),
        method.length,
        putAscii(path),
        path.length,
        timestampMs,
        putAscii(nonceBase64Url),
        nonceBase64Url.length,
        body.isEmpty ? a.alloc(1, zeroed: true) : bytesToFfi(body, a),
        body.length,
        sig,
      );
      if (!ok) {
        throw StateError('auth_sign_request failed');
      }
      out = ffiToBytes(sig, sig64Bytes);
    });
    final value = out;

    if (value == null) throw StateError('signHttpRequest produced no result');

    return value;
  }
}
