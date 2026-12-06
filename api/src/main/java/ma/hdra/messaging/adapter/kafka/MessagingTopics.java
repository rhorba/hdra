package ma.hdra.messaging.adapter.kafka;

import ma.hdra.messaging.MessageStored;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Creates {@link MessageStored#TOPIC} on startup if missing; partitions bound fan-out parallelism (ADR-4). */
@Configuration(proxyBeanMethods = false)
class MessagingTopics {

    @Bean
    NewTopic chatMessagesTopic(
            @Value("${hdra.kafka.partitions:6}") int partitions, @Value("${hdra.kafka.replicas:1}") short replicas) {
        return TopicBuilder.name(MessageStored.TOPIC)
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }
}
