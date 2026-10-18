/// App-layer content format v1 (CLIENT_DESIGN.md §6 — normative).
///
/// All content travels inside the Double Ratchet plaintext, which is itself
/// the padded frame; parsing happens only after successful unpad
/// (§5.5 steps 2–3). Every size here is a UTF-8 byte count.
library;

import 'dart:convert';
import 'dart:typed_data';

/// `b` cap: 1–4096 UTF-8 bytes (§6 composer + parser).
const int bodyMaxBytes = 4096;

/// Reply quote snapshot cap (§6).
const int quoteMaxBytes = 240;

/// `mid`: 16 random bytes, base64url unpadded → 22 chars (§6).
const int midChars = 22;

/// Why a payload could not be decoded as content v1 — drives §5.5 placeholder
/// rows: `unsupported` for envelope/type trouble, `undecryptable` when a
/// payload cannot even be trusted for dedup (§6 parser rules).
enum ContentDecodeReason {
  /// Missing/invalid `cv`, `t`, or `su`; malformed/truncated JSON (§6).
  unsupportedEnvelope,

  /// Unknown `t` — a future content type joining content v1+.
  unsupportedType,

  /// Body over the byte cap — "an over-limit body cannot come from our
  /// composer" (§6); reject strictly.
  unsupportedBody,

  /// `mid` missing/invalid — cannot be trusted for dedup.
  undecryptableMid,
}

/// Thrown only by the composer (caller-side mistakes, never wire input).
class ContentEncodeException implements Exception {
  ContentEncodeException(this.message);
  final String message;
  @override
  String toString() => 'ContentEncodeException($message)';
}

/// The parsed payload of a decrypted, unpadded content frame.
sealed class ContentPayload {
  ContentPayload._(this.cv, this.t, this.mid, this.su);

  final int cv;
  final String t;
  final String mid;
  final String su;
}

class TextContent extends ContentPayload {
  TextContent({required int cv, required String mid, required String su, required this.b})
      : super._(cv, 'text', mid, su);
  final String b;
  String get body => b;
}

class ReplyContent extends ContentPayload {
  ReplyContent({
    required int cv,
    required String mid,
    required String su,
    required this.ref,
    required this.q,
    required this.b,
  }) : super._(cv, 'reply', mid, su);
  final String ref;
  final String q;
  final String b;
  String get body => b;
}

class FwdContent extends ContentPayload {
  FwdContent({
    required int cv,
    required String mid,
    required String su,
    required this.from,
    required this.b,
  }) : super._(cv, 'fwd', mid, su);
  final String from;
  final String b;
  String get body => b;
}

class DelContent extends ContentPayload {
  DelContent({required int cv, required String mid, required String su, required this.ref})
      : super._(cv, 'del', mid, su);
  final String ref;
}

class ContentDecodeResult {
  const ContentDecodeResult.ok(this.payload)
      : reason = null,
        isUnsupported = false,
        isUndecryptable = false;

  const ContentDecodeResult.unsupported(this.reason)
      : payload = null,
        isUnsupported = true,
        isUndecryptable = false;

  const ContentDecodeResult.undecryptable(this.reason)
      : payload = null,
        isUnsupported = false,
        isUndecryptable = true;

  final ContentDecodeReason? reason;
  final ContentPayload? payload;

  /// "Unsupported message — update the app" placeholder (§5.5 step 5).
  final bool isUnsupported;

  /// "Couldn't decrypt this message" placeholder (§6 mid rule).
  final bool isUndecryptable;
}

/// Decode strict content v1 per §6 parser rules. Never throws on bad input:
/// malformed data maps to a placeholder reason, exactly like §5.5 steps 3–5.
ContentDecodeResult decodeContent(Uint8List bytes) {
  String text;
  try {
    text = utf8.decode(bytes, allowMalformed: false);
  } on FormatException {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }

  if (text.isEmpty) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }
  final first = _firstJsonObject(text);
  if (first == null) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }
  final Object? decoded;
  try {
    decoded = jsonDecode(first);
  } on FormatException {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }
  if (decoded is! Map<String, Object?>) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }

  final cv = decoded['cv'];
  if (cv is! int || cv != 1) {
    // Unknown `cv` → unsupported placeholder (§5.5 step 5).
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedType);
  }
  final t = decoded['t'];
  if (t is! String) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }
  final su = decoded['su'];
  if (su is! String || su.isEmpty) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
  }

  final midObj = decoded['mid'];
  if (midObj is! String || !isValidMid(midObj)) {
    return const ContentDecodeResult.undecryptable(ContentDecodeReason.undecryptableMid);
  }

  switch (t) {
    case 'text':
      final b = _readBody(decoded);
      return b == null
          ? _bodyResult(decoded)
          : ContentDecodeResult.ok(TextContent(cv: cv, mid: midObj, su: su, b: b));
    case 'reply':
      final ref = decoded['ref'];
      final q = decoded['q'];
      if (ref is! String || ref.isEmpty || q is! String) {
        return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
      }
      final b = _readBody(decoded);
      return b == null
          ? _bodyResult(decoded)
          : ContentDecodeResult.ok(
              ReplyContent(cv: cv, mid: midObj, su: su, ref: ref, q: q, b: b));
    case 'fwd':
      final from = decoded['from'];
      if (from is! String || from.isEmpty) {
        return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
      }
      final b = _readBody(decoded);
      return b == null
          ? _bodyResult(decoded)
          : ContentDecodeResult.ok(
              FwdContent(cv: cv, mid: midObj, su: su, from: from, b: b));
    case 'del':
      final ref = decoded['ref'];
      if (ref is! String || !isValidMid(ref)) {
        return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
      }
      return ContentDecodeResult.ok(DelContent(cv: cv, mid: midObj, su: su, ref: ref));
    default:
      // Unknown `t` → unsupported placeholder (future types, §6).
      return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedType);
  }
}

/// Body trouble: absent/empty/malformed → envelope; over cap → strict reject.
ContentDecodeResult _bodyResult(Map<String, Object?> json) {
  final b = json['b'];
  if (b is String && utf8.encode(b).length > bodyMaxBytes) {
    return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedBody);
  }
  return const ContentDecodeResult.unsupported(ContentDecodeReason.unsupportedEnvelope);
}

/// Reads `b`; returns null when absent/empty/over the cap (§6 strictness).
String? _readBody(Map<String, Object?> json) {
  final b = json['b'];
  if (b is! String) return null;
  final n = utf8.encode(b).length;
  if (n < 1) return null;
  if (n > bodyMaxBytes) return null;
  return b;
}

/// ——— composing ———

String encodeContentText({required String mid, required String su, required String body}) {
  _validateMidArg(mid);
  _checkBody(body, 'text');
  return _obj(['cv', 1, 't', 'text', 'mid', mid, 'su', su, 'b', body]);
}

String encodeContentReply({
  required String mid,
  required String su,
  required String ref,
  required String q,
  required String body,
}) {
  _validateMidArg(mid);
  if (!isValidMid(ref)) throw ContentEncodeException('reply.ref is not a mid');
  _checkQuote(q);
  _checkBody(body, 'reply');
  final quote = utf8.encode(q).length <= quoteMaxBytes
      ? q
      : truncateUtf8(q, quoteMaxBytes);
  return _obj(
      ['cv', 1, 't', 'reply', 'mid', mid, 'su', su, 'ref', ref, 'q', quote, 'b', body]);
}

String encodeContentFwd({
  required String mid,
  required String su,
  required String from,
  required String body,
}) {
  _validateMidArg(mid);
  if (from.isEmpty) throw ContentEncodeException('fwd.from empty');
  _checkBody(body, 'fwd');
  return _obj(['cv', 1, 't', 'fwd', 'mid', mid, 'su', su, 'from', from, 'b', body]);
}

String encodeContentDel({required String mid, required String su, required String ref}) {
  _validateMidArg(mid);
  if (!isValidMid(ref)) throw ContentEncodeException('del.ref is not a mid');
  return _obj(['cv', 1, 't', 'del', 'mid', mid, 'su', su, 'ref', ref]);
}

void _validateMidArg(String mid) {
  if (!isValidMid(mid)) throw ContentEncodeException('mid is not 22 base64url chars');
}

void _checkQuote(String q) {
  if (utf8.encode(q).length > quoteMaxBytes) {
    throw ContentEncodeException('quote over $quoteMaxBytes B');
  }
}

void _checkBody(String body, String type) {
  final n = utf8.encode(body).length;
  if (n < 1) throw ContentEncodeException('$type body empty');
  if (n > bodyMaxBytes) throw ContentEncodeException('$type body over $bodyMaxBytes B');
}

/// ——— primitives ———

/// base64url without padding (PROTOCOL §1: RFC 4648 §5, `-`/`_`, no `=`).
String b64urlNoPad(Uint8List bytes) =>
    base64Url.encode(bytes).replaceAll('=', '');

/// Lenient decode of unpadded base64url (PROTOCOL §1 encoding).
Uint8List b64urlDecode(String s) {
  final rest = s.replaceAll('-', '+').replaceAll('_', '/');
  final pad = (4 - rest.length % 4) % 4;
  return base64.decode(rest + '=' * pad);
}

final _midShape = RegExp(r'^[A-Za-z0-9_-]{22}$');
bool isValidMid(String s) => _midShape.hasMatch(s);

/// Fresh logical message id: the base64url of 16 random bytes.
String midFromRandom(Uint8List sixteenBytes) {
  if (sixteenBytes.length != 16) {
    throw ContentEncodeException('mid source must be 16 bytes');
  }
  return b64urlNoPad(sixteenBytes);
}

/// Truncate a string at a UTF-8 boundary so the result is ≤ maxBytes bytes
/// (used for reply quotes §6 and notification previews §4.11).
String truncateUtf8(String s, int maxBytes) {
  // Fast path.
  if (s.length == utf8.encode(s).length) {
    if (s.length <= maxBytes) return s;
    // ASCII: a plain cut is on a boundary.
    return s.substring(0, maxBytes);
  }
  final bytes = utf8.encode(s);
  if (bytes.length <= maxBytes) return s;
  var cut = maxBytes;
  // Walk back over continuation bytes (10xxxxxx).
  while (cut > 0 && (bytes[cut] & 0xC0) == 0x80) {
    cut--;
  }
  return utf8.decode(bytes.sublist(0, cut), allowMalformed: false);
}

/// ——— compact JSON writer ———
/// Field order deterministic (cv, t, mid, su, then per-type fields, §6),
/// no whitespace (content_bytes is UTF-8 JSON, compact, no spaces).

String _obj(List<Object?> kv) {
  final sb = StringBuffer()..write('{');
  for (var i = 0; i < kv.length; i += 2) {
    if (i > 0) sb.write(',');
    sb.write(_str(kv[i]! as String));
    sb.write(':');
    final v = kv[i + 1];
    if (v is String) {
      sb.write(_str(v));
    } else if (v is int) {
      sb.write(v.toString());
    } else if (v is bool) {
      sb.write(v ? 'true' : 'false');
    } else {
      throw ContentEncodeException('unencodable value type');
    }
  }
  sb.write('}');
  return sb.toString();
}

final _jsonCodec = JsonCodec();

String _str(String s) => _jsonCodec.encode(s);

/// Extract the source of the first complete top-level `{...}` object.
/// Trailing bytes after the object are tolerated/ignored (§6).
String? _firstJsonObject(String s) {
  var depth = 0;
  var inString = false;
  var started = false;
  for (var i = 0; i < s.length; i++) {
    final ch = s.codeUnitAt(i);
    if (!started) {
      if (ch == 0x20 || ch == 0x09 || ch == 0x0A || ch == 0x0D) continue;
      if (ch != 0x7B) return null; // must start with '{'
      started = true;
      depth = 1;
      continue;
    }
    if (inString) {
      if (ch == 0x5C) {
        i++; // skip the escaped character
      } else if (ch == 0x22) {
        inString = false;
      }
      continue;
    }
    if (ch == 0x22) {
      inString = true;
    } else if (ch == 0x7B) {
      depth++;
    } else if (ch == 0x7D) {
      depth--;
      if (depth == 0) return s.substring(0, i + 1);
    }
  }
  return null;
}
