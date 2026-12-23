package ma.hdra.gateway.adapter.ws;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;

/**
 * Story 6.3: the current trace as a W3C {@code traceparent}, for the Redis node channel, which has no headers: it rides
 * in {@link NodePayload}. Only the trace and span ids and the sampled flag; no baggage, so nothing about the users.
 */
class TraceParents {

    static final String TRACEPARENT = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;

    TraceParents(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** @return the current span's {@code traceparent}, or {@code null} outside any trace */
    String current() {
        var span = tracer.currentSpan();
        if (span == null || span.isNoop()) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }
}
