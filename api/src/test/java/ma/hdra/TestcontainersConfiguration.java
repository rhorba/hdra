package ma.hdra;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** The same images as compose.yaml, so tests see the infrastructure the app runs on locally. */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * A single-node replica set, as compose runs. Testcontainers 2 starts a standalone mongod unless asked, and a
     * standalone has no transactions (story 4.4 needs them).
     */
    @Bean
    @ServiceConnection
    MongoDBContainer mongoContainer() {
        return new MongoDBContainer(DockerImageName.parse("mongo:7.0")).withReplicaSet();
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
    }

    /** Story 4.1 / ADR-8: SeaweedFS's S3 API with compose's flags and local identity (tests run from {@code api/}). */
    @Bean
    GenericContainer<?> seaweedfsContainer() {
        return new GenericContainer<>(DockerImageName.parse("chrislusf/seaweedfs:4.57"))
                .withCommand(
                        "server",
                        "-dir=/data",
                        "-s3",
                        "-s3.port=8333",
                        "-s3.config=/etc/seaweedfs/s3.json",
                        "-master.volumeSizeLimitMB=64",
                        "-volume.max=0")
                .withCopyFileToContainer(
                        MountableFile.forHostPath(Path.of("..", "deploy", "seaweedfs", "s3.json")),
                        "/etc/seaweedfs/s3.json")
                .withExposedPorts(8333)
                .waitingFor(Wait.forHttp("/healthz").forPort(8333).withStartupTimeout(Duration.ofMinutes(2)));
    }

    /** The test JVM is both the API and the browser, so both endpoints are the mapped port. */
    @Bean
    DynamicPropertyRegistrar seaweedfsEndpoint(GenericContainer<?> seaweedfsContainer) {
        return registry -> {
            var url = "http://" + seaweedfsContainer.getHost() + ":" + seaweedfsContainer.getMappedPort(8333);
            registry.add("hdra.media.endpoint", () -> url);
            registry.add("hdra.media.public-endpoint", () -> url);
            registry.add("hdra.media.create-bucket", () -> "true");
            registry.add("hdra.media.local-identity", () -> "true");
        };
    }

    /** Story 1.4: the app fails fast without HDRA_MASTER_KEY, so every test context gets a fresh random one. */
    @Bean
    DynamicPropertyRegistrar masterKey() {
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        var encoded = Base64.getEncoder().encodeToString(key);
        return registry -> registry.add("hdra.crypto.master-key", () -> encoded);
    }
}
