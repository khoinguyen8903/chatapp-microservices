# Chatify — Real-time chat (microservices)

**Chatify** is a web chat system built as independent services: authentication, chat rooms and messages (REST + WebSocket/STOMP), file uploads via object storage, friends/social graph, and push notifications. The **Angular** SPA talks to backends through **Spring Cloud Gateway**. Each service uses an appropriate data store (PostgreSQL, MongoDB, Redis) and the full stack is orchestrated with **Docker Compose**.

**Live demo:** [Chatify on Azure](https://chatify-demo.eastasia.cloudapp.azure.com) · [Swagger UI](https://chatify-demo.eastasia.cloudapp.azure.com/swagger-ui.html)

---

## Screenshots

### System architecture

The original diagram shows the application layers. The Azure deployment terminates TLS at Caddy.

![System architecture diagram](docs/images/architecture.png)

### Login

![Login page](docs/images/screenshot-login.png)

### Registration

![Registration page](docs/images/screenshot-register.png)

### Chat (1:1, sidebar, presence)

![Chat interface](docs/images/screenshot-chat.png)

### Voice call (in-call UI)

![Voice call overlay](docs/images/screenshot-voice-call.png)

---

## Features

- **Auth:** Registration, login, email verification, tokens, user profile (`auth-service`)
- **Chat:** Direct and group chat — rooms (`/rooms/**`), messages (`/messages/**`), read receipts, reactions, membership (`chat-service` + MongoDB)
- **Real-time:** WebSocket endpoint `/ws`, STOMP application prefix `/app` (e.g. `@MessageMapping("/chat")`)
- **Media:** Multipart upload to `POST /api/v1/media/upload`, stored in **MinIO** (`media-service`)
- **Friends:** Requests, friend list, block/unblock, suggestions — details: [friend-service/README.md](friend-service/README.md)
- **Notifications:** FCM token registration and push (`notification-service` + Redis + Firebase)
- **Frontend:** Angular 21, Tailwind, RxStomp/SockJS, Firebase Web SDK — see [chat-client/README.md](chat-client/README.md)

---

## Architecture (text overview)

Azure routes HTTPS through Caddy to Nginx. Nginx serves Angular and proxies API and WebSocket traffic to Spring Cloud Gateway.

- **Frontend:** **Angular** is built and served by **Nginx** (Docker Compose typically exposes it on host port **3000**).
- **API gateway:** **Spring Cloud Gateway** on **8080** routes REST and STOMP traffic. It authenticates REST requests. Chat Service verifies the Bearer token in the STOMP CONNECT frame.

**Services behind the gateway:**

1. **auth-service (8081)** — accounts and users; **PostgreSQL** (`authdb`).
2. **chat-service (8082)** — rooms, messages, WebSocket `/ws`; **MongoDB** (`chatdb`); may call notification and other services internally.
3. **media-service (8083)** — uploads and metadata; **PostgreSQL** (`mediadb`) + **MinIO**.
4. **notification-service (8080)** — FCM and messaging; **Redis** + **Firebase Cloud Messaging**.
5. **friend-service (8085)** — friends, blocks, requests; **PostgreSQL** (`frienddb`).

### Data model

The applications resolve references across data stores using shared user identifiers.

```mermaid
erDiagram
    USERS ||..o{ FRIEND_REQUESTS : sends
    USERS ||..o{ FRIEND_REQUESTS : receives
    USERS ||..o{ FRIENDSHIPS : owns
    USERS ||..o{ BLOCKED_USERS : blocks
    USERS ||..o{ MEDIA_FILES : uploads
    USERS }o..o{ CHAT_ROOMS : joins
    CHAT_ROOMS ||..o{ CHAT_MESSAGES : contains
    USERS ||..o{ CHAT_MESSAGES : writes
```

Flyway versions the PostgreSQL schemas for [Auth](auth-service/src/main/resources/db/migration), [Friend](friend-service/src/main/resources/db/migration), and [Media](media-service/src/main/resources/db/migration). Chat rooms and messages live in MongoDB, and file bytes live in MinIO.

## Compose networking

The default stack publishes Nginx at `127.0.0.1:3000`. The gateway, services and data stores use Compose networks. The [Azure overlay](deploy/compose.azure.yml) publishes Caddy on port 443.

---

## Prerequisites

- **JDK 17**, **Maven 3.x**
- **Node.js** + **npm** (match `packageManager` in [chat-client/package.json](chat-client/package.json) if possible)
- **Docker** with Docker Compose v2, and **Python 3** for environment setup

---

## Quick start (Docker)

For a fresh checkout, generate the Git-ignored `.env` with independent database and storage credentials. Keep your existing credentials and volumes when upgrading.

```bash
python3 deploy/init-env.py .env
docker compose up -d --build --wait
```

- Frontend at http://localhost:3000
- Swagger UI at http://localhost:3000/swagger-ui.html
- Health at http://localhost:3000/actuator/health
- SockJS/STOMP at `http://localhost:3000/ws`

To inspect verification mail locally, run `docker compose -f docker-compose.yml -f tests/compose.chat-data.yml up -d --wait`, then open http://127.0.0.1:18025.

---

## Local development (without full Docker, optional)

1. Run PostgreSQL, MongoDB, Redis, and MinIO locally (or start only the DB containers from Compose and run Java services on the host).
2. For each microservice, set `application.yml` / environment variables, then:

   ```bash
   mvn spring-boot:run
   ```

3. **Gateway** `uri` values must match real hostnames (Docker service names vs `localhost` and ports). You may temporarily edit [api-gateway/src/main/resources/application.yaml](api-gateway/src/main/resources/application.yaml).

4. **Angular** — `ng serve` uses the **development** build by default, which replaces [chat-client/src/environments/environment.ts](chat-client/src/environments/environment.ts) with [chat-client/src/environments/environment.development.ts](chat-client/src/environments/environment.development.ts) (see `fileReplacements` in [chat-client/angular.json](chat-client/angular.json)):

   ```bash
   cd chat-client
   npm install
   npm start
   ```

   App URL: http://localhost:4200  

   Point the dev environment at your local gateway, for example:

   - `apiUrl: 'http://localhost:8080'`
   - `wsUrl: 'ws://localhost:8080/ws'`

   (Some checked-in environment files may still target a production domain; adjust as needed.)

**CORS:** Allowed origins are configured in [api-gateway/src/main/resources/application.yaml](api-gateway/src/main/resources/application.yaml) (e.g. `http://localhost:4200`). Add your production domain there when deploying.

---

## API gateway routes

Configured in [api-gateway/src/main/resources/application.yaml](api-gateway/src/main/resources/application.yaml):

| Prefix (via gateway) | Target service |
|----------------------|----------------|
| `/api/auth/**` | auth-service |
| `/api/users/**` | auth-service (+ JWT) |
| `/messages/**`, `/rooms/**` | chat-service (+ JWT for REST) |
| `/ws/**` | chat-service (SockJS, Bearer JWT on STOMP CONNECT) |
| `/api/v1/media/**` | media-service (+ JWT) |
| `/api/notifications/token` | notification-service (+ JWT). Notification delivery is internal. |
| `/api/friends/**` | friend-service (+ JWT) |
| `/chatapp-files/{key}` | media-service. Bearer JWT and current membership in the room of a matching attachment |
| `/avatars/**` | media-service. Public avatar images |

### Message history

Send a Bearer token to `GET /messages/{senderId}/{recipientId}` through the gateway. Either participant can read a private conversation with the IDs in either order. For groups, pass the group chat ID as `recipientId`. Chat Service checks the caller against the stored membership before loading messages.

A successful read returns a JSON array. Opening a new private chat returns `200 []` without creating a room. Missing or invalid tokens receive `401`. Authenticated callers outside the conversation receive `403`, including former group members.

Search, media lists and context around a message resolve a room ID or the caller's peer to a stored room. Read receipts use the room on the stored message. Upload attachments to `POST /api/v1/media/upload`. Downloads use the same gateway path for existing and new files. Media checks the uploader, the message reference and current membership on each download. Objects without a matching record stay private. On startup Media removes the anonymous policy from the configured bucket, including existing objects. Deploy the storage and gateway changes together.

Upload profile images to `POST /api/v1/media/avatar`. For older images the public legacy avatar route verifies the current profile and uploader, and serves the default image when the object also appears in chat or the association is missing.

### Public endpoints (no JWT on gateway)

For routes using the authentication filter, the following exact paths are treated as open. [RouteValidator.java](api-gateway/src/main/java/com/chatapp/api_gateway/filter/RouteValidator.java)

- `/api/auth/register`
- `/api/auth/login`
- `/eureka`

Other routes that use `AuthenticationFilter` expect a valid **Bearer** token.

### Representative REST entry points

- **Auth / users:** `POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`, `GET /api/auth/verify`, … — [AuthController](auth-service/src/main/java/com/chatapp/auth_service/controller/AuthController.java), [UserController](auth-service/src/main/java/com/chatapp/auth_service/controller/UserController.java)
- **Chat:** under `/rooms/**`, `/messages/**` — [ChatController](chat-service/src/main/java/com/chatapp/chat_service/controller/ChatController.java)
- **Media:** `POST /api/v1/media/upload` — [MediaController](media-service/src/main/java/com/chatapp/media_service/controller/MediaController.java)
- **Notifications:** `POST /api/notifications/token`, `POST /api/notifications/send` — [NotificationController](notification-service/src/main/java/com/chatapp/notification_service/controller/NotificationController.java)
- **Friends:** full list in [friend-service/README.md](friend-service/README.md)

### WebSocket / STOMP

- SockJS/STOMP endpoint: **`/ws`** (same host/port as the API through the gateway).
- Client send prefix: **`/app`** (e.g. `@MessageMapping("/chat")` → `/app/chat`).
- Server config: [WebSocketConfig.java](chat-service/src/main/java/com/chatapp/chat_service/config/WebSocketConfig.java).

---

## Environment variables (reference)

Do not commit real secrets. Typical **variable names** (use your own values):

| Area | Examples |
|------|-----------|
| Gateway / auth / chat / friend | `JWT_SECRET`, `JWT_EXPIRATION_MS` |
| Auth DB | `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SERVER_PORT` |
| Auth app | `APP_VERIFICATION_URL`, `APP_FRONTEND_URL`, `APP_BASE_URL`, `MAIL_USERNAME`, `MAIL_PASSWORD` |
| Chat | `SPRING_DATA_MONGODB_URI`, `NOTIFICATION_SERVICE_URL`, `SERVER_PORT` |
| Media | `MINIO_URL`, `MINIO_PUBLIC_URL`, `MINIO_ACCESS_KEY`, `MINIO_SECRET_KEY`, `MINIO_BUCKET` + datasource |
| Friend | `AUTH_SERVICE_URL`, `NOTIFICATION_SERVICE_URL` + datasource |
| Notification | `SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT`, `APP_FIREBASE_CONFIG` |

Compose uses `AUTH_DB_PASSWORD`, `MEDIA_DB_PASSWORD` and `FRIEND_DB_PASSWORD` for its PostgreSQL containers. See [.env.example](.env.example) for the Compose settings.

**Firebase:** `notification-service` needs a service account JSON (e.g. `firebase-service-account.json`). **Do not commit** it; use secrets or CI variables.

---

## Production frontend build

```bash
cd chat-client
npm install
npm run build
```

Output follows `angular.json`. The Docker image serves static files with nginx: [chat-client/Dockerfile](chat-client/Dockerfile).

---

## Repository layout

- `api-gateway/` — Spring Cloud Gateway  
- `auth-service/` — authentication and users  
- `chat-service/` — chat and WebSocket  
- `chat-client/` — Angular SPA  
- `friend-service/` — friends and social graph  
- `media-service/` — files and MinIO  
- `notification-service/` — FCM and Redis  
- `docs/images/` — README screenshots and architecture image  
- `docker-compose.yml` — full stack  
- `README.md` — this file  

---

## Security & GitHub hygiene

- **Never commit:** email passwords, production JWT secrets, Cloudflare tunnel tokens, real MinIO/DB credentials, or `firebase-service-account.json`.
- Supply deployment credentials through the Git-ignored `.env` or your secret store. Rotate any credentials previously exposed.
- Keep `JWT_SECRET` consistent across services that sign or validate tokens (gateway, auth, friend, etc.).
- This README does not embed Firebase API keys or VAPID keys; keep those in environment-specific config only.

---

## More documentation

- [chat-client/README.md](chat-client/README.md) — Angular CLI, `ng serve`, tests, build  
- [friend-service/README.md](friend-service/README.md) — friend APIs, schema, `curl` examples, gateway integration  

---

## Authors / thesis project

*(Add student names, class, university, academic year.)*

## License

*(Optional — e.g. MIT or your institution’s policy.)*
