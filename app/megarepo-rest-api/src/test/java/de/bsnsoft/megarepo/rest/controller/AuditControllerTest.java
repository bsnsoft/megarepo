package de.bsnsoft.megarepo.rest.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import de.bsnsoft.megarepo.database.entity.AuditLogEntity;
import de.bsnsoft.megarepo.repository.AuditService;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AuditControllerTest {

    private MockMvc mockMvc;

    @Mock
    private AuditService auditService;

    @Mock
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        var controller = new AuditController(auditService, new ObjectMapper().findAndRegisterModules());
        mockMvc = Jackson2MockMvc.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void listAll_returnsEntries() throws Exception {
        var entry = createAuditEntry("DOWNLOAD", "maven-releases", "admin", "com/example/lib.jar");
        when(auditService.find(eq(AuditService.Filter.ALL), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));

        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].action").value("DOWNLOAD"))
                .andExpect(jsonPath("$.items[0].repository").value("maven-releases"))
                .andExpect(jsonPath("$.items[0].userId").value("admin"))
                .andExpect(jsonPath("$.items[0].path").value("com/example/lib.jar"));
    }

    /** They used to be tried one after the other, and the first that was set won. */
    @Test
    void allFiltersApplyTogether() throws Exception {
        var filter = new AuditService.Filter(
                "npm-hosted", "deployer", "UPLOAD", "lodash",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-31T00:00:00Z"));
        var entry = createAuditEntry("UPLOAD", "npm-hosted", "deployer", "lodash/-/lodash-4.17.21.tgz");
        when(auditService.find(eq(filter), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));

        for (String path : List.of("/api/v1/audit", "/api/v1/audit/export")) {
            mockMvc.perform(get(path)
                            .param("repository", "npm-hosted")
                            .param("user", "deployer")
                            .param("action", "UPLOAD")
                            .param("path", "lodash")
                            .param("from", "2026-01-01T00:00:00Z")
                            .param("to", "2026-01-31T00:00:00Z"))
                    .andExpect(status().isOk());
        }

        verify(auditService, times(2)).find(eq(filter), any(Pageable.class));
    }

    /** Path, account and address are what a client sends. A spreadsheet would calculate them. */
    @Test
    void csvExport_containsNoFormulas() throws Exception {
        for (String formula : List.of("=1+1", "+1+1", "-1+1", "@SUM(1)", "\t=1+1", "\r=1+1")) {
            var entry = createAuditEntry("DOWNLOAD", "maven-releases", formula, formula);
            entry.setSourceUrl(formula);
            assertThat(export("csv", entry)).as(formula).endsWith(
                    ",\"'%1$s\",DOWNLOAD,maven-releases,\"'%1$s\",\"'%1$s\",1024,192.168.1.1,maven2,\n".formatted(formula));
        }
        // Where the separator is a semicolon, as in a German Excel, a value can begin further cells.
        assertThat(export("csv", createAuditEntry("DOWNLOAD", "maven-releases", "admin", "a;=1+1;b-1")))
                .contains(",\"a;'=1+1;b-1\",");
    }

    @Test
    void csvExport_leavesOtherValuesAsTheyAre() throws Exception {
        assertThat(export("csv", createAuditEntry("DOWNLOAD", "maven-releases", "ci-build", "com/example/a-1.0+b=c@d.jar")))
                .contains(",ci-build,DOWNLOAD,maven-releases,com/example/a-1.0+b=c@d.jar,");
        assertThat(export("csv", createAuditEntry("DOWNLOAD", "maven-releases", "admin", "a,\"b\"\nc\rd")))
                .contains(",\"a,\"\"b\"\"\nc\rd\",");
    }

    @Test
    void jsonExport_isLiteral() throws Exception {
        assertThat(export("json", createAuditEntry("DOWNLOAD", "maven-releases", "admin", "=1+1")))
                .contains("\"path\" : \"=1+1\"");
    }

    private String export(String format, AuditLogEntity entry) throws Exception {
        when(auditService.find(eq(AuditService.Filter.ALL), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));
        return mockMvc.perform(get("/api/v1/audit/export").param("format", format))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void aTimeRangeMayHaveOneEnd() throws Exception {
        var filter = new AuditService.Filter(null, null, null, null, Instant.parse("2026-01-01T00:00:00Z"), null);
        when(auditService.find(eq(filter), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        mockMvc.perform(get("/api/v1/audit").param("from", "2026-01-01T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void proxyFetchEntry_includesSourceUrl() throws Exception {
        var entry = createAuditEntry("PROXY_FETCH", "maven-central", "anonymous", "org/example/lib.jar");
        entry.setSourceUrl("https://repo1.maven.org/maven2/org/example/lib.jar");
        entry.setDurationMs(250L);

        when(auditService.find(eq(AuditService.Filter.ALL), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));

        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sourceUrl").value("https://repo1.maven.org/maven2/org/example/lib.jar"))
                .andExpect(jsonPath("$.items[0].durationMs").value(250));
    }

    @Test
    void proxyFetchEntry_hidesCredentialsInTheSourceUrl() throws Exception {
        var entry = createAuditEntry("PROXY_FETCH", "maven-proxy", "anonymous", "org/example/lib.jar");
        entry.setSourceUrl("https://bob:s3cret@repo.example.com/org/example/lib.jar");
        when(auditService.find(eq(AuditService.Filter.ALL), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));

        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sourceUrl").value("https://repo.example.com/org/example/lib.jar"));
    }

    @Test
    void pagination_returnsContinuationToken() throws Exception {
        var entries = new PageImpl<>(
                List.of(createAuditEntry("DOWNLOAD", "maven-releases", "admin", "lib.jar")),
                org.springframework.data.domain.PageRequest.of(0, 50),
                100);

        when(auditService.find(eq(AuditService.Filter.ALL), any(Pageable.class))).thenReturn(entries);

        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.continuationToken").isNotEmpty())
                .andExpect(jsonPath("$.total").value(100));
    }

    private static AuditLogEntity createAuditEntry(String action, String repo, String user, String path) {
        var entity = new AuditLogEntity();
        entity.setId(1L);
        entity.setTimestamp(Instant.parse("2026-03-28T12:00:00Z"));
        entity.setUserId(user);
        entity.setAction(action);
        entity.setRepository(repo);
        entity.setPath(path);
        entity.setFormat("maven2");
        entity.setSize(1024L);
        entity.setIpAddress("192.168.1.1");
        return entity;
    }
}
