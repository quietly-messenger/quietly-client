/// Host-side integration tests for the FFI crypto layer (TASK-005 M1).
///
/// These tests exercise the **real** library and the **real** isolate
/// plumbing: `CryptoEngine` spawns the crypto isolate, the isolate loads
/// `libquietly_crypto.so`, and a full X3DH A↔B conversation runs through the
/// gateway, including export/import continuation across simulated restarts.
///
/// Runner: `tool/test_ffi.sh` (sets `FFI_LIBRARY` to a locally built
/// `quietly-crypto/dist/libquietly_crypto.so`). Without `FFI_LIBRARY` the
/// whole group is skipped so a plain `flutter test` still passes on machines
/// that never built the crypto library.
library;

import 'dart:convert';
import 'dart:ffi';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:quietly_client/src/ffi/bindings.dart';
import 'package:quietly_client/src/ffi/crypto.dart';
import 'package:quietly_client/src/ffi/libc.dart';
import 'package:quietly_client/src/ffi/native_constants.dart' as consts;
import 'package:quietly_client/src/ffi/pow.dart';

String? _hostLibProblem() {
  final path = Platform.environment['FFI_LIBRARY'];
  if (path == null || path.isEmpty) {
    return 'FFI_LIBRARY is not set — run tool/test_ffi.sh to exercise the real library';
  }
  if (!File(path).existsSync()) {
    return 'FFI_LIBRARY points at a missing file: $path';
  }
  return null;
}

Matcher _fault(CryptoFault f) =>
    isA<CryptoException>().having((e) => e.fault, 'fault', f);

Uint8List _user(int tag) =>
    Uint8List.fromList(List<int>.generate(16, (i) => (tag + i) & 0xff));

Uint8List _content(String s) => Uint8List.fromList(utf8.encode(s));

void main() {
  group('crypto FFI roundtrip (host lib via FFI_LIBRARY)', () {
    test('X3DH A→B: initiate, respond, replies, OTPK consumed once', () async {
      final a = await CryptoEngine.spawn();
      final b = await CryptoEngine.spawn();
      addTearDown(() async {
        await a.dispose();
        await b.dispose();
      });

      final uA = _user(0x10);
      final uB = _user(0x20);
      final aKeys = await a.generateIdentityKeys();
      final bKeys = await b.generateIdentityKeys();

      // B publishes a bundle: binding + signed prekey + one-time prekey.
      final binding = await b.signIdentityBinding(
        ikSigPriv64: bKeys.sigPriv,
        ikDhPub32: bKeys.dhPub,
      );
      expect(binding.length, 64);
      final spk = await b.generatePrekey();
      final spkSig = await b.signSignedPrekey(
        ikSigPriv64: bKeys.sigPriv,
        signedPrekeyId: 1,
        spkPub32: spk.pub,
      );
      expect(spkSig.length, 64);
      final otpk = await b.generatePrekey();

      await a.bindAccount(userId16: uA, deviceId: 1, keys: aKeys);
      await b.bindAccount(userId16: uB, deviceId: 1, keys: bKeys);
      await b.setSignedPrekeys({1: spk});
      await b.addOneTimePrekeys(ids: [7], pairs: [otpk]);

      // §7.2.1 must-verify-before-use.
      final bundleOk = await a.verifyBundle(
        identityKeySig: bKeys.sigPub,
        identityKeyDh: bKeys.dhPub,
        identityBinding: binding,
        signedPrekeyId: 1,
        signedPrekey: spk.pub,
        signedPrekeySig: spkSig,
      );
      expect(bundleOk, isTrue);
      final tamperedSig = Uint8List.fromList(spkSig)..[0] ^= 0x01;
      expect(
        await a.verifyBundle(
          identityKeySig: bKeys.sigPub,
          identityKeyDh: bKeys.dhPub,
          identityBinding: binding,
          signedPrekeyId: 1,
          signedPrekey: spk.pub,
          signedPrekeySig: tamperedSig,
        ),
        isFalse,
      );

      Future<EncryptResult> initiate() => a.initiateEncrypt(
        peerUserId16: uB,
        peerDeviceId: 1,
        peerIkDh: bKeys.dhPub,
        peerIkSig: bKeys.sigPub,
        peerBinding: binding,
        peerSignedPrekeyId: 1,
        peerSignedPrekey: spk.pub,
        peerSignedPrekeySig: spkSig,
        peerOtpkId: 7,
        peerOtpk: otpk.pub,
        content: _content('{"v":1,"t":"text","mid":"m1","su":"alice"}'),
      );

      final sent1 = await initiate();
      expect(sent1.sealed, isNotEmpty);
      expect(sent1.sessionBlob, isNotEmpty);

      // A second initiate to the same device must be refused while a live
      // session exists (§7.5 — no ratchet forking).
      await expectLater(initiate(), throwsA(_fault(CryptoFault.sessionExists)));

      // B opens the sealed layer: sender claims, untrusted until decrypt.
      final claims1 = await b.openSealed(sent1.sealed);
      expect(claims1.senderUserId16, uA);
      expect(claims1.senderDeviceId, 1);
      expect(claims1.sessionType, consts.sessionTypePairwise);
      expect(claims1.msgType, consts.msgTypeInitial);

      final recv1 = await b.respondInitial(
        peerUserId16: uA,
        peerDeviceId: 1,
        initialInner: claims1.inner,
      );
      expect(
        recv1.content,
        _content('{"v":1,"t":"text","mid":"m1","su":"alice"}'),
      );
      // TOFU material (§7.2) and OTPK consumption (§8.4).
      expect(recv1.peerIkDh, aKeys.dhPub);
      expect(recv1.peerIkSig, aKeys.sigPub);
      expect(recv1.consumedOtpkId, 7);
      expect(recv1.sessionBlob, isNotEmpty);

      // Responding again to the same initial fails: the OTPK is gone, so
      // exactly-once respond also holds at the crypto layer (§7.5).
      await expectLater(
        b.respondInitial(
          peerUserId16: uA,
          peerDeviceId: 1,
          initialInner: claims1.inner,
        ),
        throwsA(_fault(CryptoFault.noPrekey)),
      );

      // B replies in-session (cached handle, no blob hint).
      final sent2 = await b.sendEncrypt(
        peerUserId16: uA,
        peerDeviceId: 1,
        recipientIkDh: aKeys.dhPub,
        content: _content('{"v":1,"t":"text","mid":"m2","su":"bob"}'),
      );
      final claims2 = await a.openSealed(sent2.sealed);
      expect(claims2.msgType, consts.msgTypeNormal);
      final recv2 = await a.decryptInner(
        peerUserId16: uB,
        peerDeviceId: 1,
        inner: claims2.inner,
      );
      expect(
        recv2.content,
        _content('{"v":1,"t":"text","mid":"m2","su":"bob"}'),
      );

      // A→B again, the other direction of the ratchet.
      final sent3 = await a.sendEncrypt(
        peerUserId16: uB,
        peerDeviceId: 1,
        recipientIkDh: bKeys.dhPub,
        content: _content('{"v":1,"t":"text","mid":"m3","su":"alice"}'),
      );
      final claims3 = await b.openSealed(sent3.sealed);
      final recv3 = await b.decryptInner(
        peerUserId16: uA,
        peerDeviceId: 1,
        inner: claims3.inner,
      );
      expect(
        recv3.content,
        _content('{"v":1,"t":"text","mid":"m3","su":"alice"}'),
      );

      // Peer identity lookup for the verification screen (§4.5).
      final peerOfA = await a.peerIdentity(peerUserId16: uB, peerDeviceId: 1);
      expect(peerOfA.ikDh, bKeys.dhPub);
      expect(peerOfA.ikSig, bKeys.sigPub);
    });

    test(
      'session blobs survive engine restarts (export/import §8.1)',
      () async {
        final uA = _user(0x30);
        final uB = _user(0x40);

        // —— phase 1: establish and talk, capturing the latest blobs ——
        final a1 = await CryptoEngine.spawn();
        final b1 = await CryptoEngine.spawn();
        final aKeys = await a1.generateIdentityKeys();
        final bKeys = await b1.generateIdentityKeys();
        final binding = await b1.signIdentityBinding(
          ikSigPriv64: bKeys.sigPriv,
          ikDhPub32: bKeys.dhPub,
        );
        final spk = await b1.generatePrekey();
        final spkSig = await b1.signSignedPrekey(
          ikSigPriv64: bKeys.sigPriv,
          signedPrekeyId: 1,
          spkPub32: spk.pub,
        );

        await a1.bindAccount(userId16: uA, deviceId: 1, keys: aKeys);
        await b1.bindAccount(userId16: uB, deviceId: 1, keys: bKeys);
        await b1.setSignedPrekeys({1: spk});

        final first = await a1.initiateEncrypt(
          peerUserId16: uB,
          peerDeviceId: 1,
          peerIkDh: bKeys.dhPub,
          peerIkSig: bKeys.sigPub,
          peerBinding: binding,
          peerSignedPrekeyId: 1,
          peerSignedPrekey: spk.pub,
          peerSignedPrekeySig: spkSig,
          peerOtpkId: 0,
          peerOtpk: null, // OTPK-less establishment is valid (§7.2)
          content: _content('open'),
        );
        var blobA = first.sessionBlob;

        final claims = await b1.openSealed(first.sealed);
        final responded = await b1.respondInitial(
          peerUserId16: uA,
          peerDeviceId: 1,
          initialInner: claims.inner,
        );
        var blobB = responded.sessionBlob;

        final reply = await b1.sendEncrypt(
          peerUserId16: uA,
          peerDeviceId: 1,
          recipientIkDh: aKeys.dhPub,
          content: _content('reply-1'),
        );
        blobB = reply.sessionBlob;
        final dec = await a1.decryptInner(
          peerUserId16: uB,
          peerDeviceId: 1,
          inner: (await a1.openSealed(reply.sealed)).inner,
        );
        blobA = dec.sessionBlob;
        expect(dec.content, _content('reply-1'));

        await a1.dispose();
        await b1.dispose();

        // —— phase 2: brand-new engines, state only from blobs ——
        final a2 = await CryptoEngine.spawn();
        final b2 = await CryptoEngine.spawn();
        addTearDown(() async {
          await a2.dispose();
          await b2.dispose();
        });
        await a2.bindAccount(userId16: uA, deviceId: 1, keys: aKeys);
        await b2.bindAccount(userId16: uB, deviceId: 1, keys: bKeys);

        final fromA = await a2.sendEncrypt(
          peerUserId16: uB,
          peerDeviceId: 1,
          recipientIkDh: bKeys.dhPub,
          content: _content('after-restart-A'),
          sessionBlobHint: blobA,
        );
        final gotByB = await b2.decryptInner(
          peerUserId16: uA,
          peerDeviceId: 1,
          inner: (await b2.openSealed(fromA.sealed)).inner,
          sessionBlobHint: blobB,
        );
        expect(gotByB.content, _content('after-restart-A'));

        final fromB = await b2.sendEncrypt(
          peerUserId16: uA,
          peerDeviceId: 1,
          recipientIkDh: aKeys.dhPub,
          content: _content('after-restart-B'),
          sessionBlobHint: gotByB.sessionBlob,
        );
        final gotByA = await a2.decryptInner(
          peerUserId16: uB,
          peerDeviceId: 1,
          inner: (await a2.openSealed(fromB.sealed)).inner,
          sessionBlobHint: fromA.sessionBlob,
        );
        expect(gotByA.content, _content('after-restart-B'));
      },
    );

    test('safety number: 60 digits, order-independent (§9.5)', () async {
      final engine = await CryptoEngine.spawn();
      addTearDown(engine.dispose);
      final aKeys = await engine.generateIdentityKeys();
      final bKeys = await engine.generateIdentityKeys();
      final uA = _user(0x50);
      final uB = _user(0x60);

      final ab = await engine.safetyNumberDigits(
        userIdA16: uA,
        ikDhA32: aKeys.dhPub,
        ikSigA32: aKeys.sigPub,
        userIdB16: uB,
        ikDhB32: bKeys.dhPub,
        ikSigB32: bKeys.sigPub,
      );
      final ba = await engine.safetyNumberDigits(
        userIdA16: uB,
        ikDhA32: bKeys.dhPub,
        ikSigA32: bKeys.sigPub,
        userIdB16: uA,
        ikDhB32: aKeys.dhPub,
        ikSigB32: aKeys.sigPub,
      );
      expect(ab, matches(RegExp(r'^\d{60}$')));
      expect(ab, ba);
    });

    test('padding roundtrip fails closed on a non-zero tail (§16.1)', () async {
      final engine = await CryptoEngine.spawn();
      addTearDown(engine.dispose);
      final content = _content('{"v":1,"t":"text","mid":"m1"}');

      final padded = await engine.padPayload(
        content,
        padKind: consts.padKindInitial,
      );
      expect(padded.length, greaterThan(content.length));
      // Small content → 512 B bucket: padded length = bucket − initial overhead.
      expect(512 - padded.length, consts.initialSealedOverhead);
      expect(await engine.unpadPayload(padded), content);

      final bad = Uint8List.fromList(padded)..[padded.length - 1] = 0x01;
      await expectLater(
        engine.unpadPayload(bad),
        throwsA(_fault(CryptoFault.badUnpad)),
      );

      await expectLater(
        engine.padPayload(content, padKind: 9),
        throwsA(_fault(CryptoFault.badArgs)),
      );
    });

    test('HTTP request signing verified independently (§5.1–5.3)', () async {
      final engine = await CryptoEngine.spawn();
      addTearDown(engine.dispose);
      final keys = await engine.generateIdentityKeys();

      const method = 'POST';
      const path = '/v1/messages';
      final ts = DateTime.now().millisecondsSinceEpoch;
      final nonce = utf8.decode(await engine.authNonce());
      expect(nonce, matches(RegExp(r'^[A-Za-z0-9_-]+$')));
      final body = _content('{"sealed":"AAAA"}');

      final sig = await engine.signHttpRequest(
        ikSigPriv64: keys.sigPriv,
        method: method,
        path: path,
        timestampMs: ts,
        nonceBase64Url: nonce,
        body: body,
      );
      expect(sig.length, 64);

      // Independent path: recompute the §5.1 canonical string with the raw
      // binding and check the signature verifies under the identity key.
      final lib = QuietlyNative(loadQuietlyLibrary());
      final arena = FfiArena();
      arena.run((a) {
        Pointer<Uint8> ascii(String s) {
          final p = a.alloc(s.length, zeroed: true);
          p.asTypedList(s.length).setAll(0, utf8.encode(s));
          return p;
        }

        final out = a.alloc(1024, zeroed: true);
        final outLen = Pointer<Int32>.fromAddress(a.alloc(4).address);
        expect(
          lib.authCanonical(
            ascii(method),
            method.length,
            ascii(path),
            path.length,
            ts,
            ascii(nonce),
            nonce.length,
            bytesToFfi(body, a),
            body.length,
            out,
            1024,
            outLen,
          ),
          isTrue,
        );
        final canonical = ffiToBytes(out, outLen.value);
        // §5.1: Ed25519 signs the domain-separated payload
        // "quietly/1 request" || 0x00 || canonical, not the bare string.
        final signedPayload = Uint8List.fromList([
          ...utf8.encode('quietly/1 request'),
          0x00,
          ...canonical,
        ]);
        expect(
          lib.identityVerify(
            bytesToFfi(keys.sigPub, a),
            bytesToFfi(signedPayload, a),
            signedPayload.length,
            bytesToFfi(sig, a),
          ),
          isTrue,
        );
        // Tampered body must not verify against the signature.
        final tampered = Uint8List.fromList(body)..[0] ^= 0x01;
        expect(
          lib.identityVerify(
            bytesToFfi(keys.sigPub, a),
            bytesToFfi(tampered, a),
            tampered.length,
            bytesToFfi(sig, a),
          ),
          isFalse,
        );
      });

      expect(lib.version(), matches(RegExp(r'^\d+\.\d+\.\d+')));
    });

    test('PoW solve/self-check and cancel (own isolate, §4.2.3)', () async {
      final ts = DateTime.now().millisecondsSinceEpoch;
      final job = await PowJob.start(
        username: 'quietly_qa',
        difficulty: 10,
        timestampMs: ts,
      );
      final solution = await job.result;
      expect(solution.difficulty, 10);
      expect(solution.timestampMs, ts);

      // Independent verification through the raw binding.
      final lib = QuietlyNative(loadQuietlyLibrary());
      final arena = FfiArena();
      arena.run((a) {
        final nameBytes = utf8.encode('quietly_qa');
        final name = a.alloc(nameBytes.length, zeroed: true);
        name.asTypedList(nameBytes.length).setAll(0, nameBytes);
        expect(
          lib.powVerify(name, nameBytes.length, ts, solution.nonce, 10),
          isTrue,
        );
        expect(
          lib.powVerify(name, nameBytes.length, ts, solution.nonce, 64),
          isFalse,
        );
      });

      // Cancel kills the solving isolate; the future completes as cancelled.
      final doomed = await PowJob.start(
        username: 'quietly_qa',
        difficulty: 32, // astronomically unlikely to finish before cancel
        timestampMs: ts,
      );
      doomed.cancel();
      await expectLater(doomed.result, throwsA(isA<PowCancelled>()));
    });
  }, skip: _hostLibProblem());
}
