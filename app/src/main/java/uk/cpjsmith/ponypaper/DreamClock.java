package uk.cpjsmith.ponypaper;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.format.DateFormat;
import java.text.DateFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/**
 * Everyday Clock–style digital overlay for the screensaver: large time and an
 * optional date line, sized relative to the surface so it stays readable on
 * phones and tablets without covering the whole herd.
 *
 * <p>Type scales with the short side of the canvas, with a larger fraction in
 * landscape so the clock reads bigger when the device is docked horizontally.
 * {@link DreamClockLayout} multiplies that size and picks the rest point
 * separately for each orientation.
 *
 * <p>Position drifts slowly in a Lissajous path around the chosen rest point
 * so the same pixels are not lit for hours on a docked OLED. Near an edge the
 * drift shrinks so the text stays on the canvas.
 */
final class DreamClock {

    /** Shared by portrait and landscape. {@code white} or {@code black}. */
    static final String PREF_COLOUR = "pref_dream_clock_colour";
    static final String COLOUR_WHITE = "white";
    static final String COLOUR_BLACK = "black";

    /** Soft white; remains legible when the dream is dimmed. */
    private static final int INK_WHITE = 0xE6FFFFFF;
    private static final int HALO_DARK = 0x99000000;
    /** Soft black, same opacity as {@link #INK_WHITE}, for light scenes. */
    private static final int INK_BLACK = 0xE6000000;
    /**
     * Light halo at the same strength as {@link #HALO_DARK}, so black ink
     * keeps a soft edge on a pale background.
     */
    private static final int HALO_LIGHT = 0x99FFFFFF;

    /** Lexend faces under {@code assets/font/}. */
    private static final String TIME_FONT_ASSET = "font/Lexend-SemiBold.ttf";
    private static final String DATE_FONT_ASSET = "font/Lexend-Medium.ttf";

    /**
     * Horizontal drift period. Incommensurate with {@link #DRIFT_PERIOD_Y_MS}
     * so the path does not retrace a simple line or small loop.
     */
    private static final long DRIFT_PERIOD_X_MS = 97_000;
    private static final long DRIFT_PERIOD_Y_MS = 139_000;
    /** Max offset from rest as a fraction of width / height (±). */
    private static final float DRIFT_AMPLITUDE_X = 0.06f;
    private static final float DRIFT_AMPLITUDE_Y = 0.05f;

    private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint datePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Calendar calendar = Calendar.getInstance();

    private SimpleDateFormat timeFormat;
    private SimpleDateFormat dateFormat;
    private boolean last24Hour = false;
    private Locale lastLocale = null;
    private int lastWidth = 0;
    private int lastHeight = 0;
    private int lastScalePercent = -1;
    private boolean typefacesLoaded = false;
    /**
     * Layout offsets computed when type size changes (integer pixels). Fixed so
     * time and date stay a rigid block as the drift path crosses subpixel
     * boundaries — independent glyph rounding used to make the date lead, then
     * snap back under the time.
     */
    private float timeBaselineFromCy = 0f;
    private float dateBaselineOffset = 0f;
    /** Blur radii last applied, so a colour change can restamp the halo. */
    private float timeShadowRadius = 8f;
    private float dateShadowRadius = 4f;
    private int shadowColour = HALO_DARK;

    DreamClock() {
        timePaint.setColor(INK_WHITE);
        timePaint.setTextAlign(Paint.Align.CENTER);
        // System faces until Lexend is loaded from assets on first draw.
        timePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        datePaint.setColor(INK_WHITE);
        datePaint.setTextAlign(Paint.Align.CENTER);
        datePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        applyShadow();
    }

    /**
     * Draws the clock on {@code canvas}, with a slow position drift around the
     * anchor from {@code prefs}. Call after the scene so the digits sit above
     * ponies and the background. A null {@code prefs} uses the built-in
     * upper-centre, 100% layout.
     */
    void draw(Canvas canvas, Context context, boolean showDate, SharedPreferences prefs) {
        if (canvas == null || context == null) return;
        int width = canvas.getWidth();
        int height = canvas.getHeight();
        if (width <= 0 || height <= 0) return;

        ensureTypefaces(context);
        syncInk(prefs);
        int scalePercent = DreamClockLayout.scalePercent(prefs, width, height);
        ensureFormats(context, width, height, scalePercent);

        calendar.setTimeInMillis(System.currentTimeMillis());
        String timeText = timeFormat.format(calendar.getTime());
        String dateText = showDate ? dateFormat.format(calendar.getTime()) : null;

        float blockWidth = timePaint.measureText(timeText);
        if (dateText != null) {
            blockWidth = Math.max(blockWidth, datePaint.measureText(dateText));
        }
        float[] ext = new float[2];
        fillExtents(dateText != null, ext);
        float topExtent = ext[0];
        float bottomExtent = ext[1];

        String anchor = DreamClockLayout.anchor(prefs, width, height);
        float restCx = DreamClockLayout.restCx(width, height, anchor, blockWidth);
        float restCy = DreamClockLayout.restCy(
                width, height, anchor, topExtent, bottomExtent);

        // Lissajous around the rest point. Amplitude shrinks near the edges
        // so a corner clock stays on the canvas.
        long t = SystemClock.uptimeMillis();
        double phaseX = (2.0 * Math.PI * (t % DRIFT_PERIOD_X_MS)) / DRIFT_PERIOD_X_MS;
        double phaseY = (2.0 * Math.PI * (t % DRIFT_PERIOD_Y_MS)) / DRIFT_PERIOD_Y_MS;
        float pad = DreamClockLayout.driftPad(width, height);
        float cx = DreamClockLayout.placeAxis(
                restCx,
                pad + blockWidth * 0.5f,
                width - pad - blockWidth * 0.5f,
                (float) Math.sin(phaseX),
                width * DRIFT_AMPLITUDE_X);
        // Cosine on Y (plus a fixed phase) fills a 2D region, not a diagonal line.
        float cy = DreamClockLayout.placeAxis(
                restCy,
                pad + topExtent,
                height - pad - bottomExtent,
                (float) Math.cos(phaseY + Math.PI * 0.25),
                height * DRIFT_AMPLITUDE_Y);

        // Pixel-align the shared origin so time and date stay a rigid block.
        // Without this, different type sizes round subpixel positions independently
        // and the date appears to lead the drift, then snap back.
        float cxPx = Math.round(cx);
        float timeBaseline = Math.round(cy + timeBaselineFromCy);

        canvas.drawText(timeText, cxPx, timeBaseline, timePaint);

        if (dateText != null) {
            canvas.drawText(dateText, cxPx, timeBaseline + dateBaselineOffset, datePaint);
        }
    }

    /**
     * Axis-aligned region the clock ink and halo can occupy, including the
     * full drift swing. Width uses a wide time and date sample so the box
     * does not change every minute. Null when the surface is empty.
     * {@code showDate} must match the date line the clock actually draws.
     */
    float[] reachableBounds(Context context, int width, int height,
            boolean showDate, SharedPreferences prefs) {
        if (context == null || width <= 0 || height <= 0) return null;
        ensureTypefaces(context);
        int scalePercent = DreamClockLayout.scalePercent(prefs, width, height);
        ensureFormats(context, width, height, scalePercent);

        float blockWidth = widestTime();
        if (showDate) {
            blockWidth = Math.max(blockWidth, widestDate());
        }
        float[] ext = new float[2];
        fillExtents(showDate, ext);
        String anchor = DreamClockLayout.anchor(prefs, width, height);
        float restCx = DreamClockLayout.restCx(width, height, anchor, blockWidth);
        float restCy = DreamClockLayout.restCy(
                width, height, anchor, ext[0], ext[1]);
        float pad = DreamClockLayout.driftPad(width, height);
        return DreamClockSpan.inkBox(
                width, height, restCx, restCy, blockWidth, ext[0], ext[1],
                pad, width * DRIFT_AMPLITUDE_X, height * DRIFT_AMPLITUDE_Y,
                timeShadowRadius);
    }

    /**
     * Distance from the time's optical centre to the ink edges. The date
     * hangs below that centre; hiding it must not move the time.
     */
    private void fillExtents(boolean showDate, float[] topBottom) {
        Paint.FontMetrics timeFm = timePaint.getFontMetrics();
        float topExtent = -(timeBaselineFromCy + timeFm.ascent);
        float bottomExtent = timeBaselineFromCy + timeFm.descent;
        if (showDate) {
            Paint.FontMetrics dateFm = datePaint.getFontMetrics();
            bottomExtent = timeBaselineFromCy + dateBaselineOffset + dateFm.descent;
        }
        topBottom[0] = topExtent;
        topBottom[1] = bottomExtent;
    }

    /** Widest sample the time pattern can draw at the current type size. */
    private float widestTime() {
        float w = timePaint.measureText(last24Hour ? "00:00" : "12:59");
        w = Math.max(w, timePaint.measureText(last24Hour ? "23:59" : "10:10"));
        w = Math.max(w, timePaint.measureText(last24Hour ? "10:10" : "01:11"));
        return w;
    }

    /**
     * Widest {@code EEEE, d MMMM} the date face is likely to draw. Uses the
     * locale's longest weekday and month, plus the line on screen now.
     */
    private float widestDate() {
        Locale locale = lastLocale != null ? lastLocale : Locale.getDefault();
        DateFormatSymbols symbols = DateFormatSymbols.getInstance(locale);
        String sample = widestLabel(symbols.getWeekdays()) + ", 30 "
                + widestLabel(symbols.getMonths());
        float w = datePaint.measureText(sample);
        if (dateFormat != null) {
            w = Math.max(w, datePaint.measureText(dateFormat.format(calendar.getTime())));
        }
        return w;
    }

    private String widestLabel(String[] values) {
        String best = "";
        float bestW = -1f;
        if (values == null) return best;
        for (int i = 0; i < values.length; i++) {
            String s = values[i];
            if (s == null || s.isEmpty()) continue;
            float width = datePaint.measureText(s);
            if (width > bestW) {
                bestW = width;
                best = s;
            }
        }
        return best;
    }

    /**
     * Light ink unless the preference is exactly {@link #COLOUR_BLACK}.
     * Anything else, including a missing preference, stays white.
     */
    static boolean blackInk(SharedPreferences prefs) {
        if (prefs == null) return false;
        return COLOUR_BLACK.equals(prefs.getString(PREF_COLOUR, COLOUR_WHITE));
    }

    /** Switches fill and halo. Radii stay as last sized in {@link #ensureFormats}. */
    private void syncInk(SharedPreferences prefs) {
        boolean black = blackInk(prefs);
        int ink = black ? INK_BLACK : INK_WHITE;
        int halo = black ? HALO_LIGHT : HALO_DARK;
        if (timePaint.getColor() == ink && shadowColour == halo) return;
        shadowColour = halo;
        timePaint.setColor(ink);
        datePaint.setColor(ink);
        applyShadow();
    }

    private void applyShadow() {
        timePaint.setShadowLayer(timeShadowRadius, 0f, timeShadowRadius * 0.35f, shadowColour);
        datePaint.setShadowLayer(dateShadowRadius, 0f, dateShadowRadius * 0.5f, shadowColour);
    }

    /**
     * Loads Lexend from assets once. Falls back to the constructor’s system
     * sans-serif faces if a file is missing or unreadable.
     */
    private void ensureTypefaces(Context context) {
        if (typefacesLoaded) return;
        typefacesLoaded = true;
        Typeface timeFace = loadAssetTypeface(context, TIME_FONT_ASSET);
        if (timeFace != null) {
            timePaint.setTypeface(timeFace);
        }
        Typeface dateFace = loadAssetTypeface(context, DATE_FONT_ASSET);
        if (dateFace != null) {
            datePaint.setTypeface(dateFace);
        }
    }

    private static Typeface loadAssetTypeface(Context context, String assetPath) {
        try {
            return Typeface.createFromAsset(context.getAssets(), assetPath);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void ensureFormats(Context context, int width, int height, int scalePercent) {
        boolean is24 = DateFormat.is24HourFormat(context);
        Locale locale = Locale.getDefault();
        boolean sizeChanged = width != lastWidth || height != lastHeight
                || scalePercent != lastScalePercent;
        boolean formatChanged = timeFormat == null
                || is24 != last24Hour
                || !locale.equals(lastLocale);

        if (formatChanged) {
            last24Hour = is24;
            lastLocale = locale;
            String timePattern = is24 ? "HH:mm" : "hh:mm";
            timeFormat = new SimpleDateFormat(timePattern, locale);
            // e.g. "Monday, 3 August"
            dateFormat = new SimpleDateFormat("EEEE, d MMMM", locale);
        }

        if (formatChanged || sizeChanged) {
            lastWidth = width;
            lastHeight = height;
            lastScalePercent = scalePercent;
            // Size relative to the short side so type stays proportional on
            // phones and tablets. Landscape uses a larger fraction so the
            // clock fills more of the docked / horizontal view. The user
            // percent multiplies those fractions; 100 leaves them unchanged.
            float shortSide = Math.min(width, height);
            boolean landscape = width > height;
            float userScale = scalePercent / 100f;
            float timeFraction = (landscape ? 0.30f : 0.18f) * userScale;
            float dateFraction = (landscape ? 0.075f : 0.045f) * userScale;
            float timeSize = shortSide * timeFraction;
            float dateSize = shortSide * dateFraction;
            timePaint.setTextSize(timeSize);
            datePaint.setTextSize(dateSize);
            // Shadow scales with type so large landscape digits keep a soft edge.
            timeShadowRadius = Math.max(8f, timeSize * 0.04f);
            dateShadowRadius = Math.max(4f, dateSize * 0.06f);
            applyShadow();
            // Keep the time on one line (e.g. "12:59 PM" or "23:59").
            float maxTimeWidth = width * 0.85f;
            String sample = is24 ? "00:00" : "12:59 PM";
            float measured = timePaint.measureText(sample);
            if (measured > maxTimeWidth && measured > 0f) {
                float scale = maxTimeWidth / measured;
                timePaint.setTextSize(timeSize * scale);
                datePaint.setTextSize(dateSize * scale);
            }
            // Cache integer layout offsets (time centred on cy; date under time).
            Paint.FontMetrics timeFm = timePaint.getFontMetrics();
            Paint.FontMetrics dateFm = datePaint.getFontMetrics();
            timeBaselineFromCy = Math.round(
                    -(timeFm.ascent + timeFm.descent) * 0.5f);
            float gap = height * 0.02f;
            dateBaselineOffset = Math.round(
                    timeFm.descent - dateFm.ascent + gap);
        }
    }
}
