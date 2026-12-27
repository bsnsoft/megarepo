package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.entity.CleanupPolicyEntity;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.database.repository.CleanupPolicyJpaRepository;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import de.bsnsoft.megarepo.rest.dto.cleanup.CreateCleanupPolicyRequest;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupAssignments;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupPolicyEvaluator;
import de.bsnsoft.megarepo.tasks.cleanup.CleanupSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class CleanupPolicyControllerTest {

    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private CleanupPolicyJpaRepository cleanupPolicyRepository;

    @Mock
    private RepositoryJpaRepository repositoryJpaRepository;

    @Mock
    private AssetJpaRepository assetJpaRepository;

    @Mock
    private ComponentJpaRepository componentJpaRepository;

    @Mock
    private CleanupAssignments assignments;

    @BeforeEach
    void setUp() {
        var controller = new CleanupPolicyController(
                cleanupPolicyRepository,
                repositoryJpaRepository,
                new CleanupSelection(new CleanupPolicyEvaluator(), assetJpaRepository, componentJpaRepository),
                assignments);
        mockMvc = Jackson2MockMvc.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listPolicies_returnsAll() throws Exception {
        var policy1 = createPolicyEntity("cleanup-snapshots", "maven2", Map.of("releaseType", "PRERELEASES"));
        var policy2 = createPolicyEntity("cleanup-old", null, Map.of("lastBlobUpdated", 30));

        when(cleanupPolicyRepository.findAll()).thenReturn(List.of(policy1, policy2));

        mockMvc.perform(get("/api/v1/cleanup-policies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].name").value("cleanup-snapshots"))
                .andExpect(jsonPath("$[0].format").value("maven2"))
                .andExpect(jsonPath("$[1].name").value("cleanup-old"));
    }

    @Test
    void getPolicy_found() throws Exception {
        var entity =
                createPolicyEntity("cleanup-snapshots", "maven2", Map.of("releaseType", "PRERELEASES", "regex", ".*"));

        when(cleanupPolicyRepository.findById("cleanup-snapshots")).thenReturn(Optional.of(entity));

        mockMvc.perform(get("/api/v1/cleanup-policies/cleanup-snapshots"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("cleanup-snapshots"))
                .andExpect(jsonPath("$.format").value("maven2"))
                .andExpect(jsonPath("$.criteria.releaseType").value("PRERELEASES"))
                .andExpect(jsonPath("$.criteria.regex").value(".*"));
    }

    @Test
    void getPolicy_notFound_returns404() throws Exception {
        when(cleanupPolicyRepository.findById("nonexistent")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/cleanup-policies/nonexistent"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void createPolicy_returns201() throws Exception {
        var request = new CreateCleanupPolicyRequest(
                "cleanup-old", "maven2", "Remove old artifacts", Map.of("lastBlobUpdated", 30), null);

        when(cleanupPolicyRepository.existsById("cleanup-old")).thenReturn(false);

        var saved = createPolicyEntity("cleanup-old", "maven2", Map.of("lastBlobUpdated", 30));
        saved.setNotes("Remove old artifacts");
        when(cleanupPolicyRepository.saveAndFlush(any(CleanupPolicyEntity.class))).thenReturn(saved);

        mockMvc.perform(post("/api/v1/cleanup-policies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/cleanup-policies/cleanup-old"))
                .andExpect(jsonPath("$.name").value("cleanup-old"))
                .andExpect(jsonPath("$.format").value("maven2"))
                .andExpect(jsonPath("$.notes").value("Remove old artifacts"));
    }

    @Test
    void createPolicy_duplicate_returns400() throws Exception {
        var request =
                new CreateCleanupPolicyRequest("cleanup-old", "maven2", "notes", Map.of("lastBlobUpdated", 30), null);

        when(cleanupPolicyRepository.existsById("cleanup-old")).thenReturn(true);

        mockMvc.perform(post("/api/v1/cleanup-policies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updatePolicy_returns200() throws Exception {
        var existing = createPolicyEntity("cleanup-old", "maven2", Map.of("lastBlobUpdated", 30));
        when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(existing));

        var request = new CreateCleanupPolicyRequest(
                "cleanup-old", "maven2", "Updated notes", Map.of("lastBlobUpdated", 60), null);

        var updated = createPolicyEntity("cleanup-old", "maven2", Map.of("lastBlobUpdated", 60));
        updated.setNotes("Updated notes");
        when(cleanupPolicyRepository.saveAndFlush(any(CleanupPolicyEntity.class))).thenReturn(updated);

        mockMvc.perform(put("/api/v1/cleanup-policies/cleanup-old")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("cleanup-old"))
                .andExpect(jsonPath("$.notes").value("Updated notes"));
    }

    @Test
    void createPolicy_appliesItToTheChosenRepositories() throws Exception {
        var releases = createRepositoryEntity("maven-releases");
        releases.setFormat("maven2");
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(releases));
        when(cleanupPolicyRepository.saveAndFlush(any(CleanupPolicyEntity.class)))
                .thenAnswer(call -> call.getArgument(0));
        when(assignments.repositoryNames("cleanup-old")).thenReturn(List.of("maven-releases"));

        mockMvc.perform(post("/api/v1/cleanup-policies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateCleanupPolicyRequest(
                                "cleanup-old", "maven2", null, Map.of("lastBlobUpdated", 30),
                                List.of("maven-releases")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.repositories[0]").value("maven-releases"));

        verify(assignments).replace("cleanup-old", List.of(releases.getId()));
    }

    /** Scripts written before the field existed must not take the policy off its repositories. */
    @Test
    void updatePolicy_withoutRepositories_keepsThem() throws Exception {
        var existing = createPolicyEntity("cleanup-old", null, Map.of("lastBlobUpdated", 30));
        when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(existing));
        when(cleanupPolicyRepository.saveAndFlush(any(CleanupPolicyEntity.class))).thenReturn(existing);

        mockMvc.perform(put("/api/v1/cleanup-policies/cleanup-old")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"cleanup-old\", \"criteria\": {\"lastBlobUpdated\": 60}}"))
                .andExpect(status().isOk());

        verify(assignments, never()).replace(any(), any());
    }

    @Test
    void updatePolicy_refusesAFormatThatItsRepositoriesDoNotHave() throws Exception {
        var existing = createPolicyEntity("cleanup-old", "maven2", Map.of("lastBlobUpdated", 30));
        when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(existing));
        when(assignments.repositoryNames("cleanup-old")).thenReturn(List.of("maven-releases"));
        when(repositoryJpaRepository.findByName("maven-releases"))
                .thenReturn(Optional.of(createRepositoryEntity("maven-releases")));

        mockMvc.perform(put("/api/v1/cleanup-policies/cleanup-old")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"cleanup-old\", \"format\": \"npm\", \"criteria\": {\"lastBlobUpdated\": 30}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("maven-releases")));

        verify(cleanupPolicyRepository, never()).saveAndFlush(any());
    }

    /** All formats include that of its repositories, and other changes have nothing to do with it. */
    @Test
    void updatePolicy_withoutRepositories_mayWidenOrKeepTheFormat() throws Exception {
        when(cleanupPolicyRepository.saveAndFlush(any(CleanupPolicyEntity.class)))
                .thenAnswer(call -> call.getArgument(0));
        lenient().when(assignments.repositoryNames("cleanup-old")).thenReturn(List.of("maven-releases"));
        lenient().when(repositoryJpaRepository.findByName("maven-releases"))
                .thenReturn(Optional.of(createRepositoryEntity("maven-releases")));

        for (String format : List.of("null", "\"\"", "\"maven2\"")) {
            when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(
                    createPolicyEntity("cleanup-old", "maven2", Map.of("lastBlobUpdated", 30))));
            mockMvc.perform(put("/api/v1/cleanup-policies/cleanup-old")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\": \"cleanup-old\", \"format\": " + format
                                    + ", \"criteria\": {\"lastBlobUpdated\": 60}}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void createPolicy_refusesRepositoriesItCannotApplyTo() throws Exception {
        var group = createRepositoryEntity("maven-public");
        group.setType("GROUP");
        var npm = createRepositoryEntity("npm-hosted");
        npm.setFormat("npm");
        when(repositoryJpaRepository.findByName("maven-public")).thenReturn(Optional.of(group));
        when(repositoryJpaRepository.findByName("npm-hosted")).thenReturn(Optional.of(npm));

        for (String repository : List.of("maven-public", "npm-hosted", "missing")) {
            mockMvc.perform(post("/api/v1/cleanup-policies")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new CreateCleanupPolicyRequest(
                                    "cleanup-old", "maven2", null, Map.of("lastBlobUpdated", 30),
                                    List.of(repository)))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message", containsString(repository)));
        }

        verify(cleanupPolicyRepository, never()).saveAndFlush(any());
    }

    @Test
    void createPolicy_refusesAPatternThatCannotBeRead() throws Exception {
        mockMvc.perform(post("/api/v1/cleanup-policies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"cleanup-old\", \"criteria\": {\"regex\": \"*.jar\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("regular expression")));

        verify(cleanupPolicyRepository, never()).saveAndFlush(any());
    }

    @Test
    void updatePolicy_notFound_returns404() throws Exception {
        when(cleanupPolicyRepository.findById("nonexistent")).thenReturn(Optional.empty());

        var request = new CreateCleanupPolicyRequest("nonexistent", null, null, Map.of("lastBlobUpdated", 10), null);

        mockMvc.perform(put("/api/v1/cleanup-policies/nonexistent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletePolicy_returns204() throws Exception {
        when(cleanupPolicyRepository.existsById("cleanup-old")).thenReturn(true);

        mockMvc.perform(delete("/api/v1/cleanup-policies/cleanup-old"))
                .andExpect(status().isNoContent());

        verify(cleanupPolicyRepository).deleteById("cleanup-old");
    }

    @Test
    void deletePolicy_notFound_returns404() throws Exception {
        when(cleanupPolicyRepository.existsById("nonexistent")).thenReturn(false);

        mockMvc.perform(delete("/api/v1/cleanup-policies/nonexistent"))
                .andExpect(status().isNotFound());
    }

    @Test
    void preview_returnsMatchingAssets() throws Exception {
        var policy = createPolicyEntity("cleanup-old", null, Map.of("lastBlobUpdated", 30));
        var repo = createRepositoryEntity("maven-releases");
        var asset = createAssetEntity(repo.getId(), "com/example/lib/1.0/lib-1.0.jar", 1024L);

        when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(policy));
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(repo));

        when(assetJpaRepository.findByRepositoryIdOrderByPath(eq(repo.getId()), any())).thenReturn(List.of(asset));

        mockMvc.perform(post("/api/v1/cleanup-policies/cleanup-old/preview")
                        .param("repository", "maven-releases"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.totalSize").value(1024))
                .andExpect(jsonPath("$.assetsToDelete", hasSize(1)))
                .andExpect(jsonPath("$.assetsToDelete[0].path").value("com/example/lib/1.0/lib-1.0.jar"));
    }

    @Test
    void preview_worksBeforeThePolicyIsSaved_andCountsMoreThanItLists() throws Exception {
        var repo = createRepositoryEntity("maven-releases");
        when(repositoryJpaRepository.findByName("maven-releases")).thenReturn(Optional.of(repo));
        var stored = IntStream.range(0, 1200)
                .mapToObj(i -> createAssetEntity(repo.getId(), "old/%04d.jar".formatted(i), 10L))
                .toList();
        when(assetJpaRepository.findByRepositoryIdOrderByPath(eq(repo.getId()), any())).thenReturn(stored);

        mockMvc.perform(post("/api/v1/cleanup-policies/preview")
                        .param("repository", "maven-releases")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"criteria\": {\"regex\": \"old/.*\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1200))
                .andExpect(jsonPath("$.totalSize").value(12000))
                .andExpect(jsonPath("$.assetsToDelete", hasSize(1000)));
        mockMvc.perform(post("/api/v1/cleanup-policies/preview")
                        .param("repository", "maven-releases")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"criteria\": {\"regex\": \"old/(\"}}"))
                .andExpect(status().isBadRequest());
        verify(cleanupPolicyRepository, never()).saveAndFlush(any());
    }

    @Test
    void preview_policyNotFound_returns404() throws Exception {
        when(cleanupPolicyRepository.findById("nonexistent")).thenReturn(Optional.empty());

        mockMvc.perform(post("/api/v1/cleanup-policies/nonexistent/preview")
                        .param("repository", "maven-releases"))
                .andExpect(status().isNotFound());
    }

    @Test
    void preview_repositoryNotFound_returns404() throws Exception {
        var policy = createPolicyEntity("cleanup-old", null, Map.of("lastBlobUpdated", 30));
        when(cleanupPolicyRepository.findById("cleanup-old")).thenReturn(Optional.of(policy));
        when(repositoryJpaRepository.findByName("nonexistent")).thenReturn(Optional.empty());

        mockMvc.perform(post("/api/v1/cleanup-policies/cleanup-old/preview")
                        .param("repository", "nonexistent"))
                .andExpect(status().isNotFound());
    }

    private static CleanupPolicyEntity createPolicyEntity(String name, String format, Map<String, Object> criteria) {
        var entity = new CleanupPolicyEntity();
        entity.setName(name);
        entity.setFormat(format);
        entity.setCriteria(criteria);
        entity.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return entity;
    }

    private static RepositoryEntity createRepositoryEntity(String name) {
        var entity = new RepositoryEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(name);
        entity.setFormat("maven2");
        entity.setType("HOSTED");
        entity.setOnline(true);
        entity.setBlobStoreName("default");
        entity.setAttributes(Map.of());
        entity.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        entity.setUpdatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return entity;
    }

    private static AssetEntity createAssetEntity(UUID repoId, String path, long size) {
        var entity = new AssetEntity();
        entity.setId(UUID.randomUUID());
        entity.setRepositoryId(repoId);
        entity.setFormat("maven2");
        entity.setPath(path);
        entity.setSize(size);
        entity.setContentType("application/java-archive");
        entity.setLastModified(Instant.parse("2025-12-01T00:00:00Z"));
        entity.setCreatedAt(Instant.parse("2025-12-01T00:00:00Z"));
        entity.setUpdatedAt(Instant.parse("2025-12-01T00:00:00Z"));
        return entity;
    }
}
