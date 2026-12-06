package uk.cpjsmith.ponypaper;

/**
 * Uniform-scale layout for the wallpaper and dream background image.
 *
 * <p>{@code cover} matches {@code ImageView} {@code CENTER_CROP}: scale to fill
 * the canvas and crop overflow. {@code contain} matches {@code FIT_CENTER}:
 * show the whole image and letterbox with the base colour.
 *
 * <p>Contain snaps to cover when the unused bars would be thinner than
 * {@link #SNAP_BAR_FRACTION} of the long canvas edge, so 16:9 art on a 16:10
 * tablet fills instead of a thin letterbox.
 */
public final class BackgroundFit {

    /** Live wallpaper {@link android.content.SharedPreferences} key. */
    public static final String PREF_WALLPAPER = "pref_background_fit";
    /** Dream {@link android.content.SharedPreferences} key. */
    public static final String PREF_DREAM = "pref_dream_background_fit";
    public static final String COVER = "cover";
    public static final String CONTAIN = "contain";
    /** Snap contain → cover when unused bars are this fraction of the long edge. */
    public static final float SNAP_BAR_FRACTION = 0.08f;
    /** Source point kept in frame when an album image has no saved focal point. */
    public static final float FOCAL_CENTER = 0.5f;

    private BackgroundFit() {}

    /** Clamp a source focal into {@code [0, 1]}. NaN becomes {@link #FOCAL_CENTER}. */
    public static float clampFocal(float value) {
        if (value != value) return FOCAL_CENTER;
        if (value < 0f) return 0f;
        if (value > 1f) return 1f;
        return value;
    }

    /**
     * {@code true} to prefer contain. Missing/unknown values use contain on the
     * dream and cover on the wallpaper.
     */
    public static boolean wantContain(String stored, boolean isDream) {
        if (CONTAIN.equals(stored)) return true;
        if (COVER.equals(stored)) return false;
        return isDream;
    }

    /**
     * Cover, or contain after the thin-bar snap. {@code true} means fill the
     * canvas (crop if needed).
     */
    public static boolean useCover(boolean wantContain, int srcW, int srcH,
            int canvasW, int canvasH) {
        if (!wantContain) return true;
        return shouldSnapToCover(srcW, srcH, canvasW, canvasH);
    }

    /**
     * Unused contain bars as a fraction of {@code max(canvasW, canvasH)}.
     * Matching aspect (no bars) is {@code false} — that is not a snap.
     */
    public static boolean shouldSnapToCover(int srcW, int srcH, int canvasW, int canvasH) {
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) return false;
        float scale = containScale(srcW, srcH, canvasW, canvasH);
        int dstW = Math.max(1, Math.round(srcW * scale));
        int dstH = Math.max(1, Math.round(srcH * scale));
        int unused = Math.max(canvasW - dstW, canvasH - dstH);
        if (unused <= 0) return false;
        int longEdge = Math.max(canvasW, canvasH);
        return unused <= longEdge * SNAP_BAR_FRACTION;
    }

    public static float fittedScale(boolean cover, int srcW, int srcH,
            int canvasW, int canvasH) {
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) return 1f;
        float sx = (float) canvasW / (float) srcW;
        float sy = (float) canvasH / (float) srcH;
        return cover ? Math.max(sx, sy) : Math.min(sx, sy);
    }

    public static int fittedWidth(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain) {
        return fittedSize(srcW, srcH, canvasW, canvasH, wantContain, true);
    }

    public static int fittedHeight(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain) {
        return fittedSize(srcW, srcH, canvasW, canvasH, wantContain, false);
    }

    /**
     * Destination in canvas pixels. Contain (after snap) pins the image to the
     * centre so home-screen offsets cannot scoot letterboxes. Cover still uses
     * {@code xOffset}/{@code yOffset} as the crop origin.
     */
    public static void layout(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain, float xOffset, float yOffset, Dest out) {
        if (out == null) return;
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) {
            out.set(0, 0, Math.max(1, canvasW), Math.max(1, canvasH));
            return;
        }
        boolean cover = useCover(wantContain, srcW, srcH, canvasW, canvasH);
        float scale = fittedScale(cover, srcW, srcH, canvasW, canvasH);
        int dstW = Math.max(1, Math.round(srcW * scale));
        int dstH = Math.max(1, Math.round(srcH * scale));
        float ox = cover ? xOffset : 0.5f;
        float oy = cover ? yOffset : 0.5f;
        int left = Math.round((canvasW - dstW) * ox);
        int top = Math.round((canvasH - dstH) * oy);
        out.set(left, top, left + dstW, top + dstH);
    }

    /**
     * Cover crop that keeps source point {@code (fx, fy)} on the canvas
     * centre, then clamped so the dest still covers the canvas. {@code 0.5}
     * matches centred {@link #layout}. This is not overflow alignment:
     * {@code fx} {@code 0.25} is a point a quarter of the way across the
     * image, not {@code xOffset} {@code 0.25}.
     *
     * <p>Contain (including a contain that does not snap) stays centred.
     * A thin-bar snap to cover uses the focal point.
     */
    public static void layoutFocal(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain, float fx, float fy, Dest out) {
        if (out == null) return;
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) {
            out.set(0, 0, Math.max(1, canvasW), Math.max(1, canvasH));
            return;
        }
        if (!useCover(wantContain, srcW, srcH, canvasW, canvasH)) {
            layout(srcW, srcH, canvasW, canvasH, true, FOCAL_CENTER, FOCAL_CENTER, out);
            return;
        }
        float scale = fittedScale(true, srcW, srcH, canvasW, canvasH);
        int dstW = Math.max(1, Math.round(srcW * scale));
        int dstH = Math.max(1, Math.round(srcH * scale));
        int left = focalOrigin(canvasW, dstW, fx);
        int top = focalOrigin(canvasH, dstH, fy);
        out.set(left, top, left + dstW, top + dstH);
    }

    /**
     * Cover origin for one axis so {@code focal} lands on the canvas centre,
     * clamped into the range that still covers {@code canvas}.
     */
    public static int focalOrigin(int canvas, int dest, float focal) {
        if (dest == canvas) return 0;
        int raw = Math.round(canvas * FOCAL_CENTER - dest * clampFocal(focal));
        return oledClampOrigin(raw, canvas, dest);
    }

    /**
     * Source focal that places {@code origin} on this axis. Inverse of
     * {@link #focalOrigin} after clamp, so a point already on the cover edge
     * stays the point the canvas centre is showing.
     */
    public static float focalForOrigin(int origin, int canvas, int dest) {
        if (dest <= 0) return FOCAL_CENTER;
        return clampFocal((canvas * FOCAL_CENTER - origin) / (float) dest);
    }

    /**
     * Largest centred rectangle in {@code viewW}×{@code viewH} with the same
     * aspect as {@code screenW}×{@code screenH}. The focal editor draws the
     * dream crop in this frame and letterboxes the rest of the view.
     */
    public static void fitScreenFrame(int viewW, int viewH, int screenW, int screenH,
            Dest out) {
        if (out == null) return;
        if (viewW <= 0 || viewH <= 0) {
            out.set(0, 0, 0, 0);
            return;
        }
        if (screenW <= 0 || screenH <= 0) {
            out.set(0, 0, viewW, viewH);
            return;
        }
        // viewW/viewH > screenW/screenH when the view is wider than the screen.
        long viewCross = (long) viewW * (long) screenH;
        long screenCross = (long) screenW * (long) viewH;
        int frameW;
        int frameH;
        if (viewCross > screenCross) {
            frameH = viewH;
            frameW = Math.max(1, (int) Math.round(
                    viewH * (double) screenW / (double) screenH));
            if (frameW > viewW) frameW = viewW;
        } else {
            frameW = viewW;
            frameH = Math.max(1, (int) Math.round(
                    viewW * (double) screenH / (double) screenW));
            if (frameH > viewH) frameH = viewH;
        }
        int left = (viewW - frameW) / 2;
        int top = (viewH - frameH) / 2;
        out.set(left, top, left + frameW, top + frameH);
    }

    /**
     * Cover window of the swapped display, in the same coordinates as
     * {@code imageDest}. {@code imageDest} is the full image placed by
     * {@link #layoutFocal} into the current screen frame. {@code screenW}×
     * {@code screenH} is that display; the other orientation is
     * {@code screenH}×{@code screenW}. The result may extend outside the
     * frame. {@code scratch} is only the other canvas layout.
     */
    public static void otherOrientationWindow(int srcW, int srcH, int screenW, int screenH,
            float fx, float fy, Dest imageDest, Dest scratch, Dest out) {
        if (out == null) return;
        if (scratch == null || imageDest == null || srcW <= 0 || srcH <= 0
                || screenW <= 0 || screenH <= 0
                || imageDest.width() <= 0 || imageDest.height() <= 0) {
            if (imageDest != null) {
                out.set(imageDest.left, imageDest.top, imageDest.right, imageDest.bottom);
            }
            return;
        }
        int otherW = screenH;
        int otherH = screenW;
        layoutFocal(srcW, srcH, otherW, otherH, false, fx, fy, scratch);
        int placedW = scratch.width();
        int placedH = scratch.height();
        if (placedW <= 0 || placedH <= 0) {
            out.set(imageDest.left, imageDest.top, imageDest.right, imageDest.bottom);
            return;
        }
        float srcLeft = (0 - scratch.left) / (float) placedW * srcW;
        float srcTop = (0 - scratch.top) / (float) placedH * srcH;
        float srcRight = (otherW - scratch.left) / (float) placedW * srcW;
        float srcBottom = (otherH - scratch.top) / (float) placedH * srcH;
        int left = imageDest.left + Math.round(srcLeft / srcW * imageDest.width());
        int top = imageDest.top + Math.round(srcTop / srcH * imageDest.height());
        int right = imageDest.left + Math.round(srcRight / srcW * imageDest.width());
        int bottom = imageDest.top + Math.round(srcBottom / srcH * imageDest.height());
        out.set(left, top, right, bottom);
    }

    /**
     * Drag a cover crop by {@code dx}/{@code dy} canvas pixels. Positive
     * {@code dx} moves the image right (the centred point moves left in the
     * source). Contain axes and axes with no slack stay put. Writes the new
     * point into {@code out} as {@code [fx, fy]}.
     */
    public static void panFocal(int srcW, int srcH, int canvasW, int canvasH,
            float fx, float fy, float dx, float dy, float[] out) {
        if (out == null || out.length < 2) return;
        Dest dest = new Dest();
        layoutFocal(srcW, srcH, canvasW, canvasH, false, fx, fy, dest);
        out[0] = fx;
        out[1] = fy;
        if (dest.width() != canvasW) {
            int left = oledClampOrigin(dest.left + Math.round(dx), canvasW, dest.width());
            out[0] = focalForOrigin(left, canvasW, dest.width());
        }
        if (dest.height() != canvasH) {
            int top = oledClampOrigin(dest.top + Math.round(dy), canvasH, dest.height());
            out[1] = focalForOrigin(top, canvasH, dest.height());
        }
    }

    /**
     * Drag as {@link #panFocal} on axes where this canvas has slack. Axes with
     * no slack pan the swapped canvas instead ({@code canvasH}×{@code canvasW}),
     * with {@code dx}/{@code dy} scaled so one preview pixel moves the other
     * orientation window by one pixel of {@code layoutFocal} on this canvas.
     */
    public static void panFocalBothOrientations(int srcW, int srcH, int canvasW, int canvasH,
            float fx, float fy, float dx, float dy, float[] out) {
        if (out == null || out.length < 2) return;
        Dest current = new Dest();
        layoutFocal(srcW, srcH, canvasW, canvasH, false, fx, fy, current);
        out[0] = fx;
        out[1] = fy;
        boolean slackX = current.width() != canvasW;
        boolean slackY = current.height() != canvasH;
        if (slackX) {
            int left = oledClampOrigin(current.left + Math.round(dx), canvasW, current.width());
            out[0] = focalForOrigin(left, canvasW, current.width());
        }
        if (slackY) {
            int top = oledClampOrigin(current.top + Math.round(dy), canvasH, current.height());
            out[1] = focalForOrigin(top, canvasH, current.height());
        }
        if (slackX && slackY) return;
        if (canvasW <= 0 || canvasH <= 0) return;
        int otherW = canvasH;
        int otherH = canvasW;
        Dest other = new Dest();
        layoutFocal(srcW, srcH, otherW, otherH, false, out[0], out[1], other);
        int placedW = other.width();
        int placedH = other.height();
        int curW = current.width();
        int curH = current.height();
        if (!slackX && placedW != otherW && curW > 0) {
            float dxOther = dx * (placedW / (float) curW);
            int left = oledClampOrigin(other.left + Math.round(dxOther), otherW, placedW);
            out[0] = focalForOrigin(left, otherW, placedW);
        }
        if (!slackY && placedH != otherH && curH > 0) {
            float dyOther = dy * (placedH / (float) curH);
            int top = oledClampOrigin(other.top + Math.round(dyOther), otherH, placedH);
            out[1] = focalForOrigin(top, otherH, placedH);
        }
    }

    /**
     * Travel (± pixels) for OLED pan. Zero when {@code dest} matches
     * {@code canvas} — matching aspect is not over-zoomed.
     */
    public static int oledMaxShift(int canvas, int dest, float amplitude) {
        int slackHalf = Math.abs(dest - canvas) / 2;
        if (slackHalf < 1) return 0;
        int fromAmplitude = Math.round(canvas * amplitude);
        if (fromAmplitude < 1) return 0;
        return Math.min(slackHalf, fromAmplitude);
    }

    /**
     * Keep a cover dest covering {@code [0, canvas)}, or a contain dest fully
     * on-canvas. Matching size leaves {@code origin} unchanged.
     */
    public static int oledClampOrigin(int origin, int canvas, int dest) {
        int min;
        int max;
        if (dest > canvas) {
            min = canvas - dest;
            max = 0;
        } else if (dest < canvas) {
            min = 0;
            max = canvas - dest;
        } else {
            return origin;
        }
        if (origin < min) return min;
        if (origin > max) return max;
        return origin;
    }

    public static int oledShiftedOrigin(int origin, int canvas, int dest,
            float amplitude, double unit) {
        int max = oledMaxShift(canvas, dest, amplitude);
        if (max < 1) return oledClampOrigin(origin, canvas, dest);
        return oledClampOrigin(origin + (int) Math.round(unit * max), canvas, dest);
    }

    private static float containScale(int srcW, int srcH, int canvasW, int canvasH) {
        return Math.min((float) canvasW / (float) srcW, (float) canvasH / (float) srcH);
    }

    private static int fittedSize(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain, boolean width) {
        if (srcW <= 0 || srcH <= 0) {
            return Math.max(1, width ? canvasW : canvasH);
        }
        if (canvasW <= 0 || canvasH <= 0) {
            return Math.max(1, width ? srcW : srcH);
        }
        boolean cover = useCover(wantContain, srcW, srcH, canvasW, canvasH);
        float scale = fittedScale(cover, srcW, srcH, canvasW, canvasH);
        int src = width ? srcW : srcH;
        return Math.max(1, Math.round(src * scale));
    }

    /** Integer destination rectangle (no Android {@code Rect}). */
    public static final class Dest {
        public int left;
        public int top;
        public int right;
        public int bottom;

        public void set(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int width() {
            return right - left;
        }

        public int height() {
            return bottom - top;
        }

        public void offsetTo(int newLeft, int newTop) {
            int w = width();
            int h = height();
            left = newLeft;
            top = newTop;
            right = newLeft + w;
            bottom = newTop + h;
        }

        public boolean fillsCanvas(int canvasW, int canvasH) {
            return left <= 0 && top <= 0 && right >= canvasW && bottom >= canvasH;
        }
    }
}
