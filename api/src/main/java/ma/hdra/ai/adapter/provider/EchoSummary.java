package ma.hdra.ai.adapter.provider;

import java.util.List;
import ma.hdra.ai.application.AiSummaryPort;
import ma.hdra.ai.application.AiSummaryPort.TranscriptLine;

/**
 * Story 5.2, {@code AI_PROVIDER=echo}: TEST AND DEMO ONLY. Calls no model and needs no network or key; the answer
 * depends only on how many lines there are and who wrote them ("Echo summary of 3 messages from Amina, Youssef."), never
 * on what they say, so end-to-end tests can assert it exactly.
 */
public class EchoSummary implements AiSummaryPort {

    @Override
    public String summarise(List<TranscriptLine> transcript) {
        var names = transcript.stream().map(TranscriptLine::name).distinct().toList();
        return "Echo summary of " + transcript.size() + (transcript.size() == 1 ? " message" : " messages") + " from "
                + String.join(", ", names) + ".";
    }
}
