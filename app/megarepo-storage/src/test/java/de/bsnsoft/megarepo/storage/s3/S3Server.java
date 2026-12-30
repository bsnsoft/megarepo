package de.bsnsoft.megarepo.storage.s3;

import com.github.dockerjava.api.model.Volume;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Servers that speak S3, each of them written independently of the others, with an empty bucket. */
enum S3Server {

    /** Apache-2.0 */
    SEAWEEDFS("chrislusf/seaweedfs:4.59", 8333) {
        @Override
        void configure(GenericContainer<?> container) {
            container.withCopyToContainer(Transferable.of("""
                            {"identities": [{"name": "root", "actions": ["Admin", "Read", "List", "Tagging", "Write"],
                              "credentials": [{"accessKey": "%s", "secretKey": "%s"}]}]}
                            """.formatted(ACCESS_KEY, SECRET_KEY)), "/etc/s3.json")
                    .withCommand("server", "-dir=/data", "-ip.bind=0.0.0.0", "-volume.max=0",
                            "-master.volumeSizeLimitMB=256", "-s3", "-s3.config=/etc/s3.json");
        }
    },

    /** AGPL-3.0 */
    GARAGE("dxflrs/garage:v2.6.0", 3900) {
        @Override
        void configure(GenericContainer<?> container) {
            container.withCopyToContainer(Transferable.of("""
                            metadata_dir = "/var/lib/garage/meta"
                            data_dir = "/var/lib/garage/data"
                            db_engine = "sqlite"
                            replication_factor = 1
                            rpc_bind_addr = "127.0.0.1:3901"
                            rpc_secret = "%s"
                            [s3_api]
                            s3_region = "%s"
                            api_bind_addr = "0.0.0.0:3900"
                            """.formatted("0123456789abcdef".repeat(4), REGION)), "/etc/garage.toml")
                    .withEnv("GARAGE_ALLOW_WORLD_READABLE_SECRETS", "true")
                    .withCommand("/garage", "server", "--single-node")
                    .waitingFor(Wait.forLogMessage(".*S3 API server listening.*", 1));
        }

        /** It accepts no other keys than those it has made. */
        @Override
        Map<String, String> login(GenericContainer<?> container) throws Exception {
            String key = container.execInContainer("/garage", "key", "create", "root").getStdout();
            container.execInContainer("/garage", "bucket", "create", BUCKET);
            container.execInContainer(
                    "/garage", "bucket", "allow", "--read", "--write", "--owner", BUCKET, "--key", "root");
            return Map.of("accessKeyId", value(key, "Key ID"), "secretAccessKey", value(key, "Secret key"));
        }

        private static String value(String text, String name) {
            Matcher line = Pattern.compile(name + ":\\s*(\\S+)").matcher(text);
            if (!line.find()) {
                throw new IllegalStateException("No " + name + " in: " + text);
            }
            return line.group(1);
        }
    },

    /** Apache-2.0 */
    VERSITYGW("versity/versitygw:v1.12.0", 7070) {
        @Override
        void configure(GenericContainer<?> container) {
            container.withEnv("ROOT_ACCESS_KEY", ACCESS_KEY).withEnv("ROOT_SECRET_KEY", SECRET_KEY)
                    .withCreateContainerCmdModifier(create -> create.withVolumes(new Volume("/data"), new Volume("/iam")))
                    .withCommand("--region", REGION, "--iam-dir", "/iam", "posix", "/data");
        }
    };

    static final String BUCKET = "megarepo";
    static final String REGION = "eu-test-1";
    private static final String ACCESS_KEY = "ENVIRONMENTTEST0001";
    private static final String SECRET_KEY = "environment-test-root-secret-0001";

    private final String image;
    private final int port;

    S3Server(String image, int port) {
        this.image = image;
        this.port = port;
    }

    abstract void configure(GenericContainer<?> container);

    Map<String, String> login(GenericContainer<?> container) throws Exception {
        return Map.of("accessKeyId", ACCESS_KEY, "secretAccessKey", SECRET_KEY);
    }

    GenericContainer<?> container() {
        var container = new GenericContainer<>(DockerImageName.parse(image)).withExposedPorts(port);
        configure(container);
        return container;
    }

    /** How a blob store reaches the server in this container. */
    Map<String, Object> settings(GenericContainer<?> container) throws Exception {
        Map<String, Object> settings = new HashMap<>(login(container));
        settings.put("endpoint", "http://" + container.getHost() + ":" + container.getMappedPort(port));
        settings.put("bucket", BUCKET);
        settings.put("region", REGION);
        return settings;
    }
}
