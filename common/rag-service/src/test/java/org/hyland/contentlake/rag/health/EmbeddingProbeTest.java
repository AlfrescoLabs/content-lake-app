package org.hyland.contentlake.rag.health;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class EmbeddingProbeTest {

    private static final String BASE = "http://mr:12434/v1";
    private static final String MODEL = "ai/mxbai-embed-large";
    private static final String EMBEDDING = "{\"data\":[{\"embedding\":[0.1,0.2,0.3]}]}";

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private final AtomicLong now = new AtomicLong();

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
    }

    private EmbeddingProbe probe(String apiKey) {
        return new EmbeddingProbe(BASE, MODEL, apiKey, builder, now::get);
    }

    @Test
    void probe_isUp_whenOneEmbeddingWorks() {
        server.expect(once(), requestTo(BASE + "/embeddings"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"model\":\"ai/mxbai-embed-large\",\"input\":[\"status check\"]}"))
                .andRespond(withSuccess(EMBEDDING, MediaType.APPLICATION_JSON));

        EmbeddingProbe.Result result = probe("").probe();

        assertThat(result).isEqualTo(new EmbeddingProbe.Result("UP", MODEL, BASE + "/embeddings", null));
        server.verify();
    }

    /** Docker Model Runner answers HTTP 500 when its llama.cpp backend cannot start. */
    @Test
    void probe_isDownWithStatusAndBody_whenModelRunnerAnswers500() {
        server.expect(requestTo(BASE + "/embeddings"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body("unable to start llama.cpp\n").contentType(MediaType.TEXT_PLAIN));

        EmbeddingProbe.Result result = probe("").probe();

        assertThat(result.status()).isEqualTo("DOWN");
        assertThat(result.error()).isEqualTo("HTTP 500: unable to start llama.cpp");
    }

    @Test
    void probe_isDownWithStatusOnly_whenErrorHasNoBody() {
        server.expect(requestTo(BASE + "/embeddings")).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThat(probe("").probe().error()).isEqualTo("HTTP 500");
    }

    @Test
    void probe_isDown_whenResponseHasNoEmbedding() {
        server.expect(requestTo(BASE + "/embeddings"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));

        EmbeddingProbe.Result result = probe("").probe();

        assertThat(result.status()).isEqualTo("DOWN");
        assertThat(result.error()).isEqualTo("the response has no embedding");
    }

    @Test
    void probe_cutsLongErrors() {
        server.expect(requestTo(BASE + "/embeddings"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("x".repeat(1000)));

        assertThat(probe("").probe().error()).hasSize(303).endsWith("...");
    }

    @Test
    void probe_reusesTheResultWithinTtl_thenProbesAgain() {
        server.expect(twice(), requestTo(BASE + "/embeddings"))
                .andRespond(withSuccess(EMBEDDING, MediaType.APPLICATION_JSON));
        EmbeddingProbe probe = probe("");

        probe.probe();
        now.addAndGet(EmbeddingProbe.TTL.toNanos() - 1);
        probe.probe();
        now.addAndGet(1);
        probe.probe();

        server.verify();
    }

    @Test
    void probe_sendsTheApiKey_whenSet() {
        server.expect(requestTo(BASE + "/embeddings"))
                .andExpect(header("Authorization", "Bearer secret"))
                .andRespond(withSuccess(EMBEDDING, MediaType.APPLICATION_JSON));

        assertThat(probe("secret").probe().status()).isEqualTo("UP");
        server.verify();
    }
}
