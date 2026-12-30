package de.bsnsoft.megarepo.format.npm.publish;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.format.npm.registry.NpmDistTags;
import de.bsnsoft.megarepo.format.npm.registry.NpmHostedPackages;
import de.bsnsoft.megarepo.format.npm.registry.NpmPackageMaintenance;
import de.bsnsoft.megarepo.format.npm.scope.ScopedPackageResolver;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarball;
import de.bsnsoft.megarepo.format.npm.upload.NpmTarballReader;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import de.bsnsoft.megarepo.repository.assets.StagedBlob;
import de.bsnsoft.megarepo.repository.firewall.UploadBlockedException;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NpmPublishHandlerTest {

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final RepositoryConfig REPO_CONFIG = new RepositoryConfig(
            REPO_ID, "npm-hosted", "npm", RepositoryType.HOSTED, true, "default", Map.of());

    @Mock
    private AssetStore assetStore;

    @Mock
    private HttpServletRequest request;

    @Mock
    private NpmHostedPackages packages;

    @Mock
    private NpmDistTags distTags;

    @Mock
    private NpmPackageMaintenance maintenance;

    @Captor
    private ArgumentCaptor<List<AssetUpload>> uploads;

    private final List<String> received = new ArrayList<>();
    private final List<StagedBlob> tarballs = new ArrayList<>();
    private NpmPublishHandler handler;

    @BeforeEach
    void setUp() {
        handler = new NpmPublishHandler(
                assetStore, new ScopedPackageResolver(), packages, distTags, maintenance, new NpmTarballReader());
        lenient().when(assetStore.receive(eq(REPO_CONFIG), eq("application/gzip"), any())).thenAnswer(call -> {
            var content = new ByteArrayOutputStream();
            try {
                call.getArgument(2, BlobContent.class).writeTo(content);
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to store blob", e);
            }
            received.add(content.toString(StandardCharsets.UTF_8));
            StagedBlob tarball = mock(StagedBlob.class);
            lenient().when(tarball.open()).thenReturn(new ByteArrayInputStream(content.toByteArray()));
            tarballs.add(tarball);
            return tarball;
        });
        lenient().when(assetStore.store(uploads.capture(), any()))
                .thenReturn(new CreatedResponse("the tarball", Map.of()));
    }

    /** Everything is stored that was received, and nothing is left behind if it was not recorded. */
    @AfterEach
    void everyTarballIsClosed() {
        tarballs.forEach(tarball -> verify(tarball).close());
    }

    private FormatResponse publish(String packageName, String body) throws IOException {
        when(request.getInputStream()).thenReturn(createServletInputStream(body.getBytes(StandardCharsets.UTF_8)));
        return handler.handlePublish(REPO_CONFIG, packageName, request);
    }

    private static String attachment(String filename, String content) {
        return "\"%s\": {\"content_type\": \"x\", \"data\": \"%s\", \"length\": 1}".formatted(
                filename, Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static String version(String name, String version) {
        return "\"%2$s\": {\"name\": \"%1$s\", \"version\": \"%2$s\", \"description\": \"A test\"}"
                .formatted(name, version);
    }

    @Test
    void handlePublish_unscopedPackage_storesTheTarballWithTheManifest() throws IOException {
        var response = publish("my-package", "{\"versions\": {%s}, \"_attachments\": {%s}}".formatted(
                version("my-package", "1.0.0"), attachment("my-package-1.0.0.tgz", "the content")));

        assertEquals("my-package", assertInstanceOf(CreatedResponse.class, response).path());
        assertEquals(List.of("the content"), received);
        AssetUpload upload = uploads.getValue().getFirst();
        assertEquals("-/my-package-1.0.0.tgz", upload.path());
        assertEquals("my-package", upload.component().name());
        assertEquals("1.0.0", upload.component().version());
        Map<String, Object> attributes = upload.attributes().apply(Map.of("manifestError", "old", "other", 1));
        assertEquals("A test", attributes.get("description"));
        assertEquals("A test", ((Map<?, ?>) attributes.get("manifest")).get("description"));
        assertEquals(1, attributes.get("other"));
        assertFalse(attributes.containsKey("manifestError"));
    }

    @Test
    void handlePublish_scopedPackage_createsWithNamespace() throws IOException {
        publish("@myorg/utils", "{\"versions\": {%s}, \"_attachments\": {%s}}".formatted(
                version("@myorg/utils", "2.0.0"), attachment("@myorg/utils-2.0.0.tgz", "x")));

        AssetUpload upload = uploads.getValue().getFirst();
        assertEquals("@myorg/utils/-/utils-2.0.0.tgz", upload.path());
        assertEquals("@myorg", upload.component().namespace());
        assertEquals("utils", upload.component().name());
    }

    /** They used to be stored one after the other, so the first ones stayed if a later one failed. */
    @Test
    void handlePublish_severalVersions_areStoredTogetherWithTheirTags() throws IOException {
        publish("pkg", "{\"dist-tags\": {\"beta\": \"2.0.0\"}, \"versions\": {%s, %s}, \"_attachments\": {%s, %s}}"
                .formatted(version("pkg", "1.0.0"), version("pkg", "2.0.0"),
                        attachment("pkg-2.0.0.tgz", "two"), attachment("pkg-1.0.0.tgz", "one")));

        assertEquals(List.of("two", "one"), received);
        assertEquals(List.of("-/pkg-1.0.0.tgz", "-/pkg-2.0.0.tgz"),
                uploads.getValue().stream().map(AssetUpload::path).toList());
        ArgumentCaptor<Consumer<List<UUID>>> afterwards = ArgumentCaptor.captor();
        verify(assetStore).store(any(), afterwards.capture());
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        afterwards.getValue().accept(List.of(one, two));
        verify(distTags).afterPublish(
                REPO_ID, "pkg", List.of(), Map.of("1.0.0", one, "2.0.0", two), Map.of("beta", "2.0.0"));
    }

    /** No client does this, but a JSON object has no order. */
    @Test
    void handlePublish_attachmentsBeforeVersions() throws IOException {
        var response = publish("pkg", "{\"_attachments\": {%s}, \"versions\": {%s}}".formatted(
                attachment("pkg-1.0.0.tgz", "x"), version("pkg", "1.0.0")));

        assertInstanceOf(CreatedResponse.class, response);
        assertEquals(List.of("x"), received);
    }

    @Test
    void handlePublish_refusedVersion_isNotReceived_andCanStillBeRead() throws IOException {
        var refusal = new ErrorResponse(400, "already there");
        when(assetStore.refusal(any())).thenReturn(Optional.of(refusal));

        assertSame(refusal, publish("pkg", "{\"versions\": {%s}, \"_attachments\": {%s}}".formatted(
                version("pkg", "1.0.0"), attachment("pkg-1.0.0.tgz", "x".repeat(100_000)))));

        assertTrue(received.isEmpty());
        assertTrue(request.getInputStream().readAllBytes().length > 0, "the router reads the rest");
    }

    @Test
    void handlePublish_blockedByTheFirewall_isNotReceived_andCanStillBeRead() throws IOException {
        var blocked = mock(UploadBlockedException.class);
        doThrow(blocked).when(assetStore).askFirewall(any());

        assertSame(blocked, assertThrows(UploadBlockedException.class,
                () -> publish("pkg", "{\"versions\": {%s}, \"_attachments\": {%s}}".formatted(
                        version("pkg", "1.0.0"), attachment("pkg-1.0.0.tgz", "x".repeat(100_000))))));

        assertTrue(received.isEmpty());
        assertTrue(request.getInputStream().readAllBytes().length > 0, "the router reads the rest");
    }

    @Test
    void handlePublish_brokenAttachments_areRefused() throws IOException {
        String versions = "\"versions\": {" + version("pkg", "1.0.0") + "}";

        assertBadRequest("missing 'data'", publish("pkg",
                "{" + versions + ", \"_attachments\": {\"pkg-1.0.0.tgz\": {\"length\": 1}}}"));
        assertBadRequest("missing 'data'", publish("pkg",
                "{" + versions + ", \"_attachments\": {\"pkg-1.0.0.tgz\": \"eA==\"}}"));
        assertBadRequest("Invalid base64 data for attachment: pkg-1.0.0.tgz", publish("pkg",
                "{" + versions + ", \"_attachments\": {\"pkg-1.0.0.tgz\": {\"data\": \"e?==\"}}}"));
        assertBadRequest("Unexpected end-of-input", publish("pkg",
                "{" + versions + ", \"_attachments\": {\"pkg-1.0.0.tgz\": {\"data\": \"eAAAAA"));
        assertBadRequest("Unexpected end-of-input", publish("pkg",
                "{" + versions + ", \"_attachments\": {\"pkg-1.0.0.tgz\": {\"data\": \"eA==\"}"));

        verify(assetStore, never()).store(any(), any());
    }

    private static void assertBadRequest(String message, FormatResponse response) {
        ErrorResponse error = assertInstanceOf(ErrorResponse.class, response);
        assertEquals(400, error.statusCode());
        assertTrue(error.message().contains(message), error.message());
    }

    /** A full disk is not the fault of the client, which used to be told that its payload is invalid. */
    @Test
    void handlePublish_storageFails_isNotABadRequest() {
        when(assetStore.receive(any(), any(), any()))
                .thenThrow(new UncheckedIOException(new IOException("No space left on device")));

        assertThrows(UncheckedIOException.class,
                () -> publish("pkg", "{\"versions\": {%s}, \"_attachments\": {%s}}".formatted(
                        version("pkg", "1.0.0"), attachment("pkg-1.0.0.tgz", "x"))));
    }

    @Test
    void publishTarball_storesTheContentUnderNameAndVersion() {
        var manifest = new ObjectMapper().createObjectNode().put("name", "pkg").put("version", "1.0.0");

        handler.publishTarball(REPO_CONFIG, "pkg", "1.0.0", manifest, new NpmTarball(new byte[0], true, false),
                BlobContent.of(new byte[1]), "alice", "ip");

        AssetUpload upload = uploads.getValue().getFirst();
        assertEquals("-/pkg-1.0.0.tgz", upload.path());
        Map<?, ?> stored = (Map<?, ?>) upload.attributes().apply(Map.of()).get("manifest");
        assertEquals(true, stored.get("_hasShrinkwrap"));
    }

    @Test
    void handlePublish_invalidJson_returnsError() throws IOException {
        when(request.getInputStream()).thenReturn(createServletInputStream("not-valid-json".getBytes()));

        var response = handler.handlePublish(REPO_CONFIG, "bad-pkg", request);

        assertInstanceOf(ErrorResponse.class, response);
        assertEquals(400, ((ErrorResponse) response).statusCode());
    }

    @Test
    void handlePublish_missingVersions_returnsError() throws IOException {
        String json = """
                {
                    "name": "bad-pkg",
                    "_attachments": {}
                }
                """;
        when(request.getInputStream()).thenReturn(createServletInputStream(json.getBytes()));

        var response = handler.handlePublish(REPO_CONFIG, "bad-pkg", request);

        assertInstanceOf(ErrorResponse.class, response);
        assertEquals(400, ((ErrorResponse) response).statusCode());
    }

    @Test
    void handlePublish_withoutAttachments_isAChangeToTheDocument() throws IOException {
        String json = """
                {
                    "name": "pkg",
                    "versions": {
                        "1.0.0": {"name": "pkg", "version": "1.0.0", "deprecated": "no"}
                    }
                }
                """;
        when(request.getInputStream()).thenReturn(createServletInputStream(json.getBytes()));
        var expected = new CreatedResponse("pkg", Map.of());
        when(maintenance.updateDocument(eq(REPO_CONFIG), eq("pkg"), any())).thenReturn(expected);

        assertSame(expected, handler.handlePublish(REPO_CONFIG, "pkg", request));
    }

    @Test
    void handlePublish_invalidDistTag_storesNothing() throws IOException {
        String json = """
                {
                    "name": "pkg",
                    "dist-tags": {"1.0": "1.0.0"},
                    "versions": {"1.0.0": {"name": "pkg", "version": "1.0.0"}},
                    "_attachments": {"pkg-1.0.0.tgz": {"data": "eA=="}}
                }
                """;
        when(request.getInputStream()).thenReturn(createServletInputStream(json.getBytes()));

        var response = handler.handlePublish(REPO_CONFIG, "pkg", request);

        assertEquals(400, assertInstanceOf(ErrorResponse.class, response).statusCode());
        verifyNoInteractions(assetStore);
    }

    @Test
    void handlePublish_emptyAttachments_isAChangeToTheDocument() throws IOException {
        var expected = new CreatedResponse("pkg", Map.of());
        when(maintenance.updateDocument(eq(REPO_CONFIG), eq("pkg"), any())).thenReturn(expected);

        assertSame(expected, publish("pkg",
                "{\"_attachments\": {}, \"versions\": {%s}}".formatted(version("pkg", "1.0.0"))));
        verifyNoInteractions(assetStore);
    }

    private ServletInputStream createServletInputStream(byte[] data) {
        ByteArrayInputStream byteStream = new ByteArrayInputStream(data);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return byteStream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                // no-op
            }

            @Override
            public int read() {
                return byteStream.read();
            }
        };
    }
}
