package ma.hdra.gateway.adapter.ws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.json.JsonMapper;

/** This node listens on its own {@code hdra:node:{id}} channel and pushes what arrives (ADR-4). */
@Configuration(proxyBeanMethods = false)
class NodeChannelConfig {

    private static final Logger log = LoggerFactory.getLogger(NodeChannelConfig.class);

    @Bean
    RedisMessageListenerContainer nodeChannel(
            RedisConnectionFactory connections, RouteTable routes, LocalPush push, JsonMapper json) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        container.addMessageListener(
                (message, pattern) -> {
                    try {
                        push.push(json.readValue(message.getBody(), NodePayload.class));
                    } catch (RuntimeException e) {
                        // Never the payload: it holds ciphertext. The client's gap repair covers the lost push.
                        log.warn("node payload dropped: {}", e.getClass().getSimpleName());
                    }
                },
                new ChannelTopic(RedisLiveDelivery.channel(routes.nodeId())));
        return container;
    }
}
