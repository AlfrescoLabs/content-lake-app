package org.hyland.contentlake.rag.controller;

import org.hyland.contentlake.client.HxprService;
import org.hyland.contentlake.model.HxprTermsAggregationResult;
import org.hyland.contentlake.rag.health.EmbeddingProbe;
import org.hyland.contentlake.rag.health.HxprHealthIndicator;
import org.hyland.contentlake.rag.health.ModelRunnerHealthIndicator;
import org.hyland.contentlake.rag.model.StatusResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.health.contributor.Health;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StatusControllerTest {

    @Mock
    private HxprService hxprService;
    @Mock
    private HxprHealthIndicator hxprHealthIndicator;
    @Mock
    private ModelRunnerHealthIndicator modelRunnerHealthIndicator;
    @Mock
    private EmbeddingProbe embeddingProbe;

    @InjectMocks
    private StatusController controller;

    @Test
    void status_aggregatesPerSourceCountsAndTotal_whenHxprUp() {
        when(hxprHealthIndicator.health()).thenReturn(Health.up().build());
        when(modelRunnerHealthIndicator.health())
                .thenReturn(Health.up().withDetail("url", "http://mr:12434/v1/models").build());
        when(embeddingProbe.probe()).thenReturn(
                new EmbeddingProbe.Result("UP", "ai/mxbai-embed-large", "http://mr:12434/v1/embeddings", null));

        HxprTermsAggregationResult agg = new HxprTermsAggregationResult();
        agg.setAggregationsBuckets(List.of(
                bucket("alfresco:repo-1", 7),
                bucket("nuxeo:prod", 3)));
        when(hxprService.termsAggregation(isNull(), eq("cin_sourceId"), isNull(), anyInt()))
                .thenReturn(agg);
        HxprTermsAggregationResult statuses = new HxprTermsAggregationResult();
        statuses.setAggregationsBuckets(List.of(bucket("INDEXED", 8), bucket("FAILED", 2)));
        when(hxprService.termsAggregation(isNull(), eq("cin_ingestProperties.contentLake_syncStatus"), isNull(), anyInt()))
                .thenReturn(statuses);

        StatusResponse response = controller.status();

        assertThat(response.getHxprStatus()).isEqualTo("UP");
        assertThat(response.getTotalDocuments()).isEqualTo(10);
        assertThat(response.getFailedDocuments()).isEqualTo(2);
        assertThat(response.getSourceCounts())
                .containsEntry("alfresco:repo-1", 7L)
                .containsEntry("nuxeo:prod", 3L);
        assertThat(response.getEmbeddingModel().getStatus()).isEqualTo("UP");
        assertThat(response.getEmbeddingModel().getUrl()).isEqualTo("http://mr:12434/v1/embeddings");
        assertThat(response.getEmbeddingModel().getModel()).isEqualTo("ai/mxbai-embed-large");
        assertThat(response.getEmbeddingModel().getError()).isNull();
    }

    /** Docker Model Runner lists its models, but its backend cannot run any of them. */
    @Test
    void status_reportsEmbeddingModelDown_whenModelsListButEmbeddingFails() {
        when(hxprHealthIndicator.health()).thenReturn(Health.down().build());
        when(modelRunnerHealthIndicator.health())
                .thenReturn(Health.up().withDetail("url", "http://mr:12434/v1/models").build());
        when(embeddingProbe.probe()).thenReturn(
                new EmbeddingProbe.Result("DOWN", "ai/mxbai-embed-large", "http://mr:12434/v1/embeddings", "HTTP 500"));

        StatusResponse.ModelRunnerStatus model = controller.status().getEmbeddingModel();

        assertThat(model.getStatus()).isEqualTo("DOWN");
        assertThat(model.getError()).isEqualTo("HTTP 500");
        assertThat(model.getModel()).isEqualTo("ai/mxbai-embed-large");
    }

    @Test
    void status_skipsEmbeddingProbe_whenModelRunnerDoesNotAnswer() {
        when(hxprHealthIndicator.health()).thenReturn(Health.down().build());
        when(modelRunnerHealthIndicator.health())
                .thenReturn(Health.down().withDetail("url", "http://mr:12434/v1/models").build());

        StatusResponse.ModelRunnerStatus model = controller.status().getEmbeddingModel();

        assertThat(model.getStatus()).isEqualTo("DOWN");
        assertThat(model.getUrl()).isEqualTo("http://mr:12434/v1/models");
        assertThat(model.getError()).isNotBlank();
        verify(embeddingProbe, never()).probe();
    }

    @Test
    void status_skipsAggregationAndReportsDown_whenHxprDown() {
        when(hxprHealthIndicator.health()).thenReturn(Health.down().build());
        when(modelRunnerHealthIndicator.health()).thenReturn(Health.down().build());

        StatusResponse response = controller.status();

        assertThat(response.getHxprStatus()).isEqualTo("DOWN");
        assertThat(response.getTotalDocuments()).isZero();
        assertThat(response.getSourceCounts()).isEmpty();
        verify(hxprService, never()).termsAggregation(any(), any(), any(), anyInt());
    }

    @Test
    void status_reportsZeroFailed_whenNoDocumentFailed() {
        upWithSources();
        HxprTermsAggregationResult statuses = new HxprTermsAggregationResult();
        statuses.setAggregationsBuckets(List.of(bucket("INDEXED", 5), bucket("SKIPPED", 1)));
        when(hxprService.termsAggregation(isNull(), eq("cin_ingestProperties.contentLake_syncStatus"), isNull(), anyInt()))
                .thenReturn(statuses);

        StatusResponse response = controller.status();

        assertThat(response.getFailedDocuments()).isZero();
        assertThat(response.getTotalDocuments()).isEqualTo(6);
    }

    @Test
    void status_keepsTheSourceCounts_whenTheFailedCountFails() {
        upWithSources();
        when(hxprService.termsAggregation(isNull(), eq("cin_ingestProperties.contentLake_syncStatus"), isNull(), anyInt()))
                .thenThrow(new IllegalStateException("aggregation failed"));

        StatusResponse response = controller.status();

        assertThat(response.getFailedDocuments()).isZero();
        assertThat(response.getTotalDocuments()).isEqualTo(6);
    }

    private void upWithSources() {
        when(hxprHealthIndicator.health()).thenReturn(Health.up().build());
        when(modelRunnerHealthIndicator.health()).thenReturn(Health.down().build());
        HxprTermsAggregationResult agg = new HxprTermsAggregationResult();
        agg.setAggregationsBuckets(List.of(bucket("alfresco:repo-1", 6)));
        when(hxprService.termsAggregation(isNull(), eq("cin_sourceId"), isNull(), anyInt())).thenReturn(agg);
    }

    private static HxprTermsAggregationResult.Bucket bucket(String key, long count) {
        HxprTermsAggregationResult.Bucket b = new HxprTermsAggregationResult.Bucket();
        b.setKey(key);
        b.setDocCount(count);
        return b;
    }
}
