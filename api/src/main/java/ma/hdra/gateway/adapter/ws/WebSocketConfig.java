package ma.hdra.gateway.adapter.ws;

import jakarta.servlet.ServletContext;
import jakarta.websocket.server.ServerContainer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.ServletContextAware;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** ADR-2: raw WebSocket on {@code /ws}, no STOMP, no SockJS. */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
@EnableConfigurationProperties(GatewayProperties.class)
class WebSocketConfig implements WebSocketConfigurer, ServletContextAware {

    /**
     * The protocol is text only: any binary frame closes the socket. Tomcat allocates this buffer in full for every
     * socket, so 16 KB here cost 32 MB of heap at 2 000 idle sockets (story 6.4).
     */
    private static final int MAX_BINARY_BYTES = 1024;

    private final GatewayHandler handler;
    private final GatewayProperties properties;

    WebSocketConfig(GatewayHandler handler, GatewayProperties properties) {
        this.handler = handler;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws")
                .setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
    }

    /**
     * The container refuses text frames over 16 KB (binary: 1 KB) with close code 1009 before any parsing happens. Done here rather
     * than with {@code ServletServerContainerFactoryBean}, which fails the context when there is no real container
     * (MockMvc tests); with no container there are no sockets to limit.
     */
    @Override
    public void setServletContext(ServletContext servletContext) {
        if (servletContext.getAttribute(ServerContainer.class.getName()) instanceof ServerContainer container) {
            container.setDefaultMaxTextMessageBufferSize(FrameCodec.MAX_FRAME_BYTES);
            container.setDefaultMaxBinaryMessageBufferSize(MAX_BINARY_BYTES);
            container.setDefaultMaxSessionIdleTimeout(properties.idleTimeout().toMillis());
        }
    }
}
