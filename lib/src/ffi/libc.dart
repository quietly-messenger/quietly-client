/// Minimal native-heap allocator over `dart:ffi` (no package:ffi — outside
/// the approved dependency policy, TASK-005 decision 5).
///
/// Binds the process's `malloc`/`free` (bionic on Android, glibc/musl on the
/// dev host). Alignment defaults to whatever `malloc` provides — ≥16 bytes on
/// all supported platforms, which is well beyond any pointer alignment the
/// bindings need for byte buffers.
library;

import 'dart:ffi';
import 'dart:typed_data';

typedef _MallocNative = Pointer<Void> Function(IntPtr size);
typedef _MallocDart = Pointer<Void> Function(int size);

typedef _FreeNative = Void Function(Pointer<Void> p);
typedef _FreeDart = void Function(Pointer<Void> p);

final class LibCAllocator implements Allocator {
  LibCAllocator._(this._malloc, this._free);

  /// `DynamicLibrary.process()` resolves the dynamic linker's own namespace,
  /// which always contains malloc/free (bionic exports them; the dev host
  /// links glibc). Fallbacks cover musl-style hosts.
  static LibCAllocator? _instance;

  static LibCAllocator get instance {
    if (_instance != null) return _instance!;
    final proc = DynamicLibrary.process();
    try {
      final m = proc.lookupFunction<_MallocNative, _MallocDart>('malloc');
      final f = proc.lookupFunction<_FreeNative, _FreeDart>('free');
      _instance = LibCAllocator._(m, f);
      return _instance!;
    } on ArgumentError {
      // fall through to libc.so open below
    }
    for (final name in const ['libc.so', 'libc.so.6']) {
      try {
        final lib = DynamicLibrary.open(name);
        final m = lib.lookupFunction<_MallocNative, _MallocDart>('malloc');
        final f = lib.lookupFunction<_FreeNative, _FreeDart>('free');
        _instance = LibCAllocator._(m, f);
        return _instance!;
      } on ArgumentError {
        continue;
      }
    }
    throw StateError(
      'no malloc/free in process namespace (FFI bootstrap failed)',
    );
  }

  final _MallocDart _malloc;
  final _FreeDart _free;

  @override
  Pointer<T> allocate<T extends NativeType>(int byteCount, {int? alignment}) {
    if (byteCount < 0) {
      throw ArgumentError.value(byteCount, 'byteCount', 'negative');
    }
    final p = _malloc(byteCount);
    if (p.address == 0) {
      throw StateError('malloc returned NULL for $byteCount bytes');
    }
    return Pointer<T>.fromAddress(p.address);
  }

  /// Zeroing allocate (calloc semantics) — used for key and out buffers.
  Pointer<Uint8> allocateZeroed(int byteCount) {
    final p = allocate<Uint8>(byteCount);
    if (byteCount > 0) {
      p.asTypedList(byteCount).fillRange(0, byteCount, 0);
    }
    return p;
  }

  @override
  void free(Pointer pointer) {
    if (pointer.address != 0) {
      _free(Pointer.fromAddress(pointer.address));
    }
  }
}

/// Arena for cold-path allocations: register pointers, free everything at
/// scope exit. Hot paths use the long-lived buffers of `native.dart` instead.
final class FfiArena {
  final _ptrs = <Pointer<Void>>[];

  Pointer<Uint8> alloc(int bytes, {bool zeroed = false}) {
    final p = LibCAllocator.instance.allocate<Uint8>(bytes);
    if (zeroed && bytes > 0) {
      p.asTypedList(bytes).fillRange(0, bytes, 0);
    }
    _ptrs.add(Pointer<Void>.fromAddress(p.address));
    return p;
  }

  void run(void Function(FfiArena) body) {
    try {
      body(this);
    } finally {
      freeAll();
    }
  }

  void freeAll() {
    for (final p in _ptrs) {
      LibCAllocator.instance.free(p);
    }
    _ptrs.clear();
  }
}

/// Copy a Dart byte list into a freshly allocated (zeroed) native buffer and
/// return its pointer.
Pointer<Uint8> bytesToFfi(Uint8List bytes, FfiArena arena) {
  final p = arena.alloc(bytes.length, zeroed: true);
  if (bytes.isNotEmpty) {
    p.asTypedList(bytes.length).setAll(0, bytes);
  }
  return p;
}

/// Read `n` bytes of native memory into a self-owned Dart copy.
Uint8List ffiToBytes(Pointer<Uint8> p, int n) =>
    Uint8List.fromList(p.asTypedList(n).toList());
