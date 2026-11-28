# Phân quyền dữ liệu chat

Nhánh review local là `feat/chat-data-authorization`. Compose dùng chung khóa JWT cho Auth, Gateway, Chat và Friend. Cần cung cấp `MINIO_ACCESS_KEY` và `MINIO_SECRET_KEY` của MinIO qua môi trường hoặc `.env`. Khi nâng cấp, giữ volume và dùng credential phù hợp với cài đặt hiện hữu.

## Đường Angular sử dụng

| Đường | Danh tính, tài nguyên và điều kiện cấp quyền |
|---|---|
| `GET /messages/{sender}/{recipient}` | Gateway xác minh Bearer JWT và ghi đè `X-User-Id`. Chat kiểm tra hai người của phòng riêng hoặc danh sách thành viên hiện tại của nhóm. Mở chat riêng mới trả `200 []`. |
| `GET /messages/{roomOrPeer}/search`, `/media`, `/around/{messageId}` | Phân giải ID phòng hoặc cặp người dùng trong MongoDB. Tìm kiếm và danh sách tệp truy vấn đúng `chatId`. Mốc phải thuộc phòng đã kiểm tra và người gọi còn quyền xem tin. |
| `GET /messages/{messageId}/read-receipts` | Lấy phòng từ tin đã lưu, kiểm tra thành viên trước khi trả danh sách người đọc. |
| `GET /rooms/{userId}`, `/rooms/group/{id}/members`, `/rooms/status/{userId}` | Danh sách phòng chỉ dành cho chính chủ. Danh sách thành viên dành cho người trong phòng. Trạng thái hiện diện dành cho chính chủ hoặc người đối thoại. |
| `POST /messages/mark-read/{sender}/{recipient}`, `/messages/delete/{messageId}/{userId}` | Người đọc hoặc người xóa cho riêng mình phải là caller. Kiểm tra phòng và tin tương ứng. |
| `POST /rooms/group`, `PUT /rooms/{id}/{role,kick,add,leave,mute}`, `GET /rooms/{id}/mute/{userId}`, `DELETE /rooms/{id}` | Chủ nhóm mới lấy từ JWT. Các thao tác trên phòng kiểm tra thành viên và vai trò tương ứng. Tùy chọn tắt thông báo gắn với chính chủ. Đã bỏ endpoint migration toàn cục `POST /messages/fix-null-status` khỏi API người dùng. |
| SockJS `/ws`, STOMP `CONNECT` | Chat xác minh chữ ký JWT và hạn dùng trên header STOMP `Authorization`, gắn subject làm Principal. Angular kết nối lại qua cùng cơ chế. |
| STOMP `SEND /app/{chat,chat.react,chat.revoke,status,typing,user.addUser,call}` | Danh sách đích gửi được phép. Người gửi, người reaction, người đọc, người gọi và người hiện diện được xác định từ Principal. Thu hồi cần đúng tác giả. Tin nhóm, reaction, typing và signaling nhóm kiểm tra thành viên. |
| STOMP `SUBSCRIBE /topic/{self}`, `/topic/call/{self}`, `/topic/presence/{self}`, `/topic/chat/{chatId}` | Chỉ các đích cá nhân khớp subject và các phòng người dùng đang tham gia. Khi phát sự kiện phòng, backend đối chiếu lại thành viên của phiên nhận. Người bị mời ra nhận thông báo để đóng phòng trên UI. |
| `POST /api/v1/media/upload`, `GET /chatapp-files/{key}` | Upload lưu người gửi và mục đích. Khi gửi tin mới, Chat xác nhận URL là tệp chat của người gửi. Mỗi lần tải, Media đối chiếu URL và uploader với một tin đính kèm còn được xem, rồi kiểm tra thành viên hiện tại của phòng trước khi mở object. |
| `POST /api/v1/media/avatar`, `GET /avatars/{key}`, `GET /avatars/legacy/{owner}/{key}` | Upload avatar cần JWT. Đường công khai cho avatar mới chỉ phục vụ object được upload theo mục đích avatar. Với avatar cũ, hồ sơ hiện tại phải trỏ đúng object và chủ hồ sơ phải là uploader. |

Angular đăng ký thiết bị nhận push qua `POST /api/notifications/token`. Gateway xác thực request và Notification Service gắn thiết bị với subject trong JWT. Đường `/api/notifications/send` chỉ dùng giữa các dịch vụ. Các đăng ký Redis cũ hết hạn theo TTL đã có. Người dùng đang bật push đăng ký lại thiết bị khi mở màn hình chat. Bản smoke local tắt khởi tạo Firebase và dùng Redis riêng.

## Tệp đã lưu

Media gỡ policy anonymous trên bucket khi khởi động, kể cả bucket đã tồn tại. URL chat cũ giữ nguyên đường dẫn. Gateway chuyển request sang Media và yêu cầu JWT. Compose chính giữ Chat, Media, Media DB và MinIO ở mạng nội bộ, không publish cổng của các dịch vụ này ra host. Các API đối chiếu `/internal/**` chỉ dành cho gọi giữa dịch vụ.

Tệp chat cũ cần đủ metadata Media, người upload và tin nhắn tương ứng. Thiếu bằng chứng thì từ chối tải. Avatar cũ thiếu bằng chứng hoặc trùng một tệp đính kèm chat hiện có sẽ hiển thị ảnh mặc định. Angular gửi Bearer qua HttpClient về gateway đã cấu hình, dùng blob cho ảnh, video và audio, và tải lại khi bấm tải file. Không cấp URL ký. Việc rời nhóm có hiệu lực với yêu cầu tải tiếp theo.

## Chạy smoke test local

Các Dockerfile Java lấy JAR trong `target`. Từ thư mục gốc, dùng PowerShell để tạo môi trường thử riêng. Mailpit giữ thư xác minh ở máy local. Dữ liệu nằm trong volume của project `chat-data-review`.

```powershell
$env:JWT_SECRET = 'local-test-jwt-signing-key-at-least-32-bytes'
$env:MINIO_ACCESS_KEY = 'review_minio'
$env:MINIO_SECRET_KEY = 'review_minio_local_only'
$composeArgs = @('-p','chat-data-review','-f','docker-compose.yml','-f','tests/compose.chat-data.yml')
docker compose @composeArgs up -d --build postgres-db media-db chat-mongo minio mailpit redis
foreach ($module in @('auth-service', 'api-gateway', 'chat-service', 'media-service', 'notification-service')) {
    mvn -q -f "$module/pom.xml" -DskipTests package
    if ($LASTEXITCODE -ne 0) { throw "Build failed for $module" }
}
docker compose @composeArgs up -d --no-deps --build auth-service api-gateway chat-service media-service notification-service
node tests/chat-data-smoke.cjs
```

Smoke test dùng phụ thuộc SockJS và STOMP trong `chat-client/node_modules`. Gateway thử ở `127.0.0.1:28080`; cổng `127.0.0.1:19000` chỉ có trong override để đối chiếu truy cập MinIO trực tiếp. Dừng các container thử bằng `docker compose @composeArgs stop`.

## Kiểm thử Maven và Angular đã chạy

Các lệnh sau dùng cache Maven local và các cổng loopback của project thử. Bộ test Auth và Media khởi động Spring với PostgreSQL thật. Bộ test Chat gồm context kết nối MongoDB, MockMvc/Mockito cho REST và kiểm tra interceptor STOMP.

```powershell
$env:JAVA_TOOL_OPTIONS = '-Duser.timezone=UTC'
$env:SPRING_DATASOURCE_USERNAME = 'postgres'
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:25432/authdb'
$env:SPRING_DATASOURCE_PASSWORD = 'review_auth_only'
mvn -o -q -f auth-service/pom.xml package
mvn -o -q -f api-gateway/pom.xml package
$env:SPRING_DATA_MONGODB_URI = 'mongodb://127.0.0.1:27029/test_context'
mvn -o -q -f chat-service/pom.xml package
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:15434/mediadb'
$env:SPRING_DATASOURCE_PASSWORD = 'review_media_only'
$env:MINIO_URL = 'http://127.0.0.1:19000'
$env:MINIO_BUCKET = 'media-context-test'
mvn -o -q -f media-service/pom.xml package
$env:APP_FIREBASE_ENABLED = 'false'
mvn -o -q -f notification-service/pom.xml package
Push-Location chat-client
npm run build
Pop-Location
```

## Kết quả ngày 28/11/2026

| Môi trường | Kết quả thực tế |
|---|---|
| Maven | 63 ca đạt, 0 lỗi, 0 bỏ qua. Auth 29, Gateway 6, Chat 26, Media 1, Notification 1. Chat gồm 16 ca REST của Day 1 và bản bổ sung, 9 ca interceptor STOMP và 1 ca context. |
| Docker qua gateway, ba tài khoản | A/B gửi, nhận và đọc lại lịch sử 1–1 và nhóm. Đã kiểm tra kết quả tìm kiếm và media chỉ thuộc đúng phòng, mốc quanh tin, read receipts, danh sách phòng và thành viên. Thiếu/sai JWT trả 401. C ngoài phòng và mốc sai phòng trả 403. Chat riêng mới trả 200 và mảng rỗng. |
| SockJS/STOMP thật | CONNECT thiếu/sai JWT bị từ chối. C không đăng ký được topic của A hoặc của nhóm và không gửi được tin nhóm. Sau khi B rời nhóm, A vẫn nhận tin và reaction mới, B vẫn nhận tin riêng qua chính socket đang mở. B không nhận tin hoặc reaction mới của nhóm. Đã kiểm tra thêm mời lại, kick, thu hồi đúng tác giả, typing, presence và signaling nhóm. |
| Media/MinIO thật | Upload và gửi file ở cả hai loại phòng. Dữ liệu tải về của thành viên khớp từng byte. File chưa gắn tin, C, người đã rời phòng và file đã thu hồi bị từ chối. Với một object thử đã có trước khi chạy Media, GET ẩn danh trực tiếp MinIO chuyển từ 200 sang 403 sau khi áp dụng policy. Có đủ bản ghi cũ thì thành viên vẫn tải được qua gateway. |
| Avatar | Avatar mới trả đúng byte qua GET công khai. Avatar cũ đúng hồ sơ và uploader hiển thị được. Sai uploader, thiếu tham chiếu hoặc trùng ảnh đã gửi trong chat trả ảnh mặc định. Key tệp chat mới không tải được qua đường avatar mới. |
| Angular/Chrome headless | Hai profile đăng nhập tách biệt. Đã gửi, nhận và tải lại lịch sử cho chat riêng và nhóm; upload ảnh qua UI và xem được ảnh blob ở trình duyệt nhận; chủ động đóng socket, kết nối lại và gửi tiếp. Đã xác nhận truyền media và kết thúc cuộc gọi thoại/video 1–1. |
| Push và bản build | Đăng ký thiết bị bằng JWT chính chủ thành công, thiếu JWT trả 401, dùng ID người khác trả 403. Gọi đường gửi nội bộ qua gateway trả 404. SHA-256 của cả 5 JAR trong container khớp JAR vừa build trong workspace. |

Các ca JWT hết hạn, wildcard SUBSCRIBE và SEND đến đích ngoài danh sách được kiểm tra ở interceptor. Smoke Docker dùng frame thiếu/sai JWT cùng các đích cá nhân và phòng cụ thể. Chrome chạy bundle Angular production với địa chỉ API đổi sang gateway loopback trong máy chủ thử. Chưa kiểm thử trên điện thoại, cuộc gọi WebRTC nhiều người hoặc chuyển phát qua Firebase bên ngoài.

## File trong bản bàn giao

```text
README.md
api-gateway/src/main/java/com/chatapp/api_gateway/filter/AuthenticationFilter.java
api-gateway/src/main/resources/application.yaml
auth-service/src/main/java/com/chatapp/auth_service/entity/User.java
chat-client/src/app/pages/chat/chat.facade.ts
chat-client/src/app/pages/chat/components/chat-window/chat-window.component.html
chat-client/src/app/pages/chat/components/chat-window/chat-window.component.ts
chat-client/src/app/pages/chat/pipes/attachment-url.pipe.ts
chat-client/src/app/pages/profile/profile.ts
chat-client/src/app/services/chat.service.ts
chat-client/src/app/services/media.service.ts
chat-client/src/app/services/webrtc.service.ts
chat-service/pom.xml
chat-service/src/main/java/com/chatapp/chat_service/client/MediaClient.java
chat-service/src/main/java/com/chatapp/chat_service/config/ChatPrincipal.java
chat-service/src/main/java/com/chatapp/chat_service/config/WebSocketChannelInterceptor.java
chat-service/src/main/java/com/chatapp/chat_service/config/WebSocketConfig.java
chat-service/src/main/java/com/chatapp/chat_service/controller/AttachmentAccessController.java
chat-service/src/main/java/com/chatapp/chat_service/controller/CallController.java
chat-service/src/main/java/com/chatapp/chat_service/controller/ChatController.java
chat-service/src/main/java/com/chatapp/chat_service/model/CallMessage.java
chat-service/src/main/java/com/chatapp/chat_service/model/ChatMessage.java
chat-service/src/main/java/com/chatapp/chat_service/repository/ChatMessageRepository.java
chat-service/src/main/java/com/chatapp/chat_service/repository/ChatRoomRepository.java
chat-service/src/main/java/com/chatapp/chat_service/service/ChatMessageService.java
chat-service/src/main/java/com/chatapp/chat_service/service/ChatRoomService.java
chat-service/src/test/java/com/chatapp/chat_service/ChatServiceApplicationTests.java
chat-service/src/test/java/com/chatapp/chat_service/config/SocketAuthorizationTest.java
chat-service/src/test/java/com/chatapp/chat_service/controller/ChatHistoryTest.java
docker-compose.yml
docs/chat-data-authorization.md
media-service/src/main/java/com/chatapp/media_service/controller/MediaController.java
media-service/src/main/java/com/chatapp/media_service/entity/MediaFile.java
media-service/src/main/java/com/chatapp/media_service/repository/MediaFileRepository.java
media-service/src/main/java/com/chatapp/media_service/service/MinioStorageService.java
media-service/src/main/resources/application.yml
media-service/src/main/resources/default-avatar.svg
notification-service/src/main/java/com/chatapp/notification_service/config/FirebaseConfig.java
notification-service/src/main/java/com/chatapp/notification_service/controller/NotificationController.java
notification-service/src/main/java/com/chatapp/notification_service/service/FcmService.java
tests/chat-data-smoke.cjs
tests/compose.chat-data.yml
```
