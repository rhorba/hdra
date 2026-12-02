package ma.hdra;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

/** The same images as compose.yaml, so tests see the infrastructure the app runs on locally. */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /** MongoDBContainer starts a single-node replica set (rs0), as compose does. */
    @Bean
    @ServiceConnection
    MongoDBContainer mongoContainer() {
        return new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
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

    /** Story 1.4: the app fails fast without HDRA_MASTER_KEY, so every test context gets a fresh random one. */
    @Bean
    DynamicPropertyRegistrar masterKey() {
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        var encoded = Base64.getEncoder().encodeToString(key);
        return registry -> registry.add("hdra.crypto.master-key", () -> encoded);
    }
}
