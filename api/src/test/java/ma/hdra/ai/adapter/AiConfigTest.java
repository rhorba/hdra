package ma.hdra.ai.adapter;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Story 5.2: a hosted provider without an API key refuses to start, with a message that says what to set. */
class AiConfigTest {

    @Test
    void anthropicOrOpenAiWithoutAKeyRefusesToStart() {
        for (var provider : new String[] {"anthropic", "openai"}) {
            var blank = new MockEnvironment()
                    .withProperty("spring.ai.anthropic.api-key", " ")
                    .withProperty("spring.ai.openai.api-key", "");
            assertThatThrownBy(() -> AiConfig.requireApiKey(provider, blank))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("AI_PROVIDER=" + provider
                            + " needs AI_API_KEY; set it, or use AI_PROVIDER=ollama (or echo)");
            assertThatThrownBy(() -> AiConfig.requireApiKey(provider, new MockEnvironment()))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aKeyOrAProviderThatNeedsNoneStarts() {
        var keys = new MockEnvironment()
                .withProperty("spring.ai.anthropic.api-key", "sk-ant-test")
                .withProperty("spring.ai.openai.api-key", "sk-test");

        assertThatCode(() -> AiConfig.requireApiKey("anthropic", keys)).doesNotThrowAnyException();
        assertThatCode(() -> AiConfig.requireApiKey("openai", keys)).doesNotThrowAnyException();
        assertThatCode(() -> AiConfig.requireApiKey(
                        "openai", new MockEnvironment().withProperty("spring.ai.openai.chat.api-key", "sk-chat")))
                .doesNotThrowAnyException();
        assertThatCode(() -> AiConfig.requireApiKey("ollama", new MockEnvironment()))
                .doesNotThrowAnyException();
    }
}
