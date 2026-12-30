package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.NegativeCacheJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.proxy.CacheService.CacheInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CacheServiceTest {

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private NegativeCacheJpaRepository negativeCacheRepository;

    @Mock
    private AssetStore assetStore;

    private CacheService service;

    private static final UUID REPO_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new CacheService(assetRepository, negativeCacheRepository, assetStore);
    }

    @Test
    void getCacheInfo_returnsAggregatedData() {
        RepositoryConfig repo = createProxyRepo();
        Instant oldest = Instant.parse("2026-01-01T00:00:00Z");
        Instant newest = Instant.parse("2026-03-28T12:00:00Z");

        when(assetRepository.countByRepositoryId(REPO_ID)).thenReturn(42L);
        when(assetRepository.sumSizeByRepositoryId(REPO_ID)).thenReturn(1048576L);
        when(negativeCacheRepository.countByRepositoryId(REPO_ID)).thenReturn(5L);
        when(assetRepository.findOldestCreatedAtByRepositoryId(REPO_ID)).thenReturn(oldest);
        when(assetRepository.findNewestCreatedAtByRepositoryId(REPO_ID)).thenReturn(newest);

        CacheInfo info = service.getCacheInfo(repo);

        assertEquals("proxy-repo", info.repository());
        assertEquals(42L, info.cachedArtifacts());
        assertEquals(1048576L, info.totalSizeBytes());
        assertEquals(5L, info.negativeCacheEntries());
        assertEquals(oldest, info.oldestEntry());
        assertEquals(newest, info.newestEntry());
    }

    @Test
    void getCacheInfo_emptyRepo_returnsZeros() {
        RepositoryConfig repo = createProxyRepo();

        when(assetRepository.countByRepositoryId(REPO_ID)).thenReturn(0L);
        when(assetRepository.sumSizeByRepositoryId(REPO_ID)).thenReturn(null);
        when(negativeCacheRepository.countByRepositoryId(REPO_ID)).thenReturn(0L);
        when(assetRepository.findOldestCreatedAtByRepositoryId(REPO_ID)).thenReturn(null);
        when(assetRepository.findNewestCreatedAtByRepositoryId(REPO_ID)).thenReturn(null);

        CacheInfo info = service.getCacheInfo(repo);

        assertEquals(0L, info.cachedArtifacts());
        assertEquals(0L, info.totalSizeBytes());
        assertEquals(0L, info.negativeCacheEntries());
        assertNull(info.oldestEntry());
        assertNull(info.newestEntry());
    }

    @Test
    void invalidateAsset_reportsWhetherItWasThere() {
        RepositoryConfig repo = createProxyRepo();
        when(assetStore.delete(REPO_ID, "com/example/artifact-1.0.jar")).thenReturn(true);

        assertTrue(service.invalidateAsset(repo, "com/example/artifact-1.0.jar"));
        assertFalse(service.invalidateAsset(repo, "com/example/nonexistent.jar"));
    }

    @Test
    void invalidateAll_deletesAllAssetsAndNegativeCache() {
        when(assetStore.deleteAll(REPO_ID)).thenReturn(2);

        assertEquals(2, service.invalidateAll(createProxyRepo()));

        verify(negativeCacheRepository).deleteByRepositoryId(REPO_ID);
    }

    @Test
    void invalidateByPattern_deletesTheMatchingAssets() {
        AssetEntity snapshot1 = createAsset("com/example/1.0-SNAPSHOT/artifact.jar", "default@blob-s1");
        AssetEntity release1 = createAsset("com/example/1.0/artifact.jar", "default@blob-r1");
        AssetEntity snapshot2 = createAsset("com/other/2.0-SNAPSHOT/other.jar", "default@blob-s2");
        when(assetRepository.findByRepositoryIdOrderByPath(eq(REPO_ID), any())).thenReturn(List.of(snapshot1, release1));
        when(assetRepository.findNextByPath(eq(REPO_ID), eq(release1.getPath()), any())).thenReturn(List.of(snapshot2));
        when(assetRepository.findNextByPath(eq(REPO_ID), eq(snapshot2.getPath()), any())).thenReturn(List.of());
        when(assetStore.deleteAll(List.of(snapshot1.getId(), snapshot2.getId()))).thenReturn(2);

        assertEquals(2, service.invalidateByPattern(createProxyRepo(), ".*SNAPSHOT.*"));
    }

    private RepositoryConfig createProxyRepo() {
        return new RepositoryConfig(
                REPO_ID,
                "proxy-repo",
                "maven2",
                RepositoryType.PROXY,
                true,
                "default",
                Map.of("proxy", Map.of("remoteUrl", "https://repo.maven.apache.org/maven2")));
    }

    private AssetEntity createAsset(String path, String blobRef) {
        var asset = new AssetEntity();
        asset.setId(UUID.randomUUID());
        asset.setRepositoryId(REPO_ID);
        asset.setPath(path);
        asset.setFormat("maven2");
        asset.setBlobRef(blobRef);
        asset.setSize(1024L);
        asset.setContentType("application/java-archive");
        asset.setLastModified(Instant.now());
        asset.setCreatedAt(Instant.now());
        asset.setUpdatedAt(Instant.now());
        return asset;
    }
}
