/// Logical message status state machine (CLIENT_DESIGN.md §14 — normative).
///
/// Aggregation lives on the logical message and recomputes from the states of
/// its per-device fan-out copies (`copies`) plus the local outbox state.
/// Nothing here may ever claim anything beyond: queued → sent → delivered,
/// with honest partial/failed outcomes.
library;

import 'models.dart';

/// Recompute §14 from one logical message's fan-out copies.
///
/// Rules (§14):
/// - all copies `sent`/`delivered` and ≥1 `delivered` → `delivered`
/// - ≥1 `delivered` and no `failed` copies → `delivered` (§14:
///   "≥1 delivery receipt received (and no failed copies)")
/// - all 202 (`sent`/`delivered`), none delivered → `sent`
/// - ≥1 202 (`sent`/`delivered`) and ≥1 device failed after retries →
///   `sent_partial`
/// - no accepted copies and at least one failed → `failed`
/// - copies still queued → `queued`
DeliveryStatus recomputeMessageStatus(Iterable<CopyState> copies) {
  if (copies.isEmpty) return DeliveryStatus.queued; // no flush attempt yet
  var queued = 0;
  var sentCount = 0;
  var deliveredCount = 0;
  var failedCount = 0;
  for (final state in copies) {
    switch (state) {
      case CopyState.queued:
        queued++;
        break;
      case CopyState.sent:
        sentCount++;
        break;
      case CopyState.delivered:
        deliveredCount++;
        break;
      case CopyState.failed:
        failedCount++;
        break;
    }
  }

  if (queued > 0) {
    // Some copies have not been attempted yet; the bubble keeps the clock.
    // A previously failed+retrying aggregate stays queued until every copy
    // has an outcome (§5.4 step 6: statuses settle "when no copies remain
    // in flight").
    return DeliveryStatus.queued;
  }
  if (deliveredCount > 0 && failedCount == 0) {
    return DeliveryStatus.delivered;
  }
  final accepted = sentCount + deliveredCount;
  if (accepted == 0) {
    return DeliveryStatus.failed; // all copies failed, retries exhausted
  }
  if (failedCount > 0) {
    return DeliveryStatus.sentPartial;
  }
  return DeliveryStatus.sent;
}

/// Per-copy wire outcome of a submission attempt (§5.4 steps d–e, §14).
enum SubmissionOutcome { accepted, rejected, networkError }

/// Effective state of a copy after a submission attempt.
CopyState applySubmissionAttempt(CopyState current, SubmissionOutcome outcome) {
  switch (outcome) {
    case SubmissionOutcome.accepted:
      return CopyState.sent;
    case SubmissionOutcome.rejected:
      return CopyState.failed;
    case SubmissionOutcome.networkError:
      // Retryable: the copy keeps its prior state until retries run out
      // (§5.4 step 7: blind retries are safe for the recipient).
      return current;
  }
}

/// Receipt fetch cadence (§5.6): 2 s after a send batch, then 10 s / 30 s /
/// 2 min backoff while any copy is pending; always once on app start.
const List<int> receiptFetchBackoffMs = [
  2000,
  10000,
  30000,
  120000,
  120000, // stays at 2 min while anything is pending
];

/// Copies with tokens older than this stop being polled (§5.6: 7-day cap;
/// the copy stays `sent`). Messages may well have been delivered; we just
/// stop asking.
const int receiptTokenRetentionMs = 7 * 24 * 3600 * 1000;
