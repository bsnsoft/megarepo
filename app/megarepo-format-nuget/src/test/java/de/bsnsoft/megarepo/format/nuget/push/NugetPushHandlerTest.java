package de.bsnsoft.megarepo.format.nuget.push;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.database.repository.ComponentJpaRepository;
import de.bsnsoft.megarepo.format.nuget.TestNupkgs;
import de.bsnsoft.megarepo.format.nuget.meta.NupkgReader;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.assets.ReplaceRule;
import de.bsnsoft.megarepo.repository.assets.StagedBlob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NugetPushHandlerTest {

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig REPO = new RepositoryConfig(
            REPO_ID, "nuget-hosted", "nuget", RepositoryType.HOSTED, true, "default", Map.of());

    @Mock
    private AssetStore assetStore;

    @Captor
    private ArgumentCaptor<AssetUpload> upload;

    private NugetPushHandler handler;

    @BeforeEach
    void setUp() {
        handler = new NugetPushHandler(
                assetStore, mock(ComponentJpaRepository.class), new NupkgReader(), new MultipartNupkgExtractor());
        lenient().when(assetStore.receive(any(), any(), any())).thenAnswer(call -> {
            var received = new ByteArrayOutputStream();
            call.getArgument(2, BlobContent.class).writeTo(received);
            StagedBlob staged = mock(StagedBlob.class);
            when(staged.open()).thenReturn(new ByteArrayInputStream(received.toByteArray()));
            return staged;
        });
        lenient().when(assetStore.store(upload.capture()))
                .thenAnswer(call -> new CreatedResponse(call.getArgument(0, AssetUpload.class).path(), Map.of()));
    }

    private FormatResponse storePackage(byte[] nupkg) {
        return handler.storePackage(REPO, BlobContent.of(nupkg), "admin", "127.0.0.1");
    }

    @Test
    void storePackage_createsLowercaseFlatContainerAssets() {
        byte[] nupkg = TestNupkgs.nupkg("My.Package", "1.0.0", "Test package");

        FormatResponse response = storePackage(nupkg);

        CreatedResponse created = assertInstanceOf(CreatedResponse.class, response);
        assertEquals("v3-flatcontainer/my.package/1.0.0/my.package.1.0.0.nupkg", created.path());

        assertEquals(
                List.of("v3-flatcontainer/my.package/1.0.0/my.package.1.0.0.nupkg",
                        "v3-flatcontainer/my.package/1.0.0/my.package.nuspec"),
                upload.getValue().paths());
    }

    @Test
    void storePackage_normalizesVersion() {
        byte[] nupkg = TestNupkgs.nupkg("Pkg", "1.0.0.0", "Revision dropped");

        FormatResponse response = storePackage(nupkg);

        CreatedResponse created = assertInstanceOf(CreatedResponse.class, response);
        assertEquals("v3-flatcontainer/pkg/1.0.0/pkg.1.0.0.nupkg", created.path());
    }

    @Test
    void storePackage_storesMetadataAsComponentAttributes() {
        byte[] nupkg = TestNupkgs.nupkgWithNuspec(
                "deps.nuspec", TestNupkgs.nuspecWithDependencies("Deps.Pkg", "2.0.0"));

        storePackage(nupkg);

        assertEquals("deps.pkg", upload.getValue().component().name());
        assertEquals("2.0.0", upload.getValue().component().version());
        Map<String, Object> attributes = upload.getValue().attributes().apply(Map.of("other", 1));
        assertEquals("Deps.Pkg", attributes.get("originalId"));
        assertTrue(attributes.get("dependencies").toString().contains("Newtonsoft.Json"));
        assertEquals(1, attributes.get("other"));
    }

    /** Whatever the write policy says. The manifest on its own, left over from a deleted package, may go. */
    @Test
    void storePackage_duplicateVersion_returns409() {
        storePackage(TestNupkgs.nupkg("Dup", "1.0.0", "Duplicate"));

        ReplaceRule rule = upload.getValue().replaceRule();
        ErrorResponse error = assertInstanceOf(
                ErrorResponse.class, rule.refuse(REPO, upload.getValue().paths().getFirst()).orElseThrow());
        assertEquals(409, error.statusCode());
        assertTrue(rule.refuse(REPO, upload.getValue().paths().getLast()).isEmpty());
    }

    @Test
    void storePackage_duplicateVersionThroughAGroup_namesTheGroup() {
        RepositoryConfig member = REPO.hiddenBehind("nuget-all");
        handler.storePackage(member, BlobContent.of(TestNupkgs.nupkg("Dup", "1.0.0", "Duplicate")), "admin", "127.0.0.1");

        FormatResponse refusal = upload.getValue().replaceRule()
                .refuse(member, upload.getValue().paths().getFirst()).orElseThrow();
        assertEquals("Package Dup 1.0.0 already exists in repository nuget-all", ((ErrorResponse) refusal).message());
    }

    @Test
    void storePackage_readOnlyRepository_receivesNothing() {
        var readOnly = new RepositoryConfig(
                REPO_ID, "nuget-hosted", "nuget", RepositoryType.HOSTED, true, "default",
                Map.of("storage", Map.of("writePolicy", "DENY")));

        FormatResponse response = handler.storePackage(
                readOnly, BlobContent.of(TestNupkgs.nupkg("A", "1.0.0", "")), "admin", "127.0.0.1");

        assertInstanceOf(FormatResponse.ErrorResponseWithHeaders.class, response);
        verifyNoInteractions(assetStore);
    }

    @Test
    void storePackage_invalidPackage_returns400() {
        FormatResponse response = storePackage("not a zip".getBytes());

        ErrorResponse error = assertInstanceOf(ErrorResponse.class, response);
        assertEquals(400, error.statusCode());
    }
}
