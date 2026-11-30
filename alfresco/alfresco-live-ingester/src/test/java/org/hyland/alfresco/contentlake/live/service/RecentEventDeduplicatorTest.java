package org.hyland.alfresco.contentlake.live.service;

import org.alfresco.repo.event.v1.model.DataAttributes;
import org.alfresco.repo.event.v1.model.NodeResource;
import org.alfresco.repo.event.v1.model.RepoEvent;
import org.alfresco.repo.event.v1.model.Resource;
import org.hyland.alfresco.contentlake.live.config.LiveIngesterProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RecentEventDeduplicatorTest {

    private static final String UPDATED = "org.alfresco.event.node.Updated";

    private LiveIngesterProperties props;
    private RecentEventDeduplicator deduplicator;

    @BeforeEach
    void setUp() {
        props = new LiveIngesterProperties();
        deduplicator = new RecentEventDeduplicator(props);
    }

    @Test
    void skipsTheSameEventOnTheSameNodeWithinTheWindow() {
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isTrue();
    }

    /** #194: enable, then disable App for OpenArch on a folder within the window. */
    @Test
    void doesNotSkipADisableRightAfterAnEnable() {
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cm:titled", "cl:indexed"), Map.of()), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cm:titled"), Map.of()), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cm:titled", "cl:indexed"), Map.of()), "folder-1")).isFalse();
    }

    @Test
    void doesNotSkipAChangeOfExcludeFromLake() {
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of(), Map.of("cl:excludeFromLake", Boolean.TRUE)), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of(), Map.of("cl:excludeFromLake", Boolean.FALSE)), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of(), Map.of()), "folder-1")).isFalse();
    }

    @Test
    void doesNotSkipTheSameEventOnAnotherNode() {
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-2")).isFalse();
    }

    @Test
    void skipsARepeatOfAnEventWithNoNodeResource() {
        RepoEvent<DataAttributes<Resource>> event = event(null);

        assertThat(deduplicator.shouldSkip(event, "file-1")).isFalse();
        assertThat(deduplicator.shouldSkip(event, "file-1")).isTrue();
    }

    @Test
    void doesNotSkipAfterTheWindow() throws InterruptedException {
        props.getDedup().setWindow(Duration.ofMillis(1));
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
        Thread.sleep(10);
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
    }

    @Test
    void neverSkipsWithAZeroWindow() {
        props.getDedup().setWindow(Duration.ZERO);
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
        assertThat(deduplicator.shouldSkip(folderEvent(Set.of("cl:indexed"), Map.of()), "folder-1")).isFalse();
    }

    private static RepoEvent<DataAttributes<Resource>> folderEvent(Set<String> aspects, Map<String, Serializable> properties) {
        return event(NodeResource.builder()
                .setId("folder-1")
                .setIsFolder(true)
                .setAspectNames(aspects)
                .setProperties(properties)
                .build());
    }

    @SuppressWarnings("unchecked")
    private static RepoEvent<DataAttributes<Resource>> event(Resource resource) {
        RepoEvent<DataAttributes<Resource>> event = mock(RepoEvent.class);
        DataAttributes<Resource> data = mock(DataAttributes.class);
        when(event.getType()).thenReturn(UPDATED);
        when(event.getData()).thenReturn(data);
        when(data.getResource()).thenReturn(resource);
        return event;
    }
}
