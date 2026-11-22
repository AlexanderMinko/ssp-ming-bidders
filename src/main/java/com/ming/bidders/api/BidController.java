package com.ming.bidders.api;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.ServerHttpObservationFilter;

import com.ming.bidders.engine.BidEngine;
import com.ming.bidders.engine.BidOutcome;
import com.ming.bidders.model.openrtb.BidRequest;
import com.ming.bidders.model.openrtb.BidResponse;

import io.micrometer.common.KeyValue;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

/**
 * One endpoint, many DSPs: {@code POST /bid/{bidderKey}}. 200 + BidResponse, 204 for any no-bid, 404 for an
 * unknown key (the exchange counts it as ERROR, so a config typo is loud rather than a silent no-bid).
 */
@RestController
@RequiredArgsConstructor
public class BidController {

    private static final String BIDDER_KEY = "bidder";

    private final BidEngine engine;

    @PostMapping(value = "/bid/{bidderKey}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<BidResponse> bid(@PathVariable String bidderKey, @RequestBody BidRequest request,
            HttpServletRequest servletRequest) {
        // The key on the server span only (high cardinality): it comes from the path, so an unknown key must not
        // become a metric label. The span name stays the route template.
        ServerHttpObservationFilter.findObservationContext(servletRequest)
                .ifPresent(context -> context.addHighCardinalityKeyValue(KeyValue.of(BIDDER_KEY, bidderKey)));
        return switch (engine.bid(bidderKey, request)) {
            case BidOutcome.Bid(var response) -> ResponseEntity.ok(response);
            case BidOutcome.NoBid _ -> ResponseEntity.noContent().build();
            case BidOutcome.UnknownBidder _ -> ResponseEntity.notFound().build();
        };
    }
}
