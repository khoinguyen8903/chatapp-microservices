# Chatify Kafka Event Contracts (v1)

## 1. Architecture Principles
- **Shared-Nothing Services:** Each microservice (`chat-service`, `friend-service`, `notification-service`) defines its own independent DTOs adhering to this contract instead of coupling via a shared Java library JAR. This preserves independent builds in `deploy/java.Dockerfile` and avoids a distributed monolith.
- **Explicit Topics Only:** `KAFKA_AUTO_CREATE_TOPICS_ENABLE` is set to `false` on the broker. Topics are explicitly declared by `notification-service` via `NewTopic` beans.
- **Per-User Ordering:** Every producer sets the Kafka record key to `payload.recipientId` so all notifications for a given recipient land on the same partition and preserve FIFO ordering.
- **Pure-Java Compression:** Producers use `compression.type=gzip` to avoid glibc native library issues (`snappy`/`lz4`) on Alpine musl + custom `jlink` JRE containers.

---

## 2. Topics & Retention Policy

| Topic Name | Partitions | Replication | Retention | Partition Key | Producer | Consumer |
| :--- | :---: | :---: | :---: | :--- | :--- | :--- |
| `chatify.chat.notifications.v1` | 3 | 1 | 7 days (`604800000` ms) | `recipientId` | `chat-service` | `notification-service` (`notification-service-v1`) |
| `chatify.friend.events.v1` | 3 | 1 | 7 days (`604800000` ms) | `recipientId` | `friend-service` | `notification-service` (`notification-service-v1`) |
| `chatify.notifications.dlt.v1` | 3 | 1 | 30 days (`2592000000` ms) | Original key | `notification-service` (`DeadLetterPublishingRecoverer`) | `notification-service` (`notification-dlt-auditor-v1`) |

---

## 3. Event Envelope v1 Schema

Every message value is UTF-8 JSON conforming to the following envelope:

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440000",
  "eventType": "CHAT_MESSAGE_CREATED",
  "schemaVersion": 1,
  "source": "chat-service",
  "occurredAt": "2026-12-07T14:30:00Z",
  "correlationId": "msg-6754321",
  "payload": {
    "recipientId": "user-b",
    "senderId": "user-a",
    "senderName": "Alice",
    "title": "Alice",
    "body": "Hello!",
    "roomId": "room-123",
    "metadata": {
      "messageId": "msg-6754321",
      "messageType": "TEXT"
    }
  }
}
```

### Required Envelope Fields
| Field | Type | Required | Description |
| :--- | :--- | :---: | :--- |
| `eventId` | `UUID String` | Yes | Globally unique ID used for Redis idempotency deduplication (`notif:dedup:{eventId}`, TTL 24h). |
| `eventType` | `Enum String` | Yes | One of `CHAT_MESSAGE_CREATED`, `FRIEND_REQUEST_SENT`, `FRIEND_REQUEST_ACCEPTED`. |
| `schemaVersion` | `Integer` | Yes | `1` for v1 contract. |
| `source` | `String` | Yes | Originating service (`chat-service`, `friend-service`). |
| `occurredAt` | `ISO-8601 Instant` | Yes | UTC timestamp when the domain event occurred. |
| `correlationId` | `String` | Optional | Domain entity ID (`messageId`, `requestId`) for end-to-end tracing. |
| `payload.recipientId` | `String` | Yes | Target user ID (also used as Kafka partition key). |
| `payload.senderId` | `String` | Optional | Acting user ID. |
| `payload.senderName` | `String` | Optional | Display name fallback (`"Người lạ"` if omitted). |
| `payload.title` | `String` | Optional | Notification title. |
| `payload.body` | `String` | Optional | Notification body text. |
| `payload.roomId` | `String` | Optional | Chat room ID (empty string if friend event). |
| `payload.metadata` | `Map<String, String>` | Optional | Flat string key-value map forwarded to FCM data payload. |

### Event Type Mapping (Consumer -> FCM)
| `eventType` | FCM `data.type` | Source Service |
| :--- | :--- | :--- |
| `CHAT_MESSAGE_CREATED` | `chat_msg` | `chat-service` |
| `FRIEND_REQUEST_SENT` | `friend_request` | `friend-service` |
| `FRIEND_REQUEST_ACCEPTED` | `friend_accepted` | `friend-service` |

---

## 4. Reliability, Deduplication & Error Handling
1. **Producer Guarantees:**
   - `friend-service` uses a PostgreSQL **Transactional Outbox** (`outbox_events`) written atomically via `JdbcTemplate` inside the business transaction, relayed by a multi-pod safe `FOR UPDATE SKIP LOCKED` poller (`acks=all`, `enable.idempotence=true`).
   - `chat-service` uses a **Fast-Path Idempotent Producer** (`acks=all`, `enable.idempotence=true`) with an automatic **MongoDB Fallback Outbox** (`chat_outbox_events` with 7-day TTL) if the broker is temporarily unreachable.
2. **Consumer Idempotency:**
   - `notification-service` acquires `SET notif:dedup:{eventId} 1 NX EX 86400` in Redis before dispatching.
   - Duplicate deliveries are acknowledged and skipped (`notif:metrics:deduplicated`).
   - On `TransientNotificationException` (e.g., FCM HTTP 5xx / `UNAVAILABLE` / `INTERNAL` / `QUOTA_EXCEEDED`), the dedup key is released (`DEL`) so Kafka retries can re-process cleanly.
3. **Retry & Dead Letter Topic (DLT):**
   - `DefaultErrorHandler` uses `ExponentialBackOffWithMaxRetries(3)` (`1s -> 2s -> 4s`) before publishing to `chatify.notifications.dlt.v1`.
   - `NonRetryableNotificationException` (malformed JSON, missing `eventId`, missing `recipientId`, unknown `eventType`) bypasses retries and routes directly to `chatify.notifications.dlt.v1`.

---

## 5. Schema Evolution Policy
- **Backward-compatible changes within v1:** Only add new *optional* fields to `payload` or `metadata`. Consumers ignore unknown properties (`FAIL_ON_UNKNOWN_PROPERTIES = false`).
- **Breaking changes:** Introduce a new versioned topic (`*.v2`) and increment `schemaVersion` to `2` without disrupting v1 consumers during rolling upgrades.
