package ma.hdra.shared.flags;

import java.util.List;

/** Where flags live. */
@FunctionalInterface
interface FlagStore {

    /** Every flag, as stored now. */
    List<FeatureFlag> findAll();
}
