/// The dedicated crypto isolate (TASK-005 decision 2).
///
/// **It owns all session handles.** The UI never touches handles: every op
/// crosses the isolate boundary as a typed command, results come back on
/// ports. The isolate holds:
///  - the account keyframe (identity private keys, SPKs incl. retired, OTPK
///    private halves),
///  - a live session-handle cache keyed strictly on (peer_user_id,
///    peer_device_id),
///  - one reused buffer pool (`FfiBuffers`) — never per-call allocation in
///    hot paths.
///
/// Session state blobs live in the encrypted client database; this isolate is
/// stateless across restarts by design — a call that supplies the current
/// blob bootstraps the cache from it, and every mutating op exports a fresh
/// blob for the caller to persist before acking (§7.1 golden rule 4).
///
/// ## Message protocol (main ↔ worker)
///
/// Request:  `[replyPort, id, opCode, ...args]`
/// Reply:    `[id, true, result]` or `[id, false, {'fault': name}]`
///
/// `id` is a monotonically increasing int owned by the caller (0 is the
/// spawn handshake). Result payloads are `Map<String, Object?>` of
/// `Uint8List`/`int`/`String`/`bool` values — all SendPort-transferable.
/// Args marked `?` may be `null`; absent/trailing optionals are not used.
library;

import 'dart:async';
import 'dart:isolate';
import 'dart:typed_data';

import 'native.dart';
import 'native_constants.dart' as consts;

/// Op codes between main isolate and worker.
///
/// Grouped: 10s keyframe, 20s keys/signatures, 30s padding, 40s sessions.
class Ctx {
  // —— keyframe ——
  static const bindAccount = 10; // [userId16, deviceId, ikPrivs160] → {ok}
  static const addOneTimePrekeys =
      11; // [ids[], pubs(32n), privs(32n)] → {count}
  static const setSignedPrekeys = 12; // [n, id,pub32,priv32 ×n] → {count}

  // —— key generation, signatures, hashing, auth ——
  static const genIdentityKeys = 20; // [] → {dhPub,dhPriv,sigPub,sigPriv}
  static const genPrekey = 21; // [] → {pub,priv}
  static const signBinding = 22; // [sigPriv64, ikDhPub32] → {sig64}
  static const signSignedPrekey = 23; // [sigPriv64, spkId, spkPub32] → {sig64}
  static const verifyBundle =
      24; // [ikSig32,ikDh32,binding64,spkId,spkPub32,spkSig64] → {ok}
  static const random = 25; // [n] → {bytes}
  static const bodySha256 = 26; // [bytes] → {hex}
  static const authNonce = 27; // [] → {nonce}
  static const signHttpRequest =
      28; // [sigPriv64,method,path,tsMs,nonce,body] → {sig64}
  static const safetyNumber =
      29; // [uA16,dhA32,sigA32,uB16,dhB32,sigB32] → {digits}

  // —— padding (§16.1) ——
  static const padContent = 30; // [content, kind] → {padded}
  static const unpadContent = 31; // [padded] → {content}

  // —— sessions (handles never cross back) ——
  static const initiateEncrypt = 40; // bundle + content → {sealed, blob}
  static const sendEncrypt = 41; // peer + content (+blob?) → {sealed, blob}
  static const openSealed = 42; // [sealed] → {senderUserId,…inner}
  static const respondInitial =
      43; // [peer,dev,inner] → {content,peerKeys,blob,…}
  static const decryptInner = 44; // [peer,dev,inner,blob?] → {content,blob}
  static const peerIdentity = 45; // [peer,dev,blob?] → {peerIkDh,peerIkSig}
  static const dropSession = 46; // [peer,dev] → {dropped}
}

/// Failure codes crossing the boundary.
enum CryptoFault {
  /// No account keyframe bound yet (onboarding has not finished).
  notBound,

  /// A live session already exists for the (peer, device) — callers use
  /// `sendEncrypt`, or `dropSession` first for a deliberate re-initiation
  /// (§11 S4).
  sessionExists,

  /// No session anywhere (cache or supplied blob) for the (peer, device).
  noSession,

  /// The named signed/one-time prekey's private half is not held (§7.3).
  noPrekey,

  /// Blob supplied by the caller failed to import (treat as lost session).
  badImport,
  badUnpad,
  badDecrypt,
  badOpen,
  badInitiate,
  badRespond,
  badEncrypt,
  badSeal,
  badArgs,
  internal,
}

/// What session-op results carry is defined in `native_constants.dart`;
/// this file references those constants as `consts.*`.

/// Main-isolate handle to the worker. Owns the command port; results arrive
/// on [requestPort] as `[id, ok, payload]`.
final class CryptoIsolate {
  CryptoIsolate._(
    this._commandPort, {
    required this.requestPort,
    required this.isolate,
  });

  final SendPort _commandPort;
  final ReceivePort requestPort;
  final Isolate isolate;

  /// Spawns the worker and completes the id-0 handshake.
  static Future<CryptoIsolate> spawn() async {
    final ready = ReceivePort();
    Isolate? isolate;
    try {
      isolate = await Isolate.spawn(
        _workerMain,
        ready.sendPort,
        debugName: 'quietly-crypto',
      );
      final dynamic init = await ready.first.timeout(
        const Duration(seconds: 30),
      );
      if (init is List && init.isNotEmpty && init[0] == 'error') {
        throw StateError('crypto isolate failed to initialize: ${init[1]}');
      }
      if (init is! List || init.length != 1 || init[0] is! SendPort) {
        throw StateError('crypto isolate failed to start');
      }
      final commandPort = init[0] as SendPort;
      // Handshake on a throwaway port (id 0): [requestPort, id, op, …] is the
      // uniform command shape, and the returned request port must stay
      // unlistened until the engine wires it.
      final probe = ReceivePort();
      commandPort.send([probe.sendPort, 0, 0]);
      final dynamic hs = await probe.first.timeout(const Duration(seconds: 30));
      probe.close();
      if (hs is! List || hs.length != 3 || hs[0] != 0 || hs[1] != true) {
        throw StateError('crypto isolate handshake failed: $hs');
      }
      return CryptoIsolate._(
        commandPort,
        requestPort: ReceivePort(),
        isolate: isolate,
      );
    } catch (_) {
      isolate?.kill(priority: Isolate.immediate);
      rethrow;
    } finally {
      ready.close();
    }
  }

  /// Sends one command; caller awaits the matching `[id, …]` reply on
  /// [requestPort].
  void send(int id, int op, List<Object?> args) =>
      _commandPort.send([requestPort.sendPort, id, op, ...args]);

  void dispose() {
    requestPort.close();
    isolate.kill(priority: Isolate.immediate);
  }
}

/// Runs inside the crypto isolate.
void _workerMain(SendPort initPort) {
  try {
    _Worker(initPort).loop();
  } catch (e) {
    initPort.send(['error', e.toString()]);
  }
}

final class _Worker {
  _Worker(this.initPort);

  final SendPort initPort;
  late final NativeOps ops;

  // ——— keyframe (owned here; never crosses back) ———

  Uint8List? _ownUserId16;
  int _ownDeviceId = 0;
  IdentityKeypairs? _own;

  /// Signed prekeys: id → pair. Current + retired (§7.3); the data layer
  /// keeps at most the two most recent, this map stores what it is told.
  final Map<int, PrekeyKeypair> _spkPairs = {};

  /// One-time prekeys: id → pair (pub needed by `session_respond`).
  final Map<int, PrekeyKeypair> _otpkPairs = {};

  // ——— live session handles: "hex(user16):device" → native handle ———

  final Map<String, int> _sessions = {};

  void loop() {
    ops = NativeOps();
    final cmd = ReceivePort();
    initPort.send([cmd.sendPort]);
    cmd.listen(_onMessage);
  }

  // ————— main loop —————

  void _onMessage(dynamic raw) {
    final msg = raw as List<Object?>;
    final reply = msg[0] as SendPort;
    final id = msg[1] as int;
    final op = msg[2] as int;
    if (id == 0) {
      // Spawn handshake.
      reply.send([
        0,
        true,
        {'ok': true},
      ]);
      return;
    }
    try {
      reply.send([id, true, _run(op, msg.sublist(3))]);
    } on CryptoFault catch (f) {
      reply.send([
        id,
        false,
        {'fault': f.name},
      ]);
    } catch (e) {
      reply.send([
        id,
        false,
        {'fault': CryptoFault.internal.name, 'message': '$e'},
      ]);
    }
  }

  // ————— dispatch —————

  Object? _run(int op, List<Object?> a) {
    switch (op) {
      // —— keyframe ——
      case Ctx.bindAccount:
        return _bindAccount(a);
      case Ctx.addOneTimePrekeys:
        return _addOneTimePrekeys(a);
      case Ctx.setSignedPrekeys:
        return _setSignedPrekeys(a);

      // —— keys, signatures, hashing, auth ——
      case Ctx.genIdentityKeys:
        final k = ops.generateIdentityKeys();
        return {
          'dhPub': k.dhPub,
          'dhPriv': k.dhPriv,
          'sigPub': k.sigPub,
          'sigPriv': k.sigPriv,
        };
      case Ctx.genPrekey:
        final k = ops.generatePrekey();
        return {'pub': k.pub, 'priv': k.priv};
      case Ctx.signBinding:
        return {
          'sig': ops.signIdentityBinding(
            _n(a[0], 'sigPriv64', 64),
            _n(a[1], 'ikDhPub32', 32),
          ),
        };
      case Ctx.signSignedPrekey:
        return {
          'sig': ops.signSignedPrekey(
            _n(a[0], 'sigPriv64', 64),
            _id(a[1]),
            _n(a[2], 'spkPub32', 32),
          ),
        };
      case Ctx.verifyBundle:
        return {
          'ok': ops.verifyBundle(
            identityKeySig: _n(a[0], 'ikSig32', 32),
            identityKeyDh: _n(a[1], 'ikDh32', 32),
            identityBinding: _n(a[2], 'binding64', 64),
            signedPrekeyId: _id(a[3]),
            signedPrekey: _n(a[4], 'spkPub32', 32),
            signedPrekeySig: _n(a[5], 'spkSig64', 64),
          ),
        };
      case Ctx.random:
        return {'bytes': ops.randomBytes(_i(a[0]))};
      case Ctx.bodySha256:
        return {'hex': ops.bodySha256Hex(_b(a[0]))};
      case Ctx.authNonce:
        return {'nonce': ops.authNonce()};
      case Ctx.signHttpRequest:
        return {
          'sig': ops.signHttpRequest(
            ikSigPriv64: _n(a[0], 'sigPriv64', 64),
            method: _s(a[1], 'method', 16),
            path: _s(a[2], 'path', 1024),
            timestampMs: _i(a[3]),
            nonceBase64Url: _s(a[4], 'nonce', 128),
            body: _b(a[5]),
          ),
        };
      case Ctx.safetyNumber:
        return {
          'digits': ops.safetyNumber(
            userIdA: _n(a[0], 'userIdA16', 16),
            ikDhA: _n(a[1], 'ikDhA32', 32),
            ikSigA: _n(a[2], 'ikSigA32', 32),
            userIdB: _n(a[3], 'userIdB16', 16),
            ikDhB: _n(a[4], 'ikDhB32', 32),
            ikSigB: _n(a[5], 'ikSigB32', 32),
          ),
        };

      // —— padding ——
      case Ctx.padContent:
        return {'padded': _pad(_b(a[0]), _i(a[1]))};
      case Ctx.unpadContent:
        return {'content': _unpad(_b(a[0]))};

      // —— sessions ——
      case Ctx.initiateEncrypt:
        return _initiateEncrypt(a);
      case Ctx.sendEncrypt:
        return _sendEncrypt(a);
      case Ctx.openSealed:
        return _openSealed(a);
      case Ctx.respondInitial:
        return _respondInitial(a);
      case Ctx.decryptInner:
        return _decryptInner(a);
      case Ctx.peerIdentity:
        return _peerIdentity(a);
      case Ctx.dropSession:
        return _dropSession(a);
    }
    throw CryptoFault.badArgs;
  }

  // ————— keyframe ops —————

  Object? _bindAccount(List<Object?> a) {
    final userId = _n(a[0], 'userId16', 16);
    final deviceId = _dev(a[1]);
    final ik = _n(a[2], 'ikPrivs160', 160);
    // A bind always starts a fresh account state: drop anything cached for a
    // previous keyframe (the caller re-adds prekeys and imports blobs after).
    for (final h in _sessions.values) {
      ops.freeSession(h);
    }
    _sessions.clear();
    _spkPairs.clear();
    _otpkPairs.clear();
    _ownUserId16 = Uint8List.fromList(userId);
    _ownDeviceId = deviceId;
    _own = IdentityKeypairs(
      dhPriv: Uint8List.fromList(ik.sublist(0, 32)),
      dhPub: Uint8List.fromList(ik.sublist(32, 64)),
      sigPub: Uint8List.fromList(ik.sublist(64, 96)),
      sigPriv: Uint8List.fromList(ik.sublist(96, 160)),
    );
    return {'ok': true};
  }

  Object? _addOneTimePrekeys(List<Object?> a) {
    final ids = a[0];
    if (ids is! List) throw CryptoFault.badArgs;
    final pubs = _b(a[1]);
    final privs = _b(a[2]);
    final n = ids.length;
    if (pubs.length != 32 * n || privs.length != 32 * n) {
      throw CryptoFault.badArgs;
    }
    for (var i = 0; i < n; i++) {
      final id = ids[i];
      if (id is! int || id < 1 || id > 0xffffffff) throw CryptoFault.badArgs;
      _otpkPairs[id] = PrekeyKeypair(
        pub: Uint8List.fromList(pubs.sublist(32 * i, 32 * i + 32)),
        priv: Uint8List.fromList(privs.sublist(32 * i, 32 * i + 32)),
      );
    }
    return {'count': n};
  }

  Object? _setSignedPrekeys(List<Object?> a) {
    // [n, id, pub32, priv32, id, pub32, priv32, …] — flat so it crosses the
    // port in one alloc; the caller sends the full retained set (current +
    // retired, ≤2 per §7.3), so this REPLACES the map.
    final n = _i(a[0]);
    var idx = 1;
    final next = <int, PrekeyKeypair>{};
    for (var i = 0; i < n; i++) {
      final id = _id(a[idx++]);
      final pub = _n(a[idx++], 'spkPub32', 32);
      final priv = _n(a[idx++], 'spkPriv32', 32);
      next[id] = PrekeyKeypair(
        pub: Uint8List.fromList(pub),
        priv: Uint8List.fromList(priv),
      );
    }
    _spkPairs
      ..clear()
      ..addAll(next);
    return {'count': n};
  }

  // ————— session ops —————

  Object? _initiateEncrypt(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final peerIkDh = _n(a[2], 'peerIkDh32', 32);
    final peerIkSig = _n(a[3], 'peerIkSig32', 32);
    final peerBinding = _n(a[4], 'peerBinding64', 64);
    final spkId = _id(a[5]);
    final spkPub = _n(a[6], 'spkPub32', 32);
    final spkSig = _n(a[7], 'spkSig64', 64);
    final otpkId = _i(a[8]); // 0 = none used
    if (otpkId < 0 || otpkId > 0xffffffff) throw CryptoFault.badArgs;
    final otpkPub = otpkId == 0 ? null : _n(a[9], 'otpkPub32', 32);
    final content = _b(a[10]);

    final own = _requireOwn();
    final key = _key(peerUser, peerDev);
    if (_sessions.containsKey(key)) throw CryptoFault.sessionExists;

    // Pad first with kind 1 (initial overhead, §16.1) — the initial wire IS
    // the first ratchet message (§9.2), produced by sessionInitiate.
    final padded = _pad(content, consts.padKindInitial);
    final res = ops.sessionInitiate(
      own: own,
      peerIkDh: peerIkDh,
      peerIkSig: peerIkSig,
      peerBinding: peerBinding,
      peerSignedPrekeyId: spkId,
      peerSignedPrekey: spkPub,
      peerSignedPrekeySig: spkSig,
      peerOtpkId: otpkId,
      peerOtpk: otpkPub,
      paddedPlain: padded,
    );
    try {
      final sealed = ops.sealSender(
        ownIdentityDhPriv: own.dhPriv,
        recipientUserId: peerUser,
        recipientDeviceId: peerDev,
        recipientIkDh: peerIkDh,
        senderUserId: _requireOwnUserId(),
        senderDeviceId: _ownDeviceId,
        sessionType: consts.sessionTypePairwise,
        msgType: consts.msgTypeInitial,
        inner: res.initialWire,
      );
      final blob = ops.exportSession(res.handle);
      _sessions[key] = res.handle;
      return {'sealed': sealed, 'blob': blob};
    } catch (_) {
      // Do not leak the half-established session into the cache or the
      // native registry (audit F-13 pattern).
      ops.freeSession(res.handle);
      rethrow;
    }
  }

  Object? _sendEncrypt(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final recipientIkDh = _n(a[2], 'recipientIkDh32', 32);
    final content = _b(a[3]);
    final blobHint = a.length > 4 ? _opt(a[4]) : null;

    final own = _requireOwn();
    final key = _key(peerUser, peerDev);
    final handle = _resolveHandle(key, blobHint);

    final padded = _pad(content, consts.padKindNormal);
    final inner = ops.sessionEncrypt(handle: handle, paddedPlain: padded);
    final sealed = ops.sealSender(
      ownIdentityDhPriv: own.dhPriv,
      recipientUserId: peerUser,
      recipientDeviceId: peerDev,
      recipientIkDh: recipientIkDh,
      senderUserId: _requireOwnUserId(),
      senderDeviceId: _ownDeviceId,
      sessionType: consts.sessionTypePairwise,
      msgType: consts.msgTypeNormal,
      inner: inner,
    );
    // §7.1 rule 4: export after EVERY mutating op, before the caller acks.
    final blob = ops.exportSession(handle);
    return {'sealed': sealed, 'blob': blob};
  }

  Object? _openSealed(List<Object?> a) {
    final sealed = _b(a[0]);
    final own = _requireOwn();
    final env = ops.openSealedSender(
      ownIdentityDhPriv: own.dhPriv,
      ownUserId: _requireOwnUserId(),
      ownDeviceId: _ownDeviceId,
      sealedBytes: sealed,
    );
    return {
      'senderUserId': env.senderUserId,
      'senderDeviceId': env.senderDeviceId,
      'sessionType': env.sessionType,
      'msgType': env.msgType,
      'inner': env.inner,
    };
  }

  Object? _respondInitial(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final inner = _b(a[2]);
    final own = _requireOwn();

    // §9.2 initial framing: spk_id @98, otpk_id @102 (u32 BE). The fixed
    // prefix ends at 146; ciphertext starts there.
    if (inner.length <
            consts.initialMessageFixedPrefix +
                consts.normalMessageHeaderSize +
                consts.tag16Bytes ||
        inner[0] != 0x01 ||
        inner[1] != consts.msgTypeInitial) {
      throw CryptoFault.badRespond;
    }
    final spkId = _u32be(inner, 98);
    final otpkId = _u32be(inner, 102);

    final spk = _spkPairs[spkId];
    if (spk == null) throw CryptoFault.noPrekey; // retired pair already dropped
    final otpk = otpkId == 0 ? null : _otpkPairs[otpkId];
    if (otpkId != 0 && otpk == null) throw CryptoFault.noPrekey;

    final res = ops.sessionRespond(
      own: own,
      signedPrekeyPriv: spk.priv,
      signedPrekeyPub: spk.pub,
      otpkPriv: otpk?.priv,
      otpkPub: otpk?.pub,
      initialMessage: inner,
    );

    final key = _key(peerUser, peerDev);
    final replaced = _sessions.remove(key);
    if (replaced != null) ops.freeSession(replaced);
    _sessions[key] = res.handle;

    // §8.4: the one-time prekey is deleted on successful decryption.
    if (otpkId != 0) _otpkPairs.remove(otpkId);

    // The caller gets the material to (a) TOFU-pin the claimed keys BEFORE
    // treating anything as trusted (§7.2), (b) persist the new blob before
    // acking (§5.5 step 8), and (c) purge the consumed OTPK row.
    return {
      'content': _unpad(res.paddedPlain),
      'peerIkDh': res.peerIkDh,
      'peerIkSig': res.peerIkSig,
      'blob': ops.exportSession(res.handle),
      'consumedOtpkId': otpkId,
    };
  }

  Object? _decryptInner(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final inner = _b(a[2]);
    final blobHint = a.length > 3 ? _opt(a[3]) : null;

    final handle = _resolveHandle(_key(peerUser, peerDev), blobHint);
    final padded = ops.sessionDecrypt(handle: handle, wireBytes: inner);
    final content = _unpad(padded);
    // Ratchet advanced — export (failure above left it untouched, §9.3).
    return {'content': content, 'blob': ops.exportSession(handle)};
  }

  Object? _peerIdentity(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final blobHint = a.length > 2 ? _opt(a[2]) : null;
    final handle = _resolveHandle(_key(peerUser, peerDev), blobHint);
    final (dh, sig) = ops.sessionPeerIdentity(handle);
    return {'peerIkDh': dh, 'peerIkSig': sig};
  }

  Object? _dropSession(List<Object?> a) {
    final peerUser = _n(a[0], 'peerUser16', 16);
    final peerDev = _dev(a[1]);
    final handle = _sessions.remove(_key(peerUser, peerDev));
    if (handle != null) ops.freeSession(handle);
    return {'dropped': handle != null};
  }

  // ————— helpers —————

  IdentityKeypairs _requireOwn() => _own ?? (throw CryptoFault.notBound);

  Uint8List _requireOwnUserId() => _ownUserId16 ?? (throw CryptoFault.notBound);

  int _resolveHandle(String key, Uint8List? blobHint) {
    final cached = _sessions[key];
    if (cached != null) return cached;
    if (blobHint == null || blobHint.isEmpty) throw CryptoFault.noSession;
    final imported = ops.importSession(blobHint);
    if (imported == 0) throw CryptoFault.badImport; // corruption, do not retry
    _sessions[key] = imported;
    return imported;
  }

  /// Pad via the pool. [padKind] is [consts.padKindNormal] or
  /// [consts.padKindInitial].
  Uint8List _pad(Uint8List content, int padKind) {
    if (padKind != consts.padKindNormal && padKind != consts.padKindInitial) {
      throw CryptoFault.badArgs;
    }
    return ops.padContent(content, kind: padKind);
  }

  Uint8List _unpad(Uint8List padded) {
    try {
      return ops.unpadContent(padded, pool: ops.buffers.padded);
    } on StateError {
      throw CryptoFault.badUnpad;
    }
  }

  static String _key(Uint8List user16, int dev) {
    final sb = StringBuffer();
    for (final b in user16) {
      sb.write(b.toRadixString(16).padLeft(2, '0'));
    }
    sb.write(':');
    sb.write(dev);
    return sb.toString();
  }

  static int _u32be(Uint8List b, int off) =>
      (b[off] << 24) | (b[off + 1] << 16) | (b[off + 2] << 8) | b[off + 3];

  // ————— argument parsers (throw badArgs, never silently coerce) —————

  static Uint8List _b(Object? o) {
    if (o is Uint8List) return o;
    throw CryptoFault.badArgs;
  }

  static Uint8List _n(Object? o, String what, int n) {
    final b = _b(o);
    if (b.length != n) throw CryptoFault.badArgs;
    return b;
  }

  static Uint8List? _opt(Object? o) {
    if (o == null) return null;
    final b = _b(o);
    return b.isEmpty ? null : b;
  }

  static int _i(Object? o) {
    if (o is int) return o;
    throw CryptoFault.badArgs;
  }

  /// A peer device id (§1: u16, starts at 1).
  static int _dev(Object? o) {
    final v = _i(o);
    if (v < 1 || v > 0xffff) throw CryptoFault.badArgs;
    return v;
  }

  /// A prekey id (§6: u32, starts at 1).
  static int _id(Object? o) {
    final v = _i(o);
    if (v < 1 || v > 0xffffffff) throw CryptoFault.badArgs;
    return v;
  }

  static String _s(Object? o, String what, int max) {
    if (o is! String || o.isEmpty || o.length > max) {
      throw CryptoFault.badArgs;
    }
    for (var i = 0; i < o.length; i++) {
      if (o.codeUnitAt(i) > 0x7f) {
        throw CryptoFault.badArgs; // ASCII by contract
      }
    }
    return o;
  }
}
