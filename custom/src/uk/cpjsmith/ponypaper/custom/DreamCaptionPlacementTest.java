package uk.cpjsmith.ponypaper.custom;

import uk.cpjsmith.ponypaper.DreamCaptionPlacement;
import uk.cpjsmith.ponypaper.DreamClockSpan;

/**
 * Checks filename placement against the clock's reachable box, and that the
 * drift span matches {@link DreamClockSpan#placeAxis}.
 * Run via {@code ./gradlew :custom:testDreamCaption}.
 */
public final class DreamCaptionPlacementTest {

    private static final int W = 1080;
    private static final int H = 2400;
    private static final int MARGIN = 96;
    private static final int LINE = 50;
    private static final int GAP = 24;
    private static final int MIN = 336;

    private DreamCaptionPlacementTest() {}

    public static void main(String[] args) {
        int failures = 0;
        failures += run("hiddenClockStaysCentered", DreamCaptionPlacementTest::testHiddenClockStaysCentered);
        failures += run("upperClockStaysCentered", DreamCaptionPlacementTest::testUpperClockStaysCentered);
        failures += run("exactClearanceStaysCentered", DreamCaptionPlacementTest::testExactClearanceStaysCentered);
        failures += run("bottomLeftUsesRightSlot", DreamCaptionPlacementTest::testBottomLeftUsesRightSlot);
        failures += run("bottomRightUsesLeftSlot", DreamCaptionPlacementTest::testBottomRightUsesLeftSlot);
        failures += run("narrowSidesRaise", DreamCaptionPlacementTest::testNarrowSidesRaise);
        failures += run("raiseClearsClockTop", DreamCaptionPlacementTest::testRaiseClearsClockTop);
        failures += run("raiseClampsOnScreen", DreamCaptionPlacementTest::testRaiseClampsOnScreen);
        failures += run("widerSideWins", DreamCaptionPlacementTest::testWiderSideWins);
        failures += run("edgeDriftCollapses", DreamCaptionPlacementTest::testEdgeDriftCollapses);
        failures += run("centerDriftUsesAmplitude", DreamCaptionPlacementTest::testCenterDriftUsesAmplitude);
        if (failures > 0) {
            System.err.println(failures + " failed");
            System.exit(1);
        }
    }

    private static void testHiddenClockStaysCentered() {
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, null, MARGIN, LINE, GAP, MIN);
        expectCenter(place, MARGIN);
    }

    private static void testUpperClockStaysCentered() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(300, 400, 780, 900);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        expectCenter(place, MARGIN);
    }

    /** Clock bottom sits exactly {@code GAP} above the caption. */
    private static void testExactClearanceStaysCentered() {
        float capT = H - MARGIN - LINE;
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(
                40, 1600, 500, capT - GAP);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        expectCenter(place, MARGIN);
    }

    private static void testBottomLeftUsesRightSlot() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(40, 1800, 500, 2350);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        int wantW = (int) Math.floor(W - MARGIN - (500 + GAP));
        if (place.side != DreamCaptionPlacement.Side.RIGHT || place.raised) {
            throw new AssertionError("side " + place.side + " raised " + place.raised);
        }
        if (place.widthPx != wantW || place.marginRight != MARGIN || place.marginLeft != 0
                || place.marginBottom != MARGIN) {
            throw new AssertionError("box " + place.widthPx + " margins "
                    + place.marginLeft + "," + place.marginRight + "," + place.marginBottom);
        }
        int captionLeft = W - MARGIN - place.widthPx;
        if (captionLeft != 500 + GAP) {
            throw new AssertionError("left " + captionLeft);
        }
    }

    private static void testBottomRightUsesLeftSlot() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(580, 1800, 1040, 2350);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        int wantW = (int) Math.floor(580 - GAP - MARGIN);
        if (place.side != DreamCaptionPlacement.Side.LEFT || place.raised
                || place.widthPx != wantW || place.marginLeft != MARGIN) {
            throw new AssertionError("side " + place.side + " w " + place.widthPx);
        }
        int captionRight = MARGIN + place.widthPx;
        if (captionRight != 580 - GAP) {
            throw new AssertionError("right " + captionRight);
        }
    }

    private static void testNarrowSidesRaise() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(80, 1800, 1000, 2350);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        if (!place.raised || place.side != DreamCaptionPlacement.Side.CENTER
                || place.widthPx != DreamCaptionPlacement.MATCH_PARENT) {
            throw new AssertionError("raised " + place.raised + " " + place.side);
        }
    }

    private static void testRaiseClearsClockTop() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(80, 1800, 1000, 2350);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        int captionBottom = H - place.marginBottom;
        if (captionBottom > 1800 - GAP) {
            throw new AssertionError("bottom " + captionBottom);
        }
    }

    private static void testRaiseClampsOnScreen() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(0, 10, W, H);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, MIN);
        int captionTop = H - place.marginBottom - LINE;
        if (captionTop < MARGIN) {
            throw new AssertionError("top " + captionTop);
        }
    }

    private static void testWiderSideWins() {
        DreamCaptionPlacement.Box clock = new DreamCaptionPlacement.Box(250, 1800, 600, 2350);
        DreamCaptionPlacement.Result place = DreamCaptionPlacement.place(
                W, H, clock, MARGIN, LINE, GAP, 100);
        if (place.side != DreamCaptionPlacement.Side.RIGHT) {
            throw new AssertionError("side " + place.side);
        }
    }

    private static void testEdgeDriftCollapses() {
        float[] box = DreamClockSpan.inkBox(
                1000, 2000, 220f, 1860f, 400f, 80f, 120f, 20f, 60f, 100f, 10f);
        expectNear("left", 10f, box[0]);
        expectNear("top", 1770f, box[1]);
        expectNear("right", 430f, box[2]);
        expectNear("bottom", 1990f, box[3]);
    }

    private static void testCenterDriftUsesAmplitude() {
        float[] box = DreamClockSpan.inkBox(
                1000, 2000, 500f, 1000f, 400f, 80f, 120f, 20f, 60f, 100f, 10f);
        expectNear("left", 230f, box[0]);
        expectNear("right", 770f, box[2]);
        expectNear("top", 810f, box[1]);
        expectNear("bottom", 1230f, box[3]);
    }

    private static void expectCenter(DreamCaptionPlacement.Result place, int margin) {
        if (place.side != DreamCaptionPlacement.Side.CENTER || place.raised
                || place.widthPx != DreamCaptionPlacement.MATCH_PARENT
                || place.marginLeft != margin || place.marginRight != margin
                || place.marginBottom != margin) {
            throw new AssertionError("center " + place.side + " raised " + place.raised
                    + " w " + place.widthPx + " m " + place.marginBottom);
        }
    }

    private static void expectNear(String name, float want, float got) {
        if (Math.abs(want - got) > 0.01f) {
            throw new AssertionError(name + " " + got + " != " + want);
        }
    }

    private interface Check {
        void run();
    }

    private static int run(String name, Check check) {
        try {
            check.run();
            System.out.println("ok  " + name);
            return 0;
        } catch (Throwable t) {
            System.err.println("FAIL " + name + ": " + t.getMessage());
            t.printStackTrace(System.err);
            return 1;
        }
    }
}
