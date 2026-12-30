package de.bsnsoft.megarepo.app.license;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.database.repository.AuditLogJpaRepository;
import de.bsnsoft.megarepo.storage.file.BlobStoreDirectories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The key that signs real licenses is not in this repository, and neither is a license signed with it:
 * anybody could use that one. So the signature is tested with a key of the test, and what follows
 * from a valid license with one that {@link #givenAValidLicense} declares valid.
 */
@ExtendWith(MockitoExtension.class)
class LicenseServiceTest {

    /** As tools/license-signer/sign-license.sh writes it. Signed with a key that is no longer in use. */
    private static final String LICENSE = """
            {
              "company": "ACME Corp",
              "email": "admin@example.com",
              "issuedAt": "2026-04-01",
              "licenseId": "lic-test-0001",
              "signature": "aqBmvwM3rPEuuaEB2wgiaG71GVi5SQz+6sU9SwfV7GRJIdFFBXAn8nPDbhgzF5XfK47K5IOgsNjV644pf7z3pMH93foPcQWHyLK+XbLmw660jjXgfgUv4iz1B2n2PCEAOH3Bbzkq/QUhIpzL7GfERrAGkKFHlmEs+g8bKiySZGP2W7MUZ0tWBtldV8J/VokL/hRFDXi2i5EzyQ7vEXOdji72OOVqlegUZcUOaDDKeRomUBFFEupnJzzAI7Vb9L7GoWSTdbkco1DnVhtDN/mOfWld5CXBQLys6g89raFVz7q7OYpJDIsT+Z3eeLFwQipLthNy4Ydc2W/45RfS9jwO5w=="
            }
            """;

    @Mock
    private AuditLogJpaRepository auditLogJpaRepository;

    @TempDir
    Path tempDir;

    private LicenseService licenseService;

    @BeforeEach
    void setUp() {
        licenseService = service(tempDir.resolve("megarepo.license").toString());
    }

    private LicenseService service(String licensePath) {
        var directories = new BlobStoreDirectories("data", tempDir);
        return spy(new LicenseService(auditLogJpaRepository, new ObjectMapper(), directories, licensePath));
    }

    private static void givenAValidLicense(LicenseService service) {
        doReturn(new LicenseInfo("ACME Corp", "admin@example.com", "2026-04-01", "2027-04-01", "lic-test-0001", true))
                .when(service).parseLicense(any());
    }

    /** The working directory of a container is not on a volume, and may be read-only. */
    @Test
    void uploadLicense_withoutASetting_savesInTheDataDirectory() throws IOException {
        var service = service("");
        givenAValidLicense(service);
        service.uploadLicense(LICENSE.getBytes(StandardCharsets.UTF_8));

        assertTrue(Files.exists(tempDir.resolve("data/megarepo.license")));
        assertFalse(Files.exists(tempDir.resolve("megarepo.license")));
    }

    @Test
    void loadLicense_fromWhereEarlierVersionsStoredIt() throws IOException {
        Files.writeString(tempDir.resolve("megarepo.license"), LICENSE);
        var service = service("");
        givenAValidLicense(service);
        service.loadLicense();
        assertTrue(service.isLicensed());

        service.removeLicense();
        service.loadLicense();

        assertFalse(service.isLicensed());
    }

    @Test
    void loadLicense_prefersTheOneInTheDataDirectory() throws IOException {
        Files.writeString(tempDir.resolve("megarepo.license"), "the old one");
        Files.createDirectories(tempDir.resolve("data"));
        Files.writeString(tempDir.resolve("data/megarepo.license"), "the new one");
        var service = service("");
        givenAValidLicense(service);

        service.loadLicense();

        verify(service).parseLicense("the new one".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parseLicense_readsTheFields_andRefusesTheSignatureOfAnotherKey() {
        var license = licenseService.parseLicense(LICENSE.getBytes(StandardCharsets.UTF_8));

        assertEquals("ACME Corp", license.company());
        assertEquals("admin@example.com", license.email());
        assertEquals("2026-04-01", license.issuedAt());
        assertEquals("lic-test-0001", license.licenseId());
        assertFalse(license.valid());
    }

    /** The text and the algorithm are those of tools/license-signer/sign-license.sh. */
    @Test
    void signature_isAcceptedForExactlyWhatWasSigned() throws Exception {
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        var signed = "ACME Corp|admin@example.com|2026-04-01|2027-04-01|lic-test-0001";
        signer.update(signed.getBytes(StandardCharsets.UTF_8));
        var signature = Base64.getEncoder().encodeToString(signer.sign());

        assertEquals(Boolean.TRUE, isSigned(signed, signature, pair.getPublic()));
        assertEquals(Boolean.FALSE, isSigned(signed.replace("2027", "2099"), signature, pair.getPublic()));
        assertEquals(Boolean.FALSE, isSigned(signed, signature, keys.generateKeyPair().getPublic()));
        assertEquals(Boolean.FALSE, isSigned(signed, "no signature", pair.getPublic()));
    }

    private Boolean isSigned(String data, String signature, PublicKey key) {
        return ReflectionTestUtils.invokeMethod(licenseService, "verifySignature", data, signature, key);
    }

    @Test
    void parseLicense_tamperedData_returnsInvalidLicense() {
        var tampered = LICENSE.replace("ACME Corp", "Hacker Corp");
        var license = licenseService.parseLicense(tampered.getBytes(StandardCharsets.UTF_8));

        assertFalse(license.valid());
    }

    @Test
    void parseLicense_malformedJson_returnsInvalidLicense() {
        var license = licenseService.parseLicense("not json".getBytes(StandardCharsets.UTF_8));

        assertFalse(license.valid());
    }

    @Test
    void parseLicense_missingFields_returnsInvalidLicense() {
        var partial = """
                {
                  "company": "Test",
                  "email": "test@test.com"
                }
                """;
        var license = licenseService.parseLicense(partial.getBytes(StandardCharsets.UTF_8));

        assertFalse(license.valid());
    }

    @Test
    void loadLicense_fileExists_loadsSuccessfully() throws IOException {
        var licensePath = tempDir.resolve("megarepo.license");
        Files.writeString(licensePath, LICENSE);

        var service = service(licensePath.toString());
        givenAValidLicense(service);
        service.loadLicense();

        assertTrue(service.isLicensed());
        assertTrue(service.getLicenseInfo().isPresent());
        assertEquals("ACME Corp", service.getLicenseInfo().get().company());
    }

    @Test
    void loadLicense_invalidFile_remainsUnlicensed() throws IOException {
        Files.writeString(tempDir.resolve("megarepo.license"), LICENSE);

        licenseService.loadLicense();

        assertFalse(licenseService.isLicensed());
        assertTrue(licenseService.getLicenseInfo().isEmpty());
    }

    @Test
    void loadLicense_noFile_remainsUnlicensed() {
        licenseService.loadLicense();

        assertFalse(licenseService.isLicensed());
        assertTrue(licenseService.getLicenseInfo().isEmpty());
    }

    @Test
    void uploadLicense_validContent_savesAndCaches() throws IOException {
        givenAValidLicense(licenseService);
        var content = LICENSE.getBytes(StandardCharsets.UTF_8);
        var license = licenseService.uploadLicense(content);

        assertTrue(license.valid());
        assertEquals("ACME Corp", license.company());
        assertTrue(licenseService.isLicensed());
        assertTrue(Files.exists(tempDir.resolve("megarepo.license")));
    }

    @Test
    void uploadLicense_invalidContent_throwsException() {
        var content = "{ \"company\": \"Evil\" }".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class, () -> licenseService.uploadLicense(content));
        assertFalse(licenseService.isLicensed());
        assertFalse(Files.exists(tempDir.resolve("megarepo.license")));
    }

    @Test
    void removeLicense_clearsCacheAndDeletesFile() throws IOException {
        givenAValidLicense(licenseService);
        var content = LICENSE.getBytes(StandardCharsets.UTF_8);
        licenseService.uploadLicense(content);
        assertTrue(licenseService.isLicensed());

        licenseService.removeLicense();

        assertFalse(licenseService.isLicensed());
        assertFalse(Files.exists(tempDir.resolve("megarepo.license")));
    }

    @Test
    void getActiveUserCount_delegatesToRepository() {
        when(auditLogJpaRepository.countDistinctActiveUsers(any(Instant.class))).thenReturn(42);

        assertEquals(42, licenseService.getActiveUserCount());
    }

    @Test
    void requiresLicense_underLimit_returnsFalse() {
        when(auditLogJpaRepository.countDistinctActiveUsers(any(Instant.class))).thenReturn(30);

        assertFalse(licenseService.requiresLicense());
    }

    @Test
    void requiresLicense_overLimitAndUnlicensed_returnsTrue() {
        when(auditLogJpaRepository.countDistinctActiveUsers(any(Instant.class))).thenReturn(55);

        assertTrue(licenseService.requiresLicense());
    }

    @Test
    void requiresLicense_overLimitButLicensed_returnsFalse() throws IOException {
        givenAValidLicense(licenseService);
        licenseService.uploadLicense(LICENSE.getBytes(StandardCharsets.UTF_8));
        when(auditLogJpaRepository.countDistinctActiveUsers(any(Instant.class))).thenReturn(55);

        assertFalse(licenseService.requiresLicense());
    }
}
