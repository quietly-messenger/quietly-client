/// Domain models shared by storage/UI/network layers.
///
/// Field sets mirror the storage schema in CLIENT_DESIGN.md §8 exactly;
/// wire-shaped models mirror api/v1/PROTOCOL.md where noted.
library;

import 'package:flutter/foundation.dart';

/// Theme choice per §4.8 Appearance.
enum ThemeChoice { system, light, dark }

ThemeChoice themeChoiceFromString(String? raw) {
  switch (raw) {
    case 'light':
      return ThemeChoice.light;
    case 'dark':
      return ThemeChoice.dark;
    case 'system':
    default:
      return ThemeChoice.system;
  }
}

/// Message direction; 0 = incoming, 1 = outgoing (touches §8 `direction`).
enum Direction { incoming, outgoing }

/// Logical message status model, §14. Nothing is ever shown for incoming
/// messages, so incoming rows persist status `none`.
enum DeliveryStatus { queued, sent, sentPartial, delivered, failed, none }

DeliveryStatus deliveryStatusFromString(String raw) {
  switch (raw) {
    case 'queued':
      return DeliveryStatus.queued;
    case 'sent':
      return DeliveryStatus.sent;
    case 'sent_partial':
      return DeliveryStatus.sentPartial;
    case 'delivered':
      return DeliveryStatus.delivered;
    case 'failed':
      return DeliveryStatus.failed;
    default:
      return DeliveryStatus.none;
  }
}

String deliveryStatusToString(DeliveryStatus s) {
  switch (s) {
    case DeliveryStatus.queued:
      return 'queued';
    case DeliveryStatus.sent:
      return 'sent';
    case DeliveryStatus.sentPartial:
      return 'sent_partial';
    case DeliveryStatus.delivered:
      return 'delivered';
    case DeliveryStatus.failed:
      return 'failed';
    case DeliveryStatus.none:
      return 'none';
  }
}

/// Outgoing per-copy state (§8 `copies.state`).
enum CopyState { queued, sent, delivered, failed }

CopyState copyStateFromString(String raw) {
  switch (raw) {
    case 'queued':
      return CopyState.queued;
    case 'delivered':
      return CopyState.delivered;
    case 'failed':
      return CopyState.failed;
    default:
      return CopyState.sent;
  }
}

String copyStateToString(CopyState s) => switch (s) {
      CopyState.queued => 'queued',
      CopyState.sent => 'sent',
      CopyState.delivered => 'delivered',
      CopyState.failed => 'failed',
    };

/// App-layer content type, §6 (`t`).
enum ContentType { text, reply, fwd, del }

ContentType? contentTypeFromString(String raw) {
  switch (raw) {
    case 'text':
      return ContentType.text;
    case 'reply':
      return ContentType.reply;
    case 'fwd':
      return ContentType.fwd;
    case 'del':
      return ContentType.del;
    default:
      return null;
  }
}

String contentTypeToString(ContentType t) => t.name;

/// Contact lifecycle, §8 `contacts.state` ∈ {new, accepted}.

/// The account row (single row per device), §8 `account`.
@immutable
class Account {
  const Account({
    required this.userId,
    required this.username,
    required this.deviceId,
    required this.server,
    required this.theme,
    required this.previews,
    required this.createdAt,
    this.pushTopic,
  });

  /// UUIDv4, canonical hyphenated form (PROTOCOL §1).
  final String userId;

  /// Username, 3–32 chars lowercase `[a-z0-9_]`.
  final String username;

  /// 1..65535 (PROTOCOL §1).
  final int deviceId;

  /// Home server origin (`https://host[:port]`).
  final String server;

  final ThemeChoice theme;

  /// "Show message previews in notifications" — default OFF (§4.8).
  final bool previews;

  /// base64url of 16 random bytes; stable across restarts (§9).
  final String? pushTopic;

  final int createdAt;

  Account copyWith({String? username, ThemeChoice? theme, bool? previews}) =>
      Account(
        userId: userId,
        username: username ?? this.username,
        deviceId: deviceId,
        server: server,
        theme: theme ?? this.theme,
        previews: previews ?? this.previews,
        createdAt: createdAt,
        pushTopic: pushTopic,
      );

  Map<String, Object?> toRow() => {
        'user_id': userId,
        'username': username,
        'device_id': deviceId,
        'server': server,
        'theme': theme.name,
        'previews': previews ? 1 : 0,
        'push_topic': pushTopic,
        'created_at': createdAt,
      };

  static Account fromRow(Map<String, Object?> row) => Account(
        userId: row['user_id']! as String,
        username: row['username']! as String,
        deviceId: row['device_id']! as int,
        server: row['server']! as String,
        theme: themeChoiceFromString(row['theme'] as String?),
        previews: (row['previews'] as int? ?? 0) == 1,
        pushTopic: row['push_topic'] as String?,
        createdAt: row['created_at']! as int,
      );

  @override
  bool operator ==(Object other) =>
      other is Account && other.userId == userId && other.deviceId == deviceId;

  @override
  int get hashCode => Object.hash(userId, deviceId);
}

/// A conversation row, §8 `chats`.
@immutable
class Chat {
  const Chat({
    required this.userId,
    required this.username,
    required this.lastActivityAt,
    required this.lastPreview,
    required this.unreadCount,
  });

  final String userId;
  final String username;
  final int lastActivityAt;

  /// "Message deleted" / "Couldn't decrypt" / short snippet (§8).
  final String lastPreview;
  final int unreadCount;
}

/// TOFU pins + verification state, §8 `identity_pins`. `state` ∈
/// {none, verified, changed}.
enum PinState { none, verified, changed }

@immutable
class IdentityPin {
  const IdentityPin({
    required this.userId,
    required this.deviceId,
    required this.ikDh,
    required this.ikSig,
    required this.state,
    required this.firstSeenAt,
    required this.changedAt,
    this.pendingDh,
    this.pendingSig,
  });

  final String userId;
  final int deviceId;
  final String ikDh;
  final String ikSig;
  final PinState state;
  final int firstSeenAt;
  final int changedAt;
  final String? pendingDh;
  final String? pendingSig;
}

/// A message row, §8 `messages`. `body` is NULL for deleted/undecryptable rows.
@immutable
class Message {
  const Message({
    required this.id,
    required this.mid,
    required this.userId,
    required this.direction,
    required this.contentType,
    required this.serverTs,
    required this.localTs,
    required this.status,
    required this.deleted,
    required this.undecryptable,
    required this.unsupported,
    this.envelopeId,
    this.body,
    this.refMid,
    this.quote,
    this.forwardedFrom,
  });

  final int id;

  /// Logical message id, 22 base64url chars (§6); unique per logical message.
  final String mid;
  final String userId;
  final Direction direction;
  final ContentType? contentType;
  final String? body;
  final String? refMid;
  final String? quote;
  final String? forwardedFrom;
  final DeliveryStatus status;
  final bool deleted;
  final bool undecryptable;
  final bool unsupported;
  final String? envelopeId;
  final int serverTs;
  final int localTs;

  bool get isIncoming => direction == Direction.incoming;

  /// Text suitable for previews/search (empty for placeholders).
  String get displayBody => body ?? '';

  @override
  bool operator ==(Object other) =>
      other is Message && other.id == id && other.mid == mid;

  @override
  int get hashCode => Object.hash(id, mid);
}

/// One outgoing fan-out copy, §8 `copies`.
@immutable
class Copy {
  const Copy({
    required this.messageId,
    required this.peerDeviceId,
    required this.state,
    required this.attempts,
    required this.updatedAt,
    this.envelopeId,
    this.receiptToken,
    this.lastError,
  });

  final int messageId;
  final int peerDeviceId;
  final CopyState state;
  final String? envelopeId;
  final String? receiptToken;
  final int attempts;
  final String? lastError;
  final int updatedAt;
}

/// A queued outgoing submission, §8 `outbox`.
@immutable
class OutboxItem {
  const OutboxItem({
    required this.id,
    required this.mid,
    required this.userId,
    required this.contentJson,
    required this.attempts,
    required this.nextAttemptAt,
    this.lastError,
  });

  final int id;
  final String mid;
  final String userId;
  final String contentJson;
  final int attempts;
  final int nextAttemptAt;
  final String? lastError;
}

/// A peer contact, §8 `contacts`.
@immutable
class Contact {
  const Contact({
    required this.userId,
    required this.username,
    required this.accepted,
    required this.addedAt,
    required this.acceptedAt,
    required this.muted,
  });

  final String userId;
  final String username;
  final bool accepted;
  final int addedAt;
  final int acceptedAt;
  final bool muted;

  bool get isNew => !accepted;

  static Contact fromRow(Map<String, Object?> row) => Contact(
        userId: row['user_id']! as String,
        username: row['username']! as String,
        accepted: row['state'] == 'accepted',
        addedAt: row['added_at']! as int,
        acceptedAt: row['accepted_at'] as int? ?? 0,
        muted: (row['muted'] as int? ?? 0) == 1,
      );
}

/// `GET /v1/users/{username}` response, PROTOCOL §12.6.
@immutable
class UserLookup {
  const UserLookup({required this.userId, required this.username, required this.devices});

  final String userId;
  final String username;
  final List<int> devices;
}

/// One device of an account, `GET /v1/devices`, PROTOCOL §12.4.
@immutable
class DeviceListing {
  const DeviceListing({
    required this.deviceId,
    required this.createdAt,
    required this.revoked,
  });

  final int deviceId;
  final int createdAt;
  final bool revoked;
}

/// Prekey bundle §7.2.
@immutable
class SignedPrekeyFields {
  const SignedPrekeyFields({
    required this.id,
    required this.publicKey,
    required this.signature,
  });

  factory SignedPrekeyFields.fromMap(Map<String, Object?> json) =>
      SignedPrekeyFields(
        id: json['id']! as int,
        publicKey: json['public_key']! as String,
        signature: json['signature']! as String,
      );

  final int id;
  final String publicKey;
  final String signature;

  Map<String, Object> toMap() => {'id': id, 'public_key': publicKey, 'signature': signature};
}

@immutable
class OneTimePrekeyFields {
  const OneTimePrekeyFields({required this.id, required this.publicKey});

  factory OneTimePrekeyFields.fromMap(Map<String, Object?> json) =>
      OneTimePrekeyFields(id: json['id']! as int, publicKey: json['public_key']! as String);

  final int id;
  final String publicKey;

  Map<String, Object> toMap() => {'id': id, 'public_key': publicKey};
}

@immutable
class Bundle {
  const Bundle({
    required this.userId,
    required this.deviceId,
    required this.identityKeyDh,
    required this.identityKeySig,
    required this.identityBinding,
    required this.signedPrekey,
    required this.deliveryToken,
    required this.oneTimePrekeysRemaining,
    this.oneTimePrekey,
  });

  factory Bundle.fromMap(Map<String, Object?> json) => Bundle(
        userId: json['user_id']! as String,
        deviceId: json['device_id']! as int,
        identityKeyDh: json['identity_key_dh']! as String,
        identityKeySig: json['identity_key_sig']! as String,
        identityBinding: json['identity_binding']! as String,
        signedPrekey: SignedPrekeyFields.fromMap(json['signed_prekey']! as Map<String, Object?>),
        oneTimePrekey: json['one_time_prekey'] == null
            ? null
            : OneTimePrekeyFields.fromMap(json['one_time_prekey']! as Map<String, Object?>),
        deliveryToken: json['delivery_token']! as String,
        oneTimePrekeysRemaining: json['one_time_prekeys_remaining'] as int? ?? 0,
      );

  final String userId;
  final int deviceId;
  final String identityKeyDh;
  final String identityKeySig;
  final String identityBinding;
  final SignedPrekeyFields signedPrekey;
  final OneTimePrekeyFields? oneTimePrekey;
  final String deliveryToken;
  final int oneTimePrekeysRemaining;
}

/// Request-authenticated device record (§7.1 registration payload).
@immutable
class DeviceRegistration {
  const DeviceRegistration({
    required this.identityKeyDh,
    required this.identityKeySig,
    required this.identityBinding,
    required this.signedPrekey,
    required this.oneTimePrekeys,
    required this.deliveryToken,
  });

  final String identityKeyDh;
  final String identityKeySig;
  final String identityBinding;
  final SignedPrekeyFields signedPrekey;
  final List<OneTimePrekeyFields> oneTimePrekeys;
  final String deliveryToken;

  Map<String, Object> toMap() => {
        'identity_key_dh': identityKeyDh,
        'identity_key_sig': identityKeySig,
        'identity_binding': identityBinding,
        'signed_prekey': signedPrekey.toMap(),
        'one_time_prekeys': [for (final k in oneTimePrekeys) k.toMap()],
        'delivery_token': deliveryToken,
      };
}

/// WebSocket envelope (§11 returned form + §13.1 `message` frame).
@immutable
class Envelope {
  const Envelope({
    required this.id,
    required this.userId,
    required this.deviceId,
    required this.sealed,
    required this.serverTs,
    required this.ttlExpiresAt,
  });

  factory Envelope.fromMap(Map<String, Object?> json) {
    final recipient = json['recipient'] as Map<String, Object?>;
    return Envelope(
      id: json['id']! as String,
      userId: recipient['user_id']! as String,
      deviceId: recipient['device_id']! as int,
      sealed: json['sealed']! as String,
      serverTs: json['server_ts'] as int? ?? 0,
      ttlExpiresAt: json['ttl_expires_at'] as int? ?? 0,
    );
  }

  final String id;
  final String userId;
  final int deviceId;
  final String sealed;
  final int serverTs;
  final int ttlExpiresAt;
}

/// Delivery receipt (§12.16 response entry).
@immutable
class Receipt {
  const Receipt({required this.messageId, required this.deliveredAt});

  factory Receipt.fromMap(Map<String, Object?> json) => Receipt(
        messageId: json['message_id']! as String,
        deliveredAt: json['delivered_at'] as int? ?? 0,
      );

  final String messageId;
  final int deliveredAt;
}
