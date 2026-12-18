package ma.hdra.ai.application;

import java.util.List;

/**
 * ADR-6: the one way to a language model. The provider is chosen by configuration ({@code AI_PROVIDER}); callers see
 * neither Spring AI nor the provider.
 */
public interface AiSummaryPort {

    /** One transcript line: who said it (display name) and what (plain text). The text is never printed. */
    record TranscriptLine(String name, String text) {

        @Override
        public String toString() {
            return "TranscriptLine[name=" + name + ", text=" + text.length() + " chars]";
        }
    }

    /**
     * A short plain-text summary of {@code transcript} (oldest first, already sanitised and bounded).
     *
     * @throws RuntimeException when the provider fails; the caller answers "summary unavailable"
     */
    String summarise(List<TranscriptLine> transcript);
}
