package com.ming.bidders.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.ming.bidders.engine.Selection.Skip;
import com.ming.bidders.engine.Selection.SkipReason;
import com.ming.bidders.model.entity.Creative;
import com.ming.bidders.model.entity.CreativeFormat;
import com.ming.bidders.model.entity.VideoSpec;
import com.ming.bidders.model.openrtb.Banner;
import com.ming.bidders.model.openrtb.Imp;
import com.ming.bidders.model.openrtb.Video;

class CreativeSelectorTest {

    /** nextLong() == 0 → nextInt(n) == 0: always the first survivor. */
    private static final RandomGenerator FIRST = () -> 0L;

    private final CreativeSelector selector = new CreativeSelector(FIRST);

    private static Creative banner(String crid, int width, int height, double price) {
        return new Creative(crid, "b-1", crid, CreativeFormat.BANNER, width, height, price,
                List.of("adv.example"), List.of("IAB1"), "<div/>", null);
    }

    private static Creative video(String crid, int width, int height, double price, int durationSec,
            List<String> mimes) {
        return new Creative(crid, "b-1", crid, CreativeFormat.VIDEO, width, height, price,
                List.of("adv.example"), List.of("IAB1"), "<VAST/>", new VideoSpec(durationSec, mimes));
    }

    private static Imp bannerImp(Integer width, Integer height, Double floor) {
        return new Imp("imp-1", new Banner(width, height), null, floor, "USD");
    }

    private static Imp videoImp(List<String> mimes, Integer maxduration) {
        return new Imp("imp-1", null, new Video(320, 480, mimes, maxduration), null, "USD");
    }

    private static Skip skip(SkipReason reason) {
        return new Skip("imp-1", reason);
    }

    @Test
    void matchesBannerBySize() {
        var creatives = List.of(banner("a", 300, 250, 1.0));

        assertThat(selector.select(bannerImp(300, 250, null), creatives))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.creative().crid()).isEqualTo("a"));
        assertThat(selector.select(bannerImp(320, 50, null), creatives)).isEqualTo(skip(SkipReason.NO_SIZE));
    }

    @Test
    void bannerImpNeverMatchesVideoCreative() {
        var creatives = List.of(video("v", 300, 250, 5.0, 15, List.of("video/mp4")));

        assertThat(selector.select(bannerImp(300, 250, null), creatives)).isEqualTo(skip(SkipReason.NO_SIZE));
    }

    @Test
    void nativeOnlyImpIsNoFormat() {
        var nativeImp = new Imp("imp-1", null, null, null, "USD");

        assertThat(selector.select(nativeImp, List.of(banner("a", 300, 250, 1.0))))
                .isEqualTo(skip(SkipReason.NO_FORMAT));
    }

    @Test
    void bannerWithoutSizeIsNoSize() {
        assertThat(selector.select(bannerImp(null, null, null), List.of(banner("a", 300, 250, 1.0))))
                .isEqualTo(skip(SkipReason.NO_SIZE));
    }

    @Test
    void emptyCatalogIsNoSize() {
        assertThat(selector.select(bannerImp(300, 250, null), List.of())).isEqualTo(skip(SkipReason.NO_SIZE));
    }

    @Test
    void floorFiltersCheaperCreatives() {
        var creatives = List.of(banner("cheap", 300, 250, 0.40), banner("rich", 300, 250, 1.50));

        assertThat(selector.select(bannerImp(300, 250, 1.0), creatives))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.creative().crid()).isEqualTo("rich"));
    }

    @Test
    void floorAboveEveryPriceIsBelowFloor() {
        var creatives = List.of(banner("cheap", 300, 250, 0.40));

        assertThat(selector.select(bannerImp(300, 250, 1.0), creatives)).isEqualTo(skip(SkipReason.BELOW_FLOOR));
    }

    @Test
    void nullAndZeroFloorBehaveTheSame() {
        var creatives = List.of(banner("cheap", 300, 250, 0.40));

        assertThat(selector.select(bannerImp(300, 250, null), creatives)).isInstanceOf(Pick.class);
        assertThat(selector.select(bannerImp(300, 250, 0.0), creatives)).isInstanceOf(Pick.class);
    }

    @Test
    void videoRespectsMaxDurationAndMimes() {
        var creatives = List.of(video("v", 320, 480, 5.0, 15, List.of("video/mp4")));

        assertThat(selector.select(videoImp(null, 10), creatives)).isEqualTo(skip(SkipReason.VIDEO_LIMITS));
        assertThat(selector.select(videoImp(List.of("video/webm"), null), creatives))
                .isEqualTo(skip(SkipReason.VIDEO_LIMITS));
        assertThat(selector.select(videoImp(null, null), creatives)).isInstanceOf(Pick.class);
        assertThat(selector.select(videoImp(List.of("video/webm", "video/mp4"), 30), creatives))
                .isInstanceOf(Pick.class);
    }

    @Test
    void videoLimitsAreCheckedBeforeTheFloor() {
        var imp = new Imp("imp-1", null, new Video(320, 480, null, 10), 50.0, "USD");

        assertThat(selector.select(imp, List.of(video("v", 320, 480, 5.0, 15, List.of("video/mp4")))))
                .isEqualTo(skip(SkipReason.VIDEO_LIMITS));
    }

    @Test
    void multiFormatImpConsidersBothFormats() {
        var both = new Imp("imp-1", new Banner(300, 250), new Video(320, 480, List.of("video/mp4"), 30), null, "USD");

        // banner size has no creative, the video does → the video wins
        assertThat(selector.select(both, List.of(video("v", 320, 480, 5.0, 15, List.of("video/mp4")))))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.creative().crid()).isEqualTo("v"));
        // and the banner still matches when it is the one with a creative
        assertThat(selector.select(both, List.of(banner("b", 300, 250, 1.0))))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.creative().crid()).isEqualTo("b"));
    }

    @Test
    void multiFormatImpKeepsTheBannerWhenTheVideoBreaksLimits() {
        var both = new Imp("imp-1", new Banner(300, 250), new Video(320, 480, null, 10), null, "USD");
        var creatives = List.of(banner("b", 300, 250, 1.0), video("v", 320, 480, 5.0, 15, List.of("video/mp4")));

        assertThat(selector.select(both, creatives))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.creative().crid()).isEqualTo("b"));
    }

    @Test
    void pickCarriesTheImp() {
        var imp = bannerImp(300, 250, null);

        assertThat(selector.select(imp, List.of(banner("a", 300, 250, 1.0))))
                .isInstanceOfSatisfying(Pick.class, pick -> assertThat(pick.imp()).isSameAs(imp));
    }

    @Test
    void picksRandomlyAmongSurvivors() {
        var seeded = new CreativeSelector(new Random(1));
        var creatives = List.of(banner("x", 300, 250, 1.0), banner("y", 300, 250, 1.0));
        var picked = new HashSet<String>();

        IntStream.range(0, 200).forEach(round -> {
            if (seeded.select(bannerImp(300, 250, null), creatives) instanceof Pick pick) {
                picked.add(pick.creative().crid());
            }
        });

        assertThat(picked).containsExactlyInAnyOrder("x", "y");
    }
}
