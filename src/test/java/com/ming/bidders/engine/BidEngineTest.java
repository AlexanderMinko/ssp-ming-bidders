package com.ming.bidders.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.slf4j.LoggerFactory;

import com.ming.bidders.catalog.BidderCatalog;
import com.ming.bidders.engine.Selection.Skip;
import com.ming.bidders.engine.Selection.SkipReason;
import com.ming.bidders.metrics.BidderMetrics;
import com.ming.bidders.model.entity.Bidder;
import com.ming.bidders.model.openrtb.Banner;
import com.ming.bidders.model.openrtb.BidRequest;
import com.ming.bidders.model.openrtb.Imp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BidEngineTest {

    private static final RandomGenerator ZERO = () -> 0L;   // nextDouble() == 0.0 → passes any bidRate > 0

    private final BidderCatalog catalog = mock(BidderCatalog.class);
    private final CreativeSelector selector = mock(CreativeSelector.class);
    private final List<Long> slept = new ArrayList<>();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Logger bidEvents = (Logger) LoggerFactory.getLogger("BID_EVENTS");
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void captureBidEvents() {
        logged.start();
        bidEvents.addAppender(logged);
    }

    @AfterEach
    void releaseBidEvents() {
        bidEvents.detachAppender(logged);
        bidEvents.setLevel(null);
    }

    /** The one BID_EVENTS line this test produced, parsed. */
    private JsonNode loggedEvent() {
        assertThat(logged.list).hasSize(1);
        return JsonMapper.shared().readTree(logged.list.get(0).getFormattedMessage());
    }

    private BidEngine engine(RandomGenerator random) {
        return engine(random, selector);
    }

    private BidEngine engine(RandomGenerator random, CreativeSelector creativeSelector) {
        return new BidEngine(catalog, creativeSelector, Mappers.getMapper(BidMapper.class),
                new BidderMetrics(registry), random, slept::add);
    }

    private void given(Bidder bidder) {
        when(catalog.bidder("alpha")).thenReturn(Optional.of(bidder));
        when(catalog.creatives(bidder.id())).thenReturn(List.of(TestData.bannerCreative("cr-1", 1.0)));
    }

    private void everyImpMatches() {
        when(selector.select(any(Imp.class), anyList())).thenAnswer(invocation ->
                new Pick(invocation.getArgument(0), TestData.bannerCreative("cr-1", 1.0)));
    }

    @Test
    void unknownBidderReturnsUnknown() {
        when(catalog.bidder("nope")).thenReturn(Optional.empty());

        assertThat(engine(ZERO).bid("nope", TestData.request(TestData.bannerImp("1"))))
                .isInstanceOf(BidOutcome.UnknownBidder.class);
        assertThat(registry.counter("bidders.requests", "bidder", "unknown", "outcome", "UNKNOWN", "reason", "none")
                .count()).isEqualTo(1.0);
        assertThat(slept).isEmpty();
    }

    @Test
    void bidRateZeroNeverBids() {
        given(TestData.bidder(0, 0, 0.0));
        everyImpMatches();

        assertThat(engine(ZERO).bid("alpha", TestData.request(TestData.bannerImp("1"))))
                .isEqualTo(new BidOutcome.NoBid(NoBidReason.BID_RATE));
    }

    @Test
    void bidRateOneAlwaysBids() {
        given(TestData.bidder(0, 0, 1.0));
        everyImpMatches();
        RandomGenerator almostOne = () -> -1L;   // nextDouble() just below 1.0

        assertThat(engine(almostOne).bid("alpha", TestData.request(TestData.bannerImp("1"))))
                .isInstanceOf(BidOutcome.Bid.class);
    }

    @Test
    void latencyIsSimulatedEvenWhenItExceedsTmax() {
        given(TestData.bidder(600, 0, 1.0));
        everyImpMatches();

        engine(ZERO).bid("alpha", new BidRequest("req-1", List.of(TestData.bannerImp("1")), 100));

        assertThat(slept).containsExactly(600L);
    }

    @Test
    void noMatchingCreativeReturnsNoMatch() {
        given(TestData.bidder(0, 0, 1.0));
        when(selector.select(any(Imp.class), anyList())).thenAnswer(invocation ->
                new Skip(invocation.<Imp>getArgument(0).id(), SkipReason.NO_SIZE));

        assertThat(engine(ZERO).bid("alpha", TestData.request(TestData.bannerImp("1"))))
                .isEqualTo(new BidOutcome.NoBid(NoBidReason.NO_MATCH));
    }

    @Test
    void bidsEveryMatchedImp() {
        given(TestData.bidder(0, 0, 1.0));
        everyImpMatches();

        var outcome = engine(ZERO).bid("alpha", TestData.request(TestData.bannerImp("1"), TestData.bannerImp("2")));

        assertThat(outcome).isInstanceOfSatisfying(BidOutcome.Bid.class,
                bid -> assertThat(bid.response().seatbid().get(0).bid()).hasSize(2));
        assertThat(registry.counter("bidders.requests", "bidder", "alpha", "outcome", "BID", "reason", "none")
                .count()).isEqualTo(1.0);
    }

    @Test
    void nullImpEntriesAreSkipped() {
        // Real selector: a mocked one never sees the null (any(Imp.class) does not match null).
        given(TestData.bidder(0, 0, 1.0));
        var engine = engine(ZERO, new CreativeSelector(ZERO));

        var mixed = engine.bid("alpha", new BidRequest("req-1", Arrays.asList(null, TestData.bannerImp("2")), 300));
        var onlyNull = engine.bid("alpha", new BidRequest("req-1", Arrays.asList((Imp) null), 300));

        assertThat(mixed).isInstanceOfSatisfying(BidOutcome.Bid.class,
                bid -> assertThat(bid.response().seatbid().get(0).bid()).extracting("impid").containsExactly("2"));
        assertThat(onlyNull).isEqualTo(new BidOutcome.NoBid(NoBidReason.NO_MATCH));
    }

    @Test
    void emptyImpListReturnsNoMatch() {
        given(TestData.bidder(0, 0, 1.0));

        assertThat(engine(ZERO).bid("alpha", new BidRequest("req-1", List.of(), 300)))
                .isEqualTo(new BidOutcome.NoBid(NoBidReason.NO_MATCH));
        assertThat(engine(ZERO).bid("alpha", new BidRequest("req-1", null, 300)))
                .isEqualTo(new BidOutcome.NoBid(NoBidReason.NO_MATCH));
    }

    // --- BID_EVENTS log -----------------------------------------------------------------------------------------

    @Test
    void bidLogsWhatCameInWhatWasSentAndWhatWasSkipped() {
        given(TestData.bidder(0, 0, 1.0));   // one 300x250 banner at 1.00 CPM
        var engine = engine(ZERO, new CreativeSelector(ZERO));
        var tooSmall = new Imp("2", new Banner(320, 50), null, null, "USD");
        var tooCheap = new Imp("3", new Banner(300, 250), null, 5.0, "USD");

        engine.bid("alpha", TestData.request(TestData.bannerImp("1"), tooSmall, tooCheap));

        var event = loggedEvent();
        assertThat(event.get("requestId").asString()).isEqualTo("req-1");
        assertThat(event.get("bidder").asString()).isEqualTo("alpha");
        assertThat(event.get("tmax").asInt()).isEqualTo(300);
        assertThat(event.get("latencyMs").asLong()).isZero();
        assertThat(event.get("imps").get(0).get("banner").asString()).isEqualTo("300x250");
        assertThat(event.get("imps").get(2).get("floor").asDouble()).isEqualTo(5.0);
        assertThat(event.get("outcome").asString()).isEqualTo("BID");
        assertThat(event.has("reason")).isFalse();
        assertThat(event.get("bids")).hasSize(1);
        assertThat(event.get("bids").get(0).get("impid").asString()).isEqualTo("1");
        assertThat(event.get("bids").get(0).get("crid").asString()).isEqualTo("cr-1");
        assertThat(event.get("bids").get(0).get("price").asDouble()).isEqualTo(1.0);
        assertThat(event.get("skipped").toString())
                .isEqualTo("[{\"impid\":\"2\",\"reason\":\"NO_SIZE\"},{\"impid\":\"3\",\"reason\":\"BELOW_FLOOR\"}]");
    }

    @Test
    void noMatchLogsEverySkippedImp() {
        given(TestData.bidder(0, 0, 1.0));
        var engine = engine(ZERO, new CreativeSelector(ZERO));
        var nativeOnly = new Imp("1", null, null, null, "USD");

        engine.bid("alpha", TestData.request(nativeOnly));

        var event = loggedEvent();
        assertThat(event.get("outcome").asString()).isEqualTo("NO_BID");
        assertThat(event.get("reason").asString()).isEqualTo("NO_MATCH");
        assertThat(event.get("bids")).isEmpty();
        assertThat(event.get("skipped").toString()).isEqualTo("[{\"impid\":\"1\",\"reason\":\"NO_FORMAT\"}]");
    }

    @Test
    void bidRateNoBidLogsTheReason() {
        given(TestData.bidder(0, 0, 0.0));

        engine(ZERO).bid("alpha", TestData.request(TestData.bannerImp("1")));

        var event = loggedEvent();
        assertThat(event.get("outcome").asString()).isEqualTo("NO_BID");
        assertThat(event.get("reason").asString()).isEqualTo("BID_RATE");
        assertThat(event.get("skipped")).isEmpty();
    }

    @Test
    void unknownBidderLogsWithoutLatency() {
        when(catalog.bidder("nope")).thenReturn(Optional.empty());

        engine(ZERO).bid("nope", TestData.request(TestData.bannerImp("1")));

        var event = loggedEvent();
        assertThat(event.get("bidder").asString()).isEqualTo("nope");
        assertThat(event.get("outcome").asString()).isEqualTo("UNKNOWN");
        assertThat(event.get("reason").asString()).isEqualTo("UNKNOWN_BIDDER");
        assertThat(event.has("latencyMs")).isFalse();
    }

    @Test
    void bidEventsOffLogsNothing() {
        bidEvents.setLevel(Level.OFF);
        given(TestData.bidder(0, 0, 1.0));
        everyImpMatches();

        engine(ZERO).bid("alpha", TestData.request(TestData.bannerImp("1")));

        assertThat(logged.list).isEmpty();
    }

    // --- simulateLatency ---------------------------------------------------------------------------------------

    @Test
    void latencySleepsWithinJitterBounds() {
        var engine = engine(new Random(7));

        IntStream.range(0, 500).forEach(round -> engine.simulateLatency(TestData.bidder(30, 10, 1.0)));

        assertThat(slept).allSatisfy(milliseconds -> assertThat(milliseconds).isBetween(20L, 40L));
        assertThat(slept).contains(20L, 40L);   // both ends of the range are reachable
    }

    @Test
    void negativeLatencyClampsToZero() {
        RandomGenerator minimum = () -> 0L;   // nextInt(bound) == 0 → the lowest offset, -jitter

        long milliseconds = engine(minimum).simulateLatency(TestData.bidder(5, 50, 1.0));

        assertThat(milliseconds).isZero();
        assertThat(slept).containsExactly(0L);
    }

    @Test
    void zeroJitterSleepsExactLatency() {
        assertThat(engine(new Random(7)).simulateLatency(TestData.bidder(30, 0, 1.0))).isEqualTo(30L);
    }
}
