package com.ming.bidders.engine;

import com.dslplatform.json.CompiledJson;

/**
 * What {@link CreativeSelector} decided for one imp: a {@link Pick}, or a {@link Skip} naming the first filter
 * that left no creative. The skip reason is what the BID_EVENTS log shows for an imp that got no bid.
 */
public sealed interface Selection permits Pick, Selection.Skip {

    @CompiledJson
    record Skip(String impid, SkipReason reason) implements Selection { }

    /** In filter order: the first one that empties the candidate list wins. */
    enum SkipReason {
        /** The imp offers neither banner nor video (e.g. native only). */
        NO_FORMAT,
        /** No creative of an offered format at the imp's exact size. */
        NO_SIZE,
        /** Size matches, but every video candidate breaks maxduration or mimes. */
        VIDEO_LIMITS,
        /** Every remaining candidate is priced under the floor. */
        BELOW_FLOOR
    }
}
