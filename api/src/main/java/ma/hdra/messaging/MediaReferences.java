package ma.hdra.messaging;

import java.util.Collection;
import java.util.Set;

/**
 * Story 5.3, public API for the orphan media sweep: which store keys a message still points at. A message deleted for
 * everyone has lost its {@code media}, so its image counts as unreferenced.
 */
public interface MediaReferences {

    /** The members of {@code keys} that some message's {@code media.key} equals. At most 1000 keys per call. */
    Set<String> referenced(Collection<String> keys);
}
