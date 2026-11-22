package com.ming.bidders.engine;

import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

import org.apache.commons.collections4.CollectionUtils;
import org.springframework.stereotype.Component;

import com.ming.bidders.engine.Selection.Skip;
import com.ming.bidders.engine.Selection.SkipReason;
import com.ming.bidders.model.entity.Creative;
import com.ming.bidders.model.openrtb.Imp;
import com.ming.bidders.model.openrtb.Video;

import lombok.RequiredArgsConstructor;

/**
 * Picks a creative for one imp the way a DSP would, one filter at a time: the imp must offer a format, a creative
 * must match an offered format at its exact size, a video creative must respect maxduration and mimes, and the
 * price must be at or above the floor. Then a random pick among the survivors. A multi-format imp (banner + video)
 * considers both. When a filter empties the list, the result is a {@link Skip} naming that filter.
 */
@Component
@RequiredArgsConstructor
public class CreativeSelector {

    private final RandomGenerator random;

    public Selection select(Imp imp, List<Creative> creatives) {
        if (Objects.isNull(imp.banner()) && Objects.isNull(imp.video())) {
            return new Skip(imp.id(), SkipReason.NO_FORMAT);
        }
        var sized = creatives.stream().filter(creative -> sizeMatches(imp, creative)).toList();
        if (sized.isEmpty()) {
            return new Skip(imp.id(), SkipReason.NO_SIZE);
        }
        var playable = sized.stream().filter(creative -> videoLimitsMatch(imp, creative)).toList();
        if (playable.isEmpty()) {
            return new Skip(imp.id(), SkipReason.VIDEO_LIMITS);
        }
        double floor = Objects.requireNonNullElse(imp.bidfloor(), 0.0);
        var priced = playable.stream().filter(creative -> creative.priceCpm() >= floor).toList();
        if (priced.isEmpty()) {
            return new Skip(imp.id(), SkipReason.BELOW_FLOOR);
        }
        return new Pick(imp, priced.get(random.nextInt(priced.size())));
    }

    private static boolean sizeMatches(Imp imp, Creative creative) {
        return switch (creative.format()) {
            case BANNER -> Objects.nonNull(imp.banner())
                    && sizeMatches(imp.banner().w(), imp.banner().h(), creative);
            case VIDEO -> Objects.nonNull(imp.video())
                    && sizeMatches(imp.video().w(), imp.video().h(), creative);
        };
    }

    private static boolean sizeMatches(Integer width, Integer height, Creative creative) {
        return Objects.nonNull(width) && Objects.nonNull(height)
                && width == creative.w() && height == creative.h();
    }

    /** Banners have no player limits. Only reached after sizeMatches, so a video creative implies imp.video(). */
    private static boolean videoLimitsMatch(Imp imp, Creative creative) {
        return switch (creative.format()) {
            case BANNER -> true;
            case VIDEO -> videoLimitsMatch(imp.video(), creative);
        };
    }

    private static boolean videoLimitsMatch(Video video, Creative creative) {
        if (Objects.isNull(creative.video())) {
            return false;
        }
        boolean durationOk = Objects.isNull(video.maxduration())
                || creative.video().durationSec() <= video.maxduration();
        boolean mimeOk = CollectionUtils.isEmpty(video.mimes())
                || CollectionUtils.containsAny(video.mimes(), CollectionUtils.emptyIfNull(creative.video().mimes()));
        return durationOk && mimeOk;
    }
}
