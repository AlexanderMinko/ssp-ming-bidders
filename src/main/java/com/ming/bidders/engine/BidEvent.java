package com.ming.bidders.engine;

import java.util.List;
import java.util.Objects;

import org.apache.commons.collections4.CollectionUtils;

import com.dslplatform.json.CompiledJson;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.ming.bidders.engine.Selection.Skip;
import com.ming.bidders.model.openrtb.BidRequest;
import com.ming.bidders.model.openrtb.BidResponse;
import com.ming.bidders.model.openrtb.Imp;

/**
 * One BID_EVENTS log line per bid request: what came in ({@code imps}), what the bidder did ({@code outcome},
 * {@code reason}), what it sent ({@code bids}) and which imps got no bid and why ({@code skipped}).
 * {@code outcome} uses the same values as the {@code bidders.requests} metric. Logged as {@code kv("bid", event)} on one
 * INFO line (BidEngine#finish), serialized by dsl-json: the Jackson annotations do not apply to the log line, so null
 * fields are written and the order is the record's own.
 */
@CompiledJson
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"requestId", "bidder", "tmax", "latencyMs", "imps", "outcome", "reason", "bids", "skipped"})
public record BidEvent(
        String requestId,
        String bidder,
        Integer tmax,
        Long latencyMs,
        List<ImpEvent> imps,
        String outcome,
        String reason,
        List<SentBid> bids,
        List<Skip> skipped) {

    static final String UNKNOWN_BIDDER = "UNKNOWN_BIDDER";

    /** The imp as the bidder read it. Sizes print as {@code WxH}; a missing format is left out. */
    @CompiledJson
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"id", "banner", "video", "maxduration", "mimes", "floor"})
    public record ImpEvent(String id, String banner, String video, Integer maxduration, List<String> mimes,
            Double floor) { }

    @CompiledJson
    public record SentBid(String impid, String crid, double price) { }

    static BidEvent of(String bidderKey, BidRequest request, Long latencyMs, BidOutcome outcome, List<Skip> skipped) {
        var imps = CollectionUtils.emptyIfNull(request.imp()).stream()
                .filter(Objects::nonNull)
                .map(BidEvent::impEvent)
                .toList();
        return switch (outcome) {
            case BidOutcome.Bid(var response) -> new BidEvent(request.id(), bidderKey, request.tmax(), latencyMs,
                    imps, "BID", null, sentBids(response), skipped);
            case BidOutcome.NoBid(var noBidReason) -> new BidEvent(request.id(), bidderKey, request.tmax(),
                    latencyMs, imps, "NO_BID", noBidReason.name(), List.of(), skipped);
            case BidOutcome.UnknownBidder _ -> new BidEvent(request.id(), bidderKey, request.tmax(), latencyMs,
                    imps, "UNKNOWN", UNKNOWN_BIDDER, List.of(), skipped);
        };
    }

    private static ImpEvent impEvent(Imp imp) {
        var banner = imp.banner();
        var video = imp.video();
        return new ImpEvent(imp.id(),
                Objects.isNull(banner) ? null : size(banner.w(), banner.h()),
                Objects.isNull(video) ? null : size(video.w(), video.h()),
                Objects.isNull(video) ? null : video.maxduration(),
                Objects.isNull(video) ? null : video.mimes(),
                imp.bidfloor());
    }

    private static String size(Integer width, Integer height) {
        return Objects.toString(width, "?") + "x" + Objects.toString(height, "?");
    }

    private static List<SentBid> sentBids(BidResponse response) {
        return CollectionUtils.emptyIfNull(response.seatbid()).stream()
                .flatMap(seat -> CollectionUtils.emptyIfNull(seat.bid()).stream())
                .map(bid -> new SentBid(bid.impid(), bid.crid(), bid.price()))
                .toList();
    }
}
