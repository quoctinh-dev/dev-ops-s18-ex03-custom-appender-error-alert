# Bài tập 3: [Custom Appender] Bắn cảnh báo ERROR lên Discord

Dự án hoàn thiện custom Logback appender `DiscordAppender` sử dụng **`java.net.http.HttpClient`** (JDK 17) để gửi thông báo **embed màu đỏ** theo thời gian thực tới Discord Webhook mỗi khi ứng dụng ghi log mức `ERROR` (ví dụ: `log.error("Lỗi DB")`).

## Cấu trúc dự án

```text
.
├── .env.example
├── .gitignore
├── pom.xml
├── README.md
└── src
    ├── main
    │   ├── java/com/example/logging
    │   │   ├── DiscordAppender.java   # Custom Logback appender gửi cảnh báo Discord
    │   │   └── DemoApplication.java   # Demo log INFO / WARN / ERROR
    │   └── resources
    │       └── logback.xml            # Cấu hình Console + DiscordAppender
    └── test
        └── java/com/example/logging
            └── DiscordAppenderTest.java # Unit test với HTTP server giả lập (JUnit 5)
```

## Điểm nổi bật kỹ thuật

- **Lọc đúng mức `ERROR`**: chỉ gửi webhook khi `eventObject.getLevel().levelInt == Level.ERROR_INT` (các log `DEBUG`/`INFO`/`WARN` bị bỏ qua).
- **Embed Discord màu đỏ (`0xE74C3C` = `15158332`)**: hiển thị rõ tiêu đề, nội dung lỗi, `Service`, `Level`, `Thread`, `Logger`, `timestamp` và block stack trace `Exception` (nếu có).
- **Serialize JSON an toàn bằng Jackson**: xử lý đúng tiếng Việt UTF-8 (ví dụ `"Lỗi DB"`), ký tự đặc biệt và stack trace.
- **Tôn trọng giới hạn Discord API**: tự động cắt ngắn `title` (≤ 256), `description` (≤ 4096) và field `Exception` (≤ 1024 ký tự).
- **Gửi bất đồng bộ (non-blocking) & shutdown an toàn**: mặc định chạy trên daemon thread pool, tránh chặn luồng nghiệp vụ; gọi `stop()` sẽ chờ gửi nốt cảnh báo đang tồn đọng.
- **Chống đệ quy vô hạn**: lỗi nội bộ của appender dùng `addWarn(...)` / `addError(...)` của Logback thay vì SLF4J logger.
- **Bảo mật Webhook URL**: không hardcode secret trong code/XML; đọc từ biến môi trường `DISCORD_WEBHOOK_URL`.

## Cách tạo Discord Webhook

1. Mở kênh Discord của đội Dev → **Edit Channel** → **Integrations** → **Webhooks** → **New Webhook**.
2. Đặt tên bot (ví dụ `Error Alert Bot`) và nhấn **Copy Webhook URL**.

## Cách chạy Unit Test

```bash
mvn test
```

Bộ test tự dựng HTTP server nội bộ (`com.sun.net.httpserver.HttpServer`) trên cổng ngẫu nhiên để kiểm tra:
- `DEBUG` / `INFO` / `WARN` không gửi webhook.
- `ERROR` gửi `POST` với `Content-Type: application/json; charset=UTF-8`, màu đỏ `15158332` và nội dung `"Lỗi DB"`.
- Có đính kèm stack trace khi log kèm `Exception`.
- Cắt ngắn an toàn message/stack trace vượt giới hạn Discord.
- Không ném exception khi webhook lỗi HTTP 500 hoặc chưa cấu hình URL.
- Chế độ async gửi và flush đầy đủ khi `stop()`.

## Cách chạy Demo gửi tin thật lên Discord

### Windows (PowerShell)
```powershell
$env:DISCORD_WEBHOOK_URL = "https://discord.com/api/webhooks/YOUR_ID/YOUR_TOKEN"
mvn compile
```
Sau đó chạy class `com.example.logging.DemoApplication` trong IntelliJ IDEA (hoặc bằng `mvn exec:java -Dexec.mainClass=com.example.logging.DemoApplication`).

### Linux / macOS (Bash)
```bash
export DISCORD_WEBHOOK_URL="https://discord.com/api/webhooks/YOUR_ID/YOUR_TOKEN"
mvn compile exec:java -Dexec.mainClass=com.example.logging.DemoApplication
```

## Tích hợp vào Spring Boot

Copy file `DiscordAppender.java` vào project Spring Boot và thêm appender vào `logback-spring.xml`:

```xml
<appender name="DISCORD" class="com.example.logging.DiscordAppender">
    <webhookUrl>${DISCORD_WEBHOOK_URL:-}</webhookUrl>
    <serviceName>${spring.application.name:-spring-service}</serviceName>
    <async>true</async>
</appender>
```

> Lưu ý: Để gửi sang **Slack Incoming Webhook**, chỉ cần đổi payload JSON sang định dạng `{ "attachments": [ { "color": "#E74C3C", "title": "ERROR ALERT", "text": "..." } ] }`.
