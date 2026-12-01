package uk.cpjsmith.ponypaper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.preference.PreferenceManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Host-agnostic scene controller: frame loop, power policy, thermal policy,
 * background, and pony herd. Used by both the live wallpaper engine and the
 * dream (screensaver).
 */
public class PonySceneController implements SharedPreferences.OnSharedPreferenceChangeListener {

    /** Preference key for {@link #DEFAULT_TARGET_FPS} and allowed list values. */
    static final String PREF_TARGET_FPS = "pref_target_fps";
    /** When true (default), system Battery Saver caps FPS, pony count, and image backgrounds. */
    static final String PREF_RESPECT_BATTERY_SAVER = "pref_respect_battery_saver";
    /** When true, use {@link #DEFAULT_TARGET_FPS} while the device is on battery power. */
    static final String PREF_BATTERY_DEFAULT_FPS = "pref_battery_default_fps";
    /** When true, use {@link #DEFAULT_NUM_PONIES} while the device is on battery power. */
    static final String PREF_BATTERY_DEFAULT_PONIES = "pref_battery_default_ponies";
    /** When true, replace image backgrounds with a solid colour while on battery. */
    static final String PREF_BATTERY_DISABLE_BACKGROUND = "pref_battery_disable_background";
    /** Packed ARGB for the solid fill behind ponies when there is no image background. */
    static final String PREF_BACKGROUND_COLOUR = "pref_background_colour";
    /** When true, decode and draw the shared background image (subject to power policy). */
    static final String PREF_BACKGROUND = "pref_background";
    /** Historical hardcoded fill; also the preference default. */
    static final int DEFAULT_BACKGROUND_COLOUR = 0xff333333;
    /** Preference key for the user's preferred number of on-screen ponies. */
    static final String PREF_NUM_PONIES = "pref_num_ponies";
    /**
     * When true, the dream uses {@link #PREF_DREAM_NUM_PONIES},
     * {@link #PREF_DREAM_TARGET_FPS}, and {@link #PREF_DREAM_BACKGROUND}
     * instead of the live-wallpaper display prefs. Off (default) inherits.
     */
    static final String PREF_DREAM_CUSTOM_DISPLAY = "pref_dream_custom_display";
    /** Dream pony count while {@link #PREF_DREAM_CUSTOM_DISPLAY} is on. */
    static final String PREF_DREAM_NUM_PONIES = "pref_dream_num_ponies";
    /** Dream target FPS while {@link #PREF_DREAM_CUSTOM_DISPLAY} is on. */
    static final String PREF_DREAM_TARGET_FPS = "pref_dream_target_fps";
    /** Dream background-image enable while {@link #PREF_DREAM_CUSTOM_DISPLAY} is on. */
    static final String PREF_DREAM_BACKGROUND = "pref_dream_background";
    /** When true, the dream draws a large digital clock over the scene. */
    static final String PREF_DREAM_SHOW_CLOCK = "pref_dream_show_clock";
    /** When true (and the clock is shown), draw the date under the time. */
    static final String PREF_DREAM_SHOW_DATE = "pref_dream_show_date";
    /**
     * When true (default), the dream slowly pans a fitted background so a
     * still image does not sit on the same pixels for hours. Matching-aspect
     * images are not over-zoomed; contain dests pan inside the bars.
     */
    static final String PREF_DREAM_OLED_SHIFT = "pref_dream_oled_shift";
    /**
     * When true, the dream walks saved album images instead of holding the
     * live wallpaper slot. No-op with fewer than two album files.
     */
    static final String PREF_DREAM_CYCLE_BACKGROUNDS = "pref_dream_cycle_backgrounds";
    /**
     * Minutes between album swaps as a string ({@code "5"}, {@code "10"},
     * {@code "15"}, {@code "30"}). Invalid values use 10.
     */
    static final String PREF_DREAM_CYCLE_INTERVAL = "pref_dream_cycle_interval";
    static final String DREAM_CYCLE_INTERVAL_DEFAULT = "10";
    /**
     * Dream idle timeout in minutes as a string ({@code "0"} = never).
     * Missing keys use {@link #defaultIdleTimeoutMinutes()}; invalid values
     * fall back the same way.
     */
    static final String PREF_DREAM_IDLE_TIMEOUT = "pref_dream_idle_timeout";
    /**
     * First-run idle timeout on devices that already sleep after dream
     * {@code finish()}. Other OEMs stay at never until lock is granted.
     */
    static final int DEFAULT_DREAM_IDLE_MINUTES = 10;
    /** Preference value for {@link #PREF_DREAM_IDLE_TIMEOUT} meaning never. */
    static final String DREAM_IDLE_TIMEOUT_NEVER = "0";
    /** Default target; motion uses delta time so speed stays consistent. */
    static final int DEFAULT_TARGET_FPS = 60;
    /** Default pony count when the preference is missing. */
    static final int DEFAULT_NUM_PONIES = 4;
    /** Hard ceiling so a corrupt preference cannot schedule a tight spin loop. */
    private static final int MAX_TARGET_FPS = 120;
    private static final int MIN_TARGET_FPS = 1;
    /** Cap one-frame jumps after pause so motion does not teleport. */
    private static final long MAX_DELTA_MS = 100;
    /** Original Berry Punch fade took ~3 frames at 25 FPS. */
    private static final int DRUNK_FADE_MS = 120;
    /** Fill/sprite alpha after the Berry Punch fade. */
    private static final int DRUNK_FILL_ALPHA = 0x33;
    /** Tableau scene reveal after wait-bag sheets are ready. */
    private static final int TABLEAU_REVEAL_MS = 300;
    /**
     * Idle redraw floor on a software canvas. Sprite timings are centiseconds;
     * 15 FPS still catches most frame changes. Moving ponies keep
     * {@link #targetFps}.
     */
    private static final int IDLE_MAX_FPS_SOFTWARE = 15;
    /**
     * Idle redraw floor on the hardware-canvas path. Matches the historical
     * 25 FPS default and {@link #BATTERY_SAVER_MAX_FPS}; HW composition is
     * cheap enough to keep idle stand animations smoother than the software
     * floor.
     */
    private static final int IDLE_MAX_FPS_HARDWARE = 25;
    /** Maximum FPS while system Battery Saver is active. */
    private static final int BATTERY_SAVER_MAX_FPS = 25;
    /** Maximum on-screen ponies while system Battery Saver is active. */
    static final int BATTERY_SAVER_MAX_PONIES = 3;

    /**
     * Thermal status codes matching {@link PowerManager} (API 29+). Inlined so
     * pre-Q devices can use the same scale for the battery-temperature fallback.
     */
    private static final int THERMAL_NONE = 0;
    private static final int THERMAL_LIGHT = 1;
    private static final int THERMAL_MODERATE = 2;
    private static final int THERMAL_SEVERE = 3;
    private static final int THERMAL_CRITICAL = 4;
    /**
     * Maximum FPS while effective thermal status is MODERATE or SEVERE.
     * Lower than Battery Saver so the image background can stay up.
     */
    private static final int THERMAL_MODERATE_MAX_FPS = 15;
    /** Maximum on-screen ponies while effective thermal status is MODERATE or SEVERE. */
    static final int THERMAL_MODERATE_MAX_PONIES = 2;
    /**
     * Battery {@link BatteryManager#EXTRA_TEMPERATURE} (tenths of °C) treated as
     * MODERATE when the Thermal API is unavailable or cooler than the pack.
     */
    private static final int BATTERY_TEMP_MODERATE_TENTHS = 430; // 43.0 °C
    /** Battery temperature (tenths of °C) treated as SEVERE (soft throttle). */
    private static final int BATTERY_TEMP_SEVERE_TENTHS = 460; // 46.0 °C
    /** Battery temperature (tenths of °C) treated as CRITICAL / emergency freeze. */
    private static final int BATTERY_TEMP_CRITICAL_TENTHS = 500; // 50.0 °C
    /** Sentinel: battery temperature not yet read. */
    private static final int BATTERY_TEMP_UNKNOWN = Integer.MIN_VALUE;
    /** Solid fill while animation is frozen for thermal emergency. */
    private static final int THERMAL_SAFE_COLOUR = 0xff333333;

    /**
     * Provides the surface and host-specific drawing state for the controller.
     */
    public interface FrameSurface {
        SurfaceHolder getSurfaceHolder();
        boolean isDrawingEnabled();
        Context getContext();
        float getBackgroundXOffset();
        float getBackgroundYOffset();

        /**
         * Whether to draw the Everyday Clock–style digital overlay. Wallpaper
         * hosts return false; the dream returns the screen-saver preference.
         */
        boolean shouldShowClock();

        /**
         * When {@link #shouldShowClock()} is true, whether to draw the date line
         * under the time.
         */
        boolean shouldShowClockDate();

        /**
         * Album hash of the bitmap now on screen, or null for a flat fill.
         * Fired when that image changes, including the start of a cross-fade
         * (the incoming file, so the caption does not keep the outgoing name).
         * A Tableau reveal waits until the new bitmap is actually swapped in.
         * Wallpaper hosts ignore this.
         */
        default void onDisplayedBackgroundChanged(String hash) {}

        /**
         * Called once when thermal emergency begins (effective status CRITICAL+).
         * Wallpaper may ignore; the dream should sleep the display
         * instead of holding a frozen screensaver.
         */
        default void onThermalHardStop() {}

        /**
         * Display this host is drawing on. Used to cap FPS at the panel's peak
         * refresh rate. Named so it does not override {@link Context#getDisplay()}
         * on windowed hosts (the dream is a {@link android.content.Context}).
         */
        default Display getHostDisplay() {
            return TargetFps.displayFor(getContext());
        }

        /**
         * Whether to call {@link Surface#setFrameRate} on this host's surface.
         * Use {@link Surface#FRAME_RATE_COMPATIBILITY_DEFAULT} only; clear the
         * vote when the host hides or freezes so a later lock does not stall.
         */
        default boolean shouldHintSurfaceFrameRate() {
            return true;
        }

        /**
         * Whether to prefer {@link SurfaceHolder#lockHardwareCanvas()} (API 26+).
         * Hosts should return true; {@link PonySceneController} falls back to
         * {@link SurfaceHolder#lockCanvas()} after a failed hardware lock until
         * the next surface recreate
         * ({@link PonySceneController#allowHardwareCanvasRetry()}).
         */
        default boolean shouldLockHardwareCanvas() {
            return true;
        }

        /**
         * Whether this host is the screen saver. Dream-only display overrides
         * ({@link PonySceneController#PREF_DREAM_CUSTOM_DISPLAY}) apply only
         * when this is true.
         */
        default boolean isDream() {
            return false;
        }
    }

    private final Context appContext;
    private final Handler handler;
    private final FrameSurface surface;

    private Ponies ponies = null;
    /**
     * Previous herd kept on-screen while a reload decodes. Tableau draws it
     * until pinned spawn. Wander instant drops (cap / mode) draw it until the
     * incoming herd is installed. Mix-shuffle drain unloads on an empty stage,
     * then decodes the incoming herd.
     */
    private Ponies outgoingPonies = null;
    /**
     * Background decoded for an in-flight Tableau reveal; swapped in when the
     * new herd becomes visible so the outgoing scene keeps its image.
     */
    private Bitmap pendingTableauBackground = null;
    /** True when {@link #pendingTableauBackground} was set by a Tableau install. */
    private boolean hasPendingTableauBackground = false;
    /**
     * Dream Tableau cutover should cross-fade {@link #pendingTableauBackground}
     * over the image already on screen. The live-wallpaper fallback counts.
     */
    private boolean pendingTableauBackgroundFade = false;
    /**
     * Album/live hash of the bitmap under a Tableau fade, captured before
     * {@link #rememberDisplayedBackground} advances {@link #displayedBackgroundHash}.
     */
    private String pendingOutgoingBackgroundHash = null;
    /**
     * True after a Tableau herd is installed until its first full-opacity
     * reveal frame (spawn gate + optional fade).
     */
    private boolean tableauRevealPending = false;
    /** {@link SystemClock#uptimeMillis()} when the fade started; 0 until spawn gate clears. */
    private long tableauRevealStartMs = 0;
    /**
     * Synced to {@link PonyScenes#PREF_ACTIVE_EPOCH} only after a successful
     * Tableau herd install. Starts unset so the first JSON notification before
     * install cannot take the hot path.
     */
    private static final int EPOCH_UNSET = Integer.MIN_VALUE;
    private int lastAppliedEpoch = EPOCH_UNSET;
    /** Snapshot of active-JSON slots used for the live Tableau herd. */
    private List<PonyScenes.TableauSlot> lastAppliedSlots = Collections.emptyList();
    /** True while {@link #ponies} was built via {@link TableauBuilder}. */
    private boolean tableauHerd = false;
    private Bitmap background = null;
    /**
     * Previous album image kept under {@link #background} during a dream
     * cycle cross-fade. Null when not fading.
     */
    private Bitmap outgoingBackground = null;
    /** {@link SystemClock#uptimeMillis()} when {@link #outgoingBackground} was parked. */
    private long backgroundFadeStartMs = 0;
    private RenderNodeSupport backgroundNode = RenderNodeSupport.create();
    /**
     * Album hashes whose files exist. Dream cycle reads this; refreshed on
     * start and when {@link BackgroundAlbum#PREF_JSON} changes. Wallpaper
     * never swaps from it.
     */
    private ArrayList<String> cycleHashes = new ArrayList<String>();
    /** Hash of the bitmap currently in {@link #background}, or null. */
    private String displayedBackgroundHash = null;
    /**
     * Last hash passed to {@link FrameSurface#onDisplayedBackgroundChanged}.
     * Distinct from {@link #displayedBackgroundHash} while a Tableau reveal
     * still has the previous bitmap on screen.
     */
    private boolean hasPublishedBackgroundHash = false;
    private String publishedBackgroundHash = null;
    /** Hash of {@link #outgoingBackground} during a cycle fade, or null. */
    private String outgoingBackgroundHash = null;
    /**
     * Dream cover focals keyed by album hash. Missing entries use the centre.
     * The home wallpaper ignores this and keeps launcher parallax.
     */
    private final HashMap<String, float[]> backgroundFocals = new HashMap<String, float[]>();
    /**
     * {@link SystemClock#elapsedRealtime()} of the last dream album install.
     * Seeded from the persisted cursor on {@link #start()} so remaining wait
     * survives DreamService teardown. 0 means unset.
     */
    private long lastBackgroundCycleMs = 0;
    private boolean cycleLoadInFlight = false;
    /** Hash currently decoding onto {@link #background}, or null. */
    private String loadingAlbumHash = null;
    /**
     * Latest manual/timer-coalesced target while a decode or fade is busy.
     * Only one pending hash; extra swipes overwrite it.
     */
    private String pendingAlbumHash = null;
    /** Bumped to discard a stale cycle/reload decode. */
    private int cycleGeneration = 0;
    /** Pixelation / canvas used for the bitmap in {@link #background}. */
    private int lastBgPixelation = -1;
    private int lastBgCanvasW = 0;
    private int lastBgCanvasH = 0;
    /** Contain-vs-cover used for the bitmap in {@link #background}. */
    private boolean lastBgContain = false;
    /**
     * Fit pref changed while {@link #sceneLoadInFlight}; re-decode after the
     * herd install so ponies are not dropped.
     */
    private boolean pendingBackgroundFitReload = false;
    private boolean drunkMode = false;
    private final Paint paint = new Paint();
    /** Incoming overlay during {@link #outgoingBackground} fade; alpha only. */
    private final Paint fadePaint = new Paint();
    private final Rect tmpSrc = new Rect();
    private final Rect tmpDst = new Rect();
    private final BackgroundFit.Dest bgLayout = new BackgroundFit.Dest();
    private final Rect clipRect = new Rect();
    /** When true, the next locked frame must paint even if ponies look unchanged. */
    private boolean forceSceneRedraw = true;
    private int lastBgDestLeft = Integer.MIN_VALUE;
    private int lastBgDestTop = Integer.MIN_VALUE;
    /** False after {@link HardwareCanvasSupport#lock} fails for this controller. */
    private boolean hardwareCanvasAllowed = true;
    /**
     * True while this controller holds a {@link SpriteCache#addCpuDemand} for
     * software-canvas sprite blits (HARDWARE-only sheets need a CPU reload).
     */
    private boolean cpuSpriteDemandHeld = false;
    /** Debug-APK HUD + force-path helper; unused when {@link BuildConfig#DEBUG} is false. */
    private final DebugOverlay debugOverlay = new DebugOverlay();
    /** Last FPS pushed to {@link Surface#setFrameRate}; negative means unset. */
    private float lastSurfaceFps = -1f;
    /**
     * Wallpaper-picker preview. Set from {@code Engine.onCreate} after the
     * wallpaper wrapper is attached; {@code Engine.isPreview()} NPEs in the
     * engine constructor.
     */
    private boolean previewEngine = false;
    private final DreamClock dreamClock = new DreamClock();
    /** Opaque user-chosen fill; drunk mode may paint a translucent copy. */
    private int baseBackgroundColour = DEFAULT_BACKGROUND_COLOUR;
    private int backgroundColour = DEFAULT_BACKGROUND_COLOUR;
    private int drunkElapsedMs = 0;
    /** Delay between draw callbacks; derived from {@link #PREF_TARGET_FPS}. */
    private int framePeriodMs = 1000 / DEFAULT_TARGET_FPS;
    /** Policy target FPS (idle schedule may use a longer period). */
    private int targetFps = DEFAULT_TARGET_FPS;
    /** Last known system Battery Saver state. */
    private boolean powerSaveMode = false;
    /** True when the device is not plugged in (running on battery). */
    private boolean onBattery = true;
    /**
     * Last status from {@link PowerManager#getCurrentThermalStatus()} (API 29+).
     * Stays {@link #THERMAL_NONE} on older devices.
     */
    private int apiThermalStatus = THERMAL_NONE;
    /** Last battery temperature in tenths of °C, or {@link #BATTERY_TEMP_UNKNOWN}. */
    private int batteryTempTenths = BATTERY_TEMP_UNKNOWN;
    /** True while effective thermal status warrants emergency freeze (CRITICAL+). */
    private boolean thermalEmergency = false;
    /** True while status is MODERATE (soft throttle; not emergency). */
    private boolean thermalThrottle = false;
    /** True while a background library-folder sync is running. */
    private boolean librarySyncInFlight = false;
    /**
     * When true, finish the in-flight library sync with a full herd rebuild
     * ({@link CustomStorage#bumpGeneration}) even if files did not change.
     */
    private boolean pendingHerdReload = false;
    /**
     * Minimum gap between accepted {@link #requestHerdReload()} calls. Longer
     * than mix-apply debounce: this path does disk sync plus a full herd rebuild.
     */
    private static final long HERD_RELOAD_COOLDOWN_MS = 3_000L;
    /** {@link SystemClock#uptimeMillis()} of the last accepted herd reload; 0 if none. */
    private long lastHerdReloadUptimeMs = 0;
    /**
     * Last {@link CustomStorage#PREF_LIBRARY_GENERATION} this host already
     * drained or rebuilt for. Echoes of a bump we wrote after a local drain
     * must not start a second drain.
     */
    private long lastHandledLibraryGeneration = Long.MIN_VALUE;
    /**
     * When a wander drain started; 0 if not draining. Used with
     * {@link HerdDrain#TIMEOUT_MS}.
     */
    private long herdDrainStartMs = 0;
    /** True while herd construction / background decode is running off the frame thread. */
    private boolean sceneLoadInFlight = false;
    /** Bumped by {@link #dropHerd} so a stale worker result is discarded. */
    private int sceneLoadGeneration = 0;
    /** True after a failed scene load until the next {@link #dropHerd}. */
    private boolean sceneLoadFailed = false;
    /**
     * Collapses a burst of preference notifications (one per checkbox when a
     * mix is applied) into a single drain or unload. Runs on {@link #handler}.
     */
    private final Runnable coalescedDropHerd = new Runnable() {
        @Override
        public void run() {
            if (!started || frozen) return;
            boolean instant = coalescedDropIsInstant;
            coalescedDropIsInstant = false;
            if (!instant && canDrainCurrentHerd()) {
                startHerdDrain();
                return;
            }
            dropHerdNow();
        }
    };
    /**
     * When true, the next {@link #coalescedDropHerd} pass skips drain (cap,
     * background, scene-mode, Tableau). Mix/checkbox bursts leave this false.
     */
    private boolean coalescedDropIsInstant = false;
    /** Token from {@link ThermalStatusSupport#register}; typed as Object for pre-Q safety. */
    private Object thermalListenerToken = null;
    /** Peak-refresh listener; null when unregistered. */
    private DisplayManager.DisplayListener displayListener = null;

    private boolean active = false;
    private boolean started = false;
    /**
     * When true, the draw loop is paused and the last surface buffer is left
     * intact. Used by the dream during content fade-out so bitmaps are not
     * redrawn/recycled under a system window transition.
     */
    private boolean frozen = false;
    private long lastFrameUptimeMs = 0;
    private final Runnable drawFrameCallback = new Runnable() {
        public void run() {
            drawFrame();
        }
    };

    private final BroadcastReceiver powerSaveReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (!PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(intent.getAction())) return;
            applyPowerPolicyState(isSystemPowerSaveMode(), onBattery);
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (!Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) return;
            applyPowerPolicyState(powerSaveMode, isOnBattery(intent));
            // Battery temp is the pre-Q thermal fallback (and a secondary elevating
            // signal when the Thermal API reports cooler than the pack).
            int temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, BATTERY_TEMP_UNKNOWN);
            if (temp != batteryTempTenths) {
                Log.d("PonyPaper", "Battery temperature changed: " + temp + " (tenths °C)");
                batteryTempTenths = temp;
                recomputeThermalPolicy();
            }
        }
    };

    public PonySceneController(Context context, Handler handler, FrameSurface surface) {
        this.appContext = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        this.handler = handler;
        this.surface = surface;
        // Nearest-neighbour: bilinear filtering of a large fitted background is a
        // major heat source on both software and hardware canvas paths.
        paint.setFilterBitmap(false);
        paint.setDither(false);
        fadePaint.setFilterBitmap(false);
        fadePaint.setDither(false);
    }

    /**
     * Re-enable hardware canvas after a surface recreate. A failed
     * {@link HardwareCanvasSupport#lock} disables it until the next buffer.
     * When recovering from software fallback, restores FPS/pony caps and
     * reloads the image background (HARDWARE-only bitmaps were dropped).
     * Debug force-software keeps the software path instead.
     */
    public void allowHardwareCanvasRetry() {
        SharedPreferences prefs = getPreferences();
        if (DebugOverlay.isForceSoftware(prefs)) {
            if (hardwareCanvasAllowed) {
                enterSoftwareCanvasFallback();
            }
            return;
        }
        boolean wasDenied = !hardwareCanvasAllowed;
        if (!wasDenied) {
            hardwareCanvasAllowed = true;
            return;
        }
        int wasEffectivePonies = getEffectivePonyCount(prefs);
        hardwareCanvasAllowed = true;
        // HW path again: drop this host's CPU sprite demand so the cache can
        // return to HARDWARE-only residency when no software host remains.
        releaseCpuSpriteDemand();
        if (!started) return;
        applyTargetFps(prefs);
        int nowEffectivePonies = getEffectivePonyCount(prefs);
        if (!frozen && wasEffectivePonies != nowEffectivePonies) {
            // Herd rebuild also reloads the background via ensureScenePrepared.
            dropHerd();
        } else {
            requestBackgroundReloadIfNeeded();
        }
    }

    /**
     * Wallpaper picker vs live instance. Call from {@code Engine.onCreate} after
     * {@code super.onCreate}, never from the engine constructor.
     */
    public void setPreviewEngine(boolean preview) {
        if (previewEngine == preview) return;
        previewEngine = preview;
        if (!started) return;
        applyTargetFps(getPreferences());
        handler.removeCallbacks(drawFrameCallback);
        if (active && !frozen && surface.isDrawingEnabled()) {
            lastFrameUptimeMs = 0;
            forceSceneRedraw = true;
            drawFrame();
        }
    }

    public void start() {
        if (started) return;
        started = true;
        Log.d("PonyPaper", "Controller starting...");
        PonySize.ensureDefault(appContext);
        TargetFps.ensureDefault(appContext);
        ensureIdleTimeoutDefault(appContext);
        SceneMode.migrate(appContext);
        getPreferences().registerOnSharedPreferenceChangeListener(this);
        powerSaveMode = isSystemPowerSaveMode();
        onBattery = isOnBattery(null);
        batteryTempTenths = readBatteryTemperatureTenths();
        applyDebugRenderPath(getPreferences());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                apiThermalStatus = pm.getCurrentThermalStatus();
                Log.d("PonyPaper", "Initial API thermal status: " + apiThermalStatus);
            }
        }
        Log.d("PonyPaper", "Initial battery temp: " + batteryTempTenths);
        applyTargetFps(getPreferences());
        applyBackgroundColour(getPreferences(), true);
        refreshCycleHashes();
        refreshBackgroundFocals(getPreferences());
        seedDreamCycleClock();
        registerPowerReceivers();
        registerThermalListener();
        registerDisplayListener();
        recomputeThermalPolicy();
    }

    /**
     * Unregisters listeners, stops the frame loop, and releases scene resources.
     */
    public void stop() {
        if (!started) return;
        started = false;
        active = false;
        frozen = false;
        unregisterDisplayListener();
        unregisterThermalListener();
        try {
            appContext.unregisterReceiver(powerSaveReceiver);
        } catch (IllegalArgumentException ignored) {
            // Already unregistered or never registered.
        }
        try {
            appContext.unregisterReceiver(batteryReceiver);
        } catch (IllegalArgumentException ignored) {
            // Already unregistered or never registered.
        }
        getPreferences().unregisterOnSharedPreferenceChangeListener(this);
        handler.removeCallbacks(drawFrameCallback);
        handler.removeCallbacks(coalescedDropHerd);
        dropHerd();
        recycleDisplayedBackground();
        displayedBackgroundHash = null;
        outgoingBackgroundHash = null;
        backgroundFocals.clear();
        lastBackgroundCycleMs = 0;
        cycleLoadInFlight = false;
        loadingAlbumHash = null;
        pendingAlbumHash = null;
        cycleGeneration++;
        cycleHashes = new ArrayList<String>();
        releaseCpuSpriteDemand();
        thermalEmergency = false;
        thermalThrottle = false;
        pendingHerdReload = false;
        lastHerdReloadUptimeMs = 0;
        lastHandledLibraryGeneration = Long.MIN_VALUE;
        herdDrainStartMs = 0;
    }

    /**
     * Unload the current herd. Cache pins drop so sheets still used by another
     * host (e.g. dream vs wallpaper) stay decoded. The displayed background is
     * kept so {@link #drawFrame} can paint the last image until
     * {@link #replaceBackground} or {@link #recycleDisplayedBackground}.
     */
    private void dropHerd() {
        handler.removeCallbacks(coalescedDropHerd);
        coalescedDropIsInstant = false;
        dropHerdNow();
    }

    /**
     * Preference commits notify once per key. Mix load writes every checkbox
     * in one commit; posting coalesces that burst onto the next looper pass.
     */
    private void scheduleDropHerd() {
        if (!started || frozen) return;
        coalescedDropIsInstant = true;
        handler.removeCallbacks(coalescedDropHerd);
        handler.post(coalescedDropHerd);
    }

    /**
     * Mix / checkbox / library-generation roster change. Coalesced onto
     * {@link #coalescedDropHerd} so a mix apply (one notify per checkbox) is
     * a single drain. Instant drops posted in the same burst still win.
     */
    private void requestRosterReload() {
        if (!started || frozen) return;
        if (!HerdDrain.shouldStartRosterReload(isHerdDraining())) {
            return;
        }
        handler.removeCallbacks(coalescedDropHerd);
        handler.post(coalescedDropHerd);
    }

    private boolean canDrainCurrentHerd() {
        if (ponies == null || tableauHerd) return false;
        if (SceneMode.isTableau(getPreferences(), isDreamHost())) return false;
        return ponies.canDrain();
    }

    private void startHerdDrain() {
        if (ponies == null) {
            dropHerdNow();
            return;
        }
        if (ponies.isDraining()) {
            return;
        }
        if (!ponies.beginDrain()) {
            scheduleDropHerd();
            return;
        }
        // Discard any stray incoming build so pin/decode cannot overlap leavers.
        sceneLoadGeneration++;
        sceneLoadInFlight = false;
        sceneLoadFailed = false;
        herdDrainStartMs = SystemClock.uptimeMillis();
        forceSceneRedraw = true;
    }

    /**
     * Compact any remaining leavers and unload the empty herd so outgoing
     * sheets hit the unpinned LRU before incoming pin/decode. Then either let
     * {@link #ensureScenePrepared} rebuild or (reload button) sync/bump first.
     */
    private void finishHerdDrain(boolean timedOut) {
        if (ponies != null && timedOut) {
            ponies.completeDrainNow();
        }
        boolean reload = pendingHerdReload;
        pendingHerdReload = false;
        // Empty stage: do not park the drained herd as outgoingPonies (nothing
        // left to draw, and holding pins would dual-reside with the next mix).
        if (ponies != null) {
            ponies.unloadSprites();
            ponies = null;
        }
        dropHerdNow();
        if (reload) {
            if (CustomStorage.hasLibraryFolder(appContext)) {
                startLibrarySync(true);
            } else {
                markHandledLibraryGenerationBump();
            }
        }
    }

    /**
     * Bump {@link CustomStorage#PREF_LIBRARY_GENERATION} so other hosts drain,
     * and record the value so this host ignores the echo.
     */
    private void markHandledLibraryGenerationBump() {
        CustomStorage.bumpGeneration(appContext);
        lastHandledLibraryGeneration = getPreferences()
                .getLong(CustomStorage.PREF_LIBRARY_GENERATION, 0L);
    }

    private void dropHerdNow() {
        sceneLoadGeneration++;
        sceneLoadInFlight = false;
        sceneLoadFailed = false;
        cycleGeneration++;
        cycleLoadInFlight = false;
        loadingAlbumHash = null;
        herdDrainStartMs = 0;
        clearTableauReveal();
        // Keep outgoing for in-session reloads (stop() clears started first).
        boolean keepOutgoing = started && ponies != null;
        if (keepOutgoing) {
            // Keep the old posed scene visible while the new one decodes.
            clearOutgoingHerd();
            outgoingPonies = ponies;
            ponies = null;
        } else {
            clearOutgoingHerd();
            if (ponies != null) {
                ponies.unloadSprites();
                ponies = null;
            }
        }
        tableauHerd = false;
        forceSceneRedraw = true;
    }

    private void clearOutgoingHerd() {
        if (outgoingPonies != null) {
            outgoingPonies.unloadSprites();
            outgoingPonies = null;
        }
        discardPendingTableauBackground();
    }

    private void discardPendingTableauBackground() {
        if (pendingTableauBackground != null) {
            if (pendingTableauBackground != background
                    && !pendingTableauBackground.isRecycled()) {
                pendingTableauBackground.recycle();
            }
            pendingTableauBackground = null;
        }
        hasPendingTableauBackground = false;
        pendingTableauBackgroundFade = false;
        pendingOutgoingBackgroundHash = null;
    }

    private void clearTableauReveal() {
        tableauRevealPending = false;
        tableauRevealStartMs = 0;
    }

    /**
     * After a Tableau install or pinned reset: gate pony draws until every slot
     * has left {@code MOTION_INIT_PINNED}, then fade in (first appear) or hard
     * cut (reload with an outgoing herd).
     */
    private void armTableauReveal() {
        tableauRevealPending = true;
        tableauRevealStartMs = 0;
        forceSceneRedraw = true;
    }

    /**
     * Swap pending background and drop the outgoing herd when the incoming
     * Tableau scene is ready to present.
     */
    private void commitTableauRevealCutover() {
        if (outgoingPonies != null) {
            outgoingPonies.unloadSprites();
            outgoingPonies = null;
        }
        if (hasPendingTableauBackground) {
            hasPendingTableauBackground = false;
            boolean fade = pendingTableauBackgroundFade;
            pendingTableauBackgroundFade = false;
            String outgoingHash = pendingOutgoingBackgroundHash;
            pendingOutgoingBackgroundHash = null;
            Bitmap next = pendingTableauBackground;
            pendingTableauBackground = null;
            if (fade) {
                installCycledBackground(next, outgoingHash);
            } else {
                replaceBackground(next);
            }
            notifyDisplayedBackground();
        }
        if (pendingBackgroundFitReload) {
            pendingBackgroundFitReload = false;
            reloadDisplayedBackground();
        }
    }

    boolean isSceneLoadInFlight() {
        return sceneLoadInFlight;
    }

    /**
     * True while a dream album decode is on the sprite worker. Mix shuffle
     * waits so a hop does not {@link #dropHerdNow} a swap already in flight.
     */
    boolean isBackgroundCycleLoadInFlight() {
        return cycleLoadInFlight;
    }

    boolean isThermalLimiting() {
        return thermalEmergency || thermalThrottle;
    }

    /** Recycle and null {@link #background}. Handler thread only. */
    private void recycleDisplayedBackground() {
        replaceBackground(null);
    }

    /**
     * Recycle {@link #outgoingBackground}. {@link #background} is already the
     * incoming (or only) image.
     */
    private void clearBackgroundFade() {
        Bitmap old = outgoingBackground;
        outgoingBackground = null;
        outgoingBackgroundHash = null;
        backgroundFadeStartMs = 0;
        if (old != null && old != background && !old.isRecycled()) {
            old.recycle();
        }
    }

    /**
     * Swap in {@code next} (may be null) and recycle the previous displayed
     * bitmap. Handler thread only. Snaps any in-flight cycle fade.
     */
    private void replaceBackground(Bitmap next) {
        clearBackgroundFade();
        Bitmap old = background;
        background = next;
        if (old != null && old != next && !old.isRecycled()) {
            old.recycle();
        }
        if (next == null) {
            displayedBackgroundHash = null;
            lastBgPixelation = -1;
            lastBgCanvasW = 0;
            lastBgCanvasH = 0;
            lastBgContain = false;
            notifyDisplayedBackground();
        }
        if (backgroundNode != null && background == null) {
            backgroundNode.discard();
        }
        forceSceneRedraw = true;
    }

    /**
     * Dream album install: keep {@code old} under {@code next} and fade, or
     * snap when there is no previous image or Berry Punch fill is translucent.
     */
    private void installCycledBackground(Bitmap next, String outgoingHash) {
        if (next == null) return;
        boolean hasPrevious = background != null && !background.isRecycled()
                && background != next;
        if (!BackgroundCrossfade.shouldFade(hasPrevious, paint.getAlpha() == 0xff)) {
            replaceBackground(next);
            return;
        }
        if (outgoingBackground != null && outgoingBackground != background
                && outgoingBackground != next && !outgoingBackground.isRecycled()) {
            outgoingBackground.recycle();
        }
        outgoingBackgroundHash = outgoingHash;
        outgoingBackground = background;
        background = next;
        backgroundFadeStartMs = SystemClock.uptimeMillis();
        forceSceneRedraw = true;
    }

    /**
     * Finish or abort the cycle fade when elapsed, the outgoing bitmap is gone,
     * or Berry Punch has settled to a translucent fill.
     */
    private void advanceBackgroundFade(long now) {
        if (outgoingBackground == null) return;
        if (outgoingBackground.isRecycled()
                || background == null
                || background.isRecycled()
                || paint.getAlpha() != 0xff
                || BackgroundCrossfade.incomingAlpha(now - backgroundFadeStartMs) >= 255) {
            clearBackgroundFade();
            forceSceneRedraw = true;
        }
    }

    /**
     * Record which album/live file {@link #background} came from. Mix-shuffle
     * herd rebuilds pass {@code bumpCycleClock} false so the album interval
     * keeps running independently of {@link PonyDreamService}'s mix timer.
     */
    private void rememberDisplayedBackground(String hash, int pixelation, int canvasW,
            int canvasH, boolean containFit, boolean bumpCycleClock) {
        rememberDisplayedBackground(hash, pixelation, canvasW, canvasH, containFit,
                bumpCycleClock, false);
    }

    private void rememberDisplayedBackground(String hash, int pixelation, int canvasW,
            int canvasH, boolean containFit, boolean bumpCycleClock, boolean albumWalk) {
        String previous = displayedBackgroundHash;
        displayedBackgroundHash = hash;
        lastBgPixelation = pixelation;
        lastBgCanvasW = canvasW;
        lastBgCanvasH = canvasH;
        lastBgContain = containFit;
        if (bumpCycleClock || lastBackgroundCycleMs == 0) {
            lastBackgroundCycleMs = SystemClock.elapsedRealtime();
        }
        persistDreamCycleCursorIfNeeded(hash, previous, bumpCycleClock, albumWalk);
    }

    /**
     * Tell the dream which album file is on screen. Skips a repeat of the
     * last published hash. Call only once {@link #background} is that file —
     * a Tableau spawn gate still shows the previous bitmap, so it publishes
     * at cutover instead of here.
     */
    private void notifyDisplayedBackground() {
        if (!isDreamHost()) return;
        String hash = displayedBackgroundHash;
        if (hasPublishedBackgroundHash && hashesEqual(publishedBackgroundHash, hash)) return;
        hasPublishedBackgroundHash = true;
        publishedBackgroundHash = hash;
        surface.onDisplayedBackgroundChanged(hash);
    }

    /**
     * Dream-only: write the album cursor after a timer/fling install, or on
     * the first paint of a session when the image is not the already-saved
     * resume target (cold start or one step after a full interval). Resuming
     * the same hash must keep the old elapsed timestamp so remaining wait
     * survives the next DreamService teardown. Cycle-off swipes set the
     * manual pin; live-slot paints do not.
     */
    private void persistDreamCycleCursorIfNeeded(String hash, String previous,
            boolean bumpCycleClock, boolean albumWalk) {
        if (!isDreamHost()) return;
        if (!BackgroundAlbumLogic.isSafeHash(hash)) return;
        SharedPreferences prefs = getPreferences();
        boolean cycleOn = BackgroundAlbum.cyclePrefEnabled(prefs);
        if (!cycleOn) {
            if (BackgroundAlbumLogic.shouldPersistSwipePin(cycleOn, albumWalk,
                    cycleHashes.contains(hash))) {
                BackgroundAlbum.saveCycleCursor(prefs, hash, true);
            }
            return;
        }
        if (previous != null && previous.equals(hash) && !bumpCycleClock) return;
        if (bumpCycleClock) {
            BackgroundAlbum.saveCycleCursor(prefs, hash, false);
            return;
        }
        if (previous != null) return;
        if (hash.equals(BackgroundAlbum.lastCycleHash(prefs))) return;
        BackgroundAlbum.saveCycleCursor(prefs, hash, false);
    }

    /**
     * Restore remaining album-interval wait after a dream restart. Unset (0)
     * when this host is not the saver, cycle is off, or the next paint will
     * be a stepped-forward image.
     */
    private void seedDreamCycleClock() {
        lastBackgroundCycleMs = 0;
        if (!isDreamHost()) return;
        SharedPreferences prefs = getPreferences();
        if (!BackgroundAlbum.cyclePrefEnabled(prefs)) return;
        long interval = BackgroundAlbum.intervalMs(prefs);
        long lastShown = BackgroundAlbum.lastShownElapsed(prefs);
        long nowElapsed = SystemClock.elapsedRealtime();
        boolean elapsed = BackgroundAlbumLogic.intervalElapsed(nowElapsed, lastShown, interval);
        String lastHash = BackgroundAlbum.lastCycleHash(prefs);
        boolean resumeSame = !elapsed && lastHash != null && cycleHashes.contains(lastHash);
        lastBackgroundCycleMs = BackgroundAlbumLogic.seedCycleElapsedMs(
                nowElapsed, lastShown, resumeSame);
    }

    private static boolean hashesEqual(String a, String b) {
        if (a == null) return b == null;
        return a.equals(b);
    }

    /**
     * Build the herd and decode the optional background on the decode worker.
     * The frame loop keeps painting the last decoded background bitmap until
     * this completes (solid fill only when there is no image yet). Wander
     * drain must finish and unload first ({@link HerdDrain#shouldPrepareIncoming}).
     */
    private void ensureScenePrepared(final int canvasW, final int canvasH) {
        if (sceneLoadInFlight || sceneLoadFailed || !started) {
            return;
        }
        if (!HerdDrain.shouldPrepareIncoming(isHerdDraining())) {
            return;
        }
        if (ponies != null) {
            return;
        }
        // Reload-herd library sync: wait for the generation bump so we do not
        // spawn a herd from stale files and then drain it when the bump lands.
        if (librarySyncInFlight && pendingHerdReload) {
            return;
        }
        final SharedPreferences prefs = getPreferences();
        final boolean dreamHost = isDreamHost();
        applyTargetFps(prefs);
        drunkMode = SceneMode.isBerryPunch(prefs, dreamHost);
        applyBackgroundColour(prefs, true);

        final boolean buildTableau = SceneMode.isTableau(prefs, dreamHost);
        if (buildTableau && (!dreamHost
                || PonyScenes.dreamUsesWallpaperActive(prefs))) {
            // Seed demo / restore previous before the worker runs. Swallow the
            // coalesced drop our own structural write would schedule. Dream
            // library picks never write wallpaper active prefs.
            handler.removeCallbacks(coalescedDropHerd);
            PonyScenes.ensureActiveScene(prefs);
            handler.removeCallbacks(coalescedDropHerd);
        }

        final int ponyCount = getEffectivePonyCount(prefs);
        final boolean wantBg = preferredBackgroundEnabled(prefs)
                && !shouldDisableBackgroundImage(prefs);
        final int pixelation = pixelationFromPrefs(prefs);
        final boolean containFit = backgroundWantContain(prefs);
        File filesDir = appContext.getExternalFilesDir(null);
        final String[] hashOut = new String[1];
        File resolvedBg = wantBg
                ? resolveDreamOrLiveBackgroundFile(prefs, filesDir, hashOut) : null;
        final String bgHash = hashOut[0];
        // Mix shuffle rebuilds the herd; keep the current album/live bitmap so
        // the cycle clock is not reset and the picture does not snap back.
        final boolean reuseBg = wantBg
                && resolvedBg != null
                && background != null && !background.isRecycled()
                && pixelation == lastBgPixelation
                && containFit == lastBgContain
                && canvasW == lastBgCanvasW && canvasH == lastBgCanvasH
                && hashesEqual(bgHash, displayedBackgroundHash);
        final File bgFile = reuseBg ? null : resolvedBg;
        final int gen = ++sceneLoadGeneration;
        sceneLoadInFlight = true;

        SpriteCache.execute(new Runnable() {
            @Override
            public void run() {
                Ponies herd = null;
                Bitmap bg = null;
                try {
                    if (buildTableau) {
                        herd = TableauBuilder.build(appContext, prefs, ponyCount,
                                dreamHost);
                        // Wait-bag only: full catalog preload delays the reveal gate.
                        herd.preloadActiveWaitBags();
                    } else {
                        herd = new Ponies(appContext, prefs, ponyCount, dreamHost);
                        herd.preloadActiveSprites();
                    }
                } catch (RuntimeException e) {
                    Log.e("PonyPaper", "Failed to build pony herd", e);
                    if (herd != null) {
                        herd.unloadSprites();
                        herd = null;
                    }
                }
                final boolean uploadHardware = wantsHardwareCanvasUpload();
                if (bgFile != null && bgFile.exists()) {
                    try {
                        bg = decodeBackgroundFile(bgFile, canvasW, canvasH, pixelation,
                                containFit, uploadHardware);
                    } catch (RuntimeException e) {
                        Log.e("PonyPaper", "Failed to decode background", e);
                        bg = null;
                    }
                }
                final Ponies readyHerd = herd;
                final Bitmap readyBg = bg;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != sceneLoadGeneration || !started) {
                            if (readyHerd != null) {
                                readyHerd.unloadSprites();
                            }
                            if (readyBg != null && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            return;
                        }
                        sceneLoadInFlight = false;
                        if (readyHerd == null) {
                            sceneLoadFailed = true;
                            if (ponies == null) {
                                clearOutgoingHerd();
                            }
                            if (readyBg != null && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            return;
                        }
                        if (ponies != null) {
                            readyHerd.unloadSprites();
                            if (readyBg != null && readyBg != background
                                    && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            return;
                        }
                        Bitmap installBg = readyBg;
                        if (installBg == null && reuseBg
                                && background != null && !background.isRecycled()) {
                            installBg = background;
                        }
                        installReadyHerd(readyHerd, installBg, buildTableau, bgHash,
                                pixelation, canvasW, canvasH, containFit, false);
                        if (active && !frozen && !thermalEmergency) {
                            lastFrameUptimeMs = 0;
                            drawFrame();
                        }
                    }
                });
            }
        });
    }

    /**
     * Bind a built herd as the live scene. Wander ponies stay in
     * {@code MOTION_INIT} until sheets decode ({@link Pony#actionsReady};
     * World Flow waits on the spawn bag only). Tableau arms the spawn/reveal
     * gate and keeps {@link #outgoingPonies}.
     */
    private void installReadyHerd(Ponies readyHerd, Bitmap readyBg, boolean buildTableau,
            String bgHash, int pixelation, int canvasW, int canvasH,
            boolean containFit, boolean bumpCycleClock) {
        ponies = readyHerd;
        // Decide before rememberDisplayedBackground updates the hash. A herd
        // rebuild while the new album is decoding still has the previous
        // bitmap up — often the live wallpaper — and that handoff should fade.
        String previousHash = displayedBackgroundHash;
        boolean fadeBg = shouldCrossfadeInstalledBackground(readyBg, bgHash);
        if (readyBg != null) {
            rememberDisplayedBackground(bgHash, pixelation, canvasW, canvasH,
                    containFit, bumpCycleClock);
        }
        if (buildTableau) {
            tableauHerd = true;
            SharedPreferences prefs = getPreferences();
            boolean dreamHost = isDreamHost();
            PonyScenes.TableauScene applied =
                    PonyScenes.resolveTableauScene(prefs, dreamHost);
            if (!dreamHost || PonyScenes.dreamUsesWallpaperActive(prefs)) {
                lastAppliedEpoch = PonyScenes.activeEpoch(prefs);
            } else {
                lastAppliedEpoch = EPOCH_UNSET;
            }
            lastAppliedSlots = PonyScenes.snapshotSlots(applied);
            discardPendingTableauBackground();
            pendingTableauBackground = readyBg;
            hasPendingTableauBackground = true;
            pendingTableauBackgroundFade = fadeBg;
            pendingOutgoingBackgroundHash = fadeBg ? previousHash : null;
            armTableauReveal();
        } else {
            tableauHerd = false;
            lastAppliedEpoch = EPOCH_UNSET;
            lastAppliedSlots = Collections.emptyList();
            clearOutgoingHerd();
            clearTableauReveal();
            if (fadeBg) {
                installCycledBackground(readyBg, previousHash);
            } else {
                replaceBackground(readyBg);
            }
            notifyDisplayedBackground();
        }
        forceSceneRedraw = true;
        if (pendingBackgroundFitReload && !hasPendingTableauBackground) {
            pendingBackgroundFitReload = false;
            reloadDisplayedBackground();
        }
    }

    /**
     * Dream herd install fades when {@code readyBg} is a different file from
     * the bitmap on screen. Same-hash redecodes snap. The wallpaper fallback
     * shown while a replaced album is still building is a different file, so
     * the first new album image fades in over it.
     */
    private boolean shouldCrossfadeInstalledBackground(Bitmap readyBg, String bgHash) {
        if (!isDreamHost() || readyBg == null) return false;
        boolean hasPrevious = background != null && !background.isRecycled()
                && background != readyBg;
        return BackgroundCrossfade.shouldFadeReplacement(
                hasPrevious, paint.getAlpha() == 0xff,
                hashesEqual(bgHash, displayedBackgroundHash));
    }

    private int pixelationFromPrefs(SharedPreferences prefs) {
        boolean dream = isDreamHost();
        String key = dream ? BackgroundPixelation.PREF_DREAM : BackgroundPixelation.PREF_WALLPAPER;
        int pixelation = prefs.getInt(key, BackgroundPixelation.defaultLevel(dream));
        return BackgroundPixelation.clamp(pixelation);
    }

    private boolean backgroundWantContain(SharedPreferences prefs) {
        boolean dream = isDreamHost();
        String key = dream ? BackgroundFit.PREF_DREAM : BackgroundFit.PREF_WALLPAPER;
        return BackgroundFit.wantContain(prefs.getString(key, null), dream);
    }

    /**
     * Re-decode the current image at the new fit / pixelation without dropping
     * the herd. In-flight scene loads finish first, then this runs.
     */
    private void onBackgroundFitPrefChanged() {
        lastBgPixelation = -1;
        lastBgCanvasW = 0;
        lastBgCanvasH = 0;
        forceSceneRedraw = true;
        if (!started || frozen) {
            redrawIfActive();
            return;
        }
        if (sceneLoadInFlight) {
            pendingBackgroundFitReload = true;
            return;
        }
        reloadDisplayedBackground();
    }

    /** Replace the displayed bitmap for a fit/pixelation-style change. */
    private void reloadDisplayedBackground() {
        if (cycleLoadInFlight) {
            cycleGeneration++;
            cycleLoadInFlight = false;
            loadingAlbumHash = null;
        }
        SharedPreferences prefs = getPreferences();
        if (!preferredBackgroundEnabled(prefs) || shouldDisableBackgroundImage(prefs)) {
            redrawIfActive();
            return;
        }
        SurfaceHolder holder = surface.getSurfaceHolder();
        if (holder == null) {
            redrawIfActive();
            return;
        }
        Rect frame = holder.getSurfaceFrame();
        if (frame == null || frame.width() <= 0 || frame.height() <= 0) {
            redrawIfActive();
            return;
        }
        File filesDir = appContext.getExternalFilesDir(null);
        String[] hashOut = new String[1];
        File bgFile = resolveDreamOrLiveBackgroundFile(prefs, filesDir, hashOut);
        if (bgFile == null) {
            redrawIfActive();
            return;
        }
        decodeBackgroundFileAsync(bgFile, hashOut[0], true, frame.width(), frame.height());
        redrawIfActive();
    }

    /**
     * Decode the background at fitted size / {@code pixelation}. Hardware-canvas
     * hosts decode ARGB_8888 on the CPU, upload {@link Bitmap.Config#HARDWARE},
     * and recycle the CPU copy. Software-only hosts and pre-O keep RGB_565.
     * 8888 OOM (decode or downscale) retries the 565 path. The frame loop
     * stretches this bitmap; it is not upsampled back to the surface.
     */
    private static Bitmap decodeBackgroundFile(File bgFile, int canvasW, int canvasH,
            int pixelation, boolean wantContain, boolean uploadHardware) {
        pixelation = BackgroundPixelation.clamp(pixelation);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inScaled = false;
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(bgFile.toString(), bounds);
        int srcW = bounds.outWidth;
        int srcH = bounds.outHeight;
        int fitW;
        int fitH;
        if (srcW > 0 && srcH > 0 && canvasW > 0 && canvasH > 0) {
            fitW = BackgroundFit.fittedWidth(srcW, srcH, canvasW, canvasH, wantContain);
            fitH = BackgroundFit.fittedHeight(srcW, srcH, canvasW, canvasH, wantContain);
        } else {
            fitW = Math.max(1, canvasW > 0 ? canvasW : srcW);
            fitH = Math.max(1, canvasH > 0 ? canvasH : srcH);
        }
        int targetW = BackgroundPixelation.targetEdge(fitW, pixelation);
        int targetH = BackgroundPixelation.targetEdge(fitH, pixelation);
        int sample = inSampleSizeForTarget(srcW, srcH, targetW, targetH);
        boolean filter = pixelation == 1;
        String path = bgFile.toString();

        Bitmap working = null;
        if (uploadHardware) {
            working = decodeBackgroundPixels(path, sample, targetW, targetH, filter, true);
            if (working == null) {
                Log.w("PonyPaper", "Background ARGB_8888 decode failed; retrying RGB_565");
            }
        }
        if (working == null) {
            working = decodeBackgroundPixels(path, sample, targetW, targetH, filter, false);
        }
        if (working != null && !working.isRecycled()) {
            working.prepareToDraw();
            if (uploadHardware) {
                // HARDWARE-only: software canvas fallback drops image backgrounds.
                working = GpuBitmaps.uploadAndRecycleSource(working);
            }
        }
        return working;
    }

    /**
     * Decode and scale to {@code targetW}/{@code targetH}. {@code argb8888} is
     * the hardware-upload CPU format; false forces RGB_565. Returns null on
     * OOM, failed decode, or an 8888 downscale that could not reach target
     * (caller may retry 565).
     */
    private static Bitmap decodeBackgroundPixels(String path, int sample,
            int targetW, int targetH, boolean filter, boolean argb8888) {
        BitmapFactory.Options bfo = new BitmapFactory.Options();
        bfo.inScaled = false;
        bfo.inJustDecodeBounds = false;
        bfo.inSampleSize = sample;
        bfo.inPreferredConfig = argb8888
                ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        Bitmap decoded;
        try {
            decoded = BitmapFactory.decodeFile(path, bfo);
        } catch (OutOfMemoryError e) {
            Log.w("PonyPaper", argb8888
                    ? "Background ARGB_8888 decode skipped (OOM)"
                    : "Background RGB_565 decode skipped (OOM)", e);
            return null;
        }
        if (decoded == null) {
            return null;
        }
        Bitmap working = argb8888 ? decoded : asRgb565(decoded);
        // Shrink extra pixels left by power-of-two inSampleSize. Do not upscale:
        // a full-surface copy would undo pixelation and cost a full blit every frame.
        working = scaleDownToTarget(working, targetW, targetH, filter);
        if (!argb8888) {
            working = asRgb565(working);
        } else if (working != null && !working.isRecycled()
                && (working.getWidth() > targetW || working.getHeight() > targetH)) {
            Log.w("PonyPaper", "Background ARGB_8888 downscale skipped (OOM)");
            recycleQuietly(working);
            return null;
        }
        return working;
    }

    private static void recycleQuietly(Bitmap b) {
        if (b != null && !b.isRecycled()) {
            b.recycle();
        }
    }

    /**
     * Live wallpaper slot, or a dream album file when cycling, when a swipe
     * already put an album member on screen, or when a cycle-off swipe pin
     * is still present. Mix rebuilds must keep that picture; the live slot
     * is the home-screen wallpaper and would snap back if cycle is off and
     * nothing is pinned. Never writes album bytes into
     * {@link CustomStorage#BACKGROUND_NAME}. {@code hashOut[0]} is the
     * album/live hash when known.
     */
    private File resolveDreamOrLiveBackgroundFile(SharedPreferences prefs, File filesDir,
            String[] hashOut) {
        if (hashOut != null && hashOut.length > 0) hashOut[0] = null;
        if (filesDir == null) return null;
        boolean cycleOn = BackgroundAlbum.cyclePrefEnabled(prefs);
        if (isDreamHost() && BackgroundAlbumLogic.shouldReadAlbumFile(
                cycleOn, cycleHashes, displayedBackgroundHash,
                BackgroundAlbum.lastCycleHash(prefs), BackgroundAlbum.dreamManual(prefs))) {
            boolean elapsed = BackgroundAlbumLogic.resumeShouldStep(cycleOn,
                    BackgroundAlbumLogic.intervalElapsed(
                            SystemClock.elapsedRealtime(),
                            BackgroundAlbum.lastShownElapsed(prefs),
                            BackgroundAlbum.intervalMs(prefs)));
            String start = BackgroundAlbumLogic.resumeFileHash(cycleHashes,
                    displayedBackgroundHash, BackgroundAlbum.lastCycleHash(prefs),
                    BackgroundAlbum.wallpaperHash(prefs), elapsed);
            File album = BackgroundAlbum.fileForHashOrNull(appContext, start);
            if (album != null) {
                if (hashOut != null && hashOut.length > 0) hashOut[0] = start;
                return album;
            }
        }
        File live = new File(filesDir, CustomStorage.BACKGROUND_NAME);
        if (!live.isFile() || live.length() <= 0) return null;
        if (hashOut != null && hashOut.length > 0) {
            hashOut[0] = BackgroundAlbum.wallpaperHash(prefs);
        }
        return live;
    }

    private void refreshCycleHashes() {
        cycleHashes = BackgroundAlbum.presentHashes(appContext);
    }

    /** Dream album focals. The wallpaper draw path does not read this map. */
    private void refreshBackgroundFocals(SharedPreferences prefs) {
        backgroundFocals.clear();
        List<BackgroundAlbum.Member> members = BackgroundAlbum.load(prefs);
        for (int i = 0; i < members.size(); i++) {
            BackgroundAlbum.Member member = members.get(i);
            if (backgroundFocals.containsKey(member.hash)) continue;
            backgroundFocals.put(member.hash,
                    new float[] { member.focalX, member.focalY });
        }
    }

    private float focalComponent(String hash, boolean vertical) {
        if (hash == null) return BackgroundFit.FOCAL_CENTER;
        float[] point = backgroundFocals.get(hash);
        if (point == null) return BackgroundFit.FOCAL_CENTER;
        return vertical ? point[1] : point[0];
    }

    /**
     * Background-only decode when recovering from software-canvas fallback
     * (HARDWARE backgrounds were recycled). Does not rebuild the pony herd.
     */
    private void requestBackgroundReloadIfNeeded() {
        if (!started || frozen || thermalEmergency) return;
        if (background != null && !background.isRecycled()) return;
        final SharedPreferences prefs = getPreferences();
        if (!preferredBackgroundEnabled(prefs) || shouldDisableBackgroundImage(prefs)) {
            return;
        }
        final SurfaceHolder holder = surface.getSurfaceHolder();
        if (holder == null) return;
        Rect frame = holder.getSurfaceFrame();
        if (frame == null || frame.width() <= 0 || frame.height() <= 0) return;
        File filesDir = appContext.getExternalFilesDir(null);
        String[] hashOut = new String[1];
        File bgFile = resolveDreamOrLiveBackgroundFile(prefs, filesDir, hashOut);
        if (bgFile == null) return;
        decodeBackgroundFileAsync(bgFile, hashOut[0], false, frame.width(), frame.height());
    }

    /**
     * Decode {@code bgFile} on the sprite worker and swap {@link #background},
     * cross-fading when a different album image is already on screen.
     * Does not touch the live wallpaper slot on disk. {@code replaceExisting}
     * is true for album cycle / turning cycle off.
     */
    private void decodeBackgroundFileAsync(final File bgFile, final String bgHash,
            final boolean replaceExisting, final int canvasW, final int canvasH) {
        decodeBackgroundFileAsync(bgFile, bgHash, replaceExisting, canvasW, canvasH, false);
    }

    private void decodeBackgroundFileAsync(final File bgFile, final String bgHash,
            final boolean replaceExisting, final int canvasW, final int canvasH,
            final boolean albumWalk) {
        if (bgFile == null || !bgFile.isFile() || canvasW <= 0 || canvasH <= 0) return;
        if (cycleLoadInFlight || sceneLoadInFlight) return;
        if (!replaceExisting && background != null && !background.isRecycled()) return;
        final SharedPreferences prefs = getPreferences();
        final int pixelation = pixelationFromPrefs(prefs);
        final boolean containFit = backgroundWantContain(prefs);
        final boolean uploadHardware = wantsHardwareCanvasUpload();
        final int gen = ++cycleGeneration;
        cycleLoadInFlight = true;
        loadingAlbumHash = bgHash;
        SpriteCache.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bg = null;
                try {
                    bg = decodeBackgroundFile(bgFile, canvasW, canvasH, pixelation,
                            containFit, uploadHardware);
                } catch (RuntimeException e) {
                    Log.e("PonyPaper", "Failed to reload background", e);
                    bg = null;
                }
                final Bitmap readyBg = bg;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != cycleGeneration || !started) {
                            if (readyBg != null && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            return;
                        }
                        cycleLoadInFlight = false;
                        loadingAlbumHash = null;
                        if (!hardwareCanvasAllowed
                                || shouldDisableBackgroundImage(getPreferences())) {
                            if (readyBg != null && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            pendingAlbumHash = null;
                            return;
                        }
                        if (!replaceExisting && background != null && !background.isRecycled()) {
                            if (readyBg != null && readyBg != background && !readyBg.isRecycled()) {
                                readyBg.recycle();
                            }
                            return;
                        }
                        if (readyBg == null) {
                            lastBackgroundCycleMs = SystemClock.elapsedRealtime();
                            return;
                        }
                        String previousHash = displayedBackgroundHash;
                        if (hashesEqual(bgHash, displayedBackgroundHash)) {
                            replaceBackground(readyBg);
                        } else {
                            installCycledBackground(readyBg, previousHash);
                        }
                        rememberDisplayedBackground(bgHash, pixelation, canvasW, canvasH,
                                containFit, true, albumWalk);
                        notifyDisplayedBackground();
                        if (active && !frozen && !thermalEmergency && surface.isDrawingEnabled()) {
                            lastFrameUptimeMs = 0;
                            drawFrame();
                        }
                    }
                });
            }
        });
    }

    /**
     * Dream-only: after {@link BackgroundAlbum#intervalMs}, decode the next
     * album file onto {@link #background}. Does not rewrite
     * {@link CustomStorage#BACKGROUND_NAME}. A pending manual skip is started
     * first so a fling is not overwritten by the timer.
     */
    private void maybeCycleBackground(long now, int canvasW, int canvasH) {
        if (pendingAlbumHash != null) {
            tryStartPendingAlbum(canvasW, canvasH);
            return;
        }
        if (!canWalkAlbum(getPreferences(), false)) return;
        if (albumSwapBusy()) return;
        if (canvasW <= 0 || canvasH <= 0) return;
        SharedPreferences prefs = getPreferences();
        if (!BackgroundAlbum.cyclePrefEnabled(prefs)) return;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (lastBackgroundCycleMs == 0) {
            lastBackgroundCycleMs = nowElapsed;
            return;
        }
        if (nowElapsed - lastBackgroundCycleMs < BackgroundAlbum.intervalMs(prefs)) return;
        String next = BackgroundAlbumLogic.nextHash(cycleHashes, displayedBackgroundHash);
        if (next == null || next.equals(displayedBackgroundHash)) {
            lastBackgroundCycleMs = nowElapsed;
            return;
        }
        startAlbumFileDecode(next, canvasW, canvasH);
    }

    /**
     * Screensaver fling: step one album image. Does not require the auto-cycle
     * preference. Serializes with the timed path; extra flings keep only the
     * latest target hash so disk is not slammed.
     *
     * @param direction negative = previous, positive = next
     */
    public void requestAlbumStep(int direction) {
        if (direction == 0) return;
        SharedPreferences prefs = getPreferences();
        if (!canWalkAlbum(prefs, true)) return;
        int[] size = albumCanvasSize();
        if (size == null) return;
        String target = BackgroundAlbumLogic.stepFrom(cycleHashes,
                displayedBackgroundHash, loadingAlbumHash, pendingAlbumHash, direction);
        if (target == null) return;
        if (target.equals(displayedBackgroundHash)) {
            pendingAlbumHash = null;
            if (loadingAlbumHash != null && !target.equals(loadingAlbumHash)) {
                abortAlbumDecode();
            }
            return;
        }
        if (target.equals(loadingAlbumHash)) {
            pendingAlbumHash = null;
            return;
        }
        if (albumSwapBusy()) {
            pendingAlbumHash = target;
            return;
        }
        startAlbumFileDecode(target, size[0], size[1]);
    }

    /**
     * Album walk eligibility. {@code refreshIfShort} re-reads present files
     * when the cached list has fewer than two members.
     */
    private boolean canWalkAlbum(SharedPreferences prefs, boolean refreshIfShort) {
        if (!isDreamHost() || !started || frozen || thermalEmergency) return false;
        if (isHerdDraining() || tableauRevealPending) return false;
        if (!preferredBackgroundEnabled(prefs) || shouldDisableBackgroundImage(prefs)) {
            return false;
        }
        if (refreshIfShort && cycleHashes.size() < 2) {
            refreshCycleHashes();
        }
        return cycleHashes.size() >= 2;
    }

    private boolean albumSwapBusy() {
        return sceneLoadInFlight || cycleLoadInFlight || outgoingBackground != null;
    }

    private int[] albumCanvasSize() {
        SurfaceHolder holder = surface.getSurfaceHolder();
        if (holder == null) return null;
        Rect frame = holder.getSurfaceFrame();
        if (frame == null || frame.width() <= 0 || frame.height() <= 0) return null;
        return new int[] { frame.width(), frame.height() };
    }

    private void tryStartPendingAlbum(int canvasW, int canvasH) {
        if (pendingAlbumHash == null) return;
        if (albumSwapBusy()) return;
        if (canvasW <= 0 || canvasH <= 0) return;
        if (!canWalkAlbum(getPreferences(), true)) {
            pendingAlbumHash = null;
            return;
        }
        String hash = pendingAlbumHash;
        if (hash.equals(displayedBackgroundHash)) {
            pendingAlbumHash = null;
            return;
        }
        startAlbumFileDecode(hash, canvasW, canvasH);
    }

    private void startAlbumFileDecode(String hash, int canvasW, int canvasH) {
        File file = BackgroundAlbum.fileForHashOrNull(appContext, hash);
        if (file == null) {
            refreshCycleHashes();
            pendingAlbumHash = null;
            return;
        }
        pendingAlbumHash = null;
        decodeBackgroundFileAsync(file, hash, true, canvasW, canvasH, true);
    }

    /** Drop an in-flight album decode so a reverse fling can keep the current image. */
    private void abortAlbumDecode() {
        if (!cycleLoadInFlight) return;
        cycleGeneration++;
        cycleLoadInFlight = false;
        loadingAlbumHash = null;
    }

    /** Largest power-of-two {@link BitmapFactory.Options#inSampleSize} that keeps both sides ≥ target. */
    private static int inSampleSizeForTarget(int srcW, int srcH, int targetW, int targetH) {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) {
            return 1;
        }
        int sample = Math.min(srcW / targetW, srcH / targetH);
        if (sample < 1) {
            return 1;
        }
        int pow2 = 1;
        while (pow2 * 2 <= sample) {
            pow2 *= 2;
        }
        return pow2;
    }

    /** RGB_565 copy when the decoder ignored {@code inPreferredConfig} (typical for PNG). */
    private static Bitmap asRgb565(Bitmap src) {
        if (src == null || src.isRecycled()) {
            return src;
        }
        if (src.getConfig() == Bitmap.Config.RGB_565) {
            return src;
        }
        try {
            Bitmap converted = src.copy(Bitmap.Config.RGB_565, false);
            if (converted != null) {
                src.recycle();
                return converted;
            }
        } catch (OutOfMemoryError e) {
            Log.w("PonyPaper", "Background RGB_565 copy skipped (OOM)", e);
        }
        return src;
    }

    /** Downscale when the decode is larger than the pixelated target. Never upscales. */
    private static Bitmap scaleDownToTarget(Bitmap src, int targetW, int targetH, boolean filter) {
        if (src == null || src.isRecycled() || targetW <= 0 || targetH <= 0) {
            return src;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= targetW && h <= targetH) {
            return src;
        }
        float scale = Math.min((float) targetW / (float) w, (float) targetH / (float) h);
        if (scale >= 1f) {
            return src;
        }
        int dstW = Math.max(1, Math.round(w * scale));
        int dstH = Math.max(1, Math.round(h * scale));
        if (dstW == w && dstH == h) {
            return src;
        }
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(src, dstW, dstH, filter);
            if (scaled != null && scaled != src) {
                src.recycle();
                return scaled;
            }
        } catch (OutOfMemoryError e) {
            Log.w("PonyPaper", "Background downscale skipped (OOM)", e);
        }
        return src;
    }

    /**
     * Fitted dest, then dream-only integer pan when {@code oledShift} is set.
     * Wallpaper parallax is {@code xOffset}/{@code yOffset} on cover only.
     * The dream ignores those and anchors cover on {@code focalHash}.
     */
    private void layoutBackgroundDest(int srcW, int srcH, int canvasW, int canvasH,
            boolean wantContain, float xOffset, float yOffset, String focalHash,
            boolean oledShift, long uptimeMs, Rect out) {
        if (isDreamHost()) {
            BackgroundFit.layoutFocal(srcW, srcH, canvasW, canvasH, wantContain,
                    focalComponent(focalHash, false), focalComponent(focalHash, true),
                    bgLayout);
        } else {
            BackgroundFit.layout(srcW, srcH, canvasW, canvasH, wantContain,
                    xOffset, yOffset, bgLayout);
        }
        if (oledShift) {
            DreamOledShift.apply(canvasW, canvasH, bgLayout, uptimeMs);
        }
        out.set(bgLayout.left, bgLayout.top, bgLayout.right, bgLayout.bottom);
    }

    /** Null when {@code b} cannot be blitted on {@code c} (recycled or HARDWARE-on-software). */
    private static Bitmap bitmapDrawableOn(Canvas c, Bitmap b) {
        if (b == null || b.isRecycled()) return null;
        if (!c.isHardwareAccelerated() && GpuBitmaps.isHardware(b)) return null;
        return b;
    }

    /**
     * Fill + fitted background. During a cycle fade, {@code fadeFrom} is the
     * opaque outgoing image and {@code drawBg} is src-over at {@code incomingAlpha}.
     * Incoming uses a blit so the RenderNode is not re-recorded every frame.
     * The base colour is painted whenever a dest does not cover the canvas.
     */
    private void drawBackgroundLayers(Canvas c, Bitmap fadeFrom, Bitmap drawBg,
            int incomingAlpha, int canvasW, int canvasH, boolean wantContain,
            float xOffset, float yOffset, boolean oledShift, long now) {
        boolean opaqueFill = paint.getAlpha() == 0xff;
        boolean needFill = !opaqueFill || drawBg == null;
        if (!needFill && fadeFrom != null
                && !backgroundDestFills(fadeFrom, canvasW, canvasH, wantContain,
                        xOffset, yOffset, outgoingBackgroundHash, oledShift, now)) {
            needFill = true;
        }
        if (!needFill && drawBg != null
                && !backgroundDestFills(drawBg, canvasW, canvasH, wantContain,
                        xOffset, yOffset, displayedBackgroundHash, oledShift, now)) {
            needFill = true;
        }
        if (needFill) {
            c.drawColor(backgroundColour);
        }
        if (fadeFrom != null) {
            drawFittedBitmap(c, fadeFrom, paint, true, canvasW, canvasH, wantContain,
                    xOffset, yOffset, outgoingBackgroundHash, oledShift, now);
            if (drawBg != null && incomingAlpha > 0) {
                fadePaint.setAlpha(incomingAlpha);
                drawFittedBitmap(c, drawBg, fadePaint, false, canvasW, canvasH,
                        wantContain, xOffset, yOffset, displayedBackgroundHash,
                        oledShift, now);
            }
            return;
        }
        if (drawBg != null) {
            drawFittedBitmap(c, drawBg, paint, true, canvasW, canvasH, wantContain,
                    xOffset, yOffset, displayedBackgroundHash, oledShift, now);
        }
    }

    private boolean backgroundDestFills(Bitmap bmp, int canvasW, int canvasH,
            boolean wantContain, float xOffset, float yOffset, String focalHash,
            boolean oledShift, long now) {
        layoutBackgroundDest(bmp.getWidth(), bmp.getHeight(), canvasW, canvasH,
                wantContain, xOffset, yOffset, focalHash, oledShift, now, tmpDst);
        return tmpDst.left <= 0 && tmpDst.top <= 0
                && tmpDst.right >= canvasW && tmpDst.bottom >= canvasH;
    }

    /**
     * Fitted {@code bmp}. {@code useNode} records the API 29+ RenderNode
     * (opaque outgoing / steady image). Incoming fade frames pass false.
     */
    private void drawFittedBitmap(Canvas c, Bitmap bmp, Paint p, boolean useNode,
            int canvasW, int canvasH, boolean wantContain, float xOffset, float yOffset,
            String focalHash, boolean oledShift, long now) {
        layoutBackgroundDest(bmp.getWidth(), bmp.getHeight(), canvasW, canvasH,
                wantContain, xOffset, yOffset, focalHash, oledShift, now, tmpDst);
        if (useNode && backgroundNode != null && c.isHardwareAccelerated()) {
            backgroundNode.update(bmp, tmpDst.width(), tmpDst.height(), p);
            backgroundNode.setTranslation(tmpDst.left, tmpDst.top);
            backgroundNode.draw(c);
        } else {
            tmpSrc.set(0, 0, bmp.getWidth(), bmp.getHeight());
            c.drawBitmap(bmp, tmpSrc, tmpDst, p);
        }
        lastBgDestLeft = tmpDst.left;
        lastBgDestTop = tmpDst.top;
    }

    /**
     * Starts or stops the draw loop. Wallpaper maps visibility here; dream maps
     * dreaming + surface-ready. Does not animate while {@link #thermalEmergency}.
     * Clearing active also clears {@link #frozen}.
     */
    public void setActive(boolean active) {
        if (!active) {
            this.active = false;
            this.frozen = false;
            handler.removeCallbacks(drawFrameCallback);
            // Drop any setFrameRate vote before the surface is hidden/destroyed;
            // a stale vote was a historical cause of wallpaper lock stalls.
            clearSurfaceFrameRate(surface.getSurfaceHolder());
            return;
        }
        // Sync in case Battery Saver, plug state, or thermal changed while inactive.
        applyPowerPolicyState(isSystemPowerSaveMode(), isOnBattery(null));
        recomputeThermalPolicy();
        this.active = true;
        this.frozen = false;
        lastFrameUptimeMs = 0;
        forceSceneRedraw = true;
        lastSurfaceFps = -1f;
        if (thermalEmergency) {
            paintSolidFrame(THERMAL_SAFE_COLOUR);
            // Dream may have attached while already hot (hard-stop was a no-op then).
            surface.onThermalHardStop();
            return;
        }
        requestLibrarySync();
        drawFrame();
    }

    /**
     * Best-effort pull/push against the user-chosen library folder. Reloads the
     * herd if files changed. Never blocks the frame loop on SAF I/O.
     */
    private void requestLibrarySync() {
        if (librarySyncInFlight) return;
        if (!CustomStorage.hasLibraryFolder(appContext)) return;
        startLibrarySync(false);
    }

    /**
     * Re-read custom pony files and rebuild the herd. Pulls the linked library
     * folder first when one is set; always bumps
     * {@link CustomStorage#PREF_LIBRARY_GENERATION} so every host reloads, even
     * when the sync finds no file changes (local edits, or no folder linked).
     *
     * @return true if the request was accepted (started or coalesced into an
     *         in-flight sync or drain); false when ignored for cooldown, an
     *         in-flight scene load, or because the controller is stopped
     */
    public boolean requestHerdReload() {
        if (!started) return false;
        long now = SystemClock.uptimeMillis();
        if (isHerdDraining()) {
            pendingHerdReload = true;
            return true;
        }
        if (sceneLoadInFlight || isHerdReloadCoolingDown(now)) {
            // Keep coalescing onto an in-flight sync so a click during cooldown
            // still forces a rebuild when that sync finishes.
            if (librarySyncInFlight) pendingHerdReload = true;
            return false;
        }
        lastHerdReloadUptimeMs = now;
        if (librarySyncInFlight) {
            pendingHerdReload = true;
            return true;
        }
        // Do not drain here. Bump/sync notifies every host (including this
        // one) via {@link CustomStorage#PREF_LIBRARY_GENERATION}, and that
        // listener starts the single drain. Draining first then bumping
        // rebuilt the incoming herd a second time.
        if (!CustomStorage.hasLibraryFolder(appContext)) {
            CustomStorage.bumpGeneration(appContext);
            return true;
        }
        startLibrarySync(true);
        return true;
    }

    /**
     * True while the chrome should treat Reload herd as unavailable: cooldown
     * after the last accepted request, library sync running, scene decode
     * still in flight, or a wander drain still exiting.
     */
    public boolean isHerdReloadBusy() {
        long now = SystemClock.uptimeMillis();
        return librarySyncInFlight || sceneLoadInFlight || isHerdDraining()
                || isHerdReloadCoolingDown(now);
    }

    /** True while the live wander herd is forcing scene exits before a reload. */
    public boolean isHerdDraining() {
        return ponies != null && ponies.isDraining();
    }

    private boolean isHerdReloadCoolingDown(long nowUptimeMs) {
        if (lastHerdReloadUptimeMs == 0) return false;
        return nowUptimeMs - lastHerdReloadUptimeMs < HERD_RELOAD_COOLDOWN_MS;
    }

    /**
     * @param forceReload when true, always {@link CustomStorage#bumpGeneration}
     *        after the sync; when false, only drop the herd if files changed
     */
    private void startLibrarySync(final boolean forceReload) {
        if (librarySyncInFlight) {
            if (forceReload) pendingHerdReload = true;
            return;
        }
        if (forceReload) pendingHerdReload = true;
        librarySyncInFlight = true;
        new Thread(new Runnable() {
            public void run() {
                final CustomStorage.SyncResult result = CustomStorage.syncLibrary(appContext);
                handler.post(new Runnable() {
                    public void run() {
                        librarySyncInFlight = false;
                        boolean reload = pendingHerdReload;
                        pendingHerdReload = false;
                        if (!started) return;
                        if (reload) {
                            if (ponies == null) {
                                // Already drained; bump is for other hosts.
                                markHandledLibraryGenerationBump();
                            } else {
                                CustomStorage.bumpGeneration(appContext);
                            }
                        } else if (result.changed) {
                            if (isHerdDraining()) {
                                pendingHerdReload = true;
                            } else {
                                dropHerd();
                            }
                        }
                    }
                });
            }
        }, "ponypaper-libsync").start();
    }

    /**
     * Freezes or unfreezes the scene. While frozen, no further frames are
     * scheduled and the last posted surface buffer is left as-is (no bitmap
     * recycle, no herd reset). Dream hosts use this during content fade-out
     * before {@code wakeUp()}/{@code finish()}. Also drops any
     * {@code setFrameRate} vote so the display can idle.
     */
    public void setFrozen(boolean frozen) {
        if (this.frozen == frozen) return;
        this.frozen = frozen;
        handler.removeCallbacks(drawFrameCallback);
        if (frozen) {
            handler.removeCallbacks(coalescedDropHerd);
            // Hardware canvas + setFrameRate holds a display vote; drop it so
            // idle-timeout sleep is not fighting an active surface.
            clearSurfaceFrameRate(surface.getSurfaceHolder());
            return;
        }
        if (active && !thermalEmergency && surface.isDrawingEnabled()) {
            lastFrameUptimeMs = 0;
            forceSceneRedraw = true;
            drawFrame();
        }
    }

    /** @return whether {@link #setFrozen(boolean)} is holding the last frame */
    public boolean isFrozen() {
        return frozen;
    }

    /**
     * Paints a single solid colour to the host surface. Used for thermal safe
     * frames and optional teardown blanks.
     */
    public void paintSolidFrame(int color) {
        final SurfaceHolder holder = surface.getSurfaceHolder();
        if (holder == null) return;
        Canvas c = null;
        try {
            c = lockFrameCanvas(holder);
            if (c != null && c.getWidth() > 0 && c.getHeight() > 0) {
                c.drawColor(color);
            }
        } finally {
            if (c != null) holder.unlockCanvasAndPost(c);
        }
    }

    /**
     * Call when the host surface size changes. Resets pony positions and
     * redraws if the scene is active. Skipped while inactive or frozen so
     * teardown / exit-size thrash does not {@link Pony#reset() recycle} bitmaps
     * under a still-visible surface buffer.
     */
    public void onSurfaceSizeChanged() {
        applyTargetFps(getPreferences());
        if (!active || frozen) {
            return;
        }
        if (ponies != null && ponies.isDraining()) {
            finishHerdDrain(true);
        } else if (ponies != null) {
            ponies.reset();
        }
        if (tableauHerd && ponies != null) {
            // Pinned reset re-enters INIT_PINNED; reuse the reveal gate/fade.
            armTableauReveal();
        }
        if (drunkMode) {
            applyBackgroundColour(getPreferences(), true);
        }
        lastSurfaceFps = -1f;
        lastBgDestLeft = Integer.MIN_VALUE;
        lastBgDestTop = Integer.MIN_VALUE;
        lastFrameUptimeMs = 0;
        forceSceneRedraw = true;
        drawFrame();
    }

    /**
     * Home-screen parallax step. Runs a frame immediately so an idle FPS cap
     * does not delay background panning.
     */
    public void onOffsetsChanged() {
        if (!started || !active || frozen || thermalEmergency) {
            return;
        }
        if (!surface.isDrawingEnabled()) {
            return;
        }
        handler.removeCallbacks(drawFrameCallback);
        drawFrame();
    }

    public void onTouchEvent(MotionEvent event) {
        // Include the pose from before the event so a finger-up drops the
        // lift on this frame, not on the next idle tick.
        boolean dragFrame = ponies != null && ponies.needsDragFrame();
        if (ponies != null) ponies.onTouchEvent(event);
        dragFrame = dragFrame || (ponies != null && ponies.needsDragFrame());
        // A drag (and the dream finger-down pop) should paint even while the
        // idle schedule is in effect. Home-screen swipes never set this.
        if (dragFrame && active && !frozen && !thermalEmergency
                && surface.isDrawingEnabled()) {
            handler.removeCallbacks(drawFrameCallback);
            drawFrame();
        }
    }

    /**
     * Whether the current gesture dragged a pony. Dream hosts use this to leave
     * an active drag alone (tap chrome, album-skip fling).
     */
    public boolean didDragThisGesture() {
        return ponies != null && ponies.didDragThisGesture();
    }

    /**
     * Whether this gesture's down hit a pony. Dream hosts ignore album-skip
     * flings that started as a grab.
     */
    public boolean touchDownHitPony() {
        return ponies != null && ponies.touchDownHitPony();
    }

    private SharedPreferences getPreferences() {
        return PreferenceManager.getDefaultSharedPreferences(appContext);
    }

    private boolean isSystemPowerSaveMode() {
        PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    /**
     * Whether the device is running on battery (not AC/USB/wireless charging).
     * Pass a sticky {@link Intent#ACTION_BATTERY_CHANGED} intent when available;
     * otherwise a sticky broadcast is queried.
     */
    private boolean isOnBattery(Intent batteryStatus) {
        Intent status = batteryStatus;
        if (status == null) {
            status = appContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        }
        if (status == null) return true; // Assume battery if unknown.
        int plugged = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return plugged == 0;
    }

    /**
     * Writes the first-run idle timeout if the user has never chosen one.
     * Uses {@code commit()} so a following {@code setDefaultValues} sees the key.
     * Pixel/AOSP get {@link #DEFAULT_DREAM_IDLE_MINUTES}; other OEMs get never
     * until lock is granted.
     */
    static void ensureIdleTimeoutDefault(Context context) {
        if (context == null) return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (prefs.contains(PREF_DREAM_IDLE_TIMEOUT)) return;
        prefs.edit().putString(PREF_DREAM_IDLE_TIMEOUT,
                Integer.toString(defaultIdleTimeoutMinutes())).commit();
    }

    /**
     * If idle timeout cannot power the panel off, store never so the setting
     * matches what the dream will actually do.
     */
    static void syncIdleTimeoutWithCapability(Context context) {
        if (context == null) return;
        if (DreamSleepAdmin.canTurnScreenOff(context)) return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (parseDreamIdleMinutes(prefs.getString(PREF_DREAM_IDLE_TIMEOUT, null)) == 0) {
            return;
        }
        prefs.edit().putString(PREF_DREAM_IDLE_TIMEOUT, DREAM_IDLE_TIMEOUT_NEVER).commit();
    }

    /** {@link #DEFAULT_DREAM_IDLE_MINUTES} where {@code finish()} sleeps; else never. */
    static int defaultIdleTimeoutMinutes() {
        return DreamSleepAdmin.systemSleepsAfterDreamFinish()
                ? DEFAULT_DREAM_IDLE_MINUTES : 0;
    }

    static int parseDreamIdleMinutes(String raw) {
        if (raw == null) return defaultIdleTimeoutMinutes();
        try {
            int minutes = Integer.parseInt(raw.trim());
            if (minutes < 0) return defaultIdleTimeoutMinutes();
            return minutes;
        } catch (NumberFormatException ignored) {
            return defaultIdleTimeoutMinutes();
        }
    }

    /**
     * Idle milliseconds before the dream should sleep the display with no touch.
     * {@code 0} means never (session keep-on / thermal hard-stop still apply),
     * including when this OEM cannot turn the panel off yet.
     */
    static long dreamIdleTimeoutMs(Context context, SharedPreferences prefs) {
        if (context != null && !DreamSleepAdmin.canTurnScreenOff(context)) {
            return 0L;
        }
        String raw = prefs != null ? prefs.getString(PREF_DREAM_IDLE_TIMEOUT, null) : null;
        int minutes = parseDreamIdleMinutes(raw);
        if (minutes <= 0) {
            return 0L;
        }
        return minutes * 60_000L;
    }

    private boolean shouldApplyBatterySaverLimits(SharedPreferences prefs) {
        return powerSaveMode && prefs.getBoolean(PREF_RESPECT_BATTERY_SAVER, true);
    }

    private boolean shouldUseDefaultFpsOnBattery(SharedPreferences prefs) {
        return onBattery && prefs.getBoolean(PREF_BATTERY_DEFAULT_FPS, false);
    }

    private boolean shouldUseDefaultPoniesOnBattery(SharedPreferences prefs) {
        return onBattery && prefs.getBoolean(PREF_BATTERY_DEFAULT_PONIES, false);
    }

    /** Soft thermal throttle (MODERATE or SEVERE): lower FPS/ponies; no full emergency freeze. */
    private boolean shouldApplyThermalThrottle() {
        return thermalThrottle && !thermalEmergency;
    }

    /**
     * Soft quality cut while this surface generation is locked to software
     * {@link SurfaceHolder#lockCanvas()}: CPU composition cannot sustain high
     * user FPS/herd settings. Caps to {@link #DEFAULT_TARGET_FPS} /
     * {@link #DEFAULT_NUM_PONIES} (milder than thermal soft throttle).
     */
    private boolean shouldApplySoftwareCanvasLimits() {
        return !hardwareCanvasAllowed;
    }

    private boolean shouldDisableBackgroundImage(SharedPreferences prefs) {
        if (thermalEmergency) return true;
        // Software lockCanvas fallback: HARDWARE-only backgrounds cannot be drawn.
        if (!hardwareCanvasAllowed) return true;
        if (shouldApplyBatterySaverLimits(prefs)) return true;
        return onBattery && prefs.getBoolean(PREF_BATTERY_DISABLE_BACKGROUND, false);
    }

    /** True when this is the dream and the user opted into separate display prefs. */
    private boolean useDreamDisplayOverrides(SharedPreferences prefs) {
        return surface.isDream() && prefs.getBoolean(PREF_DREAM_CUSTOM_DISPLAY, false);
    }

    private boolean isDreamHost() {
        return surface.isDream();
    }

    /**
     * Tableau host that should react to wallpaper active JSON / epoch writes.
     * Dream library picks ignore those keys.
     */
    private boolean tracksWallpaperActiveTableau(SharedPreferences prefs) {
        if (!SceneMode.isTableau(prefs, isDreamHost())) return false;
        return !isDreamHost() || PonyScenes.dreamUsesWallpaperActive(prefs);
    }

    private int preferredPonyCount(SharedPreferences prefs) {
        if (useDreamDisplayOverrides(prefs) && prefs.contains(PREF_DREAM_NUM_PONIES)) {
            return prefs.getInt(PREF_DREAM_NUM_PONIES, DEFAULT_NUM_PONIES);
        }
        return prefs.getInt(PREF_NUM_PONIES, DEFAULT_NUM_PONIES);
    }

    private boolean preferredBackgroundEnabled(SharedPreferences prefs) {
        if (useDreamDisplayOverrides(prefs) && prefs.contains(PREF_DREAM_BACKGROUND)) {
            return prefs.getBoolean(PREF_DREAM_BACKGROUND, false);
        }
        return prefs.getBoolean(PREF_BACKGROUND, false);
    }

    private String preferredTargetFpsRaw(SharedPreferences prefs) {
        String raw = null;
        if (useDreamDisplayOverrides(prefs) && prefs.contains(PREF_DREAM_TARGET_FPS)) {
            raw = prefs.getString(PREF_DREAM_TARGET_FPS, null);
        }
        if (raw == null) {
            raw = prefs.getString(PREF_TARGET_FPS, Integer.toString(DEFAULT_TARGET_FPS));
        }
        if (raw == null) {
            raw = Integer.toString(DEFAULT_TARGET_FPS);
        }
        return raw;
    }

    private int getEffectivePonyCount(SharedPreferences prefs) {
        // Tableau ignores pref_num_ponies / pref_dream_num_ponies; slot list +
        // the same power/thermal/software clamps decide how many stay on screen.
        // min(cap, slotCount) so rebuilds skip when the cap moves but stays
        // above the resolved scene size (demo is 3 until PR3).
        if (SceneMode.isTableau(prefs, isDreamHost())) {
            return TableauBuilder.effectiveCount(prefs,
                    shouldApplyBatterySaverLimits(prefs),
                    shouldUseDefaultPoniesOnBattery(prefs),
                    shouldApplySoftwareCanvasLimits(),
                    shouldApplyThermalThrottle(),
                    isDreamHost());
        }
        int count = preferredPonyCount(prefs);
        if (count < 1) count = DEFAULT_NUM_PONIES;
        if (shouldApplyBatterySaverLimits(prefs)) {
            count = Math.min(count, BATTERY_SAVER_MAX_PONIES);
        }
        if (shouldUseDefaultPoniesOnBattery(prefs)) {
            count = Math.min(count, DEFAULT_NUM_PONIES);
        }
        if (shouldApplySoftwareCanvasLimits()) {
            count = Math.min(count, DEFAULT_NUM_PONIES);
        }
        if (shouldApplyThermalThrottle()) {
            count = Math.min(count, THERMAL_MODERATE_MAX_PONIES);
        }
        return count;
    }

    private void registerPowerReceivers() {
        IntentFilter powerSaveFilter = new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        IntentFilter batteryFilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(powerSaveReceiver, powerSaveFilter, Context.RECEIVER_NOT_EXPORTED);
            appContext.registerReceiver(batteryReceiver, batteryFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            appContext.registerReceiver(powerSaveReceiver, powerSaveFilter);
            appContext.registerReceiver(batteryReceiver, batteryFilter);
        }
    }

    private void registerThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        if (thermalListenerToken != null) return;
        PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        thermalListenerToken = ThermalStatusSupport.register(pm, handler,
                new ThermalStatusSupport.Callback() {
                    @Override
                    public void onThermalStatusChanged(int status) {
                        if (!started) return;
                        if (apiThermalStatus == status) return;
                        apiThermalStatus = status;
                        recomputeThermalPolicy();
                    }
                });
    }

    private void unregisterThermalListener() {
        if (thermalListenerToken == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            ThermalStatusSupport.unregister(pm, thermalListenerToken);
        }
        thermalListenerToken = null;
    }

    /**
     * Battery pack temperature in tenths of a degree Celsius, or
     * {@link #BATTERY_TEMP_UNKNOWN} if the sticky battery intent is missing.
     */
    private int readBatteryTemperatureTenths() {
        Intent status = appContext.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) {
            Log.d("PonyPaper", "readBatteryTemperatureTenths: Sticky battery intent missing");
            return BATTERY_TEMP_UNKNOWN;
        }
        int temp = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, BATTERY_TEMP_UNKNOWN);
        Log.d("PonyPaper", "readBatteryTemperatureTenths: Current temp = " + temp);
        return temp;
    }

    /**
     * Map battery temperature to the same scale as {@link PowerManager} thermal
     * status. Used as the sole signal on API &lt; 29 and as a max() elevating
     * signal when the Thermal API is available.
     */
    private int batteryTemperatureThermalStatus() {
        if (batteryTempTenths == BATTERY_TEMP_UNKNOWN) return THERMAL_NONE;
        if (batteryTempTenths >= BATTERY_TEMP_CRITICAL_TENTHS) return THERMAL_CRITICAL;
        if (batteryTempTenths >= BATTERY_TEMP_SEVERE_TENTHS) return THERMAL_SEVERE;
        if (batteryTempTenths >= BATTERY_TEMP_MODERATE_TENTHS) return THERMAL_MODERATE;
        return THERMAL_NONE;
    }

    /**
     * Worst-case of system thermal status (API 29+) and battery-temperature
     * fallback. Battery temp alone covers pre-Q devices.
     */
    private int computeEffectiveThermalStatus() {
        int fromBattery = batteryTemperatureThermalStatus();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return Math.max(apiThermalStatus, fromBattery);
        }
        return fromBattery;
    }

    /**
     * Apply soft throttle (MODERATE or SEVERE) or emergency freeze (CRITICAL+).
     * SEVERE is a quality cut, not a hard stop: boot and charging HALs often
     * report it on a cool device. Leave emergency as soon as status drops
     * below CRITICAL so a CRITICAL→SEVERE settle resumes at min quality.
     */
    private void recomputeThermalPolicy() {
        int effective = computeEffectiveThermalStatus();

        boolean wantEmergency = effective >= THERMAL_CRITICAL;
        boolean wantThrottle = !wantEmergency && effective >= THERMAL_MODERATE;

        Log.d("PonyPaper", "recomputeThermalPolicy: api=" + apiThermalStatus +
                ", batteryTenths=" + batteryTempTenths +
                ", effective=" + effective +
                ", wantEmergency=" + wantEmergency +
                ", wantThrottle=" + wantThrottle);

        if (wantEmergency == thermalEmergency && wantThrottle == thermalThrottle) {
            return;
        }

        SharedPreferences prefs = getPreferences();
        int wasEffectivePonies = getEffectivePonyCount(prefs);
        boolean wasEmergency = thermalEmergency;
        boolean wasThrottle = thermalThrottle;

        thermalEmergency = wantEmergency;
        thermalThrottle = wantThrottle;

        applyTargetFps(prefs);
        int nowEffectivePonies = getEffectivePonyCount(prefs);

        if (thermalEmergency) {
            handler.removeCallbacks(drawFrameCallback);
            dropHerd();
            recycleDisplayedBackground();
            if (active && surface.isDrawingEnabled() && !frozen) {
                paintSolidFrame(THERMAL_SAFE_COLOUR);
            }
            if (!wasEmergency) {
                surface.onThermalHardStop();
            }
            return;
        }

        // Leaving emergency or crossing throttle: rebuild herd when size/profile changes.
        // Skip while frozen so exit fade does not drop bitmaps mid-transition.
        if (!frozen && (wasEmergency || wasThrottle != thermalThrottle
                || wasEffectivePonies != nowEffectivePonies)) {
            dropHerd();
        }

        handler.removeCallbacks(drawFrameCallback);
        if (active && surface.isDrawingEnabled() && !frozen) {
            lastFrameUptimeMs = 0;
            drawFrame();
        }
    }

    /**
     * Reads the opaque user fill. Missing values use
     * {@link #DEFAULT_BACKGROUND_COLOUR}; stored colours have alpha forced to
     * {@code 0xFF}.
     */
    static int backgroundColourFromPrefs(SharedPreferences prefs) {
        int raw = DEFAULT_BACKGROUND_COLOUR;
        if (prefs != null) {
            raw = prefs.getInt(PREF_BACKGROUND_COLOUR, DEFAULT_BACKGROUND_COLOUR);
        }
        return 0xff000000 | (raw & 0x00ffffff);
    }

    private static int fadedFill(int opaque) {
        return (DRUNK_FILL_ALPHA << 24) | (opaque & 0x00ffffff);
    }

    /**
     * @param resetDrunkFade when true, restore opaque fill and restart the
     *        Berry Punch fade timer; when false, keep the current fade stage
     *        and only swap RGB (used for a live colour preference change).
     */
    private void applyBackgroundColour(SharedPreferences prefs, boolean resetDrunkFade) {
        baseBackgroundColour = backgroundColourFromPrefs(prefs);
        if (resetDrunkFade) {
            drunkElapsedMs = 0;
            paint.setAlpha(0xff);
            backgroundColour = baseBackgroundColour;
            forceSceneRedraw = true;
            return;
        }
        if (paint.getAlpha() == 0xff) {
            backgroundColour = baseBackgroundColour;
        } else {
            backgroundColour = fadedFill(baseBackgroundColour);
        }
        forceSceneRedraw = true;
    }

    private void applyTargetFps(SharedPreferences prefs) {
        int fps = DEFAULT_TARGET_FPS;
        try {
            fps = Integer.parseInt(preferredTargetFpsRaw(prefs).trim());
        } catch (NumberFormatException e) {
            fps = DEFAULT_TARGET_FPS;
        }
        if (fps < MIN_TARGET_FPS) fps = DEFAULT_TARGET_FPS;
        if (fps > MAX_TARGET_FPS) fps = MAX_TARGET_FPS;
        if (shouldApplyBatterySaverLimits(prefs)) {
            fps = Math.min(fps, BATTERY_SAVER_MAX_FPS);
        }
        if (shouldUseDefaultFpsOnBattery(prefs)) {
            fps = Math.min(fps, DEFAULT_TARGET_FPS);
        }
        if (shouldApplySoftwareCanvasLimits()) {
            fps = Math.min(fps, DEFAULT_TARGET_FPS);
        }
        if (shouldApplyThermalThrottle()) {
            fps = Math.min(fps, THERMAL_MODERATE_MAX_FPS);
        }
        fps = Math.min(fps, TargetFps.maxListedFps(hostDisplay()));
        if (previewEngine) {
            fps = Math.min(fps, DEFAULT_TARGET_FPS);
        }
        if (fps != targetFps) {
            lastSurfaceFps = -1f;
            forceSceneRedraw = true;
        }
        targetFps = fps;
        framePeriodMs = Math.max(1, 1000 / fps);
    }

    /** Display the host is drawing on, else the default display. */
    private Display hostDisplay() {
        Display display = surface.getHostDisplay();
        if (display != null) return display;
        return TargetFps.displayFor(surface.getContext() != null
                ? surface.getContext() : appContext);
    }

    private void registerDisplayListener() {
        if (displayListener != null) return;
        DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;
        displayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
                onHostDisplayMaybeChanged();
            }

            @Override
            public void onDisplayRemoved(int displayId) {
                onHostDisplayMaybeChanged();
            }

            @Override
            public void onDisplayChanged(int displayId) {
                onHostDisplayMaybeChanged();
            }
        };
        dm.registerDisplayListener(displayListener, handler);
    }

    private void unregisterDisplayListener() {
        if (displayListener == null) return;
        DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            dm.unregisterDisplayListener(displayListener);
        }
        displayListener = null;
    }

    /**
     * Fold, external display, or a system 60/120 Hz toggle can change peak Hz
     * without a preference edit. Re-clamp and reschedule only when the period
     * actually changes.
     */
    private void onHostDisplayMaybeChanged() {
        if (!started) return;
        int oldPeriod = framePeriodMs;
        applyTargetFps(getPreferences());
        if (framePeriodMs == oldPeriod) return;
        handler.removeCallbacks(drawFrameCallback);
        if (active && !frozen && surface.isDrawingEnabled()) {
            lastFrameUptimeMs = 0;
            drawFrame();
        }
    }

    private int powerPolicySignature(SharedPreferences prefs) {
        int sig = 0;
        if (shouldApplyBatterySaverLimits(prefs)) sig |= 1;
        if (shouldUseDefaultFpsOnBattery(prefs)) sig |= 2;
        if (shouldUseDefaultPoniesOnBattery(prefs)) sig |= 4;
        if (shouldDisableBackgroundImage(prefs)) sig |= 8;
        if (shouldApplyThermalThrottle()) sig |= 16;
        if (thermalEmergency) sig |= 32;
        if (shouldApplySoftwareCanvasLimits()) sig |= 64;
        return sig;
    }

    private void applyPowerPolicyState(boolean newPowerSaveMode, boolean newOnBattery) {
        if (powerSaveMode == newPowerSaveMode && onBattery == newOnBattery) return;
        SharedPreferences prefs = getPreferences();
        int wasSig = powerPolicySignature(prefs);
        int wasEffective = getEffectivePonyCount(prefs);

        powerSaveMode = newPowerSaveMode;
        onBattery = newOnBattery;

        int nowSig = powerPolicySignature(prefs);
        int nowEffective = getEffectivePonyCount(prefs);

        applyTargetFps(prefs);

        // Rebuild when herd size or image-background policy changes.
        // Leave the herd alone while frozen (exit fade holds the last buffer).
        if (!frozen && (ponies == null || wasEffective != nowEffective || wasSig != nowSig)) {
            dropHerd();
        }

        handler.removeCallbacks(drawFrameCallback);
        if (active && !frozen) {
            lastFrameUptimeMs = 0;
            drawFrame();
        }
    }

    private void reapplyPowerProfilePrefs(SharedPreferences prefs) {
        applyTargetFps(prefs);
        if (!frozen) {
            dropHerd();
        }
        handler.removeCallbacks(drawFrameCallback);
        if (active && !frozen) {
            lastFrameUptimeMs = 0;
            drawFrame();
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (DebugOverlay.PREF_HUD.equals(key)) {
            forceSceneRedraw = true;
            redrawIfActive();
            return;
        }
        if (DebugOverlay.PREF_RENDER_PATH.equals(key)) {
            applyDebugRenderPath(prefs);
            redrawIfActive();
            return;
        }
        if (BackgroundAlbum.PREF_JSON.equals(key)) {
            refreshCycleHashes();
            refreshBackgroundFocals(prefs);
            if (pendingAlbumHash != null
                    && !cycleHashes.contains(pendingAlbumHash)) {
                pendingAlbumHash = null;
            }
            if (isDreamHost()) {
                forceSceneRedraw = true;
                redrawIfActive();
            }
            return;
        }
        if (BackgroundAlbum.PREF_CYCLE_LAST_HASH.equals(key)
                || BackgroundAlbum.PREF_CYCLE_LAST_SHOWN_ELAPSED.equals(key)
                || BackgroundAlbum.PREF_DREAM_MANUAL.equals(key)) {
            return;
        }
        if (key != null && key.startsWith("pref_dream_")) {
            onDreamPreferenceChanged(prefs, key);
            return;
        }
        if (SceneMode.PREF_KEY.equals(key)) {
            // Independent dream mode ignores wallpaper scene-mode flips.
            if (isDreamHost() && !SceneMode.dreamFollowsWallpaper(prefs)) {
                return;
            }
            scheduleDropHerd();
            return;
        }
        if (PREF_TARGET_FPS.equals(key)) {
            if (useDreamDisplayOverrides(prefs)) return;
            applyTargetFpsAndRedraw(prefs);
            return;
        }
        if (PREF_BACKGROUND_COLOUR.equals(key)) {
            applyBackgroundColour(prefs, false);
            redrawIfActive();
            return;
        }
        if (BackgroundFit.PREF_WALLPAPER.equals(key)
                || BackgroundPixelation.PREF_WALLPAPER.equals(key)) {
            if (isDreamHost()) return;
            onBackgroundFitPrefChanged();
            return;
        }
        if (PonySize.PREF_KEY.equals(key)) {
            // My ??? Pony ignores Character size; keep rolled sizes until herd rebuild.
            if (ponies != null && !SceneMode.isRandomSize(prefs, isDreamHost())) {
                ponies.setSizeFactor(PonySize.factor(prefs));
            }
            redrawIfActive();
            return;
        }
        if (PREF_RESPECT_BATTERY_SAVER.equals(key)
                || PREF_BATTERY_DEFAULT_FPS.equals(key)
                || PREF_BATTERY_DEFAULT_PONIES.equals(key)
                || PREF_BATTERY_DISABLE_BACKGROUND.equals(key)) {
            reapplyPowerProfilePrefs(prefs);
            return;
        }
        if (PREF_NUM_PONIES.equals(key)
                && SceneMode.isTableau(prefs, isDreamHost())) {
            return;
        }
        if (PonyScenes.PREF_ACTIVE_EPOCH.equals(key)) {
            // Structural/load batch in flight — do not assign lastAppliedEpoch.
            if (tracksWallpaperActiveTableau(prefs)) scheduleDropHerd();
            return;
        }
        if (PonyScenes.PREF_ACTIVE_JSON.equals(key)) {
            onTableauActiveJsonChanged(prefs);
            return;
        }
        if (useDreamDisplayOverrides(prefs)
                && (PREF_NUM_PONIES.equals(key) || PREF_BACKGROUND.equals(key))) {
            return;
        }
        if (PonyScenes.PREF_SCENES_JSON.equals(key)) {
            // Dream library pick deleted → fall back to wallpaper active.
            if (isDreamHost() && SceneMode.isTableau(prefs, true)) {
                String id = PonyScenes.dreamSceneIdPreference(prefs);
                if (!SceneMode.SAME.equals(id)
                        && PonyScenes.findSceneById(prefs, id) == null) {
                    scheduleDropHerd();
                }
            }
            return;
        }
        if (PREF_NUM_PONIES.equals(key) || PREF_BACKGROUND.equals(key)) {
            scheduleDropHerd();
            return;
        }
        if (CustomStorage.PREF_LIBRARY_GENERATION.equals(key)) {
            long gen = prefs.getLong(CustomStorage.PREF_LIBRARY_GENERATION, 0L);
            if (!HerdDrain.shouldReloadForGeneration(lastHandledLibraryGeneration, gen)) {
                return;
            }
            requestRosterReload();
            return;
        }
        if (isHerdMetadataKey(key)) return;
        requestRosterReload();
    }

    /**
     * Hot vs rebuild for {@link PonyScenes#PREF_ACTIVE_JSON}. Epoch mismatch or
     * missing Tableau herd → {@link #scheduleDropHerd()} without touching
     * {@link #lastAppliedEpoch}. Same epoch → idempotent per-slot hot apply.
     */
    private void onTableauActiveJsonChanged(SharedPreferences prefs) {
        if (!tracksWallpaperActiveTableau(prefs)) {
            return;
        }
        if (ponies == null || !tableauHerd) {
            scheduleDropHerd();
            return;
        }
        int epoch = PonyScenes.activeEpoch(prefs);
        if (lastAppliedEpoch == EPOCH_UNSET || epoch != lastAppliedEpoch) {
            scheduleDropHerd();
            return;
        }
        PonyScenes.TableauScene scene = PonyScenes.loadActiveScene(prefs);
        if (scene == null) {
            scheduleDropHerd();
            return;
        }
        List<PonyScenes.TableauSlot> slots = scene.slots;
        if (slots.size() != lastAppliedSlots.size()) {
            scheduleDropHerd();
            return;
        }
        int n = slots.size();
        for (int i = 0; i < n; i++) {
            if (!slots.get(i).ponyKey.equals(lastAppliedSlots.get(i).ponyKey)) {
                scheduleDropHerd();
                return;
            }
        }
        for (int i = 0; i < n; i++) {
            PonyScenes.TableauSlot slot = slots.get(i);
            PonyScenes.TableauSlot prev = lastAppliedSlots.get(i);
            if (prev.sameHot(slot)) continue;
            ponies.applyTableauHotSlot(i, slot, clipRect);
        }
        lastAppliedSlots = PonyScenes.snapshotSlots(scene);
        forceSceneRedraw = true;
        redrawIfActive();
    }

    /**
     * Dream-only keys. Wallpaper hosts ignore them so a screen-saver edit does
     * not rebuild the live wallpaper. Display overrides are ignored while
     * {@link #PREF_DREAM_CUSTOM_DISPLAY} is off (except the toggle itself).
     */
    private void onDreamPreferenceChanged(SharedPreferences prefs, String key) {
        if (!surface.isDream()) return;
        if (PREF_DREAM_CUSTOM_DISPLAY.equals(key)) {
            applyTargetFps(prefs);
            if (!frozen) dropHerd();
            redrawIfActive();
            return;
        }
        if (SceneMode.PREF_DREAM_KEY.equals(key)
                || PonyScenes.PREF_DREAM_SCENE_ID.equals(key)) {
            scheduleDropHerd();
            return;
        }
        if (PREF_DREAM_TARGET_FPS.equals(key)) {
            if (!useDreamDisplayOverrides(prefs)) return;
            applyTargetFpsAndRedraw(prefs);
            return;
        }
        if (PREF_DREAM_NUM_PONIES.equals(key)) {
            if (SceneMode.isTableau(prefs, true)) return;
            if (!useDreamDisplayOverrides(prefs)) return;
            scheduleDropHerd();
            return;
        }
        if (PREF_DREAM_BACKGROUND.equals(key)) {
            if (!useDreamDisplayOverrides(prefs)) return;
            scheduleDropHerd();
            return;
        }
        if (PREF_DREAM_OLED_SHIFT.equals(key)) {
            forceSceneRedraw = true;
            redrawIfActive();
            return;
        }
        // Clock overlay only. Rebuilding the herd here would respawn ponies
        // when the user changes size, anchor, colour, or the show-clock toggles.
        if (PREF_DREAM_SHOW_CLOCK.equals(key)
                || PREF_DREAM_SHOW_DATE.equals(key)
                || DreamClock.PREF_COLOUR.equals(key)
                || DreamClockLayout.isLayoutKey(key)) {
            forceSceneRedraw = true;
            redrawIfActive();
            return;
        }
        if (BackgroundFit.PREF_DREAM.equals(key)
                || BackgroundPixelation.PREF_DREAM.equals(key)) {
            onBackgroundFitPrefChanged();
            return;
        }
        if (PREF_DREAM_CYCLE_BACKGROUNDS.equals(key)
                || PREF_DREAM_CYCLE_INTERVAL.equals(key)) {
            refreshCycleHashes();
            lastBackgroundCycleMs = SystemClock.elapsedRealtime();
            if (PREF_DREAM_CYCLE_BACKGROUNDS.equals(key)
                    && !prefs.getBoolean(PREF_DREAM_CYCLE_BACKGROUNDS, false)) {
                BackgroundAlbum.clearDreamManual(prefs);
                cycleGeneration++;
                cycleLoadInFlight = false;
                loadingAlbumHash = null;
                pendingAlbumHash = null;
                File filesDir = appContext.getExternalFilesDir(null);
                File live = filesDir != null
                        ? new File(filesDir, CustomStorage.BACKGROUND_NAME) : null;
                SurfaceHolder holder = surface.getSurfaceHolder();
                Rect frame = holder != null ? holder.getSurfaceFrame() : null;
                if (live != null && live.isFile() && frame != null
                        && frame.width() > 0 && frame.height() > 0) {
                    decodeBackgroundFileAsync(live, BackgroundAlbum.wallpaperHash(prefs),
                            true, frame.width(), frame.height());
                }
            }
            forceSceneRedraw = true;
            redrawIfActive();
            return;
        }
        if (isHerdMetadataKey(key)) return;
        scheduleDropHerd();
    }

    /**
     * Mix sidecar / undo prefs do not change who is on. Rebuilding the herd
     * for those keys is wasted decode work.
     */
    private static boolean isHerdMetadataKey(String key) {
        if (key == null) return false;
        return PonyMixes.PREF_MIXES_JSON.equals(key)
                || PonyMixes.PREF_PREVIOUS_HERD_JSON.equals(key)
                || PonyMixes.PREF_VIEWING_LOADED_MIX.equals(key)
                || CustomStorage.PREF_LIBRARY_TREE_URI.equals(key)
                || CustomStorage.PREF_LIBRARY_SEEN_TREE.equals(key)
                || CustomStorage.PREF_LIBRARY_SEEN_NAMES.equals(key)
                || PonyScenes.PREF_SCENES_JSON.equals(key)
                || PonyScenes.PREF_PREVIOUS_JSON.equals(key)
                || PonyScenes.PREF_ACTIVE_ID.equals(key)
                || BackgroundAlbum.PREF_JSON.equals(key)
                || BackgroundAlbum.PREF_CYCLE_LAST_HASH.equals(key)
                || BackgroundAlbum.PREF_CYCLE_LAST_SHOWN_ELAPSED.equals(key)
                || BackgroundAlbum.PREF_DREAM_MANUAL.equals(key);
    }

    private void applyTargetFpsAndRedraw(SharedPreferences prefs) {
        applyTargetFps(prefs);
        redrawIfActive();
    }

    private void redrawIfActive() {
        handler.removeCallbacks(drawFrameCallback);
        if (active && !frozen) {
            lastFrameUptimeMs = 0;
            drawFrame();
        }
    }

    private void drawFrame() {
        final SurfaceHolder holder = surface.getSurfaceHolder();
        if (holder == null) {
            return;
        }
        // Prefer host flag; also respect surface-reported drawing enable.
        if (!active && !surface.isDrawingEnabled()) {
            return;
        }
        // Exit freeze: leave the last buffer alone (content fade overlay covers it).
        if (frozen) {
            handler.removeCallbacks(drawFrameCallback);
            return;
        }

        // Thermal emergency: solid safe frame only; never schedule animation.
        if (thermalEmergency) {
            paintSolidFrame(THERMAL_SAFE_COLOUR);
            handler.removeCallbacks(drawFrameCallback);
            return;
        }

        final long now = SystemClock.uptimeMillis();
        long deltaMs = framePeriodMs;
        if (lastFrameUptimeMs != 0) {
            deltaMs = now - lastFrameUptimeMs;
            if (deltaMs < 0) deltaMs = framePeriodMs;
            if (deltaMs > MAX_DELTA_MS) deltaMs = MAX_DELTA_MS;
        }
        lastFrameUptimeMs = now;

        Rect surfaceFrame = holder.getSurfaceFrame();
        int frameW = 0;
        int frameH = 0;
        if (surfaceFrame != null) {
            frameW = surfaceFrame.width();
            frameH = surfaceFrame.height();
        }
        if (frameW > 0 && frameH > 0 && ponies == null) {
            ensureScenePrepared(frameW, frameH);
        }

        applySurfaceFrameRate(holder, targetFps);

        if (drunkMode && paint.getAlpha() == 0xff) {
            drunkElapsedMs += (int) deltaMs;
            if (drunkElapsedMs >= DRUNK_FADE_MS) {
                backgroundColour = fadedFill(baseBackgroundColour);
                paint.setAlpha(DRUNK_FILL_ALPHA);
                forceSceneRedraw = true;
            }
        }

        if (frameW > 0 && frameH > 0) {
            clipRect.set(surfaceFrame);
        }

        boolean contentDirty = forceSceneRedraw;
        int revealAlpha = 0xff;
        boolean drawIncomingPonies = ponies != null;
        boolean drawOutgoingPonies = false;

        if (ponies != null && frameW > 0 && frameH > 0) {
            if (ponies.update(clipRect, deltaMs)) {
                contentDirty = true;
            }
        }

        if (ponies != null && ponies.isDraining()) {
            contentDirty = true;
            boolean timedOut = HerdDrain.timedOut(herdDrainStartMs, now);
            if (ponies.isDrainComplete() || timedOut) {
                boolean holdLoad = pendingHerdReload;
                finishHerdDrain(timedOut);
                if (!holdLoad && ponies == null && frameW > 0 && frameH > 0) {
                    ensureScenePrepared(frameW, frameH);
                }
            }
        }

        if (tableauRevealPending && ponies != null) {
            // Keep the frame loop live through spawn gate + fade.
            contentDirty = true;
            if (ponies.allPinnedSpawnsComplete()) {
                if (tableauRevealStartMs == 0) {
                    // Fade only on first appear (no outgoing herd). Reloads and
                    // surface-resize holds already showed a complete frame.
                    boolean fadeIn = outgoingPonies == null
                            && hasPendingTableauBackground;
                    commitTableauRevealCutover();
                    if (fadeIn) {
                        tableauRevealStartMs = now;
                        revealAlpha = 0;
                    } else {
                        clearTableauReveal();
                        revealAlpha = 0xff;
                    }
                } else {
                    float t = (now - tableauRevealStartMs) / (float) TABLEAU_REVEAL_MS;
                    if (t >= 1f) {
                        revealAlpha = 0xff;
                        clearTableauReveal();
                    } else {
                        if (t < 0f) t = 0f;
                        revealAlpha = Math.round(255f * t);
                    }
                }
                drawIncomingPonies = true;
            } else if (outgoingPonies != null) {
                // Reload still decoding/spawning: keep the previous posed scene.
                drawIncomingPonies = false;
                drawOutgoingPonies = true;
                if (frameW > 0 && frameH > 0
                        && outgoingPonies.update(clipRect, deltaMs)) {
                    contentDirty = true;
                }
            } else {
                // First appear / resize: hold the last surface buffer until ready.
                drawIncomingPonies = false;
                scheduleNextFrame();
                return;
            }
        } else if (outgoingPonies != null && ponies == null) {
            // Worker still building: animate the previous scene.
            contentDirty = true;
            drawIncomingPonies = false;
            drawOutgoingPonies = true;
            if (frameW > 0 && frameH > 0
                    && outgoingPonies.update(clipRect, deltaMs)) {
                contentDirty = true;
            }
        }

        if (frameW > 0 && frameH > 0) {
            maybeCycleBackground(now, frameW, frameH);
        }
        advanceBackgroundFade(now);
        if (outgoingBackground != null || forceSceneRedraw) {
            contentDirty = true;
        }

        SharedPreferences prefs = getPreferences();
        float xOffset = surface.getBackgroundXOffset();
        float yOffset = surface.getBackgroundYOffset();
        boolean containFit = backgroundWantContain(prefs);
        boolean oledShift = surface.isDream()
                && prefs.getBoolean(PREF_DREAM_OLED_SHIFT, true);
        if (background != null && !background.isRecycled() && frameW > 0 && frameH > 0) {
            layoutBackgroundDest(background.getWidth(), background.getHeight(),
                    frameW, frameH, containFit, xOffset, yOffset,
                    displayedBackgroundHash, oledShift, now, tmpDst);
            if (tmpDst.left != lastBgDestLeft || tmpDst.top != lastBgDestTop) {
                contentDirty = true;
            }
        }

        if (surface.shouldShowClock()) {
            contentDirty = true;
        }

        boolean hudOn = DebugOverlay.hudEnabled(prefs);
        // HUD must post to refresh numbers; content-clean frames still count as skips.
        boolean needDraw = contentDirty || hudOn;

        if (!needDraw) {
            if (DebugOverlay.isDebugBuild()) {
                debugOverlay.recordSchedule(false, false, 0L);
            }
            scheduleNextFrame();
            return;
        }

        Canvas c = null;
        boolean posted = false;
        long drawCostNs = 0L;
        long drawStartNs = SystemClock.elapsedRealtimeNanos();
        try {
            c = lockFrameCanvas(holder);
            // Surface may be lost or not yet ready; never touch a null/zero canvas.
            if (c != null && c.getWidth() > 0 && c.getHeight() > 0) {
                int canvasW = c.getWidth();
                int canvasH = c.getHeight();
                Bitmap drawBg = bitmapDrawableOn(c, background);
                Bitmap fadeFrom = bitmapDrawableOn(c, outgoingBackground);
                if (outgoingBackground != null && (fadeFrom == null || drawBg == null)) {
                    clearBackgroundFade();
                    fadeFrom = null;
                    drawBg = bitmapDrawableOn(c, background);
                }
                int incomingAlpha = 255;
                if (fadeFrom != null) {
                    incomingAlpha = BackgroundCrossfade.incomingAlpha(
                            now - backgroundFadeStartMs);
                }
                drawBackgroundLayers(c, fadeFrom, drawBg, incomingAlpha, canvasW, canvasH,
                        containFit, xOffset, yOffset, oledShift, now);

                if (drawOutgoingPonies && outgoingPonies != null) {
                    outgoingPonies.draw(c);
                } else if (drawIncomingPonies && ponies != null) {
                    if (revealAlpha >= 0xff) {
                        ponies.draw(c);
                    } else if (revealAlpha > 0) {
                        int layer = c.saveLayerAlpha(0f, 0f, canvasW, canvasH, revealAlpha);
                        try {
                            ponies.draw(c);
                        } finally {
                            c.restoreToCount(layer);
                        }
                    }
                }
                if (surface.shouldShowClock()) {
                    dreamClock.draw(c, surface.getContext(),
                            surface.shouldShowClockDate(), prefs);
                }
                if (hudOn) {
                    drawDebugHud(c, prefs, canvasW, canvasH);
                }
                forceSceneRedraw = false;
                posted = true;
            }
        } finally {
            if (c != null) holder.unlockCanvasAndPost(c);
            drawCostNs = SystemClock.elapsedRealtimeNanos() - drawStartNs;
        }

        if (DebugOverlay.isDebugBuild()) {
            debugOverlay.recordSchedule(contentDirty, posted, posted ? drawCostNs : 0L);
        }

        scheduleNextFrame();
    }

    private void scheduleNextFrame() {
        handler.removeCallbacks(drawFrameCallback);
        if (active && surface.isDrawingEnabled() && !thermalEmergency && !frozen) {
            handler.postDelayed(drawFrameCallback, currentSchedulePeriodMs());
        }
    }

    private int currentSchedulePeriodMs() {
        int period = framePeriodMs;
        // Keep full rate while a Tableau reload/reveal is in flight so spawn
        // checks and the fade stay smooth (incoming ponies look "idle").
        if (tableauRevealPending || outgoingPonies != null
                || outgoingBackground != null
                || (ponies != null && ponies.isDraining())) {
            return period;
        }
        if (ponies != null && ponies.allIdle()) {
            int idlePeriod = Math.max(1, 1000 / idleMaxFps());
            if (idlePeriod > period) {
                period = idlePeriod;
            }
        }
        return period;
    }

    /**
     * Idle redraw floor for the path the next frame will attempt: hardware
     * when {@link #wantsHardwareCanvasUpload()} is true, otherwise software.
     */
    private int idleMaxFps() {
        return wantsHardwareCanvasUpload()
                ? IDLE_MAX_FPS_HARDWARE
                : IDLE_MAX_FPS_SOFTWARE;
    }

    /**
     * Prefer {@link SurfaceHolder#lockHardwareCanvas()} when the host (and any
     * debug force-path) allows it. On null/exception, fall back to
     * {@link SurfaceHolder#lockCanvas()} for this surface generation
     * ({@link #allowHardwareCanvasRetry()} resets): drop any HARDWARE-only image
     * background and cap FPS/ponies to defaults until HW recovers.
     * Never mixes dirty-rect software locks with hardware locks.
     */
    private Canvas lockFrameCanvas(SurfaceHolder holder) {
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && hardwareCanvasAllowed
                && wantsHardwareCanvas()) {
            try {
                Canvas hw = HardwareCanvasSupport.lock(holder);
                if (hw != null) {
                    return hw;
                }
                Log.w("PonyPaper", "Hardware canvas returned null; using software");
            } catch (RuntimeException e) {
                Log.w("PonyPaper", "Hardware canvas unavailable; using software", e);
            }
            enterSoftwareCanvasFallback();
        }
        try {
            return holder.lockCanvas();
        } catch (RuntimeException e) {
            Log.w("PonyPaper", "Software canvas lock failed", e);
            return null;
        }
    }

    /**
     * Whether this frame should attempt a hardware canvas lock / HARDWARE bitmap
     * upload. Debug force-software returns false; force-hardware returns true;
     * otherwise the host preference is used.
     */
    private boolean wantsHardwareCanvas() {
        SharedPreferences prefs = getPreferences();
        DebugOverlay.RenderPath path = DebugOverlay.renderPath(prefs);
        if (path == DebugOverlay.RenderPath.SOFTWARE) return false;
        if (path == DebugOverlay.RenderPath.HARDWARE) return true;
        return surface.shouldLockHardwareCanvas();
    }

    /** Hardware bitmap upload only while the controller is still on the HW path. */
    private boolean wantsHardwareCanvasUpload() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && hardwareCanvasAllowed
                && wantsHardwareCanvas();
    }

    /**
     * Apply debug force-path: enter software fallback, or retry hardware after
     * leaving force-software / choosing force-hardware.
     */
    private void applyDebugRenderPath(SharedPreferences prefs) {
        if (!DebugOverlay.isDebugBuild()) return;
        if (DebugOverlay.isForceSoftware(prefs)) {
            if (hardwareCanvasAllowed) {
                enterSoftwareCanvasFallback();
            }
            return;
        }
        // Auto or force-HW: recover from a prior forced software session.
        if (!hardwareCanvasAllowed) {
            allowHardwareCanvasRetry();
        } else if (DebugOverlay.isForceHardware(prefs)) {
            // Ensure uploads / FPS reflect HW even if we never fell back.
            applyTargetFps(prefs);
            requestBackgroundReloadIfNeeded();
        }
    }

    /**
     * Software composition mode for this surface generation: no more HW locks,
     * no image background (HARDWARE-only BG cannot be blitted on software),
     * CPU sprite reload via {@link SpriteCache#addCpuDemand}, and FPS/pony count
     * capped to defaults. Called from {@link #lockFrameCanvas} mid-draw, so herd
     * unload (when the pony cap changes) is deferred via {@link #scheduleDropHerd()}.
     */
    private void enterSoftwareCanvasFallback() {
        if (!hardwareCanvasAllowed) return;
        SharedPreferences prefs = getPreferences();
        int wasEffectivePonies = getEffectivePonyCount(prefs);
        hardwareCanvasAllowed = false;
        recycleDisplayedBackground();
        forceSceneRedraw = true;
        applyTargetFps(prefs);
        acquireCpuSpriteDemand();
        Log.w("PonyPaper", "Software canvas fallback: image background disabled; "
                + "FPS/ponies capped to defaults; reloading CPU sprites");
        if (!frozen && wasEffectivePonies != getEffectivePonyCount(prefs)) {
            scheduleDropHerd();
        }
    }

    /**
     * Ask {@link SpriteCache} to keep / re-decode CPU sprite bitmaps for
     * software blits. Idempotent per controller; redraws when reload finishes.
     */
    private void acquireCpuSpriteDemand() {
        if (cpuSpriteDemandHeld) return;
        cpuSpriteDemandHeld = true;
        SpriteCache.addCpuDemand(new Runnable() {
            @Override
            public void run() {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!started || hardwareCanvasAllowed || !cpuSpriteDemandHeld) {
                            return;
                        }
                        forceSceneRedraw = true;
                        if (active && !frozen && !thermalEmergency
                                && surface.isDrawingEnabled()) {
                            lastFrameUptimeMs = 0;
                            drawFrame();
                        }
                    }
                });
            }
        });
    }

    /** Drop this controller's {@link SpriteCache#addCpuDemand} if held. */
    private void releaseCpuSpriteDemand() {
        if (!cpuSpriteDemandHeld) return;
        cpuSpriteDemandHeld = false;
        SpriteCache.removeCpuDemand();
    }

    private void drawDebugHud(Canvas c, SharedPreferences prefs, int canvasW, int canvasH) {
        DebugOverlay.Snapshot snap = debugOverlay.snapshot();
        debugOverlay.fillRates(snap);
        DebugOverlay.RenderPath path = DebugOverlay.renderPath(prefs);
        snap.hostLabel = surface.isDream() ? "dream" : "wallpaper";
        snap.preview = previewEngine;
        snap.pathRequested = DebugOverlay.pathLabel(path);
        snap.pathActualHw = c.isHardwareAccelerated();
        snap.canvasHwAccel = c.isHardwareAccelerated();
        snap.cpuDemandHeld = cpuSpriteDemandHeld;
        snap.hwAllowed = hardwareCanvasAllowed;
        snap.preferredFps = preferredTargetFpsUncapped(prefs);
        snap.effectiveFps = targetFps;
        snap.schedulePeriodMs = currentSchedulePeriodMs();
        snap.preferredPonies = preferredPonyCount(prefs);
        if (snap.preferredPonies < 1) snap.preferredPonies = DEFAULT_NUM_PONIES;
        snap.effectivePonies = getEffectivePonyCount(prefs);
        snap.livePonies = ponies != null ? ponies.getActiveCount() : 0;
        snap.worldFlowCastSize = ponies != null ? ponies.worldFlowCastSize() : 0;
        snap.worldFlowMixSize = ponies != null ? ponies.worldFlowMixSize() : 0;
        snap.preferredBg = preferredBackgroundEnabled(prefs);
        snap.bgDisabled = shouldDisableBackgroundImage(prefs);
        snap.bgPresent = background != null && !background.isRecycled();
        snap.caps = debugCapsLabel(prefs);
        snap.surfaceW = canvasW;
        snap.surfaceH = canvasH;
        Display display = hostDisplay();
        snap.displayHz = display != null ? TargetFps.peakRefreshHz(display) : 0f;
        snap.surfaceFpsVote = lastSurfaceFps > 0f ? lastSurfaceFps : 0f;
        snap.active = active;
        snap.frozen = frozen;
        snap.thermalEmergency = thermalEmergency;
        snap.thermalThrottle = thermalThrottle;
        snap.thermalStatus = computeEffectiveThermalStatus();
        snap.powerSave = powerSaveMode;
        snap.onBattery = onBattery;
        snap.sceneLoading = sceneLoadInFlight;
        Context ctx = surface.getContext() != null ? surface.getContext() : appContext;
        DisplayMetrics metrics = ctx.getResources().getDisplayMetrics();
        debugOverlay.draw(c, snap, metrics);
    }

    private int preferredTargetFpsUncapped(SharedPreferences prefs) {
        int fps = DEFAULT_TARGET_FPS;
        try {
            fps = Integer.parseInt(preferredTargetFpsRaw(prefs).trim());
        } catch (NumberFormatException e) {
            fps = DEFAULT_TARGET_FPS;
        }
        if (fps < MIN_TARGET_FPS) fps = DEFAULT_TARGET_FPS;
        if (fps > MAX_TARGET_FPS) fps = MAX_TARGET_FPS;
        return fps;
    }

    private String debugCapsLabel(SharedPreferences prefs) {
        StringBuilder caps = new StringBuilder();
        if (shouldApplyBatterySaverLimits(prefs)) appendCap(caps, "battSaver");
        if (shouldUseDefaultFpsOnBattery(prefs)) appendCap(caps, "battFps");
        if (shouldUseDefaultPoniesOnBattery(prefs)) appendCap(caps, "battPonies");
        if (onBattery && prefs.getBoolean(PREF_BATTERY_DISABLE_BACKGROUND, false)) {
            appendCap(caps, "battBg");
        }
        if (shouldApplySoftwareCanvasLimits()) appendCap(caps, "softSW");
        if (shouldApplyThermalThrottle()) appendCap(caps, "thermal");
        if (thermalEmergency) appendCap(caps, "thermalEmer");
        if (previewEngine) appendCap(caps, "preview");
        int uncapped = preferredTargetFpsUncapped(prefs);
        int displayCap = TargetFps.maxListedFps(hostDisplay());
        if (uncapped > displayCap) appendCap(caps, "displayHz");
        return caps.toString();
    }

    private static void appendCap(StringBuilder caps, String label) {
        if (caps.length() > 0) caps.append(',');
        caps.append(label);
    }

    private void applySurfaceFrameRate(SurfaceHolder holder, float fps) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        if (!surface.shouldHintSurfaceFrameRate()) return;
        if (holder == null || fps <= 0f) return;
        if (fps == lastSurfaceFps) return;
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) return;
        try {
            SurfaceFrameRateSupport.apply(s, fps);
            lastSurfaceFps = fps;
        } catch (RuntimeException e) {
            Log.d("PonyPaper", "Surface setFrameRate failed", e);
        }
    }

    private void clearSurfaceFrameRate(SurfaceHolder holder) {
        lastSurfaceFps = -1f;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        if (holder == null) return;
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) return;
        try {
            SurfaceFrameRateSupport.clear(s);
        } catch (RuntimeException e) {
            Log.d("PonyPaper", "Surface clearFrameRate failed", e);
        }
    }

}
