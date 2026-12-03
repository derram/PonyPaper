package uk.cpjsmith.ponypaper.custom;

import uk.cpjsmith.ponypaper.CrossingDrag;

/**
 * Crossing-only pickup must not swap a mid-cross clip for its walk drag pose.
 * Run via {@code ./gradlew :custom:testCrossingDrag}.
 */
public final class CrossingDragTest {

    private CrossingDragTest() {}

    public static void main(String[] args) {
        int failures = 0;
        failures += run("holdWalkDrag", CrossingDragTest::testHoldWalkDrag);
        failures += run("holdMissingDrag", CrossingDragTest::testHoldMissingDrag);
        failures += run("resumeDedicatedPose", CrossingDragTest::testResumeDedicatedPose);
        failures += run("startActionsUseNormalDrag",
                CrossingDragTest::testStartActionsUseNormalDrag);
        failures += run("idleIsNormal", CrossingDragTest::testIdleIsNormal);
        failures += run("nonCrossingClipIsNormal",
                CrossingDragTest::testNonCrossingClipIsNormal);
        if (failures > 0) {
            System.err.println(failures + " crossing-drag check(s) failed.");
            System.exit(1);
        }
        System.out.println("CrossingDrag checks passed.");
    }

    private static void testHoldWalkDrag() {
        // v_walk picked up, default drag is the walk transit clip.
        int policy = CrossingDrag.onPickup(true, true, true, true, true);
        if (policy != CrossingDrag.HOLD_CLIP) {
            throw new AssertionError("walk drag should hold the crossing clip, got " + policy);
        }
    }

    private static void testHoldMissingDrag() {
        int policy = CrossingDrag.onPickup(true, true, true, false, false);
        if (policy != CrossingDrag.HOLD_CLIP) {
            throw new AssertionError("missing drag should hold the crossing clip, got " + policy);
        }
    }

    private static void testResumeDedicatedPose() {
        int policy = CrossingDrag.onPickup(true, true, true, true, false);
        if (policy != CrossingDrag.HOLD_RESUME) {
            throw new AssertionError("dedicated drag pose should resume the cross, got " + policy);
        }
    }

    private static void testStartActionsUseNormalDrag() {
        int policy = CrossingDrag.onPickup(false, true, true, true, true);
        if (policy != CrossingDrag.NORMAL) {
            throw new AssertionError("pony with start actions keeps ordinary drag, got " + policy);
        }
    }

    private static void testIdleIsNormal() {
        int policy = CrossingDrag.onPickup(true, false, true, true, true);
        if (policy != CrossingDrag.NORMAL) {
            throw new AssertionError("not leaving should use ordinary drag, got " + policy);
        }
    }

    private static void testNonCrossingClipIsNormal() {
        int policy = CrossingDrag.onPickup(true, true, false, true, true);
        if (policy != CrossingDrag.NORMAL) {
            throw new AssertionError("non-crossing clip should use ordinary drag, got " + policy);
        }
    }

    private static int run(String name, Runnable test) {
        try {
            test.run();
            return 0;
        } catch (Throwable t) {
            System.err.println("FAIL " + name + ": " + t.getMessage());
            return 1;
        }
    }
}
