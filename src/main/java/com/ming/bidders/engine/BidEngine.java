package com.ming.bidders.engine;

import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

import org.apache.commons.collections4.CollectionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.ming.bidders.catalog.BidderCatalog;
import com.ming.bidders.engine.Selection.Skip;
import com.ming.bidders.metrics.BidderMetrics;
import com.ming.bidders.model.entity.Bidder;
import com.ming.bidders.model.openrtb.BidRequest;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bid flow for one request: resolve the bidder, simulate its latency, roll its bid rate once, select a
 * creative per imp, and map the picks to a response. Every path ends in {@link #finish}, which counts the outcome
 * and writes one JSON line to the BID_EVENTS logger.
 */
@Component
@RequiredArgsConstructor
public class BidEngine {

    private static final Logger BID_EVENTS = LoggerFactory.getLogger("BID_EVENTS");
    private static final JsonMapper JSON = JsonMapper.shared();

    private final BidderCatalog catalog;
    private final CreativeSelector selector;
    private final BidMapper bidMapper;
    private final BidderMetrics metrics;
    private final RandomGenerator random;
    private final Sleeper sleeper;

    public BidOutcome bid(String bidderKey, BidRequest request) {
        var found = catalog.bidder(bidderKey);
        if (found.isEmpty()) {
            return finish(bidderKey, request, null, new BidOutcome.UnknownBidder(), List.of());
        }
        var bidder = found.get();
        long latencyMs = simulateLatency(bidder);
        metrics.simulatedLatency(bidder.key(), latencyMs);
        if (random.nextDouble() >= bidder.bidRate()) {
            return finish(bidderKey, request, latencyMs, new BidOutcome.NoBid(NoBidReason.BID_RATE), List.of());
        }
        var creatives = catalog.creatives(bidder.id());
        var selections = CollectionUtils.emptyIfNull(request.imp()).stream()
                .filter(Objects::nonNull)
                .map(imp -> selector.select(imp, creatives))
                .toList();
        var picks = selections.stream().filter(Pick.class::isInstance).map(Pick.class::cast).toList();
        var skipped = selections.stream().filter(Skip.class::isInstance).map(Skip.class::cast).toList();
        if (picks.isEmpty()) {
            return finish(bidderKey, request, latencyMs, new BidOutcome.NoBid(NoBidReason.NO_MATCH), skipped);
        }
        picks.forEach(pick -> metrics.price(bidder.key(), pick.creative().priceCpm()));
        var outcome = new BidOutcome.Bid(bidMapper.toResponse(request, bidder, picks));
        return finish(bidderKey, request, latencyMs, outcome, skipped);
    }

    /** The one exit: count the outcome, log the event. latencyMs is null when the bidder is unknown. */
    private BidOutcome finish(String bidderKey, BidRequest request, Long latencyMs, BidOutcome outcome,
            List<Skip> skipped) {
        metrics.outcome(bidderKey, outcome);
        if (BID_EVENTS.isInfoEnabled()) {
            BID_EVENTS.info(JSON.writeValueAsString(BidEvent.of(bidderKey, request, latencyMs, outcome, skipped)));
        }
        return outcome;
    }

    long simulateLatency(Bidder bidder) {
        int jitter = Math.max(0, bidder.jitterMs());
        int offset = jitter == 0 ? 0 : random.nextInt(2 * jitter + 1) - jitter;
        long milliseconds = Math.max(0, (long) bidder.latencyMs() + offset);
        sleeper.sleep(milliseconds);
        return milliseconds;
    }
}
