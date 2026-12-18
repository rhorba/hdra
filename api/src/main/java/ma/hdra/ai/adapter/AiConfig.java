package ma.hdra.ai.adapter;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import ma.hdra.ai.adapter.provider.ChatModelSummary;
import ma.hdra.ai.adapter.provider.EchoSummary;
import ma.hdra.ai.adapter.redis.RedisQuotaStore;
import ma.hdra.ai.application.AiProperties;
import ma.hdra.ai.application.AiSummaryPort;
import ma.hdra.ai.application.DailyQuota;
import ma.hdra.ai.application.ProviderGuard;
import ma.hdra.ai.application.SummaryService;
import ma.hdra.messaging.CatchUp;
import ma.hdra.shared.flags.FeatureFlags;
import ma.hdra.users.UserDirectory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Story 5.2 / ADR-6. {@code AI_PROVIDER} sets both {@code hdra.ai.provider} and {@code spring.ai.model.chat}: for
 * {@code ollama}, {@code anthropic} or {@code openai} Spring AI builds that one chat model and the summary uses it; for
 * {@code echo} no Spring AI auto-configuration matches, no chat model exists, and the offline {@link EchoSummary}
 * answers (tests and demos only). Any other value, or anthropic/openai without AI_API_KEY, fails startup. Building a chat model never calls the provider, so
 * the app starts with no provider reachable.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
class AiConfig {

    @Bean
    AiSummaryPort aiSummaryPort(
            AiProperties properties, ObjectProvider<ChatModel> chatModels, Environment environment) {
        if (properties.echo()) {
            return new EchoSummary();
        }
        requireApiKey(properties.provider(), environment);
        var model = chatModels.getIfUnique();
        if (model == null) {
            throw new IllegalStateException("AI_PROVIDER=" + properties.provider()
                    + " built no single chat model: use ollama, anthropic, openai or echo");
        }
        return new ChatModelSummary(model);
    }

    /**
     * A hosted provider without a key would only fail on the first summary; refuse to start instead. Ollama needs no
     * key; any other provider is refused in {@link #aiSummaryPort}.
     */
    static void requireApiKey(String provider, Environment environment) {
        String key = switch (provider) {
            case "anthropic" -> environment.getProperty("spring.ai.anthropic.api-key");
            case "openai" -> {
                var chatKey = environment.getProperty("spring.ai.openai.chat.api-key");
                yield chatKey == null || chatKey.isBlank()
                        ? environment.getProperty("spring.ai.openai.api-key")
                        : chatKey;
            }
            default -> null;
        };
        if (("anthropic".equals(provider) || "openai".equals(provider)) && (key == null || key.isBlank())) {
            throw new IllegalStateException(
                    "AI_PROVIDER=" + provider + " needs AI_API_KEY; set it, or use AI_PROVIDER=ollama (or echo)");
        }
    }

    /** Provider calls run here, one virtual thread each, so a timed-out call never holds a request thread. */
    @Bean(destroyMethod = "close")
    ExecutorService aiSummaryExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    SummaryService summaryService(
            CatchUp catchUp,
            FeatureFlags flags,
            UserDirectory users,
            StringRedisTemplate redis,
            AiSummaryPort port,
            AiProperties properties,
            @Qualifier("aiSummaryExecutor") ExecutorService executor,
            MeterRegistry meters) {
        var quota = new DailyQuota(new RedisQuotaStore(redis), properties.dailyLimit(), Clock.systemUTC());
        var guard = new ProviderGuard(properties, executor);
        return new SummaryService(catchUp, flags, users, quota, guard, port, properties, meters);
    }
}
