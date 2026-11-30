package org.hyland.contentlake.rag.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hyland.contentlake.client.HxprService;
import org.hyland.contentlake.model.ContentLakeIngestProperties;
import org.hyland.contentlake.model.HxprTermsAggregationResult;
import org.hyland.contentlake.rag.health.EmbeddingProbe;
import org.hyland.contentlake.rag.health.HxprHealthIndicator;
import org.hyland.contentlake.rag.health.ModelRunnerHealthIndicator;
import org.hyland.contentlake.rag.model.StatusResponse;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Operational visibility endpoint: {@code GET /api/status}.
 *
 * <p>Aggregates hxpr connectivity, per-source indexed document counts, and the embedding model into
 * one snapshot. hxpr reuses the actuator {@link HxprHealthIndicator}. The embedding model is
 * {@code UP} only when the model runner answers ({@link ModelRunnerHealthIndicator}) and one
 * embedding works ({@link EmbeddingProbe}): a model runner can list its models while no model can
 * run. So this view can report the model {@code DOWN} while {@code /actuator/health} is {@code UP}.</p>
 *
 * <p>Authenticated like every other {@code /api/**} route (per-source counts are information
 * disclosure); the security chain's {@code anyRequest().authenticated()} covers it.</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/status")
@RequiredArgsConstructor
public class StatusController {

    /** Aggregation field: per-repository counts keyed by {@code "<type>:<id>"}. */
    private static final String SOURCE_ID_FIELD = "cin_sourceId";
    /** Aggregation field: the outcome of the last sync of each document, written by the ingesters. */
    private static final String SYNC_STATUS_FIELD =
            "cin_ingestProperties." + ContentLakeIngestProperties.CONTENT_LAKE_SYNC_STATUS;
    private static final String FAILED = "FAILED";
    private static final int MAX_SOURCE_BUCKETS = 100;

    private final HxprService hxprService;
    private final HxprHealthIndicator hxprHealthIndicator;
    private final ModelRunnerHealthIndicator modelRunnerHealthIndicator;
    private final EmbeddingProbe embeddingProbe;

    @GetMapping
    public StatusResponse status() {
        Status hxprStatus = hxprHealthIndicator.health().getStatus();
        StatusResponse.ModelRunnerStatus embeddingModel = embeddingModelStatus();

        Map<String, Long> sourceCounts = new LinkedHashMap<>();
        long total = 0;
        long failed = 0;
        if (Status.UP.equals(hxprStatus)) {
            try {
                HxprTermsAggregationResult agg =
                        hxprService.termsAggregation(null, SOURCE_ID_FIELD, null, MAX_SOURCE_BUCKETS);
                if (agg != null && agg.getAggregationsBuckets() != null) {
                    for (HxprTermsAggregationResult.Bucket bucket : agg.getAggregationsBuckets()) {
                        if (bucket.getKey() == null) {
                            continue;
                        }
                        sourceCounts.put(bucket.getKey(), bucket.getDocCount());
                        total += bucket.getDocCount();
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to aggregate per-source document counts: {}", e.getMessage());
            }
            failed = failedDocuments();
        }

        return StatusResponse.builder()
                .hxprStatus(hxprStatus.getCode())
                .totalDocuments(total)
                .failedDocuments(failed)
                .sourceCounts(sourceCounts)
                .embeddingModel(embeddingModel)
                .build();
    }

    /**
     * Documents whose last sync FAILED. They are in {@code totalDocuments} too: their metadata is in
     * hxpr, but their text and embeddings are not, so search cannot find them.
     */
    private long failedDocuments() {
        try {
            HxprTermsAggregationResult agg = hxprService.termsAggregation(null, SYNC_STATUS_FIELD, null, MAX_SOURCE_BUCKETS);
            if (agg == null || agg.getAggregationsBuckets() == null) {
                return 0;
            }
            return agg.getAggregationsBuckets().stream()
                    .filter(bucket -> FAILED.equals(bucket.getKey()))
                    .mapToLong(HxprTermsAggregationResult.Bucket::getDocCount)
                    .sum();
        } catch (Exception e) {
            log.warn("Failed to count failed documents: {}", e.getMessage());
            return 0;
        }
    }

    private StatusResponse.ModelRunnerStatus embeddingModelStatus() {
        Health modelHealth = modelRunnerHealthIndicator.health();
        if (!Status.UP.equals(modelHealth.getStatus())) {
            return StatusResponse.ModelRunnerStatus.builder()
                    .status(modelHealth.getStatus().getCode())
                    .url((String) modelHealth.getDetails().get("url"))
                    .error("the model runner does not answer")
                    .build();
        }
        EmbeddingProbe.Result probe = embeddingProbe.probe();
        return StatusResponse.ModelRunnerStatus.builder()
                .status(probe.status())
                .url(probe.url())
                .model(probe.model())
                .error(probe.error())
                .build();
    }
}
