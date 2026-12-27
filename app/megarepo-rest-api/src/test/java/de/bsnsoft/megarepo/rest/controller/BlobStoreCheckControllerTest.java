package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.repository.assets.BlobDeletions.Waiting;
import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck;
import de.bsnsoft.megarepo.repository.assets.BlobStoreCheck.Finding;
import de.bsnsoft.megarepo.repository.assets.BlobStoreReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BlobStoreCheckControllerTest {

    @Test
    @DisplayName("says how many orphaned files there are, how large they are, and that they are still there")
    void findings() throws Exception {
        var check = mock(BlobStoreCheck.class);
        when(check.findings()).thenReturn(List.of(
                new Finding("default", Instant.parse("2027-01-03T05:00:00Z"),
                        new BlobStoreReport(100, 5000, 3, 700, List.of("vol-01/chap-002/abc"), false, null, 1,
                                2, 50, 1, 9, List.of("backup.tar")),
                        new Waiting(4, 800)),
                new Finding("new", null, null, new Waiting(0, 0))));
        var mvc = MockMvcBuilders.standaloneSetup(new BlobStoreCheckController(check)).build();

        mvc.perform(get("/api/v1/admin/blob-store-checks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].blobStore").value("default"))
                .andExpect(jsonPath("$[0].report.orphanedBlobs").value(3))
                .andExpect(jsonPath("$[0].report.orphanedBytes").value(700))
                .andExpect(jsonPath("$[0].report.orphanedBlobsRemoved").value(false))
                .andExpect(jsonPath("$[0].report.assetsWithoutContent").value(1))
                .andExpect(jsonPath("$[0].waiting.bytes").value(800))
                .andExpect(jsonPath("$[1].checkedAt").isEmpty());
    }
}
