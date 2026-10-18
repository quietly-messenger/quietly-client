/// Proof-of-work solving in its own short-lived isolate (TASK-005 decision 2:
/// "PoW solve (`quietly_pow_solve`) runs in its own short-lived isolate
/// (cancelable by abandoning it)").
///
/// The server configures difficulty (§4.2.3 / PROTOCOL §12.1); solving is
/// deliberately CPU-bound and lives *outside* the crypto isolate so a solve
/// never delays message crypto, and outside the UI isolate so the spinner
/// keeps animating. Cancelling kills the isolate; the seed threading side of
/// `quietly_pow_solve` dies with it.
library;

import 'dart:async';
import 'dart:ffi';
import 'dart:isolate';
import 'dart:typed_data';

import 'bindings.dart';
import 'libc.dart';

/// Thrown into [PowJob.result] when the job was cancelled (UI "Cancel" on
/// §4.2.3, or the app leaving onboarding).
final class PowCancelled implements Exception {
  const PowCancelled();

  @override
  String toString() => 'PowCancelled';
}

/// A solved proof: the u64 nonce plus the exact inputs it was solved for.
/// Submit `{timestamp_ms, nonce}` with the registration payload (§12.2).
final class PowSolution {
  const PowSolution({
    required this.nonce,
    required this.timestampMs,
    required this.difficulty,
  });

  final int nonce; // u64
  final int timestampMs;
  final int difficulty;
}

/// A running solve. Call [cancel] when the user abandons §4.2.3.
final class PowJob {
  PowJob._(this._isolate, this._events, this._completer);

  final Isolate _isolate;
  final ReceivePort _events;
  final Completer<PowSolution> _completer;
  bool _done = false;

  Future<PowSolution> get result => _completer.future;

  /// Kills the solving isolate. [result] completes with [PowCancelled].
  void cancel() {
    if (_done) return;
    _isolate.kill(priority: Isolate.immediate);
    _settle();
    _completer.completeError(const PowCancelled());
  }

  void _settle() {
    _done = true;
    _events.close();
  }

  /// Starts a solve for [username] at [difficulty] (leading zero bits) and
  /// [timestampMs] (client clock; must be within `pow_window_ms` of the
  /// server's, PROTOCOL §4.3). The worker verifies its own solution before
  /// returning, so an `ok` result is submittable as-is.
  static Future<PowJob> start({
    required String username,
    required int difficulty,
    required int timestampMs,
  }) async {
    final events = ReceivePort();
    final isolate = await Isolate.spawn(_powWorker, [
      events.sendPort,
      username,
      difficulty,
      timestampMs,
    ], debugName: 'quietly-pow');
    final completer = Completer<PowSolution>();
    final job = PowJob._(isolate, events, completer);
    events.listen((dynamic msg) {
      if (job._done) return;
      job._settle();
      if (msg is List && msg.isNotEmpty && msg[0] == 'ok') {
        completer.complete(
          PowSolution(
            nonce: msg[1] as int,
            timestampMs: timestampMs,
            difficulty: difficulty,
          ),
        );
      } else {
        completer.completeError(
          StateError(
            'pow solve failed: ${msg is List && msg.length > 1 ? msg[1] : msg}',
          ),
        );
      }
    });
    return job;
  }
}

void _powWorker(List<Object?> args) {
  final reply = args[0] as SendPort;
  final username = args[1] as String;
  final difficulty = args[2] as int;
  final timestampMs = args[3] as int;
  try {
    final lib = QuietlyNative();
    final alloc = LibCAllocator.instance;
    // Usernames are ASCII by contract (§P-01 username charset).
    final name = Uint8List.fromList(username.codeUnits);
    final namePtr = alloc.allocateZeroed(name.isEmpty ? 1 : name.length);
    final nonceCell = alloc.allocateZeroed(8);
    try {
      if (name.isNotEmpty) {
        namePtr.asTypedList(name.length).setAll(0, name);
      }
      final noncePtr = Pointer<Uint64>.fromAddress(nonceCell.address);
      if (!lib.powSolve(
        namePtr,
        name.length,
        timestampMs,
        difficulty,
        noncePtr,
      )) {
        reply.send(['error', 'quietly_pow_solve failed']);
        return;
      }
      final nonce = noncePtr.value;
      // Self-check before handing back (cheap; catches solver/serialization
      // bugs at the earliest possible point).
      if (!lib.powVerify(
        namePtr,
        name.length,
        timestampMs,
        nonce,
        difficulty,
      )) {
        reply.send(['error', 'quietly_pow_verify rejected the solution']);
        return;
      }
      reply.send(['ok', nonce]);
    } finally {
      alloc.free(namePtr);
      alloc.free(nonceCell);
    }
  } catch (e) {
    reply.send(['error', '$e']);
  }
}
