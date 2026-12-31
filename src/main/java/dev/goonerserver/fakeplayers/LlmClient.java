package dev.goonerserver.fakeplayers;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/// Talks to any API that is compatible with OpenAI's chat completions, which both Gemini and NVIDIA are
public final class LlmClient {
    private static final String GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai";
    private static final String NVIDIA_URL = "https://integrate.api.nvidia.com/v1";

    // redirects aren't followed (the default), as those could send the API key somewhere else
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private LlmClient() {
    }

    static String apiKey(ModConfig.Ai config) {
        String fromEnvironment = System.getenv("FAKEPLAYERS_API_KEY");
        String key = fromEnvironment != null && !fromEnvironment.isBlank() ? fromEnvironment : config.apiKey;
        return key == null ? "" : key.strip();
    }

    /// Local models usually don't need a key
    static boolean isConfigured(ModConfig.Ai config) {
        return config.enabled && (!apiKey(config).isEmpty() || isCustom(config) && isLocal(URI.create(config.baseUrl)));
    }

    static String model(ModConfig.Ai config) {
        if (config.model != null && !config.model.isBlank()) {
            return config.model.strip();
        }
        return "nvidia".equalsIgnoreCase(config.provider) ? "meta/llama-3.1-8b-instruct" : "gemini-3.5-flash-lite";
    }

    /// @return the generated text, or a failed future whose message is safe to show
    public static CompletableFuture<String> complete(ModConfig.Ai config, String system, String user) {
        String key = apiKey(config);
        HttpRequest request;
        try {
            URI uri = URI.create(baseUrl(config).replaceAll("/+$", "") + "/chat/completions");
            if (!"https".equals(uri.getScheme()) && !isLocal(uri)) {
                throw new IllegalArgumentException("baseUrl has to use https, as the API key would be sent unencrypted otherwise");
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(createBody(config, system, user).toString()));
            if (!key.isEmpty()) {
                builder.header("Authorization", "Bearer " + key);
            }
            request = builder.build();
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(e);
        }

        return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            if (response.statusCode() != 200) {
                throw new CompletionException(new ApiException(response.statusCode(), summarize(response.body(), key)));
            }
            try {
                return parse(response.body());
            } catch (RuntimeException e) {
                throw new CompletionException(new IOException("Unexpected answer: " + summarize(response.body(), key)));
            }
        });
    }

    private static String baseUrl(ModConfig.Ai config) {
        if (isCustom(config)) {
            return config.baseUrl;
        }
        return "nvidia".equalsIgnoreCase(config.provider) ? NVIDIA_URL : GEMINI_URL;
    }

    private static boolean isCustom(ModConfig.Ai config) {
        return "custom".equalsIgnoreCase(config.provider) && config.baseUrl != null;
    }

    private static boolean isLocal(URI uri) {
        return "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
    }

    static JsonObject createBody(ModConfig.Ai config, String system, String user) {
        JsonArray messages = new JsonArray();
        messages.add(message("system", system));
        messages.add(message("user", user));

        JsonObject body = new JsonObject();
        body.addProperty("model", model(config));
        body.add("messages", messages);
        body.addProperty("max_tokens", config.maxTokens);
        body.addProperty("temperature", 1.0);
        // not every NVIDIA model knows about this, and those reject it
        if ("gemini".equalsIgnoreCase(config.provider) && config.reasoningEffort != null && !config.reasoningEffort.isBlank()) {
            body.addProperty("reasoning_effort", config.reasoningEffort);
        }
        return body;
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    static String parse(String body) {
        JsonElement content = JsonParser.parseString(body).getAsJsonObject()
            .getAsJsonArray("choices").get(0).getAsJsonObject()
            .getAsJsonObject("message").get("content");
        // models that used up all of their tokens for thinking don't have any content
        return content == null || content.isJsonNull() ? "" : content.getAsString();
    }

    private static String summarize(String body, String key) {
        String summary = body.replaceAll("\\s+", " ").strip();
        if (!key.isEmpty()) {
            summary = summary.replace(key, "<api key>");
        }
        return summary.length() > 300 ? summary.substring(0, 300) + "..." : summary;
    }

    static final class ApiException extends IOException {
        final int status;

        ApiException(int status, String details) {
            super("HTTP " + status + ": " + details);
            this.status = status;
        }
    }
}
