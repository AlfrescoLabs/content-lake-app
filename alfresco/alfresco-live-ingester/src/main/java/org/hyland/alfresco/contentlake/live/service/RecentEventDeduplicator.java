package org.hyland.alfresco.contentlake.live.service;

import lombok.RequiredArgsConstructor;
import org.hyland.alfresco.contentlake.live.config.LiveIngesterProperties;
import org.alfresco.repo.event.v1.model.DataAttributes;
import org.alfresco.repo.event.v1.model.NodeResource;
import org.alfresco.repo.event.v1.model.RepoEvent;
import org.alfresco.repo.event.v1.model.Resource;
import org.hyland.alfresco.contentlake.service.ContentLakeScopeResolver;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Drops an event that repeats a recent one: the same event type on the same node, with the same
 * App for OpenArch scope state, within {@code live-ingester.dedup.window}.
 *
 * <p>Only the last event of a type on a node counts, and its scope state ({@code cl:indexed}
 * present, the value of {@code cl:excludeFromLake}, read from the event's own resource) must match.
 * Enabling and then disabling App for OpenArch on a folder are both {@code node.Updated} events on
 * that folder, and a key of type and node alone would drop a disable that follows an enable, so the
 * folder would stay indexed. Comparing with the last event only also keeps an enable, disable,
 * enable sequence: the second enable differs from the disable before it.</p>
 */
@Service
@RequiredArgsConstructor
public class RecentEventDeduplicator {

    private final LiveIngesterProperties props;

    private final Map<String, Seen> recentKeys = new ConcurrentHashMap<>();

    /** The scope state of the last event of a type on a node, and when it stops counting. */
    private record Seen(String scopeState, Instant expiresAt) {
    }

    private final AtomicInteger cleanupCounter = new AtomicInteger();

    /** The deduplication window. */
    public Duration window() {
        return props.getDedup().getWindow();
    }

    public boolean shouldSkip(RepoEvent<DataAttributes<Resource>> event, String nodeId) {
        Duration window = window();
        if (window == null || window.isZero() || window.isNegative()) {
            return false;
        }

        String key = buildKey(event, nodeId);
        if (key == null) {
            return false;
        }

        Instant now = Instant.now();
        maybeCleanup(now);

        String scopeState = scopeState(event);
        boolean[] skip = {false};
        recentKeys.compute(key, (k, seen) -> {
            if (seen != null && seen.expiresAt().isAfter(now) && seen.scopeState().equals(scopeState)) {
                skip[0] = true;
                return seen;
            }
            return new Seen(scopeState, now.plus(window));
        });
        return skip[0];
    }

    private String buildKey(RepoEvent<DataAttributes<Resource>> event, String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return null;
        }

        String type = event.getType() != null ? event.getType() : "unknown";
        return type + "|" + nodeId;
    }

    /** The App for OpenArch scope state of the event's node, as the event reports it. */
    private static String scopeState(RepoEvent<DataAttributes<Resource>> event) {
        if (event.getData() == null || !(event.getData().getResource() instanceof NodeResource node)) {
            return "-";
        }
        boolean indexed = node.getAspectNames() != null
                && node.getAspectNames().contains(ContentLakeScopeResolver.INDEXED_ASPECT);
        Object excluded = node.getProperties() == null
                ? null
                : node.getProperties().get(ContentLakeScopeResolver.EXCLUDE_FROM_LAKE_PROPERTY);
        return "indexed=" + indexed + ",excluded=" + excluded;
    }

    private void maybeCleanup(Instant now) {
        if (cleanupCounter.incrementAndGet() % 128 != 0 && recentKeys.size() <= props.getDedup().getMaxEntries()) {
            return;
        }

        recentKeys.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }
}
