package ma.hdra.shared.ratelimit;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TokensInheritanceStrategy;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.SslOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Buckets in Redis through Bucket4j's compare-and-swap Lettuce proxy, on a connection of its own so the limiter's
 * short command timeout does not change anyone else's. Commands fail rather than queue while disconnected, so an
 * outage costs a fallback, not a stalled request.
 *
 * <p>The request path never connects and never takes a lock: {@link #start()} opens the connection in the background
 * at startup, and while there is none {@link #tryConsume} fails at once and asks for another background attempt, at
 * most every {@link #RECONNECT_EVERY}. Once open, Lettuce reconnects the connection by itself.
 */
class LettuceRemoteBuckets implements RemoteBuckets, AutoCloseable {

    static final Duration RECONNECT_EVERY = Duration.ofSeconds(5);

    /** Opening a connection (TCP, TLS, handshake) may take longer than a command: it is off the request path. */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

    /** A key lives until its bucket would be full again, plus this margin. */
    static final Duration KEY_TTL_MARGIN = Duration.ofSeconds(10);

    private static final RedisCodec<String, byte[]> CODEC = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE);

    private final RedisClient client;
    private final RedisURI uri;
    private final Duration commandTimeout;
    private final AtomicReference<ProxyManager<String>> buckets = new AtomicReference<>();
    private final AtomicReference<StatefulRedisConnection<String, byte[]>> connection = new AtomicReference<>();
    private final AtomicBoolean connecting = new AtomicBoolean();
    private final AtomicLong nextConnectAt = new AtomicLong(System.nanoTime());
    private volatile boolean closed;

    /**
     * @param sslOptions trust and key material for TLS, or {@code null} for the JDK defaults
     * @param commandTimeout how long one Redis command may take before the caller falls back
     */
    LettuceRemoteBuckets(RedisURI uri, SslOptions sslOptions, Duration commandTimeout) {
        uri.setTimeout(commandTimeout);
        this.uri = uri;
        this.commandTimeout = commandTimeout;
        this.client = RedisClient.create();
        var options = ClientOptions.builder()
                .socketOptions(
                        SocketOptions.builder().connectTimeout(CONNECT_TIMEOUT).build())
                .timeoutOptions(TimeoutOptions.enabled(commandTimeout))
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
        if (sslOptions != null) {
            options.sslOptions(sslOptions);
        }
        client.setOptions(options.build());
    }

    /** Opens the connection in the background (bean init), so the first requests usually find it ready. */
    void start() {
        connectInBackground();
    }

    boolean isConnected() {
        return buckets.get() != null;
    }

    @Override
    public ConsumptionProbe tryConsume(String key, BucketConfiguration configuration, long version) {
        var current = buckets.get();
        if (current == null) {
            connectInBackground();
            throw new IllegalStateException("no Redis rate-limit connection to " + uri.getHost() + ":" + uri.getPort());
        }
        return current.builder()
                .withImplicitConfigurationReplacement(version, TokensInheritanceStrategy.PROPORTIONALLY)
                .build(key, () -> configuration)
                .tryConsumeAndReturnRemaining(1);
    }

    /** One attempt in flight at a time, at most every {@link #RECONNECT_EVERY}; losers return at once. */
    private void connectInBackground() {
        if (closed || buckets.get() != null || !connecting.compareAndSet(false, true)) {
            return;
        }
        long now = System.nanoTime();
        if (now - nextConnectAt.get() < 0) {
            connecting.set(false);
            return;
        }
        nextConnectAt.set(now + RECONNECT_EVERY.toNanos());
        client.connectAsync(CODEC, uri).whenComplete((opened, failure) -> {
            if (failure == null) {
                if (closed) {
                    opened.closeAsync();
                } else {
                    connection.set(opened);
                    buckets.set(Bucket4jLettuce.casBasedBuilder(opened)
                            .expirationAfterWrite(
                                    ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(KEY_TTL_MARGIN))
                            .requestTimeout(commandTimeout)
                            .build());
                }
            }
            connecting.set(false);
        });
    }

    @Override
    public void close() {
        closed = true;
        var open = connection.getAndSet(null);
        if (open != null) {
            open.close();
        }
        client.shutdown();
    }
}
