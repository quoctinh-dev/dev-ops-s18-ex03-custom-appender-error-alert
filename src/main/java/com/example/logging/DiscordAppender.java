package com.example.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Custom Logback appender that sends a real-time red embed alert to a Discord Webhook
 * whenever an ERROR-level log event is recorded.
 */
public class DiscordAppender extends AppenderBase<ILoggingEvent> {

    private static final int DISCORD_RED_COLOR = 0xE74C3C; // 15158332
    private static final int MAX_TITLE_LENGTH = 256;
    private static final int MAX_DESCRIPTION_LENGTH = 4096;
    private static final int MAX_FIELD_VALUE_LENGTH = 1024;
    private static final String ENV_WEBHOOK_URL = "DISCORD_WEBHOOK_URL";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private String webhookUrl;
    private String username = "Error Alert Bot";
    private String serviceName = "demo-service";
    private String title = "ERROR ALERT";
    private int timeoutSeconds = 5;
    private boolean async = true;

    private URI webhookUri;
    private HttpClient httpClient;
    private ExecutorService executor;

    @Override
    public void start() {
        int effectiveTimeout = Math.max(1, timeoutSeconds);
        String resolvedUrl = resolveWebhookUrl();

        if (isBlank(resolvedUrl)) {
            addWarn("DiscordAppender started without a webhookUrl. Set <webhookUrl> in logback.xml or env "
                    + ENV_WEBHOOK_URL + ". Alerts will be skipped.");
            this.webhookUri = null;
        } else {
            try {
                URI uri = URI.create(resolvedUrl.trim());
                String scheme = uri.getScheme();
                if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                    addError("Invalid Discord webhook URL scheme: " + resolvedUrl);
                    this.webhookUri = null;
                } else {
                    this.webhookUri = uri;
                }
            } catch (IllegalArgumentException e) {
                addError("Invalid Discord webhook URL: " + resolvedUrl, e);
                this.webhookUri = null;
            }
        }

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(effectiveTimeout))
                .build();

        if (async) {
            this.executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "discord-appender-worker");
                thread.setDaemon(true);
                return thread;
            });
        }

        super.start();
    }

    @Override
    public void stop() {
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(Math.max(1, timeoutSeconds), TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        super.stop();
    }

    @Override
    protected void append(ILoggingEvent eventObject) {
        if (eventObject == null || eventObject.getLevel() == null) {
            return;
        }

        if (eventObject.getLevel().levelInt != Level.ERROR_INT) {
            return;
        }

        if (webhookUri == null || httpClient == null) {
            return;
        }

        final String payload;
        try {
            payload = buildDiscordPayload(eventObject);
        } catch (Exception e) {
            // Always use Logback status methods (addError) instead of SLF4J logger to avoid infinite recursion.
            addError("Failed to serialize Discord alert payload", e);
            return;
        }

        if (async && executor != null && !executor.isShutdown()) {
            try {
                executor.submit(() -> sendWebhook(payload));
            } catch (Exception e) {
                addError("Failed to schedule Discord webhook task", e);
            }
        } else {
            sendWebhook(payload);
        }
    }

    String buildDiscordPayload(ILoggingEvent event) throws Exception {
        String message = event.getFormattedMessage();
        if (isBlank(message)) {
            message = "(empty error message)";
        }

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(field("Service", safeField(serviceName), true));
        fields.add(field("Level", safeField(event.getLevel().toString()), true));
        fields.add(field("Thread", safeField(event.getThreadName()), true));
        fields.add(field("Logger", safeField(event.getLoggerName()), false));

        IThrowableProxy throwableProxy = event.getThrowableProxy();
        if (throwableProxy != null) {
            String stackTrace = ThrowableProxyUtil.asString(throwableProxy);
            fields.add(field("Exception", wrapCodeBlock(stackTrace, MAX_FIELD_VALUE_LENGTH), false));
        }

        Map<String, Object> footer = new LinkedHashMap<>();
        footer.put("text", "Logback Custom DiscordAppender");

        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", truncate(isBlank(title) ? "ERROR ALERT" : title, MAX_TITLE_LENGTH));
        embed.put("description", truncate(message, MAX_DESCRIPTION_LENGTH));
        embed.put("color", DISCORD_RED_COLOR);
        embed.put("fields", fields);
        embed.put("footer", footer);
        embed.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());

        Map<String, Object> root = new LinkedHashMap<>();
        if (!isBlank(username)) {
            root.put("username", username);
        }
        root.put("embeds", List.of(embed));

        return OBJECT_MAPPER.writeValueAsString(root);
    }

    private void sendWebhook(String jsonPayload) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(webhookUri)
                    .timeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int statusCode = response.statusCode();

            if (statusCode < 200 || statusCode >= 300) {
                addWarn("Discord webhook returned HTTP " + statusCode + ": " + truncate(response.body(), 300));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            addError("Interrupted while sending Discord webhook alert", e);
        } catch (Exception e) {
            addError("Failed to send Discord webhook alert to " + webhookUri, e);
        }
    }

    private String resolveWebhookUrl() {
        if (!isBlank(webhookUrl) && !webhookUrl.endsWith("_IS_UNDEFINED")) {
            return webhookUrl;
        }
        String envUrl = System.getenv(ENV_WEBHOOK_URL);
        if (!isBlank(envUrl)) {
            return envUrl;
        }
        return null;
    }

    private static Map<String, Object> field(String name, String value, boolean inline) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("value", value);
        map.put("inline", inline);
        return map;
    }

    private static String safeField(String value) {
        return isBlank(value) ? "N/A" : truncate(value, MAX_FIELD_VALUE_LENGTH);
    }

    private static String wrapCodeBlock(String text, int maxTotalLength) {
        String prefix = "```\n";
        String suffix = "\n```";
        int maxContentLength = maxTotalLength - prefix.length() - suffix.length();
        String content = truncate(text == null ? "" : text.trim(), maxContentLength);
        return prefix + content + suffix;
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLength) {
            return text;
        }
        if (maxLength <= 3) {
            return text.substring(0, maxLength);
        }
        return text.substring(0, maxLength - 3) + "...";
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public String getWebhookUrl() {
        return webhookUrl;
    }

    public void setWebhookUrl(String webhookUrl) {
        this.webhookUrl = webhookUrl;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getServiceName() {
        return serviceName;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public boolean isAsync() {
        return async;
    }

    public void setAsync(boolean async) {
        this.async = async;
    }
}
