package uk.cpjsmith.ponypaper;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.preference.PreferenceManager;
import android.service.dreams.DreamService;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.Display;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * Optional screensaver (Daydream) host. Uses the same {@link PonySceneController}
 * as the live wallpaper so scene, prefs, power, and thermal policy stay in one place.
 *
 * <p>When the dream runs is decided entirely by the system (typically after screen
 * timeout while charging or docked — see Display → Screen saver → When to start).
 * This service only controls content and interactive exit.
 *
 * <p>Interactive so a press-and-slide can drag a pony. A still hold is left
 * to the system screensaver switcher (Android 17’s long-press “Edit”
 * popup). Starts dimmed for dock/idle power use.
 * First contact on a dim scene brightens immediately (no gear yet). A confirmed
 * single tap that is not a completed drag shows or hides session
 * chrome (a gear). A horizontal fling on empty scene steps the saved-background
 * album (left = next, right = previous) when at least two images are present;
 * extra flings keep only the latest target so disk is not slammed. Double-tap
 * on the scene or Back / Escape after the start grace window gently wake the
 * dream and start {@link UnlockRequestActivity}
 * so a secure keyguard can show the unlock method (PIN / pattern / biometrics)
 * without an extra lock-screen swipe. The session sheet’s Reload herd row
 * re-reads custom ponies from disk instead. Chrome and the sheet do not unlock
 * on tap — that would fight settings use.
 *
 * <p>Session chrome (keep-screen-on, disable-auto-dim, and mix shuffle) lives
 * only for this dream and is not written to preferences. While that chrome is
 * up, the stored album filename of the image on screen sits in italics along
 * the bottom and fades with the gear. A bottom or oversized clock moves that
 * line to the free side of the edge, or above the clock when the side gap is
 * too narrow to read. A flat fill shows nothing. Keep-screen-on skips
 * the idle sleep; disable-auto-dim skips the 30s re-dim after wake.
 * Brightness stays with the host device. Thermal hard-stop still ends the dream.
 * Loading a mix (or a shuffle hop) writes the live herd the same way Settings
 * does, so the home-screen wallpaper follows. Shuffle hops among named mixes
 * and Previous herd when that snapshot is distinct from the named list, or a
 * user-chosen subset ({@link PonyMixes#PREF_SHUFFLE_MIX_IDS}; unset means all).
 *
 * <p>Enter and exit use a black content overlay (fade-in / fade-out) so the herd
 * does not hard-cut against the lock screen, and so any OEM window wipe only
 * animates a solid black buffer instead of stretching live sprites.
 *
 * <p>After {@link PonySceneController#dreamIdleTimeoutMs} with no touch or
 * portrait→landscape rotation, the dream ends so the display can sleep, unless
 * the preference is never or the user opted to keep the screen on for this
 * session. Touch and portrait→landscape both reset that timer and brighten a
 * dim scene (same as contact). Landscape→portrait is left to the system, which
 * ends the dream. Thermal hard-stop uses the same path — neither should prompt
 * for unlock.
 *
 * <p>AOSP/Pixel treats {@link #finish()} after a timeout-started dream as
 * screen-off (AOD may run). Several OEMs, notably Samsung, return to keyguard
 * instead, which restarts the saver while idle and charging. Those devices
 * tear down the hardware-canvas surface, then {@code lockNow()} (device admin)
 * and {@link #finish()}. Without admin, idle timeout leaves the saver running
 * rather than dimming the panel and pretending it is off.
 */
public class PonyDreamService extends DreamService implements PonySceneController.FrameSurface {

    /**
     * Ignore dismiss gestures for a short time after the dream becomes visible.
     * Some devices deliver a synthetic CANCEL/UP when the window attaches; finishing
     * on those would make the screensaver appear not to start after idle timeout.
     */
    private static final long DISMISS_GRACE_MS = 750;

    /**
     * After a tap brightens a dim dream, re-dim if there is no further interaction.
     * Keeps dock/idle power behaviour without requiring a second tap to exit first.
     */
    private static final long RE_DIM_IDLE_MS = 30_000;

    /** Hide the gear when the session sheet is not open. */
    private static final long CHROME_AUTO_HIDE_MS = 5_000;
    /** Hide everything when the session sheet IS open. */
    private static final long SHEET_AUTO_HIDE_MS = 15_000;
    private static final long CHROME_FADE_MS = 180;
    /** Session shuffle hops among named mixes and Previous herd. */
    private static final long SHUFFLE_INTERVAL_MS = 5 * 60 * 1000L;
    /** Retry a hop that hit an in-flight herd load or thermal throttle. */
    private static final long SHUFFLE_RETRY_MS = 2_000L;
    /** Ignore repeat mix taps while a herd rebuild is starting. */
    private static final long MIX_APPLY_DEBOUNCE_MS = 400L;
    /** Poll the Reload herd row while it is busy so it re-enables promptly. */
    private static final long RELOAD_HERD_UI_POLL_MS = 250L;
    /** Clearance between the clock halo and the filename, in dp. */
    private static final float CAPTION_CLOCK_GAP_DP = 8f;
    /** Side slot narrower than this many ems is not worth reading. */
    private static final float CAPTION_MIN_EMS = 8f;

    /** Black overlay fade when the dream becomes visible. */
    private static final long FADE_IN_MS = 350;
    /**
     * Brief hold at full black so the first scene frame can paint under the
     * overlay before it dissolves.
     */
    private static final long FADE_IN_DELAY_MS = 50;
    /** Black overlay fade before {@link #wakeUp()} / {@link #finish()}. */
    private static final long FADE_OUT_MS = 250;
    /** Treat overlay as already solid black above this alpha. */
    private static final float FADE_OPAQUE_EPSILON = 0.99f;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable reDimRunnable = new Runnable() {
        @Override
        public void run() {
            if (dreaming && !exiting && !disableAutoDim && isScreenBright()) {
                sessionAwake = false;
                hideChrome(false);
                applyDisplayPolicy();
            }
        }
    };
    private final Runnable maxIdleRunnable = new Runnable() {
        @Override
        public void run() {
            if (dreaming && !exiting && !keepScreenOn
                    && DreamSleepAdmin.canTurnScreenOff(PonyDreamService.this)) {
                beginGracefulExit(new Runnable() {
                    @Override
                    public void run() {
                        endDreamForSleep();
                    }
                });
            }
        }
    };
    private final Runnable chromeAutoHideRunnable = new Runnable() {
        @Override
        public void run() {
            if (dreaming && !exiting && chromeVisible) {
                hideChrome(true);
            }
        }
    };
    /** Posted so a layout or preference change does not move the caption mid-pass. */
    private final Runnable placeCaptionRunnable = new Runnable() {
        @Override
        public void run() {
            placeBackgroundCaption();
        }
    };
    private final Runnable shuffleMixRunnable = new Runnable() {
        @Override
        public void run() {
            if (!dreaming || exiting || !shuffleMixes) return;
            if (!applyShuffleHop()) {
                if (shuffleMixes) scheduleShuffle(SHUFFLE_RETRY_MS);
                return;
            }
            if (shuffleMixes) scheduleShuffle(SHUFFLE_INTERVAL_MS);
        }
    };
    private final Runnable reloadHerdUiRunnable = new Runnable() {
        @Override
        public void run() {
            updateReloadHerdRow();
        }
    };
    private final Runnable mixSidecarChangedRunnable = new Runnable() {
        @Override
        public void run() {
            if (!dreaming || exiting) return;
            if (!canShuffleUserMixes()) {
                stopShuffle();
            } else if (shuffleMixes) {
                refillShuffleBag(shuffleCandidates());
            }
            if (sheetExpanded) {
                syncChromeWidgets();
                if (mixListVisible) populateMixItems();
            }
        }
    };
    private final Random shuffleRandom = new Random();
    private final ArrayList<String> shuffleBag = new ArrayList<String>();
    private PonySceneController controller;
    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    /** Full-screen black veil for content enter/exit transitions. */
    private View fadeOverlay;
    private GestureDetector sceneGestureDetector;
    /** Horizontal fling must exceed this (px/s); {@link ViewConfiguration} × 1.5. */
    private int albumFlingMinVelocity;
    /** Horizontal travel must exceed this (px); paging slop or 4× touch slop. */
    private int albumFlingMinDistance;
    private float sceneDownX;
    private float sceneDownY;
    private View chromeRoot;
    private ImageButton gearButton;
    /** Album filename along the bottom; visible only with the gear. */
    private TextView backgroundCaption;
    /**
     * Measures the clock's reachable box for the filename. Not the instance
     * that draws; that one lives on the frame thread.
     */
    private final DreamClock captionClock = new DreamClock();
    /** Bottom inset from the caption layout, in pixels. */
    private int captionMarginPx;
    /** {@link #CAPTION_CLOCK_GAP_DP} in pixels. */
    private int captionGapPx;
    /** Hash last published for {@link #backgroundCaption}. Null is a flat fill. */
    private String labeledBackgroundHash;
    /** Resolved caption, or null when {@link #labeledBackgroundHash} is not in the album. */
    private String backgroundCaptionLabel;
    private View sessionSheet;
    private View sheetMain;
    private View sheetMixPage;
    private TextView mixSummary;
    private TextView mixHomeHerdNote;
    private TextView shuffleSummary;
    private View reloadHerdRow;
    private TextView reloadHerdSummary;
    private Switch keepScreenOnSwitch;
    private Switch disableAutoDimSwitch;
    private Switch shuffleMixesSwitch;
    private LinearLayout mixItems;
    private MaxHeightScrollView mixScroll;
    private boolean dreaming = false;
    private boolean surfaceReady = false;
    /** True while a content fade-out is in progress (or completed) for this exit. */
    private boolean exiting = false;
    /** True after the enter fade for this dream session has been started. */
    private boolean fadeInStarted = false;
    /** Uptime millis when {@link #onDreamingStarted} last ran; 0 if not dreaming. */
    private long dreamingStartedAtMs = 0;
    /** True after a real {@link MotionEvent#ACTION_DOWN} we own for the current gesture. */
    private boolean gestureDown = false;
    /**
     * Pony drag completed on the previous gesture. The controller clears
     * {@link PonySceneController#didDragThisGesture()} on the next DOWN, but
     * {@link GestureDetector.OnDoubleTapListener#onDoubleTap} also fires on that
     * DOWN, so the prior gesture must be remembered.
     */
    private boolean lastCompletedGestureWasDrag = false;

    /** User woke the display this session (or keep-on is holding it). */
    private boolean sessionAwake = false;
    /** Session opt-in: skip the idle sleep. */
    private boolean keepScreenOn = false;
    /** Session opt-in: skip the 30s re-dim after wake. The idle timeout still applies. */
    private boolean disableAutoDim = false;
    private boolean chromeVisible = false;
    private boolean sheetExpanded = false;
    private boolean mixListVisible = false;
    /** Session opt-in: hop among the shuffle bag on a timer. */
    private boolean shuffleMixes = false;
    /** Last applied mix id (or {@link PonyMixes#PREVIOUS_HERD_ID}), used to skip repeats. */
    private String lastUserMixId = "";
    private long mixApplyBusyUntilMs = 0;
    /** Do not run switch listeners while syncing widgets from session state. */
    private boolean updatingChromeUi = false;
    /**
     * Last {@link Configuration#orientation} while dreaming. Used to treat
     * portrait→landscape as user activity; landscape→portrait ends the dream.
     */
    private int lastOrientation = Configuration.ORIENTATION_UNDEFINED;

    private final SharedPreferences.OnSharedPreferenceChangeListener dreamPrefListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
                    if (key == null
                            || PonySceneController.PREF_DREAM_IDLE_TIMEOUT.equals(key)) {
                        if (dreaming && !exiting && !keepScreenOn) {
                            scheduleMaxIdle();
                        }
                    }
                    if (PonyMixes.PREF_MIXES_JSON.equals(key)
                            || PonyMixes.PREF_PREVIOUS_HERD_JSON.equals(key)
                            || PonyMixes.PREF_SHUFFLE_MIX_IDS.equals(key)) {
                        // Sidecar writes land during mix commit. Listing custom
                        // files / rebuilding the bag here freezes the frame thread.
                        handler.removeCallbacks(mixSidecarChangedRunnable);
                        handler.post(mixSidecarChangedRunnable);
                    }
                    if (BackgroundAlbum.PREF_JSON.equals(key)) {
                        updateBackgroundCaption();
                    }
                    if (PonySceneController.PREF_DREAM_SHOW_CLOCK.equals(key)
                            || PonySceneController.PREF_DREAM_SHOW_DATE.equals(key)
                            || DreamClockLayout.isLayoutKey(key)) {
                        handler.removeCallbacks(placeCaptionRunnable);
                        handler.post(placeCaptionRunnable);
                    }
                    if (SceneMode.PREF_KEY.equals(key)
                            || SceneMode.PREF_DREAM_KEY.equals(key)) {
                        if (SceneMode.isTableau(sharedPreferences, true)) {
                            stopShuffle();
                            if (mixListVisible) hideMixList();
                        }
                        if (sheetExpanded) {
                            syncChromeWidgets();
                        }
                    }
                }
            };

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        PonySize.ensureDefault(this);
        TargetFps.ensureDefault(this);
        PonySceneController.ensureIdleTimeoutDefault(this);
        SceneMode.migrate(this);
        PrefDefaults.apply(this);
        PonySceneController.syncIdleTimeoutWithCapability(this);

        setInteractive(true);
        setFullscreen(true);
        // Keep the default dimmed screen for dock/idle power use.
        setScreenBright(false);

        rootLayout = new FrameLayout(this);
        surfaceView = new SurfaceView(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (controller != null) {
                    controller.allowHardwareCanvasRetry();
                }
                updateActive();
                maybeStartFadeIn();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                surfaceReady = true;
                if (controller != null) {
                    controller.allowHardwareCanvasRetry();
                    controller.onSurfaceSizeChanged();
                }
                // Dream window aspect is the reliable rotation signal (config
                // callbacks can miss TYPE_DREAM). Portrait→landscape only.
                noteOrientationFromSize(width, height);
                updateActive();
                maybeStartFadeIn();
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                if (controller != null) {
                    // Freeze first so any late size/policy work does not unload bitmaps.
                    controller.setFrozen(true);
                    controller.setActive(false);
                }
            }
        });

        fadeOverlay = new View(this);
        fadeOverlay.setBackgroundColor(Color.BLACK);
        fadeOverlay.setAlpha(1f);
        sceneGestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (controller != null && controller.didDragThisGesture()) {
                    return true;
                }
                if (canDismissFromTouch()) {
                    onSceneTap();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (lastCompletedGestureWasDrag) {
                    return true;
                }
                if (canDismissFromTouch()) {
                    requestUserUnlock();
                }
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX,
                    float velocityY) {
                if (!canDismissFromTouch() || controller == null) return false;
                if (controller.didDragThisGesture() || lastCompletedGestureWasDrag) {
                    return false;
                }
                if (controller.touchDownHitPony()) return false;
                float x1 = e1 != null ? e1.getX() : sceneDownX;
                float y1 = e1 != null ? e1.getY() : sceneDownY;
                if (e2 == null) return false;
                float dx = e2.getX() - x1;
                float dy = e2.getY() - y1;
                if (Math.abs(dx) < albumFlingMinDistance) return false;
                if (Math.abs(dx) <= Math.abs(dy)) return false;
                if (Math.abs(velocityX) < albumFlingMinVelocity) return false;
                if (Math.abs(velocityX) <= Math.abs(velocityY)) return false;
                // Swipe left → next, swipe right → previous (gallery convention).
                controller.requestAlbumStep(velocityX < 0 ? 1 : -1);
                return true;
            }
        });
        // Long-press on empty space should still count as a tap; pony grab is
        // handled by the scene controller, not GestureDetector's long-press.
        sceneGestureDetector.setIsLongpressEnabled(false);
        ViewConfiguration vc = ViewConfiguration.get(this);
        albumFlingMinVelocity = vc.getScaledMinimumFlingVelocity() * 3 / 2;
        albumFlingMinDistance = Math.max(vc.getScaledPagingTouchSlop(),
                vc.getScaledTouchSlop() * 4);
        // Overlay sits above the surface for the whole dream; it owns touch so
        // events still reach the herd while alpha is 0. Session chrome is stacked
        // above this and receives gear / sheet hits first.
        fadeOverlay.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (exiting) {
                    // Swallow input during fade-out so a second tap cannot re-enter unlock.
                    return true;
                }
                if (controller != null) {
                    controller.onTouchEvent(event);
                }
                int action = event.getActionMasked();
                switch (action) {
                    case MotionEvent.ACTION_DOWN:
                        gestureDown = true;
                        sceneDownX = event.getX();
                        sceneDownY = event.getY();
                        // Defer re-dim until the finger is up so a long drag cannot dim mid-gesture.
                        cancelReDim();
                        // Real contact counts as activity; ignore orphan UP/CANCEL for idle.
                        noteUserActivity();
                        maybeWakeFromContact();
                        break;
                    case MotionEvent.ACTION_UP:
                        lastCompletedGestureWasDrag = controller != null
                                && controller.didDragThisGesture();
                        // Drag ended (or grace/incomplete gesture): stay bright if already so.
                        maybeScheduleReDim();
                        gestureDown = false;
                        break;
                    case MotionEvent.ACTION_CANCEL:
                        lastCompletedGestureWasDrag = controller != null
                                && controller.didDragThisGesture();
                        // Surface/window may cancel without a user intent to exit.
                        maybeScheduleReDim();
                        gestureDown = false;
                        break;
                    case MotionEvent.ACTION_POINTER_UP:
                        // Primary pointer only ends the gesture for dismiss purposes.
                        break;
                    default:
                        break;
                }
                if (sceneGestureDetector != null) {
                    sceneGestureDetector.onTouchEvent(event);
                }
                return true;
            }
        });

        FrameLayout.LayoutParams matchParent = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rootLayout.addView(surfaceView, matchParent);
        rootLayout.addView(fadeOverlay, matchParent);
        inflateSessionChrome(matchParent);
        setContentView(rootLayout);
        surfaceView.requestFocus();

        controller = new PonySceneController(this, handler, this);
        controller.start();
        getDreamPreferences().registerOnSharedPreferenceChangeListener(dreamPrefListener);
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        dreaming = true;
        exiting = false;
        dreamingStartedAtMs = SystemClock.uptimeMillis();
        gestureDown = false;
        lastCompletedGestureWasDrag = false;
        lastOrientation = getResources().getConfiguration().orientation;
        if (surfaceView != null) {
            surfaceView.setVisibility(View.VISIBLE);
        }
        fadeInStarted = false;
        resetSessionDisplayState();
        // Always start dimmed; a prior bright session must not stick across dreams.
        applyDisplayPolicy();
        cancelReDim();
        scheduleMaxIdle();
        if (controller != null) {
            controller.setFrozen(false);
        }
        // Cover the scene until the first frames are ready, then dissolve.
        if (fadeOverlay != null) {
            fadeOverlay.animate().cancel();
            fadeOverlay.setAlpha(1f);
        }
        updateActive();
        maybeStartFadeIn();
        if (surfaceView != null) {
            surfaceView.requestFocus();
        }
    }

    @Override
    public void onDreamingStopped() {
        dreaming = false;
        dreamingStartedAtMs = 0;
        gestureDown = false;
        lastCompletedGestureWasDrag = false;
        lastOrientation = Configuration.ORIENTATION_UNDEFINED;
        fadeInStarted = false;
        resetSessionDisplayState();
        cancelReDim();
        cancelMaxIdle();
        cancelOverlayAnimations();
        if (fadeOverlay != null) {
            fadeOverlay.setAlpha(1f);
        }
        if (controller != null) {
            // Hold the last buffer; do not recycle under any residual window anim.
            controller.setFrozen(true);
            controller.setActive(false);
        }
        exiting = false;
        super.onDreamingStopped();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        SpriteCache.trimMemory(level);
    }

    @Override
    public void onDetachedFromWindow() {
        dreaming = false;
        exiting = false;
        fadeInStarted = false;
        dreamingStartedAtMs = 0;
        gestureDown = false;
        lastCompletedGestureWasDrag = false;
        surfaceReady = false;
        sceneGestureDetector = null;
        resetSessionDisplayState();
        cancelReDim();
        cancelMaxIdle();
        cancelShuffle();
        handler.removeCallbacks(reloadHerdUiRunnable);
        handler.removeCallbacks(mixSidecarChangedRunnable);
        handler.removeCallbacks(placeCaptionRunnable);
        cancelOverlayAnimations();
        getDreamPreferences().unregisterOnSharedPreferenceChangeListener(dreamPrefListener);
        if (controller != null) {
            controller.stop();
            controller = null;
        }
        fadeOverlay = null;
        surfaceView = null;
        rootLayout = null;
        chromeRoot = null;
        gearButton = null;
        backgroundCaption = null;
        labeledBackgroundHash = null;
        backgroundCaptionLabel = null;
        sessionSheet = null;
        sheetMain = null;
        sheetMixPage = null;
        mixSummary = null;
        mixHomeHerdNote = null;
        shuffleSummary = null;
        reloadHerdRow = null;
        reloadHerdSummary = null;
        keepScreenOnSwitch = null;
        disableAutoDimSwitch = null;
        shuffleMixesSwitch = null;
        mixItems = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (sheetMain != null) {
                sheetMain.setSystemGestureExclusionRects(Collections.<Rect>emptyList());
            }
            if (mixScroll != null) {
                mixScroll.setSystemGestureExclusionRects(Collections.<Rect>emptyList());
            }
            Window window = getWindow();
            if (window != null) {
                window.setSystemGestureExclusionRects(Collections.<Rect>emptyList());
            }
        }
        mixScroll = null;
        super.onDetachedFromWindow();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int newOrientation = newConfig.orientation;
        // Only portrait→landscape: the system ends the dream on landscape→portrait.
        if (lastOrientation == Configuration.ORIENTATION_PORTRAIT
                && newOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            onPortraitToLandscape();
        }
        lastOrientation = newOrientation;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (exiting) {
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            int code = event.getKeyCode();
            // HOME is often not delivered to apps; BACK/ESCAPE still help on docks.
            // Back exits regardless of dim/bright — a single tap does not unlock.
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (mixListVisible) {
                    hideMixList();
                    noteChromeActivity();
                    return true;
                }
                if (canDismissFromTouch()) {
                    requestUserUnlock();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Portrait→landscape counts as interaction: brighten a dim scene, restart
     * the idle sleep countdown, and (re)arm the 30s re-dim like a completed touch.
     */
    private void onPortraitToLandscape() {
        if (!dreaming || exiting) return;
        cancelReDim();
        noteUserActivity();
        maybeWakeFromContact();
        maybeScheduleReDim();
    }

    /**
     * Infer orientation from the dream surface size and wake on portrait→landscape.
     * Idempotent with {@link #onConfigurationChanged} via {@link #lastOrientation}.
     */
    private void noteOrientationFromSize(int width, int height) {
        if (width <= 0 || height <= 0 || width == height) return;
        int orientation = width > height
                ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
        if (lastOrientation == Configuration.ORIENTATION_PORTRAIT
                && orientation == Configuration.ORIENTATION_LANDSCAPE) {
            onPortraitToLandscape();
        }
        lastOrientation = orientation;
    }

    /**
     * User intends to leave the dream and unlock. Fades content to black, then
     * starts the keyguard-dismiss trampoline (API 26+) and {@link #wakeUp()} so
     * the dream ends gently and the device stays awake. Idle / thermal paths
     * keep using {@link #endDreamForSleep()} so they do not prompt for credentials.
     */
    private void requestUserUnlock() {
        beginGracefulExit(new Runnable() {
            @Override
            public void run() {
                if (!dreaming) return;
                UnlockRequestActivity.launch(PonyDreamService.this);
                wakeUp();
            }
        });
    }

    /**
     * Content-side exit: freeze the herd, fade the black overlay to opaque, then
     * run {@code afterFade} ({@link #wakeUp()} or {@link #finish()}).
     * Idempotent for the lifetime of one exit so double-taps cannot stack
     * unlock requests.
     */
    private void beginGracefulExit(final Runnable afterFade) {
        if (exiting) {
            return;
        }
        exiting = true;
        hideChrome(false);
        cancelReDim();
        cancelMaxIdle();
        cancelShuffle();
        cancelOverlayAnimations();
        if (controller != null) {
            controller.setFrozen(true);
        }
        if (fadeOverlay == null) {
            if (afterFade != null) afterFade.run();
            return;
        }
        float alpha = fadeOverlay.getAlpha();
        if (alpha >= FADE_OPAQUE_EPSILON) {
            fadeOverlay.setAlpha(1f);
            if (afterFade != null) afterFade.run();
            return;
        }
        fadeOverlay.animate()
                .alpha(1f)
                .setDuration(FADE_OUT_MS)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (afterFade != null) afterFade.run();
                    }
                })
                .start();
    }

    /**
     * Dissolves the black overlay once the dream is active and the surface is
     * ready. Started at most once per dream session so surface size churn does
     * not restart the enter animation.
     */
    private void maybeStartFadeIn() {
        if (!dreaming || !surfaceReady || exiting
                || fadeInStarted || fadeOverlay == null) {
            return;
        }
        fadeInStarted = true;
        cancelOverlayAnimations();
        fadeOverlay.setAlpha(1f);
        fadeOverlay.animate()
                .alpha(0f)
                .setStartDelay(FADE_IN_DELAY_MS)
                .setDuration(FADE_IN_MS)
                .start();
    }

    private void cancelOverlayAnimations() {
        if (fadeOverlay != null) {
            fadeOverlay.animate().cancel();
        }
        cancelChromeAnimations();
    }

    /**
     * Whether a user-driven dismiss / brighten is allowed. Blocks the brief window
     * after the dream starts so attach-time input noise cannot call
     * {@link #requestUserUnlock()} / flip brightness.
     */
    private boolean canDismissFromTouch() {
        if (!dreaming || exiting || dreamingStartedAtMs == 0) return false;
        return SystemClock.uptimeMillis() - dreamingStartedAtMs >= DISMISS_GRACE_MS;
    }

    /**
     * First contact on a dim scene: brighten immediately so a docked display
     * does not wait for {@link GestureDetector.OnDoubleTapListener#onSingleTapConfirmed}.
     * Chrome waits for that confirmed single tap so a double-tap unlock does
     * not flash the gear.
     */
    private void maybeWakeFromContact() {
        if (!canDismissFromTouch() || isScreenBright()) return;
        sessionAwake = true;
        applyDisplayPolicy();
    }

    /**
     * Confirmed non-drag single tap on the scene (not on chrome). Wakes a dim
     * dream if contact did not already, then toggles the gear; never unlocks.
     */
    private void onSceneTap() {
        if (!isScreenBright()) {
            sessionAwake = true;
            applyDisplayPolicy();
            showChrome(false);
            return;
        }
        if (chromeVisible) {
            hideChrome(true);
        } else {
            showChrome(false);
        }
    }

    private void scheduleReDim() {
        handler.removeCallbacks(reDimRunnable);
        handler.postDelayed(reDimRunnable, RE_DIM_IDLE_MS);
    }

    private void cancelReDim() {
        handler.removeCallbacks(reDimRunnable);
    }

    private void maybeScheduleReDim() {
        if (!dreaming || exiting || disableAutoDim || !isScreenBright()) return;
        scheduleReDim();
    }

    /**
     * User interacted with the dream (touch or portrait→landscape); restart the
     * max-idle countdown so interaction keeps the screensaver running.
     */
    private void noteUserActivity() {
        if (!dreaming || exiting) return;
        if (!keepScreenOn) {
            scheduleMaxIdle();
        }
    }

    /** Chrome controls count as activity and must not lose a race with re-dim. */
    private void noteChromeActivity() {
        cancelReDim();
        noteUserActivity();
        scheduleChromeAutoHide();
    }

    private void scheduleMaxIdle() {
        handler.removeCallbacks(maxIdleRunnable);
        if (!dreaming || exiting || keepScreenOn) return;
        long idleMs = PonySceneController.dreamIdleTimeoutMs(this, getDreamPreferences());
        if (idleMs <= 0L) return;
        handler.postDelayed(maxIdleRunnable, idleMs);
    }

    private void cancelMaxIdle() {
        handler.removeCallbacks(maxIdleRunnable);
    }

    /**
     * Apply dim/bright and which idle timers may run.
     * Does not itself restart the idle countdown.
     */
    private void applyDisplayPolicy() {
        boolean wantBright = dreaming && !exiting && sessionAwake;
        setScreenBright(wantBright);
        if (keepScreenOn) {
            cancelMaxIdle();
        }
        if (disableAutoDim || !wantBright) {
            cancelReDim();
        }
    }

    private void resetSessionDisplayState() {
        sessionAwake = false;
        keepScreenOn = false;
        disableAutoDim = false;
        shuffleMixes = false;
        lastUserMixId = "";
        shuffleBag.clear();
        mixApplyBusyUntilMs = 0;
        cancelShuffle();
        hideChrome(false);
    }

    private void inflateSessionChrome(FrameLayout.LayoutParams matchParent) {
        chromeRoot = LayoutInflater.from(this).inflate(R.layout.dream_session_chrome, rootLayout, false);
        rootLayout.addView(chromeRoot, matchParent);
        gearButton = chromeRoot.findViewById(R.id.dream_gear);
        backgroundCaption = chromeRoot.findViewById(R.id.dream_background_caption);
        if (backgroundCaption != null) {
            backgroundCaption.setAlpha(0f);
            ViewGroup.LayoutParams captionLp = backgroundCaption.getLayoutParams();
            if (captionLp instanceof FrameLayout.LayoutParams) {
                captionMarginPx = ((FrameLayout.LayoutParams) captionLp).bottomMargin;
            }
            if (captionMarginPx <= 0) {
                captionMarginPx = Math.round(32f * getResources().getDisplayMetrics().density);
            }
            captionGapPx = Math.round(
                    CAPTION_CLOCK_GAP_DP * getResources().getDisplayMetrics().density);
        }
        if (chromeRoot != null) {
            chromeRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (right - left == oldRight - oldLeft
                            && bottom - top == oldBottom - oldTop) {
                        return;
                    }
                    handler.removeCallbacks(placeCaptionRunnable);
                    handler.post(placeCaptionRunnable);
                }
            });
        }
        sessionSheet = chromeRoot.findViewById(R.id.dream_session_sheet);
        sheetMain = chromeRoot.findViewById(R.id.dream_sheet_main);
        sheetMixPage = chromeRoot.findViewById(R.id.dream_sheet_mix_page);
        mixSummary = chromeRoot.findViewById(R.id.dream_mix_summary);
        mixHomeHerdNote = chromeRoot.findViewById(R.id.dream_mix_home_herd);
        shuffleSummary = chromeRoot.findViewById(R.id.dream_shuffle_summary);
        keepScreenOnSwitch = chromeRoot.findViewById(R.id.dream_keep_screen_on);
        disableAutoDimSwitch = chromeRoot.findViewById(R.id.dream_disable_auto_dim);
        shuffleMixesSwitch = chromeRoot.findViewById(R.id.dream_shuffle_mixes);
        mixItems = chromeRoot.findViewById(R.id.dream_mix_items);
        mixScroll = chromeRoot.findViewById(R.id.dream_mix_scroll);
        View mixRow = chromeRoot.findViewById(R.id.dream_mix);
        View mixBack = chromeRoot.findViewById(R.id.dream_mix_back);
        reloadHerdRow = chromeRoot.findViewById(R.id.dream_reload_herd);
        reloadHerdSummary = chromeRoot.findViewById(R.id.dream_reload_herd_summary);
        if (gearButton != null) {
            gearButton.setAlpha(0f);
            gearButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onGearClicked();
                }
            });
        }
        if (chromeRoot != null) {
            chromeRoot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (sheetExpanded) {
                        hideChrome(true);
                    }
                }
            });
            // setOnClickListener makes the root clickable; empty taps must reach
            // the fade overlay unless the sheet is open.
            chromeRoot.setClickable(false);
        }
        if (keepScreenOnSwitch != null) {
            keepScreenOnSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (updatingChromeUi) return;
                    keepScreenOn = isChecked;
                    applyDisplayPolicy();
                    if (!keepScreenOn) {
                        scheduleMaxIdle();
                    }
                    maybeScheduleReDim();
                    noteChromeActivity();
                }
            });
        }
        if (disableAutoDimSwitch != null) {
            disableAutoDimSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (updatingChromeUi) return;
                    disableAutoDim = isChecked;
                    if (disableAutoDim) {
                        sessionAwake = true;
                    }
                    applyDisplayPolicy();
                    if (!disableAutoDim) {
                        maybeScheduleReDim();
                    }
                    noteChromeActivity();
                }
            });
        }
        if (reloadHerdRow != null) {
            reloadHerdRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    noteChromeActivity();
                    if (controller == null) return;
                    if (controller.requestHerdReload()) {
                        updateReloadHerdRow();
                    }
                }
            });
        }
        if (mixRow != null) {
            mixRow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    noteChromeActivity();
                    if (mixesBlockedByTableau()) {
                        toastTableauMixBlocked();
                        return;
                    }
                    showMixList();
                }
            });
        }
        if (mixBack != null) {
            mixBack.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    hideMixList();
                    noteChromeActivity();
                }
            });
        }
        if (sheetMain != null) {
            sheetMain.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                        noteChromeActivity();
                    }
                    return false;
                }
            });
            sheetMain.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (sheetExpanded && !mixListVisible) {
                        updateSheetGestureExclusion();
                    }
                }
            });
        }
        if (mixScroll != null) {
            mixScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                        noteChromeActivity();
                    }
                    return false;
                }
            });
            mixScroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (mixListVisible) {
                        updateSheetGestureExclusion();
                    }
                }
            });
        }
        if (chromeRoot != null) {
            chromeRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (mixListVisible) {
                        updateMixScrollViewport();
                    } else if (sheetExpanded) {
                        updateSheetGestureExclusion();
                    }
                }
            });
        }
        if (shuffleMixesSwitch != null) {
            shuffleMixesSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (updatingChromeUi) return;
                    noteChromeActivity();
                    if (mixesBlockedByTableau()) {
                        toastTableauMixBlocked();
                        updatingChromeUi = true;
                        try {
                            buttonView.setChecked(false);
                        } finally {
                            updatingChromeUi = false;
                        }
                        stopShuffle();
                        return;
                    }
                    if (isChecked) {
                        startShuffle();
                    } else {
                        stopShuffle();
                    }
                    syncChromeWidgets();
                }
            });
        }
    }

    private void onGearClicked() {
        if (exiting || !dreaming) return;
        noteChromeActivity();
        if (!chromeVisible) {
            sessionAwake = true;
            applyDisplayPolicy();
            showChrome(true);
            return;
        }
        if (sheetExpanded) {
            collapseSheet();
        } else {
            expandSheet();
        }
    }

    private void showChrome(boolean expandSheet) {
        if (!dreaming || exiting || chromeRoot == null || gearButton == null) return;
        chromeVisible = true;
        noteChromeActivity();
        gearButton.animate().cancel();
        gearButton.setVisibility(View.VISIBLE);
        gearButton.animate()
                .alpha(1f)
                .setDuration(CHROME_FADE_MS)
                .start();
        updateBackgroundCaption();
        if (expandSheet) {
            expandSheet();
        } else {
            collapseSheet();
        }
    }

    private void hideChrome(boolean animate) {
        cancelChromeAutoHide();
        handler.removeCallbacks(reloadHerdUiRunnable);
        chromeVisible = false;
        sheetExpanded = false;
        hideMixList();
        if (chromeRoot != null) {
            chromeRoot.setClickable(false);
        }
        if (sessionSheet != null) {
            sessionSheet.animate().cancel();
            sessionSheet.setVisibility(View.GONE);
            sessionSheet.setAlpha(1f);
        }
        if (dreaming && !exiting) {
            maybeScheduleReDim();
        }
        hideBackgroundCaption(animate);
        if (gearButton == null) return;
        gearButton.animate().cancel();
        if (!animate || gearButton.getVisibility() != View.VISIBLE) {
            gearButton.setAlpha(0f);
            gearButton.setVisibility(View.INVISIBLE);
            return;
        }
        gearButton.animate()
                .alpha(0f)
                .setDuration(CHROME_FADE_MS)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (gearButton != null && !chromeVisible) {
                            gearButton.setVisibility(View.INVISIBLE);
                        }
                    }
                })
                .start();
    }

    private void expandSheet() {
        if (sessionSheet == null || chromeRoot == null) return;
        sheetExpanded = true;
        hideMixList();
        chromeRoot.setClickable(true);
        scheduleChromeAutoHide();
        syncChromeWidgets();
        sessionSheet.animate().cancel();
        sessionSheet.setAlpha(0f);
        sessionSheet.setVisibility(View.VISIBLE);
        sessionSheet.animate()
                .alpha(1f)
                .setDuration(CHROME_FADE_MS)
                .start();
        sessionSheet.post(new Runnable() {
            @Override
            public void run() {
                updateSheetGestureExclusion();
            }
        });
    }

    private void collapseSheet() {
        sheetExpanded = false;
        hideMixList();
        if (chromeRoot != null) {
            chromeRoot.setClickable(false);
        }
        if (sessionSheet == null) return;
        sessionSheet.animate().cancel();
        sessionSheet.setVisibility(View.GONE);
        sessionSheet.setAlpha(1f);
        updateSheetGestureExclusion();
    }

    private void syncChromeWidgets() {
        updatingChromeUi = true;
        try {
            if (keepScreenOnSwitch != null) {
                keepScreenOnSwitch.setChecked(keepScreenOn);
            }
            if (disableAutoDimSwitch != null) {
                disableAutoDimSwitch.setChecked(disableAutoDim);
            }
            boolean tableau = mixesBlockedByTableau();
            if (tableau && shuffleMixes) {
                shuffleMixes = false;
                shuffleBag.clear();
                cancelShuffle();
            }
            boolean canShuffle = !tableau && canShuffleUserMixes();
            if (!canShuffle && shuffleMixes) {
                shuffleMixes = false;
                shuffleBag.clear();
                cancelShuffle();
            }
            if (shuffleMixesSwitch != null) {
                shuffleMixesSwitch.setEnabled(canShuffle);
                shuffleMixesSwitch.setChecked(shuffleMixes);
            }
            if (shuffleSummary != null) {
                if (tableau) {
                    shuffleSummary.setText(R.string.dream_mix_tableau_toast);
                } else if (canShuffle) {
                    shuffleSummary.setText(shuffleSummaryText());
                } else {
                    shuffleSummary.setText(shuffleNeedTwoText());
                }
            }
            if (mixHomeHerdNote != null) {
                mixHomeHerdNote.setVisibility(tableau ? View.GONE : View.VISIBLE);
            }
            if (mixSummary != null) {
                mixSummary.setText(tableau
                        ? getString(R.string.dream_mix_tableau_toast)
                        : currentMixLabel());
            }
            View mixRow = chromeRoot != null
                    ? chromeRoot.findViewById(R.id.dream_mix) : null;
            if (mixRow != null) {
                mixRow.setEnabled(!tableau);
                mixRow.setAlpha(tableau ? 0.45f : 1f);
            }
            updateReloadHerdRow();
        } finally {
            updatingChromeUi = false;
        }
    }

    private void updateReloadHerdRow() {
        if (reloadHerdRow == null) return;
        boolean busy = controller != null && controller.isHerdReloadBusy();
        reloadHerdRow.setEnabled(!busy);
        reloadHerdRow.setAlpha(busy ? 0.45f : 1f);
        if (reloadHerdSummary != null) {
            reloadHerdSummary.setText(busy
                    ? R.string.dream_reload_herd_busy
                    : R.string.dream_reload_herd_summary);
        }
        handler.removeCallbacks(reloadHerdUiRunnable);
        if (busy && dreaming && !exiting && sheetExpanded) {
            handler.postDelayed(reloadHerdUiRunnable, RELOAD_HERD_UI_POLL_MS);
        }
    }

    private void showMixList() {
        if (sheetMain == null || sheetMixPage == null) return;
        if (mixesBlockedByTableau()) {
            toastTableauMixBlocked();
            return;
        }
        populateMixItems();
        sheetMain.setVisibility(View.GONE);
        sheetMixPage.setVisibility(View.VISIBLE);
        mixListVisible = true;
        scheduleChromeAutoHide();
        sheetMixPage.post(new Runnable() {
            @Override
            public void run() {
                updateMixScrollViewport();
            }
        });
    }

    private void hideMixList() {
        mixListVisible = false;
        if (sheetMixPage != null) {
            sheetMixPage.setVisibility(View.GONE);
        }
        if (sheetMain != null) {
            sheetMain.setVisibility(View.VISIBLE);
        }
        if (mixScroll != null) {
            mixScroll.setMaxHeight(mixScroll.getXmlMaxHeight());
        }
        updateSheetGestureExclusion();
    }

    /**
     * Cap the mix list to the remaining window below the back row. A wrap_content
     * {@link android.widget.ScrollView} that measures as tall as its children
     * cannot scroll; the parent then clips it on a short phone. Also publish
     * system-gesture exclusion so Pixel dream overlay (shade / bouncer / back)
     * does not pilfer the drag — the sheet sits in the top-end gesture zone.
     */
    private void updateMixScrollViewport() {
        if (!mixListVisible || mixScroll == null || chromeRoot == null) return;
        int rootH = chromeRoot.getHeight();
        if (rootH <= 0) return;
        int[] rootLoc = new int[2];
        int[] scrollLoc = new int[2];
        chromeRoot.getLocationOnScreen(rootLoc);
        mixScroll.getLocationOnScreen(scrollLoc);
        int topInRoot = scrollLoc[1] - rootLoc[1];
        int bottomPad = 0;
        if (sessionSheet != null) {
            bottomPad = sessionSheet.getPaddingBottom();
        }
        int available = rootH - topInRoot - bottomPad;
        if (available < 0) available = 0;
        int xmlMax = mixScroll.getXmlMaxHeight();
        int cap = xmlMax < available ? xmlMax : available;
        int minPx = (int) (48f * getResources().getDisplayMetrics().density + 0.5f);
        if (cap < minPx && available > 0) {
            cap = available < minPx ? available : minPx;
        }
        mixScroll.setMaxHeight(cap);
        updateSheetGestureExclusion();
    }

    /**
     * Keep dream / system edge gestures from stealing sheet scrolls. Covers the
     * main settings page and the mix list; both sit in the top-end gesture zone.
     */
    private void updateSheetGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        List<Rect> windowRects = Collections.emptyList();
        boolean sheetOpen = sheetExpanded && sessionSheet != null
                && sessionSheet.getVisibility() == View.VISIBLE;
        if (sheetOpen) {
            Rect sheet = new Rect();
            if (sessionSheet.getGlobalVisibleRect(sheet) && !sheet.isEmpty()) {
                Window window = getWindow();
                if (window != null) {
                    View decor = window.getDecorView();
                    if (decor != null) {
                        int[] loc = new int[2];
                        decor.getLocationOnScreen(loc);
                        sheet.offset(-loc[0], -loc[1]);
                    }
                }
                ArrayList<Rect> list = new ArrayList<Rect>(1);
                list.add(sheet);
                windowRects = list;
            }
        }
        Window window = getWindow();
        if (window != null) {
            window.setSystemGestureExclusionRects(windowRects);
        }
        // Local full-bounds on the active scroll surface; empty when hidden.
        setLocalGestureExclusion(sheetMain, sheetOpen && !mixListVisible);
        setLocalGestureExclusion(mixScroll, sheetOpen && mixListVisible);
    }

    private void setLocalGestureExclusion(View view, boolean enabled) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        if (!enabled || view.getWidth() <= 0 || view.getHeight() <= 0) {
            view.setSystemGestureExclusionRects(Collections.<Rect>emptyList());
            return;
        }
        ArrayList<Rect> list = new ArrayList<Rect>(1);
        list.add(new Rect(0, 0, view.getWidth(), view.getHeight()));
        view.setSystemGestureExclusionRects(list);
    }

    private String currentMixLabel() {
        SharedPreferences prefs = getDreamPreferences();
        ArrayList<String> herdKeys = AllPonies.allHerdKeys(this);
        PonyMixes.Mix user = PonyMixes.matchingUserMix(prefs, herdKeys);
        if (user != null) {
            lastUserMixId = user.id;
            return user.name;
        }
        if (prefs.getBoolean(PonyMixes.PREF_VIEWING_LOADED_MIX, false)) {
            AllPonies.StockGroup group = PonyMixes.matchingStockGroup(prefs);
            if (group != null) {
                return getString(R.string.pref_load_mix_stock_item, getString(group.titleRes));
            }
        }
        if (PonyMixes.matchingPreviousHerd(prefs, herdKeys) != null) {
            lastUserMixId = PonyMixes.PREVIOUS_HERD_ID;
            return getString(R.string.pref_load_mix_previous_name);
        }
        return getString(R.string.dream_mix_current_herd);
    }

    private void populateMixItems() {
        if (mixItems == null) return;
        mixItems.removeAllViews();
        SharedPreferences prefs = getDreamPreferences();
        ArrayList<String> herdKeys = AllPonies.allHerdKeys(this);
        final List<PonyMixes.Mix> mixes = PonyMixes.loadUserMixes(prefs);

        if (canShuffleUserMixes()) {
            addMixRow(getString(R.string.dream_mix_shuffle_now),
                    getString(R.string.dream_mix_shuffle_now_summary),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            onShuffleNowClicked();
                        }
                    });
        }
        if (PonyMixes.hasPreviousHerdDistinct(prefs, herdKeys)) {
            PonyMixes.Mix prev = PonyMixes.loadPreviousHerd(prefs);
            HashSet<String> live = new HashSet<String>();
            if (prev != null) {
                for (int i = 0; i < herdKeys.size(); i++) {
                    String key = herdKeys.get(i);
                    if (prev.keys.contains(key)) live.add(key);
                }
            }
            String label = getString(R.string.pref_load_mix_previous_item,
                    PonyMixes.countBuiltIn(live), PonyMixes.countCustom(live));
            addMixRow(label, null, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onPreviousHerdPicked();
                }
            });
        }
        AllPonies.StockGroup[] groups = AllPonies.stockGroups();
        for (int i = 0; i < groups.length; i++) {
            final AllPonies.StockGroup group = groups[i];
            String label = getString(R.string.pref_load_mix_stock_item, getString(group.titleRes));
            addMixRow(label, getString(R.string.pref_load_mix_stock_summary),
                    new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onStockMixPicked(group);
                }
            });
        }
        for (int i = 0; i < mixes.size(); i++) {
            final PonyMixes.Mix mix = mixes.get(i);
            String label = getString(R.string.pref_load_mix_user_item, mix.name,
                    PonyMixes.countBuiltIn(mix.keys), PonyMixes.countCustom(mix.keys));
            addMixRow(label, null, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onUserMixPicked(mix);
                }
            });
        }
    }

    private void addMixRow(String title, String summary, View.OnClickListener click) {
        View row = LayoutInflater.from(this).inflate(R.layout.dream_mix_row, mixItems, false);
        TextView titleView = row.findViewById(R.id.dream_mix_row_title);
        TextView summaryView = row.findViewById(R.id.dream_mix_row_summary);
        if (titleView != null) titleView.setText(title);
        if (summaryView != null) {
            if (summary == null || summary.length() == 0) {
                summaryView.setVisibility(View.GONE);
            } else {
                summaryView.setVisibility(View.VISIBLE);
                summaryView.setText(summary);
            }
        }
        row.setOnClickListener(click);
        mixItems.addView(row);
    }

    private boolean mixApplyBusy() {
        return SystemClock.uptimeMillis() < mixApplyBusyUntilMs;
    }

    private void markMixApplied() {
        mixApplyBusyUntilMs = SystemClock.uptimeMillis() + MIX_APPLY_DEBOUNCE_MS;
        hideMixList();
        syncChromeWidgets();
        noteChromeActivity();
    }

    private void onUserMixPicked(PonyMixes.Mix mix) {
        if (exiting || !dreaming || mixApplyBusy() || mix == null) return;
        if (mixesBlockedByTableau()) {
            toastTableauMixBlocked();
            return;
        }
        stopShuffle();
        PonyMixes.applyUserMix(this, mix);
        lastUserMixId = mix.id;
        markMixApplied();
    }

    private void onStockMixPicked(AllPonies.StockGroup group) {
        if (exiting || !dreaming || mixApplyBusy() || group == null) return;
        if (mixesBlockedByTableau()) {
            toastTableauMixBlocked();
            return;
        }
        stopShuffle();
        HashSet<String> keys = new HashSet<String>();
        for (int i = 0; i < group.keys.length; i++) {
            keys.add(group.keys[i]);
        }
        PonyMixes.applyStockMix(this, keys);
        lastUserMixId = "";
        markMixApplied();
    }

    private void onPreviousHerdPicked() {
        if (exiting || !dreaming || mixApplyBusy()) return;
        if (mixesBlockedByTableau()) {
            toastTableauMixBlocked();
            return;
        }
        stopShuffle();
        if (PonyMixes.applyPreviousHerd(this) == null) return;
        lastUserMixId = PonyMixes.PREVIOUS_HERD_ID;
        markMixApplied();
    }

    private void onShuffleNowClicked() {
        if (exiting || !dreaming || mixApplyBusy()) return;
        if (mixesBlockedByTableau()) {
            toastTableauMixBlocked();
            return;
        }
        if (!applyShuffleHop()) return;
        if (shuffleMixes) scheduleShuffle(SHUFFLE_INTERVAL_MS);
        markMixApplied();
    }

    private boolean canShuffleUserMixes() {
        return shuffleCandidates().size() >= 2;
    }

    private List<PonyMixes.Mix> shuffleCandidates() {
        return PonyMixes.shuffleCandidates(getDreamPreferences(), AllPonies.allHerdKeys(this));
    }

    private CharSequence shuffleSummaryText() {
        SharedPreferences prefs = getDreamPreferences();
        if (PonyMixes.loadShuffleInclude(prefs) == null) {
            return getString(R.string.dream_shuffle_summary);
        }
        ArrayList<String> herdKeys = AllPonies.allHerdKeys(this);
        int n = PonyMixes.shuffleCandidates(prefs, herdKeys).size();
        int total = PonyMixes.shuffleEligible(prefs, herdKeys).size();
        return getString(R.string.dream_shuffle_summary_bag, n, total);
    }

    private CharSequence shuffleNeedTwoText() {
        SharedPreferences prefs = getDreamPreferences();
        if (PonyMixes.loadShuffleInclude(prefs) == null) {
            return getString(R.string.dream_shuffle_need_two);
        }
        return getString(R.string.dream_shuffle_need_two_bag);
    }

    /** Mix / shuffle rewrite herd checkboxes — no-op while Tableau owns the scene. */
    private boolean mixesBlockedByTableau() {
        return SceneMode.isTableau(getDreamPreferences(), true);
    }

    private void toastTableauMixBlocked() {
        Toast.makeText(this, R.string.dream_mix_tableau_toast, Toast.LENGTH_SHORT).show();
    }

    private void startShuffle() {
        if (mixesBlockedByTableau() || !canShuffleUserMixes()) {
            shuffleMixes = false;
            cancelShuffle();
            return;
        }
        shuffleMixes = true;
        rememberCurrentUserMix();
        refillShuffleBag(shuffleCandidates());
        scheduleShuffle(SHUFFLE_INTERVAL_MS);
    }

    private void stopShuffle() {
        shuffleMixes = false;
        shuffleBag.clear();
        cancelShuffle();
    }

    private void scheduleShuffle(long delayMs) {
        handler.removeCallbacks(shuffleMixRunnable);
        if (!dreaming || exiting || !shuffleMixes || mixesBlockedByTableau()) return;
        handler.postDelayed(shuffleMixRunnable, delayMs);
    }

    private void cancelShuffle() {
        handler.removeCallbacks(shuffleMixRunnable);
    }

    /**
     * Apply the next shuffle candidate. Returns false when the hop should be
     * retried (herd still loading, thermal throttle, or Previous herd vanished).
     * Returns true when a mix was applied, or when shuffle was turned off.
     */
    private boolean applyShuffleHop() {
        if (mixesBlockedByTableau()) {
            stopShuffle();
            if (sheetExpanded) syncChromeWidgets();
            return true;
        }
        List<PonyMixes.Mix> mixes = shuffleCandidates();
        if (mixes.size() < 2) {
            stopShuffle();
            if (sheetExpanded) syncChromeWidgets();
            return true;
        }
        if (controller != null
                && (controller.isSceneLoadInFlight()
                        || controller.isBackgroundCycleLoadInFlight()
                        || controller.isThermalLimiting()
                        || controller.isHerdDraining())) {
            return false;
        }
        rememberCurrentUserMix();
        PonyMixes.Mix next = takeNextShuffleMix(mixes);
        if (next == null) return false;
        if (PonyMixes.isPreviousHerdId(next.id)) {
            if (PonyMixes.applyPreviousHerd(this) == null) return false;
            lastUserMixId = PonyMixes.PREVIOUS_HERD_ID;
        } else {
            PonyMixes.applyUserMix(this, next);
            lastUserMixId = next.id;
        }
        mixApplyBusyUntilMs = SystemClock.uptimeMillis() + MIX_APPLY_DEBOUNCE_MS;
        if (sheetExpanded) {
            syncChromeWidgets();
            if (mixListVisible) populateMixItems();
        }
        return true;
    }

    private void rememberCurrentUserMix() {
        if (lastUserMixId.length() > 0) return;
        SharedPreferences prefs = getDreamPreferences();
        ArrayList<String> herdKeys = AllPonies.allHerdKeys(this);
        PonyMixes.Mix match = PonyMixes.matchingUserMix(prefs, herdKeys);
        if (match != null) {
            lastUserMixId = match.id;
            return;
        }
        if (PonyMixes.matchingPreviousHerd(prefs, herdKeys) != null) {
            lastUserMixId = PonyMixes.PREVIOUS_HERD_ID;
        }
    }

    private void refillShuffleBag(List<PonyMixes.Mix> mixes) {
        shuffleBag.clear();
        if (mixes == null) return;
        for (int i = 0; i < mixes.size(); i++) {
            String id = mixes.get(i).id;
            if (id.length() > 0 && !id.equals(lastUserMixId)) {
                shuffleBag.add(id);
            }
        }
        if (shuffleBag.isEmpty()) {
            for (int i = 0; i < mixes.size(); i++) {
                String id = mixes.get(i).id;
                if (id.length() > 0) shuffleBag.add(id);
            }
        }
        Collections.shuffle(shuffleBag, shuffleRandom);
    }

    private PonyMixes.Mix takeNextShuffleMix(List<PonyMixes.Mix> mixes) {
        if (mixes == null || mixes.isEmpty()) return null;
        for (int pass = 0; pass < 2; pass++) {
            if (shuffleBag.isEmpty()) refillShuffleBag(mixes);
            while (!shuffleBag.isEmpty()) {
                String id = shuffleBag.remove(shuffleBag.size() - 1);
                PonyMixes.Mix mix = mixById(mixes, id);
                if (mix == null) continue;
                if (lastUserMixId.length() > 0 && id.equals(lastUserMixId)) continue;
                return mix;
            }
        }
        return mixById(mixes, lastUserMixId);
    }

    private static PonyMixes.Mix mixById(List<PonyMixes.Mix> mixes, String id) {
        if (mixes == null || id == null) return null;
        for (int i = 0; i < mixes.size(); i++) {
            if (id.equals(mixes.get(i).id)) return mixes.get(i);
        }
        return null;
    }

    private void scheduleChromeAutoHide() {
        handler.removeCallbacks(chromeAutoHideRunnable);
        if (!dreaming || exiting || !chromeVisible) return;
        long delay = sheetExpanded ? SHEET_AUTO_HIDE_MS : CHROME_AUTO_HIDE_MS;
        handler.postDelayed(chromeAutoHideRunnable, delay);
    }

    private void cancelChromeAutoHide() {
        handler.removeCallbacks(chromeAutoHideRunnable);
    }

    private void cancelChromeAnimations() {
        cancelChromeAutoHide();
        if (gearButton != null) {
            gearButton.animate().cancel();
        }
        if (backgroundCaption != null) {
            backgroundCaption.animate().cancel();
        }
        if (sessionSheet != null) {
            sessionSheet.animate().cancel();
        }
    }

    /**
     * Album filename for {@link #labeledBackgroundHash}, matching Saved
     * backgrounds. Null when the dream is on a flat fill or the file is not
     * in the album.
     */
    private String backgroundCaptionText() {
        if (labeledBackgroundHash == null) return null;
        List<BackgroundAlbum.Member> members = BackgroundAlbum.membersForUi(this);
        ArrayList<String> hashes = new ArrayList<String>(members.size());
        ArrayList<String> names = new ArrayList<String>(members.size());
        for (int i = 0; i < members.size(); i++) {
            BackgroundAlbum.Member member = members.get(i);
            hashes.add(member.hash);
            names.add(member.name);
        }
        BackgroundAlbumLogic.DreamCaption caption = BackgroundAlbumLogic.dreamCaption(
                hashes, names, labeledBackgroundHash);
        if (!caption.visible()) return null;
        if (caption.name != null) return caption.name;
        return getString(R.string.pref_saved_backgrounds_item, caption.savedIndex);
    }

    /**
     * Show or refresh the filename while session chrome is up. Hidden chrome
     * keeps the resolved label for the next fade-in.
     */
    private void updateBackgroundCaption() {
        backgroundCaptionLabel = backgroundCaptionText();
        placeBackgroundCaption();
        if (backgroundCaption == null) return;
        boolean want = chromeVisible && backgroundCaptionLabel != null;
        if (!want) {
            if (!chromeVisible) return;
            if (backgroundCaption.getVisibility() == View.VISIBLE) {
                hideBackgroundCaption(true);
            } else {
                backgroundCaption.setText("");
                backgroundCaption.setAlpha(0f);
                backgroundCaption.setVisibility(View.INVISIBLE);
            }
            return;
        }
        backgroundCaption.setText(backgroundCaptionLabel);
        if (backgroundCaption.getVisibility() == View.VISIBLE
                && backgroundCaption.getAlpha() >= 1f) {
            return;
        }
        backgroundCaption.animate().cancel();
        if (backgroundCaption.getVisibility() != View.VISIBLE) {
            backgroundCaption.setAlpha(0f);
        }
        backgroundCaption.setVisibility(View.VISIBLE);
        backgroundCaption.animate()
                .alpha(1f)
                .setDuration(CHROME_FADE_MS)
                .start();
    }

    /**
     * Keep the filename off the clock. The box is the full drift swing, so the
     * line does not follow the Lissajous path. No-op until the chrome has a size.
     */
    private void placeBackgroundCaption() {
        if (backgroundCaption == null || chromeRoot == null) return;
        int canvasW = chromeRoot.getWidth();
        int canvasH = chromeRoot.getHeight();
        if (canvasW <= 0 || canvasH <= 0) return;

        DreamCaptionPlacement.Box clock = null;
        if (shouldShowClock()) {
            float[] bounds = captionClock.reachableBounds(
                    this, canvasW, canvasH, shouldShowClockDate(), getDreamPreferences());
            if (bounds != null) {
                clock = new DreamCaptionPlacement.Box(
                        bounds[0], bounds[1], bounds[2], bounds[3]);
            }
        }
        int line = backgroundCaption.getLineHeight();
        if (line <= 0) {
            line = Math.round(backgroundCaption.getTextSize());
        }
        int minWidth = Math.round(backgroundCaption.getTextSize() * CAPTION_MIN_EMS);
        applyCaptionPlace(DreamCaptionPlacement.place(
                canvasW, canvasH, clock, captionMarginPx, line, captionGapPx, minWidth));
    }

    private void applyCaptionPlace(DreamCaptionPlacement.Result place) {
        ViewGroup.LayoutParams raw = backgroundCaption.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int gravity = Gravity.BOTTOM;
        int textGravity = Gravity.CENTER_VERTICAL;
        if (place.side == DreamCaptionPlacement.Side.LEFT) {
            gravity |= Gravity.LEFT;
            textGravity |= Gravity.LEFT;
        } else if (place.side == DreamCaptionPlacement.Side.RIGHT) {
            gravity |= Gravity.RIGHT;
            textGravity |= Gravity.RIGHT;
        } else {
            gravity |= Gravity.CENTER_HORIZONTAL;
            textGravity |= Gravity.CENTER_HORIZONTAL;
        }
        int width = place.widthPx < 0
                ? ViewGroup.LayoutParams.MATCH_PARENT : place.widthPx;
        boolean rtl = chromeRoot.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int start = rtl ? place.marginRight : place.marginLeft;
        int end = rtl ? place.marginLeft : place.marginRight;
        if (lp.gravity == gravity
                && lp.width == width
                && lp.bottomMargin == place.marginBottom
                && lp.topMargin == 0
                && lp.getMarginStart() == start
                && lp.getMarginEnd() == end
                && backgroundCaption.getGravity() == textGravity) {
            return;
        }
        lp.gravity = gravity;
        lp.width = width;
        lp.topMargin = 0;
        lp.bottomMargin = place.marginBottom;
        lp.setMarginStart(start);
        lp.setMarginEnd(end);
        backgroundCaption.setGravity(textGravity);
        backgroundCaption.setLayoutParams(lp);
    }

    private void hideBackgroundCaption(boolean animate) {
        if (backgroundCaption == null) return;
        backgroundCaption.animate().cancel();
        if (!animate || backgroundCaption.getVisibility() != View.VISIBLE) {
            backgroundCaption.setAlpha(0f);
            backgroundCaption.setVisibility(View.INVISIBLE);
            return;
        }
        backgroundCaption.animate()
                .alpha(0f)
                .setDuration(CHROME_FADE_MS)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (backgroundCaption == null) return;
                        if (chromeVisible && backgroundCaptionLabel != null) return;
                        if (backgroundCaption.getAlpha() > 0f) return;
                        backgroundCaption.setVisibility(View.INVISIBLE);
                    }
                })
                .start();
    }

    @Override
    public void onDisplayedBackgroundChanged(String hash) {
        labeledBackgroundHash = hash;
        updateBackgroundCaption();
    }

    private void updateActive() {
        if (controller == null) return;
        // Keep the controller "active" only while living and not mid-exit freeze
        // beyond what setFrozen already handles; surface still needed for first paint.
        boolean wantActive = dreaming && surfaceReady && !exiting;
        if (wantActive) {
            controller.setActive(true);
        } else if (!dreaming || !surfaceReady) {
            controller.setActive(false);
        }
        // When exiting, leave active as-is under freeze so we do not clear frozen
        // via setActive(false) until dreaming stops / surface dies.
    }

    // --- FrameSurface ---

    @Override
    public SurfaceHolder getSurfaceHolder() {
        return surfaceView != null ? surfaceView.getHolder() : null;
    }

    @Override
    public boolean isDrawingEnabled() {
        // Allow the last pre-exit frames; freeze stops the loop separately.
        return dreaming && surfaceReady && !exiting;
    }

    @Override
    public Context getContext() {
        return this;
    }

    @Override
    public Display getHostDisplay() {
        if (surfaceView != null) {
            Display display = surfaceView.getDisplay();
            if (display != null) return display;
        }
        return TargetFps.displayFor(this);
    }

    @Override
    public float getBackgroundXOffset() {
        return 0.5f;
    }

    @Override
    public float getBackgroundYOffset() {
        return 0.5f;
    }

    @Override
    public boolean isDream() {
        return true;
    }

    @Override
    public boolean shouldShowClock() {
        return getDreamPreferences().getBoolean(
                PonySceneController.PREF_DREAM_SHOW_CLOCK, false);
    }

    @Override
    public boolean shouldShowClockDate() {
        SharedPreferences prefs = getDreamPreferences();
        return prefs.getBoolean(PonySceneController.PREF_DREAM_SHOW_CLOCK, false)
                && prefs.getBoolean(PonySceneController.PREF_DREAM_SHOW_DATE, true);
    }

    /**
     * Thermal emergency (CRITICAL+): fade out then sleep the display
     * instead of holding a frozen screensaver on a hot device.
     * Runs even when the user asked this session to keep the screen on.
     * On OEMs without device admin, {@link #finish()} is still used so the
     * dream stops rendering; that may bounce to keyguard.
     */
    @Override
    public void onThermalHardStop() {
        if (!dreaming) return;
        beginGracefulExit(new Runnable() {
            @Override
            public void run() {
                endDreamForSleep();
                if (dreaming) {
                    hideDreamSurface();
                    finish();
                }
            }
        });
    }

    /**
     * Idle / thermal: let the panel sleep without prompting for unlock.
     * {@link #finish()} on AOSP/Pixel; hide the hardware-canvas surface, then
     * {@code lockNow()} and {@link #finish()} when device admin is active.
     * Without a way to actually power off, this is a no-op so the saver is
     * not replaced by a black powered panel.
     */
    private void endDreamForSleep() {
        if (!dreaming) return;
        boolean canLock = DreamSleepAdmin.isActive(this);
        if (!canLock && !DreamSleepAdmin.systemSleepsAfterDreamFinish()) {
            return;
        }
        hideDreamSurface();
        if (canLock) {
            SleepRequestActivity.launch(this);
            DreamSleepAdmin.lockNow(this);
        }
        finish();
    }

    /**
     * Drop the BLAST / hardware-canvas layer before sleep so SurfaceFlinger
     * is not holding a display vote across {@code lockNow}/{@code finish}.
     */
    private void hideDreamSurface() {
        if (controller != null) {
            controller.setFrozen(true);
        }
        if (surfaceView != null) {
            surfaceView.setVisibility(View.GONE);
        }
    }

    private SharedPreferences getDreamPreferences() {
        return PreferenceManager.getDefaultSharedPreferences(this);
    }
}
