package uk.cpjsmith.ponypaper;

/**
 * Where the dream's filename sits relative to the clock. The default is a
 * centred line on the bottom edge. When the clock's reachable box meets that
 * line, the name moves to the wider free side of the same edge, or lifts
 * above the clock when neither side is wide enough to read.
 *
 * <p>Coordinates are physical canvas pixels, origin at the top-left. The
 * clock box is the full drift swing, not the current frame.
 */
public final class DreamCaptionPlacement {

    /** {@link #Result#widthPx} when the line should span the parent. */
    public static final int MATCH_PARENT = -1;

    public enum Side { CENTER, LEFT, RIGHT }

    public static final class Box {
        final float left;
        final float top;
        final float right;
        final float bottom;

        public Box(float left, float top, float right, float bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    public static final class Result {
        public final Side side;
        /** True when the line sits above the clock instead of on the bottom edge. */
        public final boolean raised;
        public final int marginLeft;
        public final int marginRight;
        public final int marginBottom;
        /** Explicit width in pixels, or {@link #MATCH_PARENT}. */
        public final int widthPx;

        public Result(Side side, boolean raised, int marginLeft, int marginRight,
                int marginBottom, int widthPx) {
            this.side = side;
            this.raised = raised;
            this.marginLeft = marginLeft;
            this.marginRight = marginRight;
            this.marginBottom = marginBottom;
            this.widthPx = widthPx;
        }
    }

    private DreamCaptionPlacement() {}

    /**
     * @param clock reachable clock ink, or null when the clock is hidden
     * @param marginPx inset of the default bottom line
     * @param lineHeightPx height of one caption line
     * @param gapPx clearance kept between the clock halo and the caption
     * @param minWidthPx narrowest side slot that is still worth using
     */
    public static Result place(int canvasW, int canvasH, Box clock,
            int marginPx, int lineHeightPx, int gapPx, int minWidthPx) {
        int margin = Math.max(0, marginPx);
        int line = Math.max(1, lineHeightPx);
        int gap = Math.max(0, gapPx);
        int minW = Math.max(1, minWidthPx);
        Result centered = new Result(Side.CENTER, false, margin, margin, margin, MATCH_PARENT);
        if (canvasW <= 0 || canvasH <= 0 || clock == null
                || clock.right <= clock.left || clock.bottom <= clock.top) {
            return centered;
        }

        float capL = margin;
        float capR = canvasW - margin;
        float capB = canvasH - margin;
        float capT = capB - line;
        if (!overlaps(clock, capL, capT, capR, capB, gap)) {
            return centered;
        }

        int leftW = (int) Math.floor(clock.left - gap - margin);
        int rightW = (int) Math.floor(canvasW - margin - (clock.right + gap));
        boolean leftOk = leftW >= minW;
        boolean rightOk = rightW >= minW;
        if (rightOk && (!leftOk || rightW >= leftW)) {
            return new Result(Side.RIGHT, false, 0, margin, margin, rightW);
        }
        if (leftOk) {
            return new Result(Side.LEFT, false, margin, 0, margin, leftW);
        }

        int marginBottom = (int) Math.ceil(canvasH - (clock.top - gap));
        int maxMarginBottom = canvasH - margin - line;
        if (maxMarginBottom < 0) maxMarginBottom = 0;
        if (marginBottom > maxMarginBottom) marginBottom = maxMarginBottom;
        if (marginBottom < margin) marginBottom = margin;
        return new Result(Side.CENTER, true, margin, margin, marginBottom, MATCH_PARENT);
    }

    /** True when {@code clock} grown by {@code gap} meets the caption rect. */
    private static boolean overlaps(Box clock, float left, float top, float right, float bottom,
            float gap) {
        return clock.left - gap < right
                && clock.right + gap > left
                && clock.top - gap < bottom
                && clock.bottom + gap > top;
    }
}
