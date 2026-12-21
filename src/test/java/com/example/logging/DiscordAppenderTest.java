package com.example.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordAppenderTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private HttpServer server;
    private String webhookUrl;
    private List<String> receivedBodies;
    private List<String> receivedMethods;
    private List<String> receivedContentTypes;
    private AtomicInteger responseStatus;

    private LoggerContext loggerContext;
    private Logger logger;
    private DiscordAppender appender;

    @BeforeEach
    void setUp() throws IOException {
        receivedBodies = new CopyOnWriteArrayList<>();
        receivedMethods = new CopyOnWriteArrayList<>();
        receivedContentTypes = new CopyOnWriteArrayList<>();
        responseStatus = new AtomicInteger(204);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            receivedMethods.add(exchange.getRequestMethod());
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            receivedContentTypes.add(contentType == null ? "" : contentType);
            try (InputStream in = exchange.getRequestBody()) {
                receivedBodies.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            int status = responseStatus.get();
            byte[] responseBytes = status == 204 ? new byte[0] : "error".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, responseBytes.length == 0 ? -1 : responseBytes.length);
            if (responseBytes.length > 0) {
                exchange.getResponseBody().write(responseBytes);
            }
            exchange.close();
        });
        server.start();

        int port = server.getAddress().getPort();
        webhookUrl = "http://127.0.0.1:" + port + "/webhook";

        loggerContext = new LoggerContext();
        logger = loggerContext.getLogger("com.example.TestService");
        logger.setLevel(Level.DEBUG);

        appender = new DiscordAppender();
        appender.setContext(loggerContext);
        appender.setWebhookUrl(webhookUrl);
        appender.setServiceName("order-service");
        appender.setUsername("DevOps Alert Bot");
        appender.setTitle("ERROR ALERT");
        appender.setAsync(false);
        appender.start();

        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        if (loggerContext != null) {
            loggerContext.stop();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void shouldNotSendWebhookForNonErrorLevels() {
        logger.debug("Debug message");
        logger.info("Info message");
        logger.warn("Warn message");

        assertTrue(receivedBodies.isEmpty(), "Expected no webhook calls for DEBUG/INFO/WARN logs");
    }

    @Test
    void shouldSendRedEmbedJsonOnErrorLog() throws Exception {
        logger.error("Lỗi DB");

        assertEquals(1, receivedBodies.size());
        assertEquals("POST", receivedMethods.get(0));
        assertTrue(receivedContentTypes.get(0).contains("application/json"));

        JsonNode root = OBJECT_MAPPER.readTree(receivedBodies.get(0));
        assertEquals("DevOps Alert Bot", root.path("username").asText());

        JsonNode embed = root.path("embeds").get(0);
        assertEquals("ERROR ALERT", embed.path("title").asText());
        assertEquals("Lỗi DB", embed.path("description").asText());
        assertEquals(0xE74C3C, embed.path("color").asInt());
        assertTrue(!embed.path("timestamp").asText().isBlank());

        JsonNode fields = embed.path("fields");
        assertEquals("order-service", findFieldValue(fields, "Service"));
        assertEquals("ERROR", findFieldValue(fields, "Level"));
        assertEquals("com.example.TestService", findFieldValue(fields, "Logger"));
    }

    @Test
    void shouldIncludeStackTraceWhenExceptionProvided() throws Exception {
        logger.error("Lỗi DB", new IllegalStateException("Connection refused"));

        assertEquals(1, receivedBodies.size());
        JsonNode embed = OBJECT_MAPPER.readTree(receivedBodies.get(0)).path("embeds").get(0);
        String exceptionValue = findFieldValue(embed.path("fields"), "Exception");

        assertTrue(exceptionValue.startsWith("```\n"));
        assertTrue(exceptionValue.endsWith("\n```"));
        assertTrue(exceptionValue.contains("IllegalStateException"));
        assertTrue(exceptionValue.contains("Connection refused"));
    }

    @Test
    void shouldTruncateOversizedMessageAndStackTraceToDiscordLimits() throws Exception {
        String longMessage = "L".repeat(5000);
        String longExceptionMessage = "E".repeat(2000);

        logger.error(longMessage, new RuntimeException(longExceptionMessage));

        assertEquals(1, receivedBodies.size());
        JsonNode embed = OBJECT_MAPPER.readTree(receivedBodies.get(0)).path("embeds").get(0);

        assertEquals(4096, embed.path("description").asText().length());
        String exceptionValue = findFieldValue(embed.path("fields"), "Exception");
        assertTrue(exceptionValue.length() <= 1024);
        assertTrue(exceptionValue.endsWith("\n```"));
    }

    @Test
    void shouldNotThrowWhenWebhookReturnsServerError() {
        responseStatus.set(500);

        assertDoesNotThrow(() -> logger.error("Lỗi DB"));
        assertEquals(1, receivedBodies.size());
    }

    @Test
    void shouldSkipGracefullyWhenWebhookUrlIsBlank() {
        DiscordAppender emptyAppender = new DiscordAppender();
        emptyAppender.setContext(loggerContext);
        emptyAppender.setWebhookUrl("");
        emptyAppender.setAsync(false);
        emptyAppender.start();

        Logger isolatedLogger = loggerContext.getLogger("com.example.EmptyWebhook");
        isolatedLogger.addAppender(emptyAppender);

        assertDoesNotThrow(() -> isolatedLogger.error("Lỗi DB"));
        assertTrue(receivedBodies.isEmpty());
    }

    @Test
    void shouldSendAlertAsynchronouslyAndFlushOnStop() throws Exception {
        DiscordAppender asyncAppender = new DiscordAppender();
        asyncAppender.setContext(loggerContext);
        asyncAppender.setWebhookUrl(webhookUrl);
        asyncAppender.setAsync(true);
        asyncAppender.setTimeoutSeconds(5);
        asyncAppender.start();

        Logger asyncLogger = loggerContext.getLogger("com.example.AsyncLogger");
        asyncLogger.addAppender(asyncAppender);

        asyncLogger.error("Lỗi DB async");
        asyncAppender.stop();

        assertEquals(1, receivedBodies.size());
        JsonNode embed = OBJECT_MAPPER.readTree(receivedBodies.get(0)).path("embeds").get(0);
        assertEquals("Lỗi DB async", embed.path("description").asText());
    }

    private static String findFieldValue(JsonNode fields, String fieldName) {
        for (JsonNode field : fields) {
            if (fieldName.equals(field.path("name").asText())) {
                return field.path("value").asText();
            }
        }
        return "";
    }
}
