package com.example.logging;

import ch.qos.logback.classic.LoggerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Demo entry point illustrating that only ERROR logs trigger Discord webhook alerts.
 */
public class DemoApplication {

    private static final Logger log = LoggerFactory.getLogger(DemoApplication.class);

    public static void main(String[] args) {
        log.info("Ứng dụng đã khởi động thành công.");
        log.warn("Cảnh báo: Pool kết nối DB đang gần đạt giới hạn.");

        // Theo yêu cầu bài tập: log.error("Lỗi DB") sẽ bắn cảnh báo đỏ lên Discord.
        log.error("Lỗi DB");

        // Ví dụ log ERROR kèm Exception stack trace.
        try {
            simulateDatabaseFailure();
        } catch (RuntimeException ex) {
            log.error("Lỗi DB: Không thể thực thi truy vấn", ex);
        }

        // Dừng LoggerContext để đảm bảo các request async trong DiscordAppender hoàn tất trước khi JVM thoát.
        if (LoggerFactory.getILoggerFactory() instanceof LoggerContext loggerContext) {
            loggerContext.stop();
        }
    }

    private static void simulateDatabaseFailure() {
        throw new RuntimeException("Connection refused: jdbc:postgresql://localhost:5432/app_db");
    }
}
