package ma.hdra.shared.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/**
 * Story 6.3: traces are real traffic only (ported from Nuzul). Background work would otherwise bury the messages in
 * Tempo: Prometheus and the kubelet call {@code /actuator} every few seconds, every device pings Redis every 25 s, and
 * the Mongo driver traces every command, including startup migrations, key rewraps and receipt frames that run under
 * no observation. Dropped (no span and no observation metric):
 *
 * <ul>
 *   <li>requests to {@code /actuator/**} (probes, scrapes);
 *   <li>scheduled task runs ({@code tasks.scheduled.execution}): the nightly cleanup trigger;
 *   <li>a Mongo command or operation ({@code mongodb.*}) with no real observation around it: what is left of the
 *       above, plus the migrations, the key rewrap loop and anything else off the traced paths. Inside
 *       {@code ws.send}, a Kafka listener, {@code ws.push} or a REST request they are kept;
 *   <li>Spring Security's filter-chain observations under a dropped request (the actuator calls);
 *   <li>Lettuce (Redis) commands: route writes, presence pings and pub/sub would each be a separate root trace. Redis
 *       time still shows inside the caller's span.
 * </ul>
 *
 * A dropped observation stays in scope as a no-op, which is what "no real observation around it" checks. Spring
 * Batch's own job and step observations, if any, are kept: one trace per job per night is the cleanup's record.
 */
@Configuration(proxyBeanMethods = false)
class ObservationConfig {

    static final String SCHEDULED_TASK = "tasks.scheduled.execution";
    static final String MONGO_PREFIX = "mongodb.";
    static final String SECURITY_PREFIX = "spring.security.";
    static final String LETTUCE = "lettuce";

    @Bean
    ObservationPredicate trafficOnly(ObjectProvider<ObservationRegistry> registry) {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext request) {
                return !request.getCarrier().getRequestURI().startsWith("/actuator");
            }
            if (SCHEDULED_TASK.equals(name) || LETTUCE.equals(name)) {
                return false;
            }
            if (name.startsWith(MONGO_PREFIX)) {
                return underRealWork(registry, true);
            }
            if (name.startsWith(SECURITY_PREFIX)) {
                return underRealWork(registry, false);
            }
            return true;
        };
    }

    /**
     * Whether the observation in scope (the one the new observation would be a child of) is real work. A dropped one
     * sits in scope as a no-op ({@link Observation#isNoop()}); with none at all, {@code parentRequired} decides.
     */
    private static boolean underRealWork(ObjectProvider<ObservationRegistry> registry, boolean parentRequired) {
        Observation current = registry.getObject().getCurrentObservation();
        if (current == null) {
            return !parentRequired;
        }
        return !current.isNoop();
    }
}
