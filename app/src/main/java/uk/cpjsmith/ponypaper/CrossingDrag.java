package uk.cpjsmith.ponypaper;

/**
 * Pickup policy for a crossing-only character (no start actions) that is
 * already walking a crossing.
 *
 * <p>Those ponies list a transit clip as the drag successor, usually
 * {@code walk} or a walk-speed gait of it. Applying that successor freezes
 * the walk sheet in place (a walk-wait) and drops the gutter target. A
 * dedicated drag pose that is not itself a crossing clip may still show
 * while held; release resumes the crossing clip.
 */
public final class CrossingDrag {

    /** Ordinary drag: apply the drag successor and clear the exit. */
    public static final int NORMAL = 0;
    /** Stay on the crossing sheet already playing. Keep the gutter target. */
    public static final int HOLD_CLIP = 1;
    /**
     * Show a dedicated drag pose while held, then restore the crossing clip
     * on release.
     */
    public static final int HOLD_RESUME = 2;

    private CrossingDrag() {}

    /**
     * @param crossingOnly       pony has crossing actions and no start actions
     * @param leaving            current trip is an exit ({@code LM_GOING})
     * @param currentIsCrossing  current clip is in the crossing bag
     * @param hasDrag            current clip has a real drag successor
     * @param dragIsCrossing     that successor is also a crossing clip
     *                           (ignored when {@code hasDrag} is false)
     * @return {@link #NORMAL}, {@link #HOLD_CLIP}, or {@link #HOLD_RESUME}
     */
    public static int onPickup(boolean crossingOnly, boolean leaving,
            boolean currentIsCrossing, boolean hasDrag, boolean dragIsCrossing) {
        if (!crossingOnly || !leaving || !currentIsCrossing) {
            return NORMAL;
        }
        if (!hasDrag || dragIsCrossing) {
            return HOLD_CLIP;
        }
        return HOLD_RESUME;
    }
}
