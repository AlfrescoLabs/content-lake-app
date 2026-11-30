package org.hyland.contentlake.rag.health;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Makes one embedding with the configured embedding model, for {@code GET /api/status}.
 *
 * <p>{@link ModelRunnerHealthIndicator} only lists the models. Docker Model Runner answers that list
 * also when its inference backend cannot start, and then every embedding fails with HTTP 500. This
 * probe sends the same request as ingestion and search, so the status shows that failure.</p>
 *
 * <p>The probe is not a health contributor on purpose: the container healthcheck reads
 * {@code /actuator/health}, other services wait for rag-service to be healthy, and the first
 * embedding after a start loads the model, which can take longer than the healthcheck timeout. The
 * result is cached for {@link #TTL}, because the UI reads {@code /api/status} on every page that
 * lists sources.</p>
 */
@Slf4j
@Component
public class EmbeddingProbe {

    static final Duration TTL = Duration.ofSeconds(60);
    private static final int MAX_ERROR_LENGTH = 300;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String model;
    private final String url;
    private final RestClient restClient;
    private final LongSupplier nanoTime;

    private Result cached;
    private long cachedAt;

    @Autowired
    public EmbeddingProbe(@Value("${spring.ai.openai.base-url}") String baseUrl,
                          @Value("${spring.ai.openai.embedding.model}") String model,
                          @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this(baseUrl, model, apiKey, RestClient.builder().requestFactory(requestFactory()), System::nanoTime);
    }

    EmbeddingProbe(String baseUrl, String model, String apiKey, RestClient.Builder builder, LongSupplier nanoTime) {
        this.model = model;
        this.url = baseUrl + "/embeddings";
        RestClient.Builder b = builder.baseUrl(baseUrl);
        if (apiKey != null && !apiKey.isBlank()) {
            b.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
        this.restClient = b.build();
        this.nanoTime = nanoTime;
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        // The first embedding after a start loads the model.
        factory.setReadTimeout(Duration.ofSeconds(30));
        return factory;
    }

    /** Returns the cached result, or makes one embedding when the cache is older than {@link #TTL}. */
    public synchronized Result probe() {
        long now = nanoTime.getAsLong();
        if (cached == null || now - cachedAt >= TTL.toNanos()) {
            cached = embed();
            cachedAt = now;
            if (cached.error() != null) {
                log.warn("Embedding probe failed for model {}: {}", model, cached.error());
            }
        }
        return cached;
    }

    private Result embed() {
        try {
            String body = restClient.post()
                    .uri("/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(MAPPER.writeValueAsString(Map.of("model", model, "input", List.of("status check"))))
                    .retrieve()
                    .body(String.class);
            JsonNode vector = body == null ? null : MAPPER.readTree(body).path("data").path(0).path("embedding");
            if (vector == null || !vector.isArray() || vector.isEmpty()) {
                return Result.down(model, url, "the response has no embedding");
            }
            return Result.up(model, url);
        } catch (RestClientResponseException e) {
            String detail = e.getResponseBodyAsString().strip();
            return Result.down(model, url, "HTTP " + e.getStatusCode().value() + (detail.isEmpty() ? "" : ": " + detail));
        } catch (Exception e) {
            return Result.down(model, url, String.valueOf(e.getMessage()));
        }
    }

    /** Outcome of one probe. {@code error} is null when the status is {@code UP}. */
    public record Result(String status, String model, String url, String error) {

        static Result up(String model, String url) {
            return new Result("UP", model, url, null);
        }

        static Result down(String model, String url, String error) {
            String e = error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) + "..." : error;
            return new Result("DOWN", model, url, e);
        }
    }
}
