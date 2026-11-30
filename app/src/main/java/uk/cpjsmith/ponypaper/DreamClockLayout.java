package uk.cpjsmith.ponypaper;

import android.content.SharedPreferences;

/**
 * Per-orientation size and anchor for {@link DreamClock}. Portrait and
 * landscape are separate because the built-in type fractions already differ
 * (18% of the short side vs 30%).
 *
 * <p>Size is a percent of those fractions. 100 keeps today's type size.
 * Anchors are physical canvas edges (left is the left of the surface), with
 * {@link #ANCHOR_UPPER_CENTER} matching the old rest point at half the width
 * and 42% of the height. Edge anchors hug the text block in by
 * {@link #EDGE_MARGIN_FRACTION} of the short side so a corner clock clears
 * the cutout and the gesture bar.
 */
final class DreamClockLayout {

    static final String PREF_ANCHOR_PORTRAIT = "pref_dream_clock_anchor_portrait";
    static final String PREF_ANCHOR_LANDSCAPE = "pref_dream_clock_anchor_landscape";
    static final String PREF_SCALE_PORTRAIT = "pref_dream_clock_scale_portrait";
    static final String PREF_SCALE_LANDSCAPE = "pref_dream_clock_scale_landscape";

    static final String ANCHOR_UPPER_CENTER = "upper_center";
    static final int DEFAULT_SCALE_PERCENT = 100;

    /** Inset for top, bottom, left, and right anchors, as a fraction of the short side. */
    static final float EDGE_MARGIN_FRACTION = 0.08f;
    /**
     * Closest the drifted ink may sit to the canvas edge. Smaller than the
     * anchor margin so a centred clock keeps its full drift, and an edge
     * clock still has a little room to move.
     */
    static final float DRIFT_PAD_FRACTION = 0.02f;
    /** Vertical rest of {@link #ANCHOR_UPPER_CENTER}, as a fraction of height. */
    static final float UPPER_CENTER_Y = 0.42f;

    private static final String[] ANCHORS = {
            "top_left", "top_center", "top_right",
            ANCHOR_UPPER_CENTER,
            "middle_left", "middle_center", "middle_right",
            "bottom_left", "bottom_center", "bottom_right",
    };

    private DreamClockLayout() {}

    static boolean isLayoutKey(String key) {
        return PREF_ANCHOR_PORTRAIT.equals(key)
                || PREF_ANCHOR_LANDSCAPE.equals(key)
                || PREF_SCALE_PORTRAIT.equals(key)
                || PREF_SCALE_LANDSCAPE.equals(key);
    }

    /** Landscape when the dream canvas is wider than it is tall. */
    static boolean isLandscape(int width, int height) {
        return width > height;
    }

    static String anchor(SharedPreferences prefs, int width, int height) {
        if (prefs == null) return ANCHOR_UPPER_CENTER;
        String key = isLandscape(width, height) ? PREF_ANCHOR_LANDSCAPE : PREF_ANCHOR_PORTRAIT;
        return knownAnchor(prefs.getString(key, ANCHOR_UPPER_CENTER));
    }

    static int scalePercent(SharedPreferences prefs, int width, int height) {
        if (prefs == null) return DEFAULT_SCALE_PERCENT;
        String key = isLandscape(width, height) ? PREF_SCALE_LANDSCAPE : PREF_SCALE_PORTRAIT;
        return knownScale(prefs.getString(key, Integer.toString(DEFAULT_SCALE_PERCENT)));
    }

    /**
     * Horizontal rest for the centre of the text block.
     * {@code blockWidth} is the wider of the time and date lines.
     */
    static float restCx(int width, int height, String anchor, float blockWidth) {
        float margin = margin(width, height);
        if (isLeft(anchor)) return margin + blockWidth * 0.5f;
        if (isRight(anchor)) return width - margin - blockWidth * 0.5f;
        return width * 0.5f;
    }

    /**
     * Vertical rest for the time's optical centre. {@code topExtent} is the
     * distance from that centre up to the top of the time; {@code bottomExtent}
     * is the distance down to the bottom of the date, or of the time when the
     * date is hidden.
     */
    static float restCy(int width, int height, String anchor,
            float topExtent, float bottomExtent) {
        float margin = margin(width, height);
        if (isTop(anchor)) return margin + topExtent;
        if (isBottom(anchor)) return height - margin - bottomExtent;
        if (isMiddle(anchor)) return height * 0.5f;
        return height * UPPER_CENTER_Y;
    }

    /**
     * One axis of the drift path. Clamps the rest point into {@code [min, max]}
     * and shrinks {@code fullAmplitude} so the whole swing stays inside that
     * range. {@code signedUnit} is the phase in {@code [-1, 1]}.
     */
    static float placeAxis(float rest, float min, float max,
            float signedUnit, float fullAmplitude) {
        float clamped = clampRest(rest, min, max);
        float room = max - min;
        if (room <= 0f || fullAmplitude <= 0f) return clamped;
        float slack = Math.min(clamped - min, max - clamped);
        float amplitude = slack > 0f ? Math.min(fullAmplitude, slack) : 0f;
        return clamped + signedUnit * amplitude;
    }

    static float margin(int width, int height) {
        return Math.min(width, height) * EDGE_MARGIN_FRACTION;
    }

    static float driftPad(int width, int height) {
        return Math.min(width, height) * DRIFT_PAD_FRACTION;
    }

    private static float clampRest(float rest, float min, float max) {
        if (max < min) return (min + max) * 0.5f;
        if (rest < min) return min;
        if (rest > max) return max;
        return rest;
    }

    private static String knownAnchor(String raw) {
        if (raw == null) return ANCHOR_UPPER_CENTER;
        for (int i = 0; i < ANCHORS.length; i++) {
            if (ANCHORS[i].equals(raw)) return raw;
        }
        return ANCHOR_UPPER_CENTER;
    }

    private static int knownScale(String raw) {
        if (raw == null) return DEFAULT_SCALE_PERCENT;
        try {
            int value = Integer.parseInt(raw.trim());
            if (value >= 50 && value <= 200 && value % 10 == 0) return value;
        } catch (NumberFormatException ignored) {
        }
        return DEFAULT_SCALE_PERCENT;
    }

    private static boolean isLeft(String anchor) {
        return anchor.endsWith("_left");
    }

    private static boolean isRight(String anchor) {
        return anchor.endsWith("_right");
    }

    private static boolean isTop(String anchor) {
        return anchor.startsWith("top_");
    }

    private static boolean isBottom(String anchor) {
        return anchor.startsWith("bottom_");
    }

    private static boolean isMiddle(String anchor) {
        return anchor.startsWith("middle_");
    }
}
