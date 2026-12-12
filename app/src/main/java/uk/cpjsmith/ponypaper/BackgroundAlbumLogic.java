package uk.cpjsmith.ponypaper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure helpers for the saved-background album and screensaver cycle.
 * Android file/pref I/O lives in {@link BackgroundAlbum}.
 */
public final class BackgroundAlbumLogic {

    public static final int HASH_LENGTH = 40;
    public static final int MAX_MEMBERS = 20;
    public static final long MAX_TOTAL_BYTES = 200L * 1024L * 1024L;
    public static final long MAX_MEMBER_BYTES = 64L * 1024L * 1024L;
    public static final int DEFAULT_INTERVAL_MINUTES = 10;
    public static final int MIN_INTERVAL_MINUTES = 5;
    public static final int MAX_INTERVAL_MINUTES = 30;

    /** Subfolder of the linked library tree that holds album images. */
    public static final String ALBUM_DIR_NAME = "album";
    /** SAF display-name prefix; providers often append {@code .txt}. */
    public static final String ALBUM_MARKER_PREFIX = "album-images-go-here";
    public static final String ALBUM_MARKER_LIBRARY_NAME = ALBUM_MARKER_PREFIX + ".txt";
    public static final int MAX_ALBUM_FILE_NAME = 120;
    /**
     * Focal sidecar in {@link #ALBUM_DIR_NAME}. Keyed by album filename.
     * Some document providers append {@code .txt}; {@link #focalSidecarRank}
     * accepts that copy and prefers the bare name.
     */
    public static final String FOCALS_FILE_NAME = "ponypaper-focals.json";
    /** Same slack as the album image mtime compare. */
    public static final long FOCAL_MTIME_SLACK_MS = 2000L;
    /** Points closer than this are the same focal. Matches four decimal places. */
    public static final float FOCAL_EPSILON = 0.00005f;

    private BackgroundAlbumLogic() {}

    /**
     * SHA-1 hex from {@link CustomStorage} ingest (lowercase, 40 chars).
     * Rejects anything that could be a path element.
     */
    public static boolean isSafeHash(String hash) {
        if (hash == null || hash.length() != HASH_LENGTH) return false;
        for (int i = 0; i < hash.length(); i++) {
            char c = hash.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }

    /** True when the screen saver should walk album files instead of the live slot. */
    public static boolean shouldCycle(boolean prefEnabled, int presentCount) {
        return prefEnabled && presentCount >= 2;
    }

    /**
     * Dream reads an album member instead of the live wallpaper slot when
     * auto-cycle is on, or when {@code current} is already an album hash
     * (manual swipe with cycle off). Mix/herd rebuilds must keep that picture.
     */
    public static boolean shouldReadAlbumFile(boolean cyclePrefEnabled,
            List<String> hashes, String current) {
        return shouldReadAlbumFile(cyclePrefEnabled, hashes, current, null, false);
    }

    /**
     * Same as {@link #shouldReadAlbumFile(boolean, List, String)} with a
     * cycle-off swipe pin. {@code resumePinned} plus a still-present
     * {@code lastHash} restores the last swipe across sessions. A leftover
     * auto-cycle cursor without the pin does not: turning cycle off snaps to
     * the live slot.
     */
    public static boolean shouldReadAlbumFile(boolean cyclePrefEnabled,
            List<String> hashes, String current, String lastHash, boolean resumePinned) {
        int n = hashes == null ? 0 : hashes.size();
        if (shouldCycle(cyclePrefEnabled, n)) return true;
        if (indexOfHash(hashes, current) >= 0) return true;
        return !cyclePrefEnabled && resumePinned && indexOfHash(hashes, lastHash) >= 0;
    }

    /**
     * Auto-cycle resume may step when the interval has elapsed. A cycle-off
     * swipe pin must not.
     */
    public static boolean resumeShouldStep(boolean cycleEnabled, boolean intervalElapsed) {
        return cycleEnabled && intervalElapsed;
    }

    /**
     * Persist {@code lastCycleHash} as a cycle-off swipe pin only for an
     * album-walk install. The live-slot paint (turning cycle off) must not
     * overwrite the auto-cycle cursor.
     */
    public static boolean shouldPersistSwipePin(boolean cycleEnabled, boolean albumWalk,
            boolean hashInAlbum) {
        return !cycleEnabled && albumWalk && hashInAlbum;
    }

    /**
     * Index of {@code wallpaperHash} in {@code hashes}, or 0 when missing/empty.
     * {@code -1} when the list is empty.
     */
    public static int startingIndex(List<String> hashes, String wallpaperHash) {
        if (hashes == null || hashes.isEmpty()) return -1;
        if (wallpaperHash != null) {
            for (int i = 0; i < hashes.size(); i++) {
                if (wallpaperHash.equals(hashes.get(i))) return i;
            }
        }
        return 0;
    }

    public static String startingHash(List<String> hashes, String wallpaperHash) {
        int i = startingIndex(hashes, wallpaperHash);
        if (i < 0) return null;
        return hashes.get(i);
    }

    /**
     * File to show while cycling. Keep {@code current} across herd rebuilds
     * (mix shuffle) so the album timer is not reset to the wallpaper slot.
     */
    public static String cycleFileHash(List<String> hashes, String current,
            String wallpaperHash) {
        return cycleFileHash(hashes, current, null, wallpaperHash);
    }

    /**
     * Same as {@link #cycleFileHash(List, String, String)} with a persisted
     * screensaver cursor between {@code current} and {@code wallpaperHash}.
     * Missing or unknown {@code lastCycleHash} is ignored.
     */
    public static String cycleFileHash(List<String> hashes, String current,
            String lastCycleHash, String wallpaperHash) {
        if (indexOfHash(hashes, current) >= 0) return current;
        if (indexOfHash(hashes, lastCycleHash) >= 0) return lastCycleHash;
        return startingHash(hashes, wallpaperHash);
    }

    /**
     * First paint of a new dream session. In-session {@code current} is kept
     * even when the interval has elapsed (the timer path advances). Otherwise
     * one step forward from a still-present {@code lastCycleHash} when
     * {@code intervalElapsed}, never several. Falls through to
     * {@link #cycleFileHash(List, String, String, String)}.
     */
    public static String resumeFileHash(List<String> hashes, String current,
            String lastCycleHash, String wallpaperHash, boolean intervalElapsed) {
        if (indexOfHash(hashes, current) >= 0) return current;
        if (intervalElapsed && indexOfHash(hashes, lastCycleHash) >= 0) {
            String next = nextHash(hashes, lastCycleHash);
            if (next != null) return next;
        }
        return cycleFileHash(hashes, current, lastCycleHash, wallpaperHash);
    }

    /**
     * True when a persisted {@code lastShownElapsed} is old enough that the
     * next dream session should step one album image. {@code 0} or a value
     * after {@code nowElapsedRealtime} (reboot) is not elapsed.
     */
    public static boolean intervalElapsed(long nowElapsedRealtime, long lastShownElapsed,
            long intervalMs) {
        if (lastShownElapsed <= 0L || intervalMs <= 0L) return false;
        if (lastShownElapsed > nowElapsedRealtime) return false;
        return nowElapsedRealtime - lastShownElapsed >= intervalMs;
    }

    /**
     * In-session cycle clock seed on the elapsedRealtime basis. {@code 0} means
     * unset: the first tick starts a full interval. When resuming the same
     * image, returns {@code lastShownElapsed} so remaining wait is preserved.
     * Reboot ({@code lastShownElapsed > nowElapsed}) and a stepped-forward
     * image both return 0.
     */
    public static long seedCycleElapsedMs(long nowElapsed, long lastShownElapsed,
            boolean resumeSameImage) {
        if (!resumeSameImage) return 0L;
        if (lastShownElapsed <= 0L || lastShownElapsed > nowElapsed) return 0L;
        return lastShownElapsed;
    }

    /**
     * Next hash after {@code current} in list order, wrapping. If {@code current}
     * is missing, returns the first member. Null when the list is empty.
     */
    public static String nextHash(List<String> hashes, String current) {
        return stepHash(hashes, current, 1);
    }

    /**
     * Next hash after {@code current} in list order. Does not wrap. Null when
     * {@code current} is missing or last, or when the list has fewer than two
     * entries.
     */
    public static String nextHashAfter(List<String> hashes, String current) {
        int i = indexOfHash(hashes, current);
        if (i < 0 || hashes == null || i + 1 >= hashes.size()) return null;
        return hashes.get(i + 1);
    }

    /**
     * Previous hash before {@code current} in list order, wrapping. If
     * {@code current} is missing, returns the first member. Null when the list
     * is empty.
     */
    public static String previousHash(List<String> hashes, String current) {
        return stepHash(hashes, current, -1);
    }

    /**
     * Neighbor of {@code current}. {@code direction < 0} is previous, anything
     * else is next. Same missing-current / empty / singleton rules as
     * {@link #nextHash}.
     */
    public static String stepHash(List<String> hashes, String current, int direction) {
        if (hashes == null || hashes.isEmpty()) return null;
        if (hashes.size() == 1) return hashes.get(0);
        int i = indexOfHash(hashes, current);
        if (i < 0) return hashes.get(0);
        int n = hashes.size();
        if (direction < 0) {
            return hashes.get((i + n - 1) % n);
        }
        return hashes.get((i + 1) % n);
    }

    /**
     * Target hash for a manual album step. {@code pending} is the last
     * coalesced request, {@code loading} the in-flight decode, {@code displayed}
     * what is on screen. The first non-null in that order is the origin.
     */
    public static String stepFrom(List<String> hashes, String displayed,
            String loading, String pending, int direction) {
        String from = pending != null ? pending : loading != null ? loading : displayed;
        return stepHash(hashes, from, direction);
    }

    private static int indexOfHash(List<String> hashes, String current) {
        if (hashes == null || current == null) return -1;
        for (int n = 0; n < hashes.size(); n++) {
            if (current.equals(hashes.get(n))) return n;
        }
        return -1;
    }

    /**
     * Cycle interval from a minutes preference string. Invalid values become
     * {@link #DEFAULT_INTERVAL_MINUTES}. Clamped to
     * [{@link #MIN_INTERVAL_MINUTES}, {@link #MAX_INTERVAL_MINUTES}].
     */
    public static long intervalMs(String raw) {
        int minutes = DEFAULT_INTERVAL_MINUTES;
        if (raw != null) {
            try {
                minutes = Integer.parseInt(raw.trim());
            } catch (NumberFormatException ignored) {
                minutes = DEFAULT_INTERVAL_MINUTES;
            }
        }
        if (minutes < MIN_INTERVAL_MINUTES) minutes = MIN_INTERVAL_MINUTES;
        if (minutes > MAX_INTERVAL_MINUTES) minutes = MAX_INTERVAL_MINUTES;
        return minutes * 60L * 1000L;
    }

    /**
     * True when {@code extraBytes} can join {@code count} members totalling
     * {@code totalBytes} without exceeding the album caps.
     */
    public static boolean canFit(int count, long totalBytes, long extraBytes) {
        if (extraBytes < 0 || extraBytes > MAX_MEMBER_BYTES) return false;
        if (count < 0 || totalBytes < 0) return false;
        return count < MAX_MEMBERS && totalBytes + extraBytes <= MAX_TOTAL_BYTES;
    }

    /**
     * {@code custom-ponies-go-here.txt}-style marker in {@link #ALBUM_DIR_NAME},
     * including SAF {@code (N)} copies.
     */
    public static boolean isAlbumMarkerName(String displayName) {
        return albumMarkerRank(displayName) >= 0;
    }

    /**
     * 0 = canonical {@code .txt}, 1 = prefix only, 2 = uniquified copy,
     * {@code -1} = not a marker.
     */
    public static int albumMarkerRank(String displayName) {
        if (displayName == null) return -1;
        String name = displayName.trim().toLowerCase(Locale.US);
        if (!name.startsWith(ALBUM_MARKER_PREFIX)) return -1;
        if (ALBUM_MARKER_LIBRARY_NAME.equals(name)) return 0;
        if (ALBUM_MARKER_PREFIX.equals(name)) return 1;
        String rest = name.substring(ALBUM_MARKER_PREFIX.length());
        if (rest.startsWith(".txt")) {
            rest = rest.substring(4);
        } else if (rest.endsWith(".txt")) {
            rest = rest.substring(0, rest.length() - 4);
        }
        rest = rest.trim();
        if (rest.length() == 0) return 1;
        if (rest.charAt(0) != '(' || rest.charAt(rest.length() - 1) != ')') return -1;
        String inner = rest.substring(1, rest.length() - 1);
        if (inner.length() == 0) return -1;
        for (int i = 0; i < inner.length(); i++) {
            char ch = inner.charAt(i);
            if (ch < '0' || ch > '9') return -1;
        }
        return 2;
    }

    public static boolean isImageExtension(String ext) {
        if (ext == null || ext.length() == 0) return false;
        String e = ext.toLowerCase(Locale.US);
        if (e.charAt(0) != '.') e = "." + e;
        return e.equals(".jpg") || e.equals(".jpeg") || e.equals(".jpe") || e.equals(".jfif")
                || e.equals(".png") || e.equals(".webp") || e.equals(".gif") || e.equals(".bmp");
    }

    public static boolean isImageFileName(String name) {
        if (name == null) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot >= name.length() - 1) return false;
        return isImageExtension(name.substring(dot));
    }

    /**
     * Safe basename for an album folder file. Path segments stripped, marker
     * names rejected, only {@code [A-Za-z0-9._-]} kept, image extension required.
     *
     * @return sanitized name, or null if nothing usable remains
     */
    public static String sanitizeAlbumFileName(String raw) {
        if (raw == null) return null;
        String name = raw.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            return null;
        }
        if (isAlbumMarkerName(name)) return null;
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot >= name.length() - 1) return null;
        String ext = name.substring(dot).toLowerCase(Locale.US);
        if (!isImageExtension(ext)) return null;
        String base = name.substring(0, dot);
        StringBuilder sb = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char ch = base.charAt(i);
            if ((ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '_' || ch == '-') {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        String safeBase = sb.toString();
        while (safeBase.startsWith(".")) {
            safeBase = safeBase.substring(1);
        }
        if (safeBase.isEmpty() || safeBase.equals(".") || safeBase.equals("..")) {
            return null;
        }
        int maxBase = MAX_ALBUM_FILE_NAME - ext.length();
        if (maxBase < 1) return null;
        if (safeBase.length() > maxBase) {
            safeBase = safeBase.substring(0, maxBase);
        }
        return safeBase + ext;
    }

    /**
     * {@code desired} if unused, otherwise {@code base-2.ext}, {@code base-3.ext},
     * … Comparison is case-insensitive.
     */
    public static String uniqueAlbumFileName(String desired, Collection<String> taken) {
        String sanitized = sanitizeAlbumFileName(desired);
        if (sanitized == null) return null;
        if (!containsIgnoreCase(taken, sanitized)) return sanitized;
        int dot = sanitized.lastIndexOf('.');
        String base = sanitized.substring(0, dot);
        String ext = sanitized.substring(dot);
        for (int n = 2; n < 1000; n++) {
            String candidate = base + "-" + n + ext;
            if (candidate.length() > MAX_ALBUM_FILE_NAME) {
                int keep = MAX_ALBUM_FILE_NAME - ext.length() - ("-" + n).length();
                if (keep < 1) return null;
                candidate = base.substring(0, Math.min(keep, base.length())) + "-" + n + ext;
            }
            if (!containsIgnoreCase(taken, candidate)) return candidate;
        }
        return null;
    }

    public static boolean containsIgnoreCase(Collection<String> names, String value) {
        if (names == null || value == null) return false;
        for (String name : names) {
            if (name != null && name.equalsIgnoreCase(value)) return true;
        }
        return false;
    }

    /**
     * Image extension (including the dot) from a file prefix, or null.
     */
    public static String imageExtensionFromPrefix(byte[] prefix) {
        if (prefix == null || prefix.length < 3) return null;
        if ((prefix[0] & 0xff) == 0xff && (prefix[1] & 0xff) == 0xd8 && (prefix[2] & 0xff) == 0xff) {
            return ".jpg";
        }
        if (prefix.length >= 8
                && (prefix[0] & 0xff) == 0x89
                && prefix[1] == 0x50 && prefix[2] == 0x4e && prefix[3] == 0x47
                && prefix[4] == 0x0d && prefix[5] == 0x0a
                && prefix[6] == 0x1a && prefix[7] == 0x0a) {
            return ".png";
        }
        if (prefix[0] == 'G' && prefix[1] == 'I' && prefix[2] == 'F') {
            return ".gif";
        }
        if (prefix[0] == 'B' && prefix[1] == 'M') {
            return ".bmp";
        }
        if (prefix.length >= 12
                && prefix[0] == 'R' && prefix[1] == 'I' && prefix[2] == 'F' && prefix[3] == 'F'
                && prefix[8] == 'W' && prefix[9] == 'E' && prefix[10] == 'B' && prefix[11] == 'P') {
            return ".webp";
        }
        return null;
    }

    /**
     * Label for the dream image identified by {@code hash}.
     *
     * <p>{@link DreamCaption#name} is the stored album filename. A blank name
     * leaves that null and sets {@link DreamCaption#savedIndex} to the
     * 1-based position in {@code hashes} (same order as Saved backgrounds).
     * A null hash, or a hash that is not in the album, is hidden — a flat
     * fill has no file to name. The first matching hash wins.
     */
    public static DreamCaption dreamCaption(List<String> hashes, List<String> names, String hash) {
        if (hash == null || hashes == null) return DreamCaption.HIDDEN;
        int index = -1;
        for (int i = 0; i < hashes.size(); i++) {
            if (hash.equals(hashes.get(i))) {
                index = i;
                break;
            }
        }
        if (index < 0) return DreamCaption.HIDDEN;
        String name = null;
        if (names != null && index < names.size()) {
            name = names.get(index);
        }
        if (name != null) {
            name = name.trim();
            if (name.length() == 0) name = null;
        }
        if (name != null) return new DreamCaption(name, 0);
        return new DreamCaption(null, index + 1);
    }

    /**
     * Dream chrome label for one album image. {@link #HIDDEN} when the dream
     * is not showing a saved background.
     */
    public static final class DreamCaption {
        static final DreamCaption HIDDEN = new DreamCaption(null, 0);

        /** Stored filename, or null when the member has no name. */
        public final String name;
        /**
         * 1-based album position when {@link #name} is null and this image is
         * in the album. {@code 0} when named or hidden.
         */
        public final int savedIndex;

        private DreamCaption(String name, int savedIndex) {
            this.name = name;
            this.savedIndex = savedIndex;
        }

        public boolean visible() {
            return name != null || savedIndex > 0;
        }
    }

    public static String mimeForAlbumFileName(String name) {
        if (name == null) return "application/octet-stream";
        int dot = name.lastIndexOf('.');
        if (dot < 0) return "application/octet-stream";
        String ext = name.substring(dot).toLowerCase(Locale.US);
        if (ext.equals(".jpg") || ext.equals(".jpeg") || ext.equals(".jpe") || ext.equals(".jfif")) {
            return "image/jpeg";
        }
        if (ext.equals(".png")) return "image/png";
        if (ext.equals(".webp")) return "image/webp";
        if (ext.equals(".gif")) return "image/gif";
        if (ext.equals(".bmp")) return "image/bmp";
        return "application/octet-stream";
    }

    /**
     * 0 = {@link #FOCALS_FILE_NAME}, 1 = the same name with a provider {@code .txt}
     * suffix, {@code -1} = not the sidecar.
     */
    public static int focalSidecarRank(String displayName) {
        if (displayName == null) return -1;
        String name = displayName.trim().toLowerCase(Locale.US);
        if (name.equals(FOCALS_FILE_NAME)) return 0;
        if (name.equals(FOCALS_FILE_NAME + ".txt")) return 1;
        return -1;
    }

    /**
     * True when {@code sidecarMtime} should replace the focals last applied.
     * An unknown mtime ({@code <= 0}) applies once, while {@code syncedMs} is still 0.
     * Album sync does not use this for pulls: in-place sidecar overwrites often
     * keep {@code LAST_MODIFIED}, so a readable file is applied unless prefs are dirty.
     */
    public static boolean sidecarIsNewer(long sidecarMtime, long syncedMs) {
        if (sidecarMtime <= 0L) return syncedMs <= 0L;
        return sidecarMtime > syncedMs + FOCAL_MTIME_SLACK_MS;
    }

    /**
     * Pull sidecar points when the file can be read and Settings is not waiting
     * to push. Mtime is ignored on purpose.
     */
    public static boolean shouldPullSidecar(boolean filePresent, boolean fileUnusable,
            boolean prefsDirty) {
        return filePresent && !fileUnusable && !prefsDirty;
    }

    public static boolean focalDiffers(float a, float b) {
        float da = BackgroundFit.clampFocal(a);
        float db = BackgroundFit.clampFocal(b);
        float delta = da - db;
        if (delta < 0f) delta = -delta;
        return delta > FOCAL_EPSILON;
    }

    /** One album image the sidecar merge can see. {@code name} may be unsanitized. */
    public static final class MemberFocal {
        public final String name;
        public final String hash;
        public final float focalX;
        public final float focalY;

        public MemberFocal(String name, String hash, float focalX, float focalY) {
            this.name = name;
            this.hash = hash;
            this.focalX = focalX;
            this.focalY = focalY;
        }
    }

    /** One sidecar entry. {@code sha1} is null when the file did not name a hash. */
    public static final class FocalPoint {
        public final String name;
        public final float focalX;
        public final float focalY;
        public final String sha1;

        public FocalPoint(String name, float focalX, float focalY, String sha1) {
            this.name = name;
            this.focalX = focalX;
            this.focalY = focalY;
            this.sha1 = sha1;
        }
    }

    /** Parsed sidecar. {@code unsupportedVersion} must not be overwritten or applied. */
    public static final class FocalDocument {
        public final boolean readable;
        public final boolean unsupportedVersion;
        public final ArrayList<FocalPoint> points;

        FocalDocument(boolean readable, boolean unsupportedVersion, ArrayList<FocalPoint> points) {
            this.readable = readable;
            this.unsupportedVersion = unsupportedVersion;
            this.points = points;
        }
    }

    /**
     * Result of comparing prefs focals with the sidecar text.
     * {@code replacement} is the document to write, or null to leave the file.
     */
    public static final class FocalReconcile {
        public final float[] focalX;
        public final float[] focalY;
        public final boolean membersChanged;
        public final String replacement;
        /** A newer readable sidecar was applied. Record its mtime. */
        public final boolean appliedSidecar;
        /** A prefs push already matches the file, or there was nothing to publish. */
        public final boolean pushSettled;

        FocalReconcile(float[] focalX, float[] focalY, boolean membersChanged,
                String replacement, boolean appliedSidecar, boolean pushSettled) {
            this.focalX = focalX;
            this.focalY = focalY;
            this.membersChanged = membersChanged;
            this.replacement = replacement;
            this.appliedSidecar = appliedSidecar;
            this.pushSettled = pushSettled;
        }
    }

    /**
     * Read {@code album/ponypaper-focals.json}. Null, blank, and malformed text
     * are unreadable. Version other than 1 is unsupported and left untouched.
     * A missing {@code version} is accepted. Unknown keys are ignored.
     */
    public static FocalDocument parseFocalSidecar(String text) {
        ArrayList<FocalPoint> empty = new ArrayList<FocalPoint>();
        if (text == null) return new FocalDocument(false, false, empty);
        String body = text;
        if (body.length() > 0 && body.charAt(0) == '\uFEFF') body = body.substring(1);
        if (body.trim().length() == 0) return new FocalDocument(false, false, empty);
        try {
            return parseFocalDocument(body);
        } catch (RuntimeException e) {
            return new FocalDocument(false, false, empty);
        }
    }

    /**
     * Apply or publish focals.
     *
     * <p>A listed name updates that member, including an explicit centre.
     * A name that is absent leaves the member alone. A {@code sha1} that does
     * not match the member hash skips that entry. {@code pushPrefs} writes the
     * member points back: off-centre points are added, and a centre point is
     * written only when the file already has that name. Other names stay.
     * An unsupported version is neither applied nor replaced.
     */
    public static FocalReconcile reconcileFocals(List<MemberFocal> members, String sidecarText,
            boolean sidecarNewer, boolean pushPrefs) {
        int n = members == null ? 0 : members.size();
        float[] fx = new float[n];
        float[] fy = new float[n];
        for (int i = 0; i < n; i++) {
            MemberFocal member = members.get(i);
            fx[i] = BackgroundFit.clampFocal(member.focalX);
            fy[i] = BackgroundFit.clampFocal(member.focalY);
        }
        FocalDocument doc = parseFocalSidecar(sidecarText);
        if (doc.unsupportedVersion) {
            return new FocalReconcile(fx, fy, false, null, false, false);
        }
        if (!pushPrefs) {
            if (!(sidecarNewer && doc.readable)) {
                return new FocalReconcile(fx, fy, false, null, false, false);
            }
            boolean changed = applyFocalPoints(members, doc.points, fx, fy);
            return new FocalReconcile(fx, fy, changed, null, true, false);
        }
        LinkedHashMap<String, FocalPoint> desired = new LinkedHashMap<String, FocalPoint>();
        if (doc.readable) {
            for (int i = 0; i < doc.points.size(); i++) {
                FocalPoint point = doc.points.get(i);
                desired.put(point.name.toLowerCase(Locale.US), point);
            }
        }
        boolean structural = false;
        for (int i = 0; i < n; i++) {
            String name = sanitizeAlbumFileName(members.get(i).name);
            if (name == null) continue;
            String key = name.toLowerCase(Locale.US);
            FocalPoint prev = desired.get(key);
            boolean centre = !focalDiffers(fx[i], BackgroundFit.FOCAL_CENTER)
                    && !focalDiffers(fy[i], BackgroundFit.FOCAL_CENTER);
            if (centre && prev == null) continue;
            if (prev != null && !focalDiffers(prev.focalX, fx[i]) && !focalDiffers(prev.focalY, fy[i])) {
                continue;
            }
            String sha = isSafeHash(members.get(i).hash) ? members.get(i).hash : null;
            desired.put(key, new FocalPoint(name, fx[i], fy[i], sha));
            structural = true;
        }
        if (!structural) {
            return new FocalReconcile(fx, fy, false, null, false, true);
        }
        return new FocalReconcile(fx, fy, false, formatFocalSidecar(desired), false, false);
    }

    private static boolean applyFocalPoints(List<MemberFocal> members, List<FocalPoint> points,
            float[] fx, float[] fy) {
        boolean changed = false;
        if (members == null || points == null) return false;
        for (int p = 0; p < points.size(); p++) {
            FocalPoint point = points.get(p);
            for (int i = 0; i < members.size(); i++) {
                String name = sanitizeAlbumFileName(members.get(i).name);
                if (name == null || !name.equalsIgnoreCase(point.name)) continue;
                if (point.sha1 != null && !point.sha1.equals(members.get(i).hash)) continue;
                if (!focalDiffers(fx[i], point.focalX) && !focalDiffers(fy[i], point.focalY)) {
                    continue;
                }
                fx[i] = point.focalX;
                fy[i] = point.focalY;
                changed = true;
            }
        }
        return changed;
    }

    static String formatFocalSidecar(Map<String, FocalPoint> points) {
        ArrayList<FocalPoint> ordered = new ArrayList<FocalPoint>(points.values());
        Collections.sort(ordered, new Comparator<FocalPoint>() {
            @Override
            public int compare(FocalPoint a, FocalPoint b) {
                return a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
            }
        });
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"version\": 1,\n  \"points\": {");
        if (ordered.isEmpty()) {
            sb.append("}\n}\n");
            return sb.toString();
        }
        sb.append('\n');
        for (int i = 0; i < ordered.size(); i++) {
            FocalPoint point = ordered.get(i);
            sb.append("    ");
            sb.append(jsonString(point.name));
            sb.append(": { \"fx\": ");
            sb.append(formatFocalComponent(point.focalX));
            sb.append(", \"fy\": ");
            sb.append(formatFocalComponent(point.focalY));
            if (isSafeHash(point.sha1)) {
                sb.append(", \"sha1\": ");
                sb.append(jsonString(point.sha1));
            }
            sb.append(" }");
            if (i + 1 < ordered.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  }\n}\n");
        return sb.toString();
    }

    static String formatFocalComponent(float value) {
        return String.format(Locale.US, "%.4f", (double) BackgroundFit.clampFocal(value));
    }

    private static FocalDocument parseFocalDocument(String text) {
        JsonCursor cursor = new JsonCursor(text);
        cursor.expect('{');
        boolean sawVersion = false;
        boolean unsupported = false;
        ArrayList<FocalPoint> points = new ArrayList<FocalPoint>();
        if (!cursor.eat('}')) {
            while (true) {
                String key = cursor.string();
                cursor.expect(':');
                if ("version".equals(key)) {
                    sawVersion = true;
                    cursor.skip();
                    if (cursor.i >= cursor.s.length()) throw new IllegalArgumentException("version");
                    char c = cursor.s.charAt(cursor.i);
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        double version = cursor.number();
                        if (version != 1.0d) unsupported = true;
                    } else {
                        cursor.skipValue();
                        unsupported = true;
                    }
                } else if ("points".equals(key)) {
                    points = cursor.focalPoints();
                } else {
                    cursor.skipValue();
                }
                if (cursor.eat('}')) break;
                cursor.expect(',');
            }
        }
        cursor.skip();
        if (cursor.i != cursor.s.length()) throw new IllegalArgumentException("trailing");
        if (!sawVersion) {
            // Hand-written files may omit version. Treat them as version 1.
        }
        if (unsupported) return new FocalDocument(false, true, new ArrayList<FocalPoint>());
        return new FocalDocument(true, false, points);
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Tiny JSON reader for the focal sidecar. Rejects anything it cannot place. */
    private static final class JsonCursor {
        final String s;
        int i;

        JsonCursor(String s) {
            this.s = s;
        }

        void skip() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') i++;
                else break;
            }
        }

        boolean eat(char want) {
            skip();
            if (i < s.length() && s.charAt(i) == want) {
                i++;
                return true;
            }
            return false;
        }

        void expect(char want) {
            if (!eat(want)) throw new IllegalArgumentException(String.valueOf(want));
        }

        String string() {
            skip();
            if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("string");
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw new IllegalArgumentException("escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"':
                        case '\\':
                        case '/':
                            sb.append(e);
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (i + 4 > s.length()) throw new IllegalArgumentException("u");
                            int cp = Integer.parseInt(s.substring(i, i + 4), 16);
                            sb.append((char) cp);
                            i += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("escape");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("control");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated");
        }

        double number() {
            skip();
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                throw new IllegalArgumentException("number");
            }
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i < s.length() && s.charAt(i) == '.') {
                i++;
                if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                    throw new IllegalArgumentException("fraction");
                }
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                    throw new IllegalArgumentException("exponent");
                }
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            }
            if (i == start) throw new IllegalArgumentException("number");
            return Double.parseDouble(s.substring(start, i));
        }

        void skipLiteral() {
            skip();
            if (startsWith("true") || startsWith("null")) {
                i += 4;
                return;
            }
            if (startsWith("false")) {
                i += 5;
                return;
            }
            throw new IllegalArgumentException("literal");
        }

        boolean startsWith(String token) {
            return i + token.length() <= s.length() && s.startsWith(token, i);
        }

        void skipValue() {
            skip();
            if (i >= s.length()) throw new IllegalArgumentException("value");
            char c = s.charAt(i);
            if (c == '"') {
                string();
                return;
            }
            if (c == '{') {
                skipObject();
                return;
            }
            if (c == '[') {
                skipArray();
                return;
            }
            if (c == 't' || c == 'f' || c == 'n') {
                skipLiteral();
                return;
            }
            number();
        }

        void skipObject() {
            expect('{');
            if (eat('}')) return;
            while (true) {
                string();
                expect(':');
                skipValue();
                if (eat('}')) return;
                expect(',');
            }
        }

        void skipArray() {
            expect('[');
            if (eat(']')) return;
            while (true) {
                skipValue();
                if (eat(']')) return;
                expect(',');
            }
        }

        ArrayList<FocalPoint> focalPoints() {
            ArrayList<FocalPoint> out = new ArrayList<FocalPoint>();
            expect('{');
            if (eat('}')) return out;
            while (true) {
                String rawName = string();
                expect(':');
                skip();
                if (i >= s.length() || s.charAt(i) != '{') throw new IllegalArgumentException("point");
                FocalPoint point = focalPoint(rawName);
                if (point != null) {
                    for (int n = out.size() - 1; n >= 0; n--) {
                        if (out.get(n).name.equalsIgnoreCase(point.name)) out.remove(n);
                    }
                    out.add(point);
                }
                if (eat('}')) return out;
                expect(',');
            }
        }

        FocalPoint focalPoint(String rawName) {
            expect('{');
            boolean sawX = false;
            boolean sawY = false;
            float fx = BackgroundFit.FOCAL_CENTER;
            float fy = BackgroundFit.FOCAL_CENTER;
            String sha = null;
            if (!eat('}')) {
                while (true) {
                    String key = string();
                    expect(':');
                    if ("fx".equals(key)) {
                        fx = BackgroundFit.clampFocal((float) number());
                        sawX = true;
                    } else if ("fy".equals(key)) {
                        fy = BackgroundFit.clampFocal((float) number());
                        sawY = true;
                    } else if ("sha1".equals(key)) {
                        String value = string();
                        if (isSafeHash(value)) sha = value;
                    } else {
                        skipValue();
                    }
                    if (eat('}')) break;
                    expect(',');
                }
            }
            if (!sawX && !sawY) return null;
            String name = sanitizeAlbumFileName(rawName);
            if (name == null) return null;
            return new FocalPoint(name, fx, fy, sha);
        }
    }
}
