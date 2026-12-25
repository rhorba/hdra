package ma.hdra.shared.kafka;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/**
 * Kafka consumers poll on platform threads. With {@code spring.threads.virtual.enabled} Boot gives them virtual ones,
 * and on Java 21 that can deadlock the JVM: a closing consumer enters the Kafka client's {@code AppInfoParser}, whose
 * methods are static and synchronized and log inside, so it pins its carrier while it waits for the log appender's
 * lock. Consumers closing together can pin every carrier; then no virtual thread runs again, and the next Kafka client
 * to be created waits for that monitor forever (seen in CI on 2026-12-25). There are only a few consumers and they live
 * as long as the app, so virtual threads gained them nothing.
 */
@Configuration(proxyBeanMethods = false)
class KafkaListenerThreadsConfig {

    /** Boot applies it to its default container factory; a factory of our own must set it itself. */
    @Bean
    ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>> platformListenerThreads() {
        return container ->
                container.getContainerProperties().setListenerTaskExecutor(new SimpleAsyncTaskExecutor("kafka-"));
    }
}
