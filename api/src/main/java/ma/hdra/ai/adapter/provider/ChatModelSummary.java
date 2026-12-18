package ma.hdra.ai.adapter.provider;

import java.util.List;
import ma.hdra.ai.application.AiSummaryPort;
import ma.hdra.ai.application.SummaryPrompt;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * ADR-6: the summary from whichever Spring AI chat model {@code spring.ai.model.chat} built (Ollama, Anthropic or
 * OpenAI). Model, output tokens and temperature come from the provider's {@code spring.ai.*} settings. The system
 * prompt carries the rules; the user message is only the delimited transcript.
 */
public class ChatModelSummary implements AiSummaryPort {

    private final ChatModel model;

    public ChatModelSummary(ChatModel model) {
        this.model = model;
    }

    @Override
    public String summarise(List<TranscriptLine> transcript) {
        var prompt = new Prompt(
                new SystemMessage(SummaryPrompt.SYSTEM), new UserMessage(SummaryPrompt.transcript(transcript)));
        var response = model.call(prompt);
        if (response == null || response.getResult() == null) {
            throw new IllegalStateException("the model returned no result");
        }
        return response.getResult().getOutput().getText();
    }
}
