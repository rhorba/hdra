package ma.hdra.shared.flags;

import java.util.List;

/** Where flags live. */
interface FlagStore {

    /** Every flag, as stored now. */
    List<FeatureFlag> findAll();

    /** Creates the flag, or replaces the one with its name. */
    void save(FeatureFlag flag);
}
