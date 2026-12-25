package ma.hdra.media.adapter.kafka;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

/**
 * Story 4.1: the thumbnail listener's own container factory, so its retry policy does not touch the fan-out listener
 * (which keeps Boot's default factory and error handler). Spring Kafka's default retries 9 times with no pause, which a
 * store blip burns through in milliseconds. Here a record whose store calls keep failing is tried 5 times, waiting 1 s,
 * 3 s, 9 s and 27 s between attempts (capped at 30 s), then skipped: its message stays PENDING and {@code GET
 * ?variant=thumb} falls back to the full image. Permanent failures never get here: they end as FAILED without
 * throwing.
 */
@Configuration(proxyBeanMethods = false)
class ThumbnailKafkaConfig {

    static final String CONTAINER_FACTORY = "mediaThumbnailsContainerFactory";

    static final int RETRIES = 4;
    static final long INITIAL_INTERVAL_MS = 1_000;
    static final double MULTIPLIER = 3.0;
    static final long MAX_INTERVAL_MS = 30_000;

    /** Built like Boot's default factory (same consumer properties), with only the error handler replaced. */
    @Bean(CONTAINER_FACTORY)
    ConcurrentKafkaListenerContainerFactory<Object, Object> mediaThumbnailsContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ObjectProvider<ConsumerFactory<Object, Object>> consumerFactory,
            ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>> listenerThreads) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
        configurer.configure(factory, consumerFactory.getObject());
        factory.setCommonErrorHandler(errorHandler());
        factory.setContainerCustomizer(listenerThreads); // Boot customizes its own factory only
        return factory;
    }

    static DefaultErrorHandler errorHandler() {
        return new DefaultErrorHandler(backOff());
    }

    static ExponentialBackOffWithMaxRetries backOff() {
        var backOff = new ExponentialBackOffWithMaxRetries(RETRIES);
        backOff.setInitialInterval(INITIAL_INTERVAL_MS);
        backOff.setMultiplier(MULTIPLIER);
        backOff.setMaxInterval(MAX_INTERVAL_MS);
        return backOff;
    }
}
