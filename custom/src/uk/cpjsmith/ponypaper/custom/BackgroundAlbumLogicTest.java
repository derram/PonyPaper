package uk.cpjsmith.ponypaper.custom;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import uk.cpjsmith.ponypaper.BackgroundAlbumLogic;

/**
 * Checks saved-background album cycle helpers.
 * Run via {@code ./gradlew :custom:testBackgroundAlbum}.
 */
public final class BackgroundAlbumLogicTest {

    private BackgroundAlbumLogicTest() {}

    public static void main(String[] args) {
        int failures = 0;
        failures += run("safeHash", BackgroundAlbumLogicTest::testSafeHash);
        failures += run("shouldCycle", BackgroundAlbumLogicTest::testShouldCycle);
        failures += run("shouldReadAlbumFile", BackgroundAlbumLogicTest::testShouldReadAlbumFile);
        failures += run("resumeShouldStep", BackgroundAlbumLogicTest::testResumeShouldStep);
        failures += run("shouldPersistSwipePin", BackgroundAlbumLogicTest::testShouldPersistSwipePin);
        failures += run("startingIndex", BackgroundAlbumLogicTest::testStartingIndex);
        failures += run("cycleFileHash", BackgroundAlbumLogicTest::testCycleFileHash);
        failures += run("resumeFileHash", BackgroundAlbumLogicTest::testResumeFileHash);
        failures += run("intervalElapsed", BackgroundAlbumLogicTest::testIntervalElapsed);
        failures += run("seedCycleElapsedMs", BackgroundAlbumLogicTest::testSeedCycleElapsedMs);
        failures += run("nextHash", BackgroundAlbumLogicTest::testNextHash);
        failures += run("nextHashAfter", BackgroundAlbumLogicTest::testNextHashAfter);
        failures += run("previousHash", BackgroundAlbumLogicTest::testPreviousHash);
        failures += run("stepFrom", BackgroundAlbumLogicTest::testStepFrom);
        failures += run("intervalMs", BackgroundAlbumLogicTest::testIntervalMs);
        failures += run("canFit", BackgroundAlbumLogicTest::testCanFit);
        failures += run("albumMarker", BackgroundAlbumLogicTest::testAlbumMarker);
        failures += run("sanitizeAlbumFileName", BackgroundAlbumLogicTest::testSanitizeAlbumFileName);
        failures += run("uniqueAlbumFileName", BackgroundAlbumLogicTest::testUniqueAlbumFileName);
        failures += run("imageMagic", BackgroundAlbumLogicTest::testImageMagic);
        failures += run("dreamCaption", BackgroundAlbumLogicTest::testDreamCaption);
        failures += run("focalSidecar", BackgroundAlbumLogicTest::testFocalSidecar);
        if (failures > 0) {
            System.err.println(failures + " background-album check(s) failed.");
            System.exit(1);
        }
        System.out.println("BackgroundAlbumLogic checks passed.");
    }

    private interface Check {
        void run() throws Exception;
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

    private static String hash(char c) {
        char[] buf = new char[BackgroundAlbumLogic.HASH_LENGTH];
        java.util.Arrays.fill(buf, c);
        return new String(buf);
    }

    private static void testSafeHash() {
        if (BackgroundAlbumLogic.isSafeHash(null)) {
            throw new AssertionError("null");
        }
        if (BackgroundAlbumLogic.isSafeHash("abc")) {
            throw new AssertionError("short");
        }
        String ok = hash('a');
        if (!BackgroundAlbumLogic.isSafeHash(ok)) {
            throw new AssertionError("lowercase hex");
        }
        if (BackgroundAlbumLogic.isSafeHash(hash('A'))) {
            throw new AssertionError("uppercase");
        }
        char[] slash = ok.toCharArray();
        slash[0] = '.';
        if (BackgroundAlbumLogic.isSafeHash(new String(slash))) {
            throw new AssertionError("dot");
        }
    }

    private static void testShouldCycle() {
        if (BackgroundAlbumLogic.shouldCycle(true, 1)) {
            throw new AssertionError("one image is still");
        }
        if (!BackgroundAlbumLogic.shouldCycle(true, 2)) {
            throw new AssertionError("two images cycle");
        }
        if (BackgroundAlbumLogic.shouldCycle(false, 5)) {
            throw new AssertionError("pref off");
        }
    }

    private static void testShouldReadAlbumFile() {
        String a = hash('a');
        String b = hash('b');
        List<String> hashes = Arrays.asList(a, b);
        if (BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, null)) {
            throw new AssertionError("cycle off, first show uses live slot");
        }
        if (!BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, b)) {
            throw new AssertionError("cycle off, keep swiped album member");
        }
        if (!BackgroundAlbumLogic.shouldReadAlbumFile(true, hashes, null)) {
            throw new AssertionError("cycle on, first show uses album");
        }
        if (BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, hash('c'))) {
            throw new AssertionError("unknown current is not an album file");
        }
        if (BackgroundAlbumLogic.shouldReadAlbumFile(true, Collections.singletonList(a), null)) {
            throw new AssertionError("one image still uses live slot");
        }
        if (!BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, null, b, true)) {
            throw new AssertionError("cycle off, pinned swipe");
        }
        if (BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, null, b, false)) {
            throw new AssertionError("cycle off, leftover cycle cursor is not a pin");
        }
        if (BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, null, hash('c'), true)) {
            throw new AssertionError("pinned hash missing from album");
        }
        if (!BackgroundAlbumLogic.shouldReadAlbumFile(false, hashes, b, a, false)) {
            throw new AssertionError("in-session swipe still wins without pin");
        }
        if (BackgroundAlbumLogic.shouldReadAlbumFile(true, Collections.singletonList(a),
                null, a, true)) {
            throw new AssertionError("cycle on, one image ignores pin");
        }
    }

    private static void testResumeShouldStep() {
        if (!BackgroundAlbumLogic.resumeShouldStep(true, true)) {
            throw new AssertionError("cycle on elapsed");
        }
        if (BackgroundAlbumLogic.resumeShouldStep(true, false)) {
            throw new AssertionError("cycle on remaining");
        }
        if (BackgroundAlbumLogic.resumeShouldStep(false, true)) {
            throw new AssertionError("cycle off must not step");
        }
        if (BackgroundAlbumLogic.resumeShouldStep(false, false)) {
            throw new AssertionError("cycle off remaining");
        }
    }

    private static void testShouldPersistSwipePin() {
        if (!BackgroundAlbumLogic.shouldPersistSwipePin(false, true, true)) {
            throw new AssertionError("cycle off album walk");
        }
        if (BackgroundAlbumLogic.shouldPersistSwipePin(false, false, true)) {
            throw new AssertionError("live-slot paint is not a pin");
        }
        if (BackgroundAlbumLogic.shouldPersistSwipePin(false, true, false)) {
            throw new AssertionError("hash not in album");
        }
        if (BackgroundAlbumLogic.shouldPersistSwipePin(true, true, true)) {
            throw new AssertionError("cycle on uses the cycle cursor, not the pin");
        }
    }

    private static void testStartingIndex() {
        String a = hash('a');
        String b = hash('b');
        List<String> hashes = Arrays.asList(a, b);
        if (BackgroundAlbumLogic.startingIndex(hashes, b) != 1) {
            throw new AssertionError("wallpaper match");
        }
        if (BackgroundAlbumLogic.startingIndex(hashes, hash('c')) != 0) {
            throw new AssertionError("unknown wallpaper starts at 0");
        }
        if (BackgroundAlbumLogic.startingIndex(Collections.<String>emptyList(), a) != -1) {
            throw new AssertionError("empty");
        }
        if (!a.equals(BackgroundAlbumLogic.startingHash(hashes, null))) {
            throw new AssertionError("null wallpaper");
        }
    }

    private static void testCycleFileHash() {
        String a = hash('a');
        String b = hash('b');
        List<String> hashes = Arrays.asList(a, b);
        if (!b.equals(BackgroundAlbumLogic.cycleFileHash(hashes, b, a))) {
            throw new AssertionError("keep current across rebuild");
        }
        if (!a.equals(BackgroundAlbumLogic.cycleFileHash(hashes, null, a))) {
            throw new AssertionError("first show uses wallpaper");
        }
        if (!a.equals(BackgroundAlbumLogic.cycleFileHash(hashes, hash('c'), a))) {
            throw new AssertionError("stale current falls back");
        }
        if (!b.equals(BackgroundAlbumLogic.cycleFileHash(hashes, null, b, a))) {
            throw new AssertionError("persisted cursor beats wallpaper");
        }
        if (!a.equals(BackgroundAlbumLogic.cycleFileHash(hashes, a, b, hash('c')))) {
            throw new AssertionError("in-session current beats cursor");
        }
        if (!a.equals(BackgroundAlbumLogic.cycleFileHash(hashes, null, hash('c'), a))) {
            throw new AssertionError("stale cursor falls to wallpaper");
        }
        if (BackgroundAlbumLogic.cycleFileHash(null, a, b, a) != null) {
            throw new AssertionError("null list");
        }
    }

    private static void testResumeFileHash() {
        String a = hash('a');
        String b = hash('b');
        String c = hash('c');
        List<String> hashes = Arrays.asList(a, b, c);
        if (!a.equals(BackgroundAlbumLogic.resumeFileHash(hashes, null, a, b, false))) {
            throw new AssertionError("resume same image");
        }
        if (!b.equals(BackgroundAlbumLogic.resumeFileHash(hashes, null, a, c, true))) {
            throw new AssertionError("elapsed steps once");
        }
        if (!a.equals(BackgroundAlbumLogic.resumeFileHash(hashes, null, c, b, true))) {
            throw new AssertionError("elapsed wrap is one step");
        }
        if (!a.equals(BackgroundAlbumLogic.resumeFileHash(hashes, a, c, b, true))) {
            throw new AssertionError("in-session current ignores elapsed");
        }
        if (!a.equals(BackgroundAlbumLogic.resumeFileHash(hashes, null, hash('d'), a, true))) {
            throw new AssertionError("missing cursor falls to wallpaper");
        }
        if (!a.equals(BackgroundAlbumLogic.resumeFileHash(
                Collections.singletonList(a), null, a, null, true))) {
            throw new AssertionError("singleton elapsed stays");
        }
        if (BackgroundAlbumLogic.resumeFileHash(
                Collections.<String>emptyList(), null, a, a, true) != null) {
            throw new AssertionError("empty");
        }
    }

    private static void testIntervalElapsed() {
        long interval = 10L * 60L * 1000L;
        if (BackgroundAlbumLogic.intervalElapsed(1000L, 0L, interval)) {
            throw new AssertionError("unset last-shown");
        }
        if (BackgroundAlbumLogic.intervalElapsed(1000L, 2000L, interval)) {
            throw new AssertionError("reboot last-shown in the future");
        }
        if (BackgroundAlbumLogic.intervalElapsed(1000L, 500L, 0L)) {
            throw new AssertionError("no interval");
        }
        if (BackgroundAlbumLogic.intervalElapsed(interval, 1L, interval)) {
            throw new AssertionError("still remaining");
        }
        if (!BackgroundAlbumLogic.intervalElapsed(interval + 1L, 1L, interval)) {
            throw new AssertionError("exactly elapsed");
        }
        if (!BackgroundAlbumLogic.intervalElapsed(interval * 3L, 1L, interval)) {
            throw new AssertionError("long gap is still elapsed");
        }
    }

    private static void testSeedCycleElapsedMs() {
        if (BackgroundAlbumLogic.seedCycleElapsedMs(50_000L, 40_000L, false) != 0L) {
            throw new AssertionError("stepped-forward image starts unset");
        }
        if (BackgroundAlbumLogic.seedCycleElapsedMs(50_000L, 0L, true) != 0L) {
            throw new AssertionError("missing last-shown");
        }
        if (BackgroundAlbumLogic.seedCycleElapsedMs(1_000L, 9_000L, true) != 0L) {
            throw new AssertionError("reboot");
        }
        if (BackgroundAlbumLogic.seedCycleElapsedMs(80_000L, 40_000L, true) != 40_000L) {
            throw new AssertionError("resume same keeps last-shown");
        }
    }

    private static void testNextHash() {
        String a = hash('a');
        String b = hash('b');
        String c = hash('c');
        List<String> hashes = Arrays.asList(a, b, c);
        if (!b.equals(BackgroundAlbumLogic.nextHash(hashes, a))) {
            throw new AssertionError("a -> b");
        }
        if (!a.equals(BackgroundAlbumLogic.nextHash(hashes, c))) {
            throw new AssertionError("wrap");
        }
        if (!a.equals(BackgroundAlbumLogic.nextHash(hashes, null))) {
            throw new AssertionError("missing current");
        }
        if (BackgroundAlbumLogic.nextHash(Collections.<String>emptyList(), a) != null) {
            throw new AssertionError("empty next");
        }
        if (!a.equals(BackgroundAlbumLogic.nextHash(Collections.singletonList(a), a))) {
            throw new AssertionError("singleton");
        }
    }

    private static void testNextHashAfter() {
        String a = hash('a');
        String b = hash('b');
        String c = hash('c');
        List<String> hashes = Arrays.asList(a, b, c);
        if (!b.equals(BackgroundAlbumLogic.nextHashAfter(hashes, a))) {
            throw new AssertionError("a -> b");
        }
        if (!c.equals(BackgroundAlbumLogic.nextHashAfter(hashes, b))) {
            throw new AssertionError("b -> c");
        }
        if (BackgroundAlbumLogic.nextHashAfter(hashes, c) != null) {
            throw new AssertionError("no wrap");
        }
        if (BackgroundAlbumLogic.nextHashAfter(hashes, null) != null) {
            throw new AssertionError("missing current");
        }
        if (BackgroundAlbumLogic.nextHashAfter(hashes, hash('d')) != null) {
            throw new AssertionError("unknown current");
        }
        if (BackgroundAlbumLogic.nextHashAfter(Collections.<String>emptyList(), a) != null) {
            throw new AssertionError("empty");
        }
        if (BackgroundAlbumLogic.nextHashAfter(Collections.singletonList(a), a) != null) {
            throw new AssertionError("singleton");
        }
        if (BackgroundAlbumLogic.nextHashAfter(null, a) != null) {
            throw new AssertionError("null list");
        }
    }

    private static void testPreviousHash() {
        String a = hash('a');
        String b = hash('b');
        String c = hash('c');
        List<String> hashes = Arrays.asList(a, b, c);
        if (!c.equals(BackgroundAlbumLogic.previousHash(hashes, a))) {
            throw new AssertionError("wrap");
        }
        if (!a.equals(BackgroundAlbumLogic.previousHash(hashes, b))) {
            throw new AssertionError("b -> a");
        }
        if (!a.equals(BackgroundAlbumLogic.previousHash(hashes, null))) {
            throw new AssertionError("missing current");
        }
        if (BackgroundAlbumLogic.previousHash(Collections.<String>emptyList(), a) != null) {
            throw new AssertionError("empty previous");
        }
        if (!a.equals(BackgroundAlbumLogic.previousHash(Collections.singletonList(a), a))) {
            throw new AssertionError("singleton");
        }
        if (!c.equals(BackgroundAlbumLogic.stepHash(hashes, a, -1))) {
            throw new AssertionError("step prev");
        }
        if (!b.equals(BackgroundAlbumLogic.stepHash(hashes, a, 1))) {
            throw new AssertionError("step next");
        }
    }

    private static void testStepFrom() {
        String a = hash('a');
        String b = hash('b');
        String c = hash('c');
        List<String> hashes = Arrays.asList(a, b, c);
        if (!b.equals(BackgroundAlbumLogic.stepFrom(hashes, a, null, null, 1))) {
            throw new AssertionError("from displayed");
        }
        if (!c.equals(BackgroundAlbumLogic.stepFrom(hashes, a, b, null, 1))) {
            throw new AssertionError("from loading");
        }
        if (!a.equals(BackgroundAlbumLogic.stepFrom(hashes, a, b, c, 1))) {
            throw new AssertionError("from pending wrap");
        }
        if (!a.equals(BackgroundAlbumLogic.stepFrom(hashes, a, b, null, -1))) {
            throw new AssertionError("reverse loading");
        }
    }

    private static void testIntervalMs() {
        long ten = 10L * 60L * 1000L;
        if (BackgroundAlbumLogic.intervalMs(null) != ten) {
            throw new AssertionError("default");
        }
        if (BackgroundAlbumLogic.intervalMs("5") != 5L * 60L * 1000L) {
            throw new AssertionError("5");
        }
        if (BackgroundAlbumLogic.intervalMs("99") != 30L * 60L * 1000L) {
            throw new AssertionError("clamp high");
        }
        if (BackgroundAlbumLogic.intervalMs("1") != 5L * 60L * 1000L) {
            throw new AssertionError("clamp low");
        }
        if (BackgroundAlbumLogic.intervalMs("nope") != ten) {
            throw new AssertionError("invalid");
        }
    }

    private static void testCanFit() {
        if (!BackgroundAlbumLogic.canFit(0, 0L, 1L)) {
            throw new AssertionError("empty album");
        }
        if (BackgroundAlbumLogic.canFit(BackgroundAlbumLogic.MAX_MEMBERS, 0L, 1L)) {
            throw new AssertionError("count cap");
        }
        if (BackgroundAlbumLogic.canFit(0, 0L, BackgroundAlbumLogic.MAX_MEMBER_BYTES + 1)) {
            throw new AssertionError("one file too big");
        }
        if (BackgroundAlbumLogic.canFit(1, BackgroundAlbumLogic.MAX_TOTAL_BYTES, 1L)) {
            throw new AssertionError("total cap");
        }
        if (!BackgroundAlbumLogic.canFit(19, 0L, BackgroundAlbumLogic.MAX_MEMBER_BYTES)) {
            throw new AssertionError("19+64MB should fit");
        }
    }

    private static void testAlbumMarker() {
        if (!BackgroundAlbumLogic.isAlbumMarkerName("album-images-go-here.txt")) {
            throw new AssertionError("canonical");
        }
        if (BackgroundAlbumLogic.albumMarkerRank("album-images-go-here.txt") != 0) {
            throw new AssertionError("rank txt");
        }
        if (BackgroundAlbumLogic.albumMarkerRank("album-images-go-here") != 1) {
            throw new AssertionError("rank bare");
        }
        if (BackgroundAlbumLogic.albumMarkerRank("album-images-go-here (1).txt") != 2) {
            throw new AssertionError("rank uniquified");
        }
        if (BackgroundAlbumLogic.isAlbumMarkerName("sunset.png")) {
            throw new AssertionError("image is not marker");
        }
        if (BackgroundAlbumLogic.isAlbumMarkerName("custom-ponies-go-here.txt")) {
            throw new AssertionError("pony marker is not album marker");
        }
    }

    private static void testSanitizeAlbumFileName() {
        if (!"sunset.png".equals(BackgroundAlbumLogic.sanitizeAlbumFileName("sunset.png"))) {
            throw new AssertionError("plain");
        }
        if (!"foo_bar.jpg".equals(BackgroundAlbumLogic.sanitizeAlbumFileName("foo bar.jpg"))) {
            throw new AssertionError("space");
        }
        if (!"photo.jpeg".equals(BackgroundAlbumLogic.sanitizeAlbumFileName("dir/photo.JPEG"))) {
            throw new AssertionError("path and ext case");
        }
        if (BackgroundAlbumLogic.sanitizeAlbumFileName("notes.txt") != null) {
            throw new AssertionError("txt");
        }
        if (BackgroundAlbumLogic.sanitizeAlbumFileName("album-images-go-here.txt") != null) {
            throw new AssertionError("marker");
        }
        if (!"x.png".equals(BackgroundAlbumLogic.sanitizeAlbumFileName("../x.png"))) {
            throw new AssertionError("basename only");
        }
        if (BackgroundAlbumLogic.sanitizeAlbumFileName("noext") != null) {
            throw new AssertionError("no extension");
        }
        if (!BackgroundAlbumLogic.isImageFileName("a.webp")) {
            throw new AssertionError("webp");
        }
        if (BackgroundAlbumLogic.isImageFileName("a.xml")) {
            throw new AssertionError("xml");
        }
    }

    private static void testUniqueAlbumFileName() {
        java.util.HashSet<String> taken = new java.util.HashSet<String>();
        taken.add("sunset.png");
        if (!"sunset-2.png".equals(BackgroundAlbumLogic.uniqueAlbumFileName("sunset.png", taken))) {
            throw new AssertionError("suffix");
        }
        taken.add("Sunset-2.PNG");
        String third = BackgroundAlbumLogic.uniqueAlbumFileName("sunset.png", taken);
        if (!"sunset-3.png".equals(third)) {
            throw new AssertionError("case-insensitive taken: " + third);
        }
        if (BackgroundAlbumLogic.uniqueAlbumFileName("notes.txt", taken) != null) {
            throw new AssertionError("non-image");
        }
    }

    private static void testImageMagic() {
        byte[] jpeg = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00};
        if (!".jpg".equals(BackgroundAlbumLogic.imageExtensionFromPrefix(jpeg))) {
            throw new AssertionError("jpeg");
        }
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        if (!".png".equals(BackgroundAlbumLogic.imageExtensionFromPrefix(png))) {
            throw new AssertionError("png");
        }
        byte[] gif = new byte[] {'G', 'I', 'F', '8', '9', 'a'};
        if (!".gif".equals(BackgroundAlbumLogic.imageExtensionFromPrefix(gif))) {
            throw new AssertionError("gif");
        }
        if (BackgroundAlbumLogic.imageExtensionFromPrefix(new byte[] {0, 1, 2}) != null) {
            throw new AssertionError("unknown");
        }
        if (!"image/png".equals(BackgroundAlbumLogic.mimeForAlbumFileName("x.png"))) {
            throw new AssertionError("mime png");
        }
        if (!"image/jpeg".equals(BackgroundAlbumLogic.mimeForAlbumFileName("x.JPG"))) {
            throw new AssertionError("mime jpeg");
        }
    }

    private static void testDreamCaption() {
        List<String> hashes = Arrays.asList("aaa", "bbb", "ccc", "aaa");
        List<String> names = Arrays.asList("sunset.png", "  ", null, "shore-2.jpg");
        BackgroundAlbumLogic.DreamCaption named =
                BackgroundAlbumLogic.dreamCaption(hashes, names, "aaa");
        if (!"sunset.png".equals(named.name) || named.savedIndex != 0 || !named.visible()) {
            throw new AssertionError("named first hash");
        }
        BackgroundAlbumLogic.DreamCaption blank =
                BackgroundAlbumLogic.dreamCaption(hashes, names, "bbb");
        if (blank.name != null || blank.savedIndex != 2 || !blank.visible()) {
            throw new AssertionError("blank name uses 1-based index");
        }
        BackgroundAlbumLogic.DreamCaption unnamed =
                BackgroundAlbumLogic.dreamCaption(hashes, names, "ccc");
        if (unnamed.name != null || unnamed.savedIndex != 3 || !unnamed.visible()) {
            throw new AssertionError("null name");
        }
        if (BackgroundAlbumLogic.dreamCaption(hashes, names, null).visible()) {
            throw new AssertionError("null hash");
        }
        if (BackgroundAlbumLogic.dreamCaption(hashes, names, "missing").visible()) {
            throw new AssertionError("not in album");
        }
        if (BackgroundAlbumLogic.dreamCaption(null, names, "aaa").visible()) {
            throw new AssertionError("null album");
        }
        BackgroundAlbumLogic.DreamCaption shortNames =
                BackgroundAlbumLogic.dreamCaption(hashes, Collections.singletonList("only.png"), "bbb");
        if (shortNames.name != null || shortNames.savedIndex != 2) {
            throw new AssertionError("names shorter than hashes");
        }
    }

    private static BackgroundAlbumLogic.MemberFocal focalMember(
            String name, String hash, float x, float y) {
        return new BackgroundAlbumLogic.MemberFocal(name, hash, x, y);
    }

    private static void testFocalSidecar() {
        if (BackgroundAlbumLogic.focalSidecarRank("ponypaper-focals.json") != 0) {
            throw new AssertionError("canonical sidecar");
        }
        if (BackgroundAlbumLogic.focalSidecarRank("PonyPaper-Focals.json.txt") != 1) {
            throw new AssertionError("provider txt suffix");
        }
        if (BackgroundAlbumLogic.focalSidecarRank("meadow.png") != -1) {
            throw new AssertionError("image is not the sidecar");
        }
        if (!BackgroundAlbumLogic.sidecarIsNewer(0L, 0L)) {
            throw new AssertionError("unknown mtime applies once");
        }
        if (BackgroundAlbumLogic.sidecarIsNewer(0L, 5_000L)) {
            throw new AssertionError("unknown mtime after a sync");
        }
        if (BackgroundAlbumLogic.sidecarIsNewer(10_000L, 9_000L)) {
            throw new AssertionError("inside slack");
        }
        if (!BackgroundAlbumLogic.sidecarIsNewer(12_001L, 10_000L)) {
            throw new AssertionError("past slack");
        }
        if (!BackgroundAlbumLogic.shouldPullSidecar(true, false, false)) {
            throw new AssertionError("readable sidecar pulls without a dirty prefs flag");
        }
        if (BackgroundAlbumLogic.shouldPullSidecar(true, false, true)) {
            throw new AssertionError("dirty prefs must push instead of pulling");
        }
        if (BackgroundAlbumLogic.shouldPullSidecar(false, false, false)) {
            throw new AssertionError("missing sidecar");
        }
        if (BackgroundAlbumLogic.shouldPullSidecar(true, true, false)) {
            throw new AssertionError("unreadable sidecar");
        }

        String hashA = hash('a');
        String hashB = hash('b');
        List<BackgroundAlbumLogic.MemberFocal> members = Arrays.asList(
                focalMember("meadow.png", hashA, 0.5f, 0.5f),
                focalMember("forest.png", hashB, 0.2f, 0.8f));
        String doc = "{\n"
                + "  \"version\": 1,\n"
                + "  \"points\": {\n"
                + "    \"meadow.png\": { \"fx\": 0.32, \"fy\": 0.41 },\n"
                + "    \"forest.png\": { \"fx\": 0.2000, \"fy\": 0.8000, \"sha1\": \"" + hashB + "\" },\n"
                + "    \"gone.png\": { \"fx\": 0.1, \"fy\": 0.1 },\n"
                + "    \"nope.txt\": { \"fx\": 0.1, \"fy\": 0.2 }\n"
                + "  },\n"
                + "  \"extra\": true\n"
                + "}";
        BackgroundAlbumLogic.FocalReconcile applied =
                BackgroundAlbumLogic.reconcileFocals(members, doc, true, false);
        if (!applied.appliedSidecar || !applied.membersChanged || applied.replacement != null) {
            throw new AssertionError("pull should apply");
        }
        if (BackgroundAlbumLogic.focalDiffers(applied.focalX[0], 0.32f)
                || BackgroundAlbumLogic.focalDiffers(applied.focalY[0], 0.41f)) {
            throw new AssertionError("meadow " + applied.focalX[0] + "," + applied.focalY[0]);
        }
        if (BackgroundAlbumLogic.focalDiffers(applied.focalX[1], 0.2f)
                || BackgroundAlbumLogic.focalDiffers(applied.focalY[1], 0.8f)) {
            throw new AssertionError("matching sha1 should still apply equal values as unchanged");
        }

        String stale = "{ \"version\": 1, \"points\": { \"meadow.png\": { \"fx\": 0.1, \"fy\": 0.2, \"sha1\": \""
                + hashB + "\" } } }";
        BackgroundAlbumLogic.FocalReconcile skipped =
                BackgroundAlbumLogic.reconcileFocals(members, stale, true, false);
        if (skipped.membersChanged || BackgroundAlbumLogic.focalDiffers(skipped.focalX[0], 0.5f)) {
            throw new AssertionError("sha1 mismatch must not move the point");
        }

        String centre = "{ \"version\": 1, \"points\": { \"forest.png\": { \"fx\": 0.5, \"fy\": 0.5 } } }";
        BackgroundAlbumLogic.FocalReconcile cleared =
                BackgroundAlbumLogic.reconcileFocals(members, centre, true, false);
        if (!cleared.membersChanged || BackgroundAlbumLogic.focalDiffers(cleared.focalY[1], 0.5f)) {
            throw new AssertionError("explicit centre clears");
        }
        if (BackgroundAlbumLogic.focalDiffers(cleared.focalX[0], 0.5f)) {
            throw new AssertionError("absent name stays");
        }

        BackgroundAlbumLogic.FocalReconcile ignored =
                BackgroundAlbumLogic.reconcileFocals(members, doc, false, false);
        if (ignored.membersChanged || ignored.appliedSidecar) {
            throw new AssertionError("older sidecar stays put");
        }

        BackgroundAlbumLogic.FocalDocument badVersion =
                BackgroundAlbumLogic.parseFocalSidecar("{ \"version\": 2, \"points\": {} }");
        if (!badVersion.unsupportedVersion || badVersion.readable) {
            throw new AssertionError("version 2");
        }
        BackgroundAlbumLogic.FocalReconcile keepVersion =
                BackgroundAlbumLogic.reconcileFocals(members,
                        "{ \"version\": 2, \"points\": { \"meadow.png\": { \"fx\": 0.1, \"fy\": 0.1 } } }",
                        true, true);
        if (keepVersion.membersChanged || keepVersion.replacement != null || keepVersion.pushSettled) {
            throw new AssertionError("version 2 must not be applied or replaced");
        }
        if (BackgroundAlbumLogic.parseFocalSidecar("{").readable) {
            throw new AssertionError("broken json");
        }

        List<BackgroundAlbumLogic.MemberFocal> edited = Arrays.asList(
                focalMember("Meadow.png", hashA, 0.25f, 0.5f),
                focalMember("forest.png", hashB, 0.5f, 0.5f),
                focalMember("beach.png", hash('c'), 0.5f, 0.75f));
        String previous = "{ \"version\": 1, \"points\": {"
                + " \"forest.png\": { \"fx\": 0.2000, \"fy\": 0.8000 },"
                + " \"other.png\": { \"fx\": 0.1000, \"fy\": 0.2000 }"
                + " } }";
        BackgroundAlbumLogic.FocalReconcile pushed =
                BackgroundAlbumLogic.reconcileFocals(edited, previous, true, true);
        if (pushed.replacement == null || pushed.appliedSidecar) {
            throw new AssertionError("push writes");
        }
        BackgroundAlbumLogic.FocalDocument written =
                BackgroundAlbumLogic.parseFocalSidecar(pushed.replacement);
        if (!written.readable || written.points.size() != 4) {
            throw new AssertionError("points " + written.points.size() + "\n" + pushed.replacement);
        }
        boolean sawCentre = false;
        boolean sawOther = false;
        boolean sawBeach = false;
        boolean sawMeadow = false;
        for (int i = 0; i < written.points.size(); i++) {
            BackgroundAlbumLogic.FocalPoint point = written.points.get(i);
            if (point.name.equals("forest.png")) {
                sawCentre = !BackgroundAlbumLogic.focalDiffers(point.focalX, 0.5f)
                        && !BackgroundAlbumLogic.focalDiffers(point.focalY, 0.5f);
            } else if (point.name.equals("other.png")) {
                sawOther = !BackgroundAlbumLogic.focalDiffers(point.focalX, 0.1f);
            } else if (point.name.equals("beach.png")) {
                sawBeach = !BackgroundAlbumLogic.focalDiffers(point.focalY, 0.75f)
                        && hash('c').equals(point.sha1);
            } else if (point.name.equals("Meadow.png")) {
                sawMeadow = !BackgroundAlbumLogic.focalDiffers(point.focalX, 0.25f)
                        && hashA.equals(point.sha1);
            }
        }
        if (!sawCentre || !sawOther || !sawBeach || !sawMeadow) {
            throw new AssertionError(pushed.replacement);
        }
        BackgroundAlbumLogic.FocalReconcile again =
                BackgroundAlbumLogic.reconcileFocals(edited, pushed.replacement, false, true);
        if (again.replacement != null || !again.pushSettled) {
            throw new AssertionError("second push is quiet");
        }

        String escaped = "{ \"version\": 1, \"points\": { \"\\u006dedow.png\": { \"fx\": 0.3, \"fy\": 0.4 } } }";
        BackgroundAlbumLogic.FocalDocument unicode = BackgroundAlbumLogic.parseFocalSidecar(escaped);
        if (!unicode.readable || unicode.points.size() != 1
                || !unicode.points.get(0).name.equals("medow.png")) {
            throw new AssertionError("unicode name");
        }
    }
}
