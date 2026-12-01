# Chatify

Chatify là ứng dụng nhắn tin thời gian thực xây dựng theo kiến trúc microservices. Giao diện Angular truy cập các dịch vụ Spring Boot qua Spring Cloud Gateway. Dự án dùng PostgreSQL, MongoDB, Redis và MinIO, với Docker Compose để khởi chạy toàn bộ hệ thống.

[Demo trên Azure](https://chatify-demo.eastasia.cloudapp.azure.com) · [Swagger UI](https://chatify-demo.eastasia.cloudapp.azure.com/swagger-ui.html) · [GitHub Actions](https://github.com/khoinguyen8903/chatapp-microservices/actions/workflows/verify.yml)

## Tính năng

- Đăng ký, xác minh email, đăng nhập bằng JWT và quản lý hồ sơ.
- Nhắn tin cá nhân và nhóm qua WebSocket/STOMP, xem lịch sử, tìm kiếm, thả cảm xúc, thu hồi và xem trạng thái đã đọc.
- Quản lý thành viên và vai trò nhóm, gửi lời mời kết bạn, chặn người dùng và nhận đề xuất kết bạn.
- Tải lên ảnh đại diện và tệp đính kèm. Quyền tải tệp trong hội thoại được kiểm tra theo người dùng và tư cách thành viên.
- Gọi thoại và video bằng WebRTC. Nhận thông báo Firebase Cloud Messaging (FCM) trên trình duyệt đã cấp quyền.

## Chạy trên máy cá nhân

Cần **Docker** với lệnh `docker compose` v2 và **Python 3**. Khi chạy trực tiếp các lệnh build hoặc test, dùng thêm **JDK 17**, **Maven 3.x** và **Node.js 24** theo môi trường CI.

Chạy từ thư mục gốc của repo. Các ví dụ shell dùng Bash. Trên Windows, dùng `python` nếu đó là lệnh Python 3 trên máy.

```bash
python3 deploy/init-env.py .env --url http://127.0.0.1:3000
docker compose -f docker-compose.yml -f tests/compose.chat-data.yml up -d --build --wait --wait-timeout 360
```

Lệnh đầu chỉ dùng khi tạo môi trường mới. Với stack đã có dữ liệu, dùng lại `.env` và các volume đang sử dụng. `CHATIFY_PUBLIC_URL` cần khớp với địa chỉ mở ứng dụng để liên kết xác minh trong email trỏ đúng nơi.

| Điểm truy cập | Địa chỉ |
| --- | --- |
| Ứng dụng web | [http://127.0.0.1:3000](http://127.0.0.1:3000) |
| Swagger UI | [http://127.0.0.1:3000/swagger-ui.html](http://127.0.0.1:3000/swagger-ui.html) |
| Health check | [http://127.0.0.1:3000/actuator/health](http://127.0.0.1:3000/actuator/health) |
| Hộp thư thử nghiệm Mailpit | [http://127.0.0.1:18025](http://127.0.0.1:18025) |

Đăng ký một tài khoản, mở thư xác minh trong Mailpit, bấm liên kết xác minh rồi đăng nhập. Tạo thêm một tài khoản để thử nhắn tin và kết bạn giữa hai phiên trình duyệt.

Dừng stack local bằng `docker compose -f docker-compose.yml -f tests/compose.chat-data.yml down`. Lệnh này giữ các volume dữ liệu.

## Kiến trúc

Trên Azure, Caddy nhận HTTPS, kết thúc TLS và chuyển tiếp yêu cầu qua HTTP đến Nginx. Nginx phục vụ nội dung Angular và chuyển tiếp yêu cầu API, WebSocket đến Gateway. Cổng 443 là điểm truy cập công khai. Các cổng dịch vụ còn lại là cổng nội bộ của container.

```mermaid
flowchart LR
    Browser["Trình duyệt"] --> Caddy["Caddy · HTTPS 443"]
    Caddy --> Frontend["Nginx · 80 / Angular SPA"]
    Frontend -->|REST và WebSocket| Gateway["Spring Cloud Gateway · 8080"]

    Gateway --> Auth["Auth · 8081"]
    Gateway --> Chat["Chat · 8082"]
    Gateway --> Media["Media · 8083"]
    Gateway --> Notice["Notification · 8080"]
    Gateway --> Friend["Friend · 8085"]

    Auth --> AuthDB[("PostgreSQL · authdb")]
    Auth --> SMTP["SMTP · Gmail trên VPS"]
    Chat --> Mongo[("MongoDB · chatdb")]
    Media --> MediaDB[("PostgreSQL · mediadb")]
    Media --> MinIO[("MinIO · lưu nội dung tệp")]
    Friend --> FriendDB[("PostgreSQL · frienddb")]
    Chat --> Notice
    Friend --> Notice
    Notice --> Redis[("Redis · đăng ký thiết bị")]
    Notice --> FCM["Firebase Cloud Messaging"]
    FCM -.-> Browser
```

**Mô hình dữ liệu.** Flyway quản lý schema PostgreSQL của Auth, Friend và Media. Chat lưu phòng và tin nhắn trong MongoDB. Các dịch vụ đối chiếu ID người dùng ở tầng ứng dụng khi tham chiếu qua các kho dữ liệu.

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

<details>
<summary>Sơ đồ kiến trúc phiên bản trước</summary>

Ảnh này ghi lại giai đoạn dùng Cloudflare Tunnel. Sơ đồ Mermaid phía trên mô tả bản triển khai Azure hiện tại với Caddy và Friend Service.

![Sơ đồ kiến trúc Chatify phiên bản trước](docs/images/architecture.png)

</details>

## API và giao tiếp thời gian thực

Các đường dẫn dưới đây dùng chung origin với ứng dụng web. Xem [cấu hình Gateway](api-gateway/src/main/resources/application.yaml) và [Swagger UI của bản demo](https://chatify-demo.eastasia.cloudapp.azure.com/swagger-ui.html) để tra cứu chi tiết.

| Đường dẫn | Mục đích | Xác thực |
| --- | --- | --- |
| `/api/auth/register`, `/api/auth/login`, `/api/auth/verify` | Đăng ký, đăng nhập và xác minh email | Công khai. Xác minh dùng token trong liên kết email |
| `/api/auth/me`, `/api/users/**` | Tài khoản hiện tại và hồ sơ người dùng | Bearer JWT |
| `/messages/**`, `/rooms/**` | Lịch sử, phòng chat và thành viên | Bearer JWT và kiểm tra quyền theo hội thoại |
| `/ws` | SockJS/STOMP, gửi sự kiện qua tiền tố `/app` | Bearer JWT trong frame STOMP `CONNECT` |
| `/api/v1/media/**`, `/chatapp-files/**` | Tải lên và tải xuống tệp | Bearer JWT, kiểm tra quyền hội thoại khi tải xuống |
| `/avatars/**` | Đọc ảnh đại diện | Công khai với `GET` và `HEAD` |
| `/api/friends/**` | Lời mời, bạn bè, chặn và đề xuất | Bearer JWT |
| `POST /api/notifications/token` | Gắn token đẩy với người dùng đang đăng nhập | Bearer JWT |

`GET /messages/{senderId}/{recipientId}` trả về `200 []` khi hội thoại cá nhân chưa có tin nhắn. Các tuyến được bảo vệ trả về `401` khi token thiếu hoặc sai. Người dùng đã đăng nhập nhưng thiếu quyền truy cập hội thoại nhận `403`. Luồng gửi push giữa các dịch vụ dùng tuyến nội bộ. Chi tiết tại [tài liệu phân quyền dữ liệu chat](docs/chat-data-authorization.md).

## Cấu hình và triển khai

- **Local** dùng Mailpit để nhận thư xác minh. Stack mặc định chỉ mở Nginx ở loopback. Overlay dùng ở phần chạy local mở thêm Mailpit và một cổng MinIO trên loopback để kiểm thử.
- **VPS Azure** dùng Caddy trên cổng 443. Đặt `CHATIFY_PUBLIC_URL` thành origin HTTPS của bản triển khai. Ba PostgreSQL dùng `AUTH_DB_PASSWORD`, `MEDIA_DB_PASSWORD` và `FRIEND_DB_PASSWORD` riêng. Các dịch vụ xác thực dùng chung `JWT_SECRET`.
- **Gmail SMTP** dùng `SMTP_HOST=smtp.gmail.com`, `SMTP_PORT=587`, `SMTP_AUTH=true` và `SMTP_TLS=true`. Cấp tài khoản gửi thông qua `SMTP_USERNAME` và `SMTP_FROM`, lưu App Password trong `SMTP_PASSWORD`. Xem [.env.example](.env.example) và [hướng dẫn SMTP của Google](https://support.google.com/mail/answer/7104828).
- **Firebase Push** bật `APP_FIREBASE_ENABLED=true` cho Notification Service qua Compose override. Mount service account chỉ đọc vào `/run/secrets/firebase-service-account.json`. Cung cấp cấu hình web và VAPID public key qua `/chatify-config.js`, được dùng bởi cả Angular và service worker. Người dùng cần cấp quyền thông báo trên trình duyệt.

Lưu mật khẩu, JWT signing secret và Firebase service account trong cấu hình riêng của môi trường triển khai hoặc kho bí mật. Khi nâng cấp dữ liệu cũ, dùng [script backup](deploy/backup-legacy.sh), [kiểm tra schema](deploy/check-legacy-schema.sh) và [rehearsal Flyway](deploy/rehearse-upgrade.sh) trước khi chuyển ứng dụng sang bản mới. [Overlay HTTPS cho Azure](deploy/compose.azure.yml).

## Kiểm thử và nghiệm thu

Mốc tham chiếu [`ad41941`](https://github.com/khoinguyen8903/chatapp-microservices/commit/ad4194105008f4a8f2e8206dafbf81670c6ac3af) đã qua **97 test Maven**, **5 test Angular**, production build và **4 script smoke**. Line coverage JaCoCo của năm package tầng service đạt **79,7–100%**. Line coverage gộp trên sáu module backend là **53,2%**. [Kết quả CI tại mốc nghiệm thu](https://github.com/khoinguyen8903/chatapp-microservices/actions/runs/46546946284/attempts/2).

### Backend

Chạy trên project Compose dành riêng cho kiểm thử. Dùng tên khác nếu đang có project cùng tên. Ba cổng mặc định của bộ test là `45432` (PostgreSQL), `47017` (MongoDB) và `49001` (MinIO).

```bash
python3 deploy/init-env.py .env.verify
docker compose -p chatify-verify --env-file .env.verify -f docker-compose.yml -f tests/compose.verify.yml up -d --build --wait --wait-timeout 180 postgres-db chat-mongo minio
python3 tests/maven-verify.py --project chatify-verify --env-file .env.verify auth-service chat-service media-service friend-service api-gateway notification-service
docker compose -p chatify-verify --env-file .env.verify -f docker-compose.yml -f tests/compose.verify.yml down
```

Nếu đã tạo `.env.verify`, dùng lại file đó. Mở `<module>/target/site/jacoco/index.html` để xem coverage theo package hoặc `<module>/target/surefire-reports/` để xem kết quả test.

### Frontend và smoke

```bash
npm ci --prefix chat-client
npm test --prefix chat-client -- --watch=false
npm run build --prefix chat-client
```

Với stack local Mailpit ở phần chạy nhanh, các script smoke tạo tài khoản và dữ liệu thử nghiệm. Đặt `VERIFY_FRIEND_SQL=true` khi khởi động Friend Service để script đo truy vấn có log SQL.

```bash
npm ci --prefix tests
node tests/node_modules/playwright/cli.js install chromium
export CHATIFY_URL=http://127.0.0.1:3000
export MAILPIT_URL=http://127.0.0.1:18025
export MINIO_TEST_URL=http://127.0.0.1:19000
export VERIFY_FRIEND_SQL=true
docker compose -f docker-compose.yml -f tests/compose.chat-data.yml up -d --wait --wait-timeout 360
export FRIEND_SQL_LOG_CONTAINER="$(docker compose -f docker-compose.yml -f tests/compose.chat-data.yml ps -q friend-service)"
node tests/friends-query-count.cjs
node tests/chat-data-smoke.cjs
node tests/demo-browser.cjs
node tests/friends-browser.cjs
```

Quy trình cài dependency trình duyệt trên runner Linux, kiểm tra script deploy và tải báo cáo test lên GitHub nằm trong [workflow Verify Chatify](.github/workflows/verify.yml).

### Đối chiếu kiến thức JavaTimeline

| Chủ đề | Bằng chứng trong dự án |
| --- | --- |
| Java Core | Stream API, collections và lọc dữ liệu trong [dịch vụ đề xuất bạn bè](friend-service/src/main/java/com/chatapp/friend_service/service/RecommendationService.java), cùng `try-with-resources` trong [dịch vụ lưu trữ tệp](media-service/src/main/java/com/chatapp/media_service/service/MinioStorageService.java). |
| Cơ sở dữ liệu và kiểm thử | JPA/Hibernate, Flyway, Mockito và JaCoCo. [Test số truy vấn](tests/friends-query-count.cjs) kiểm tra batching cho danh sách bạn bè và đề xuất. |
| Spring Boot và bảo mật | DI, REST, xác thực JWT, quyền theo thành viên và vai trò phòng chat. [Cấu hình bảo mật Auth](auth-service/src/main/java/com/chatapp/auth_service/config/SecurityConfig.java) và [phân quyền dữ liệu chat](docs/chat-data-authorization.md). |
| DevOps | Build đa giai đoạn với `jlink`, Docker Compose, CI và rehearsal dữ liệu. [Dockerfile Java](deploy/java.Dockerfile) và [workflow kiểm thử](.github/workflows/verify.yml). |

## Giao diện

<details>
<summary>Đăng nhập và đăng ký</summary>

![Màn hình đăng nhập Chatify](docs/images/screenshot-login.png)

![Màn hình đăng ký Chatify](docs/images/screenshot-register.png)

</details>

<details>
<summary>Chat và gọi thoại</summary>

![Giao diện hội thoại Chatify](docs/images/screenshot-chat.png)

![Giao diện gọi thoại Chatify](docs/images/screenshot-voice-call.png)

</details>

## Tài liệu liên quan

- [Frontend Angular](chat-client/README.md)
- [Friend Service](friend-service/README.md)
- [Phân quyền dữ liệu chat](docs/chat-data-authorization.md)
- [Slide báo cáo thực tập](docs/presentation/Chatify-Bao-cao-thuc-tap.pptx)
