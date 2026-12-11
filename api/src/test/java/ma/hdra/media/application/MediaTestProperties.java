package ma.hdra.media.application;

import java.time.Duration;
import java.util.List;

/** The security doc's limits, as application.yml sets them. */
final class MediaTestProperties {

    static final MediaProperties DEFAULTS = new MediaProperties(
            "hdra-media",
            "eu-west-3",
            "",
            "",
            false,
            false,
            5_242_880,
            List.of("image/jpeg", "image/png", "image/webp"),
            Duration.ofMinutes(10));

    private MediaTestProperties() {}
}
