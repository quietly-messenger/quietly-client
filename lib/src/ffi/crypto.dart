/// The main-isolate facade over the crypto isolate (TASK-005 decision 2).
///
/// [CryptoGateway] is the interface every consumer (repositories, onboarding,
/// tests) programs against; [CryptoEngine] is the real implementation backed
/// by [CryptoIsolate]. Widget tests fake the interface — no FFI, no isolates.
///
/// Contract highlights:
///  - No native handle ever crosses this boundary; a "session" is addressed
///    by `(peerUserId16, peerDeviceId)` plus an opaque blob the data layer
///    persists (§7.1 rule 4: callers persist [EncryptResult.sessionBlob] /
///    [DecryptResult.sessionBlob] **before** acking anything).
///  - Methods are asynchronous by construction: every call is a round trip
///    to the worker isolate.
library;

import 'dart:async';
import 'dart:typed_data';

import 'crypto_isolate.dart';
import 'native.dart' show IdentityKeypairs, PrekeyKeypair;

export 'crypto_isolate.dart' show CryptoFault;
export 'native.dart' show IdentityKeypairs, PrekeyKeypair;

/// A typed failure from the crypto layer.
final class CryptoException implements Exception {
  CryptoException(this.fault, [this.message]);

  final CryptoFault fault;
  final String? message;

  @override
  String toString() =>
      'CryptoException(${fault.name}${message == null ? '' : ': $message'})';
}

/// Result of an encrypt-side session op: the sealed wire blob to POST plus
/// the fresh session state to persist.
final class EncryptResult {
  const EncryptResult({required this.sealed, required this.sessionBlob});

  final Uint8List sealed;
  final Uint8List sessionBlob;
}

/// Claims read from the sealed layer before any session work (§10.2). The
/// sender is **untrusted** until the inner ratchet authenticates (§10.4).
final class SealedClaims {
  const SealedClaims({
    required this.senderUserId16,
    required this.senderDeviceId,
    required this.sessionType,
    required this.msgType,
    required this.inner,
  });

  final Uint8List senderUserId16;
  final int senderDeviceId;
  final int sessionType;
  final int msgType;

  /// Inner ratchet message (§9.2).
  final Uint8List inner;
}

/// Result of [CryptoGateway.respondInitial]: the initiator's first plaintext
/// (unpadded), the claimed peer identity keys to TOFU-pin (§7.2), the new
/// session blob to persist before acking, and the OTPK id the data layer
/// must purge from its store (§8.4).
final class InitialReceiveResult {
  const InitialReceiveResult({
    required this.content,
    required this.peerIkDh,
    required this.peerIkSig,
    required this.sessionBlob,
    required this.consumedOtpkId,
  });

  final Uint8List content;
  final Uint8List peerIkDh; // 32
  final Uint8List peerIkSig; // 32
  final Uint8List sessionBlob;

  /// 0 = no one-time prekey was used.
  final int consumedOtpkId;
}

/// Result of [CryptoGateway.decryptInner].
final class DecryptResult {
  const DecryptResult({required this.content, required this.sessionBlob});

  final Uint8List content;
  final Uint8List sessionBlob;
}

/// Peer identity keys of an established session (§4.5 safety number source).
final class PeerIdentityKeys {
  const PeerIdentityKeys({required this.ikDh, required this.ikSig});

  final Uint8List ikDh; // 32
  final Uint8List ikSig; // 32
}

/// Everything the app needs from the crypto core. Fakeable in tests.
abstract interface class CryptoGateway {
  /// Binds the account keyframe (identity private keys + device id). All
  /// session ops require a bind first. Re-binding resets cached state.
  Future<void> bindAccount({
    required Uint8List userId16,
    required int deviceId,
    required IdentityKeypairs keys,
  });

  /// Registers one-time prekey private halves so inbound initiations that
  /// name them can be answered (§7.2). [ids] and [pairs] are parallel.
  Future<void> addOneTimePrekeys({
    required List<int> ids,
    required List<PrekeyKeypair> pairs,
  });

  /// Replaces the retained signed-prekey set: current + retired, ≤ 2 (§7.3).
  Future<void> setSignedPrekeys(Map<int, PrekeyKeypair> pairs);

  Future<IdentityKeypairs> generateIdentityKeys();
  Future<PrekeyKeypair> generatePrekey();

  /// `quietly/1 identity-binding` signature over the identity DH public key.
  Future<Uint8List> signIdentityBinding({
    required Uint8List ikSigPriv64,
    required Uint8List ikDhPub32,
  });

  /// `quietly/1 signed-prekey` signature over `(id_be32 || spk_pub)`.
  Future<Uint8List> signSignedPrekey({
    required Uint8List ikSigPriv64,
    required int signedPrekeyId,
    required Uint8List spkPub32,
  });

  /// §7.2.1 must-verify-before-use bundle check.
  Future<bool> verifyBundle({
    required Uint8List identityKeySig,
    required Uint8List identityKeyDh,
    required Uint8List identityBinding,
    required int signedPrekeyId,
    required Uint8List signedPrekey,
    required Uint8List signedPrekeySig,
  });

  Future<Uint8List> randomBytes(int n);

  /// Lowercase hex SHA-256 of [bytes] (`quietly_auth_body_hash`).
  Future<String> bodySha256Hex(Uint8List bytes);

  /// Fresh ASCII base64url nonce for `X-Quietly-Nonce` (§5.2).
  Future<Uint8List> authNonce();

  /// Ed25519 signature over the §5.1 canonical request string.
  Future<Uint8List> signHttpRequest({
    required Uint8List ikSigPriv64,
    required String method,
    required String path,
    required int timestampMs,
    required String nonceBase64Url,
    required Uint8List body,
  });

  /// Combined safety number, 60 raw digits (render as 12 groups of 5, §9.5).
  Future<String> safetyNumberDigits({
    required Uint8List userIdA16,
    required Uint8List ikDhA32,
    required Uint8List ikSigA32,
    required Uint8List userIdB16,
    required Uint8List ikDhB32,
    required Uint8List ikSigB32,
  });

  /// §16.1 padding; [padKind] is 0 normal / 1 initial.
  Future<Uint8List> padPayload(Uint8List content, {required int padKind});
  Future<Uint8List> unpadPayload(Uint8List padded);

  /// First message to a peer device: X3DH initiate + pad(kind=1) + seal.
  /// Fails with [CryptoFault.sessionExists] if a live session exists — call
  /// [dropSession] first for a deliberate re-initiation (§11 S4).
  Future<EncryptResult> initiateEncrypt({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List peerIkDh,
    required Uint8List peerIkSig,
    required Uint8List peerBinding,
    required int peerSignedPrekeyId,
    required Uint8List peerSignedPrekey,
    required Uint8List peerSignedPrekeySig,
    required int peerOtpkId, // 0 = none used
    required Uint8List? peerOtpk,
    required Uint8List content,
  });

  /// Established-session message: pad(kind=0) + ratchet encrypt + seal.
  /// [sessionBlobHint] bootstraps the handle cache from the DB (§8.1).
  Future<EncryptResult> sendEncrypt({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List recipientIkDh,
    required Uint8List content,
    Uint8List? sessionBlobHint,
  });

  /// Unseal only — no session state change (§5.5 step 2).
  Future<SealedClaims> openSealed(Uint8List sealed);

  /// Responder path for an initial message (§5.5, §7.5); consumes the named
  /// one-time prekey on success. Call at most once per initial envelope id.
  Future<InitialReceiveResult> respondInitial({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List initialInner,
  });

  /// Ratchet-decrypt a normal message (never advances state on failure).
  Future<DecryptResult> decryptInner({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List inner,
    Uint8List? sessionBlobHint,
  });

  /// Peer identity keys of an established session, for the verification
  /// screen and bundle-pin reconciliation (§4.5, §7.2).
  Future<PeerIdentityKeys> peerIdentity({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    Uint8List? sessionBlobHint,
  });

  /// Forgets the live handle for a peer device (§11 S4 reset). The caller
  /// also removes the persisted blob; returns whether a handle existed.
  Future<bool> dropSession({
    required Uint8List peerUserId16,
    required int peerDeviceId,
  });

  /// Kills the worker isolate. The engine is unusable afterwards.
  Future<void> dispose();
}

/// Real [CryptoGateway], backed by a spawned [CryptoIsolate].
final class CryptoEngine implements CryptoGateway {
  CryptoEngine._(this._isolate) {
    _isolate.requestPort.listen(_onReply);
  }

  /// Spawns the worker isolate and wires the reply pump.
  static Future<CryptoEngine> spawn() async =>
      CryptoEngine._(await CryptoIsolate.spawn());

  final CryptoIsolate _isolate;

  /// Monotonic ids; 0 is reserved for the spawn handshake.
  int _nextId = 1;
  final Map<int, Completer<Map<String, Object?>>> _pending = {};
  bool _disposed = false;

  void _onReply(dynamic raw) {
    if (raw is! List || raw.length != 3 || raw[0] is! int) return;
    final id = raw[0] as int;
    if (id == 0) return; // handshake, already consumed by spawn()
    final completer = _pending.remove(id);
    if (completer == null) return;
    if (raw[1] == true) {
      completer.complete((raw[2] as Map).cast<String, Object?>());
    } else {
      final err = (raw[2] as Map?)?.cast<String, Object?>();
      final fault =
          CryptoFault.values.asNameMap()[err?['fault']] ?? CryptoFault.internal;
      completer.completeError(
        CryptoException(fault, err?['message'] as String?),
      );
    }
  }

  Future<Map<String, Object?>> _call(int op, List<Object?> args) {
    if (_disposed) {
      throw StateError('CryptoEngine has been disposed');
    }
    final id = _nextId++;
    final completer = Completer<Map<String, Object?>>();
    _pending[id] = completer;
    _isolate.send(id, op, args);
    return completer.future;
  }

  // —— typed readers for reply payloads ——

  static Uint8List _bytes(Map<String, Object?> r, String key) =>
      r[key] as Uint8List;

  static int _intVal(Map<String, Object?> r, String key) => r[key] as int;

  // ————— implementation —————

  @override
  Future<void> bindAccount({
    required Uint8List userId16,
    required int deviceId,
    required IdentityKeypairs keys,
  }) async {
    final ik = Uint8List(160)
      ..setAll(0, keys.dhPriv)
      ..setAll(32, keys.dhPub)
      ..setAll(64, keys.sigPub)
      ..setAll(96, keys.sigPriv);
    await _call(Ctx.bindAccount, [userId16, deviceId, ik]);
  }

  @override
  Future<void> addOneTimePrekeys({
    required List<int> ids,
    required List<PrekeyKeypair> pairs,
  }) async {
    if (ids.length != pairs.length) {
      throw ArgumentError('ids and pairs must be parallel');
    }
    final pubs = Uint8List(32 * pairs.length);
    final privs = Uint8List(32 * pairs.length);
    for (var i = 0; i < pairs.length; i++) {
      pubs.setAll(32 * i, pairs[i].pub);
      privs.setAll(32 * i, pairs[i].priv);
    }
    await _call(Ctx.addOneTimePrekeys, [ids, pubs, privs]);
  }

  @override
  Future<void> setSignedPrekeys(Map<int, PrekeyKeypair> pairs) async {
    final flat = <Object?>[pairs.length];
    pairs.forEach((id, pair) {
      flat
        ..add(id)
        ..add(pair.pub)
        ..add(pair.priv);
    });
    await _call(Ctx.setSignedPrekeys, flat);
  }

  @override
  Future<IdentityKeypairs> generateIdentityKeys() async {
    final r = await _call(Ctx.genIdentityKeys, const []);
    return IdentityKeypairs(
      dhPub: _bytes(r, 'dhPub'),
      dhPriv: _bytes(r, 'dhPriv'),
      sigPub: _bytes(r, 'sigPub'),
      sigPriv: _bytes(r, 'sigPriv'),
    );
  }

  @override
  Future<PrekeyKeypair> generatePrekey() async {
    final r = await _call(Ctx.genPrekey, const []);
    return PrekeyKeypair(pub: _bytes(r, 'pub'), priv: _bytes(r, 'priv'));
  }

  @override
  Future<Uint8List> signIdentityBinding({
    required Uint8List ikSigPriv64,
    required Uint8List ikDhPub32,
  }) async =>
      _bytes(await _call(Ctx.signBinding, [ikSigPriv64, ikDhPub32]), 'sig');

  @override
  Future<Uint8List> signSignedPrekey({
    required Uint8List ikSigPriv64,
    required int signedPrekeyId,
    required Uint8List spkPub32,
  }) async => _bytes(
    await _call(Ctx.signSignedPrekey, [ikSigPriv64, signedPrekeyId, spkPub32]),
    'sig',
  );

  @override
  Future<bool> verifyBundle({
    required Uint8List identityKeySig,
    required Uint8List identityKeyDh,
    required Uint8List identityBinding,
    required int signedPrekeyId,
    required Uint8List signedPrekey,
    required Uint8List signedPrekeySig,
  }) async =>
      (await _call(Ctx.verifyBundle, [
            identityKeySig,
            identityKeyDh,
            identityBinding,
            signedPrekeyId,
            signedPrekey,
            signedPrekeySig,
          ]))['ok']
          as bool;

  @override
  Future<Uint8List> randomBytes(int n) async =>
      _bytes(await _call(Ctx.random, [n]), 'bytes');

  @override
  Future<String> bodySha256Hex(Uint8List bytes) async =>
      (await _call(Ctx.bodySha256, [bytes]))['hex'] as String;

  @override
  Future<Uint8List> authNonce() async =>
      _bytes(await _call(Ctx.authNonce, const []), 'nonce');

  @override
  Future<Uint8List> signHttpRequest({
    required Uint8List ikSigPriv64,
    required String method,
    required String path,
    required int timestampMs,
    required String nonceBase64Url,
    required Uint8List body,
  }) async => _bytes(
    await _call(Ctx.signHttpRequest, [
      ikSigPriv64,
      method,
      path,
      timestampMs,
      nonceBase64Url,
      body,
    ]),
    'sig',
  );

  @override
  Future<String> safetyNumberDigits({
    required Uint8List userIdA16,
    required Uint8List ikDhA32,
    required Uint8List ikSigA32,
    required Uint8List userIdB16,
    required Uint8List ikDhB32,
    required Uint8List ikSigB32,
  }) async =>
      (await _call(Ctx.safetyNumber, [
            userIdA16,
            ikDhA32,
            ikSigA32,
            userIdB16,
            ikDhB32,
            ikSigB32,
          ]))['digits']
          as String;

  @override
  Future<Uint8List> padPayload(
    Uint8List content, {
    required int padKind,
  }) async => _bytes(await _call(Ctx.padContent, [content, padKind]), 'padded');

  @override
  Future<Uint8List> unpadPayload(Uint8List padded) async =>
      _bytes(await _call(Ctx.unpadContent, [padded]), 'content');

  @override
  Future<EncryptResult> initiateEncrypt({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List peerIkDh,
    required Uint8List peerIkSig,
    required Uint8List peerBinding,
    required int peerSignedPrekeyId,
    required Uint8List peerSignedPrekey,
    required Uint8List peerSignedPrekeySig,
    required int peerOtpkId,
    required Uint8List? peerOtpk,
    required Uint8List content,
  }) async {
    final r = await _call(Ctx.initiateEncrypt, [
      peerUserId16,
      peerDeviceId,
      peerIkDh,
      peerIkSig,
      peerBinding,
      peerSignedPrekeyId,
      peerSignedPrekey,
      peerSignedPrekeySig,
      peerOtpkId,
      peerOtpk,
      content,
    ]);
    return EncryptResult(
      sealed: _bytes(r, 'sealed'),
      sessionBlob: _bytes(r, 'blob'),
    );
  }

  @override
  Future<EncryptResult> sendEncrypt({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List recipientIkDh,
    required Uint8List content,
    Uint8List? sessionBlobHint,
  }) async {
    final r = await _call(Ctx.sendEncrypt, [
      peerUserId16,
      peerDeviceId,
      recipientIkDh,
      content,
      sessionBlobHint,
    ]);
    return EncryptResult(
      sealed: _bytes(r, 'sealed'),
      sessionBlob: _bytes(r, 'blob'),
    );
  }

  @override
  Future<SealedClaims> openSealed(Uint8List sealed) async {
    final r = await _call(Ctx.openSealed, [sealed]);
    return SealedClaims(
      senderUserId16: _bytes(r, 'senderUserId'),
      senderDeviceId: _intVal(r, 'senderDeviceId'),
      sessionType: _intVal(r, 'sessionType'),
      msgType: _intVal(r, 'msgType'),
      inner: _bytes(r, 'inner'),
    );
  }

  @override
  Future<InitialReceiveResult> respondInitial({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List initialInner,
  }) async {
    final r = await _call(Ctx.respondInitial, [
      peerUserId16,
      peerDeviceId,
      initialInner,
    ]);
    return InitialReceiveResult(
      content: _bytes(r, 'content'),
      peerIkDh: _bytes(r, 'peerIkDh'),
      peerIkSig: _bytes(r, 'peerIkSig'),
      sessionBlob: _bytes(r, 'blob'),
      consumedOtpkId: _intVal(r, 'consumedOtpkId'),
    );
  }

  @override
  Future<DecryptResult> decryptInner({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    required Uint8List inner,
    Uint8List? sessionBlobHint,
  }) async {
    final r = await _call(Ctx.decryptInner, [
      peerUserId16,
      peerDeviceId,
      inner,
      sessionBlobHint,
    ]);
    return DecryptResult(
      content: _bytes(r, 'content'),
      sessionBlob: _bytes(r, 'blob'),
    );
  }

  @override
  Future<PeerIdentityKeys> peerIdentity({
    required Uint8List peerUserId16,
    required int peerDeviceId,
    Uint8List? sessionBlobHint,
  }) async {
    final r = await _call(Ctx.peerIdentity, [
      peerUserId16,
      peerDeviceId,
      sessionBlobHint,
    ]);
    return PeerIdentityKeys(
      ikDh: _bytes(r, 'peerIkDh'),
      ikSig: _bytes(r, 'peerIkSig'),
    );
  }

  @override
  Future<bool> dropSession({
    required Uint8List peerUserId16,
    required int peerDeviceId,
  }) async =>
      (await _call(Ctx.dropSession, [peerUserId16, peerDeviceId]))['dropped']
          as bool;

  @override
  Future<void> dispose() async {
    if (_disposed) return;
    _disposed = true;
    for (final c in _pending.values) {
      c.completeError(StateError('CryptoEngine disposed with calls in flight'));
    }
    _pending.clear();
    _isolate.dispose();
  }
}
