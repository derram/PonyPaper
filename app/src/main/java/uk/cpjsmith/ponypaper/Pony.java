package uk.cpjsmith.ponypaper;

import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import java.util.Random;

/**
 * Represents the current status of a pony. This class must be subclassed to
 * provide methods to create the initial state of the pony and to determine the
 * transition between states.
 */
public class Pony {
    
    private static final int MOTION_INIT = 0;
    private static final int MOTION_WAITING = 1;
    private static final int MOTION_MOVING = 2;
    private static final int MOTION_DRAGGED = 3;
    private static final int MOTION_SPECIAL = 4;
    /** Pinned re-entry after {@link #reset()}: wait for sheets then {@link #pinAt}. */
    private static final int MOTION_INIT_PINNED = 5;
    
    private static final int LM_NORMAL = 0;
    private static final int LM_GOING = 1;
    private static final int LM_GONE = 2;

    static final String FACING_RANDOM = "random";
    static final String FACING_LEFT = "left";
    static final String FACING_RIGHT = "right";
    
    /**
     * Sprite timings are stored in centiseconds (1/100 s). Animation time is
     * advanced from real elapsed milliseconds so it is independent of the
     * wallpaper redraw rate.
     */
    private static final float CS_PER_MS = 0.1f;
    
    /**
     * Movement speed ceiling in unscaled pixels per second. Matches the
     * historical behaviour of 3 pixels per frame at 25 FPS. Actual travel uses
     * this times the current action's {@link PonyAction#speed}.
     */
    private static final float MOVE_SPEED_PER_SECOND = 75f;
    
    /** Idle wait range in milliseconds (was 25–274 frames at 25 FPS). */
    private static final int WAIT_MIN_MS = 2000;
    private static final int WAIT_EXTRA_MS = 10000;
    
    private static final PonyEffectDef[] NO_EFFECTS = new PonyEffectDef[0];

    private static final PonyAction[] NO_ACTIONS = new PonyAction[0];

    private final PonyAction[] allActions;
    private PonyAction[] startActions;
    /** Enter-and-always-leave spawn bag; empty when unused. */
    private PonyAction[] crossingActions = NO_ACTIONS;
    private final PonyEffectDef[] effectDefs;
    /**
     * Soft destination preference for actions that inherit movement.
     * Defaults to {@link WanderTarget#WANDER_HORIZONTAL}.
     */
    private String wander = WanderTarget.WANDER_HORIZONTAL;
    /**
     * Preference key that enabled this pony (e.g. {@code pref_ts},
     * {@code pref_custom_foo.xml}). Used for waifu / priority selection.
     */
    private String prefKey = "";

    /**
     * When true, every spawn is a crossing and idle waiting is suppressed
     * ({@link SceneMode#WORLD_FLOW}). Survives {@link #reset()}.
     */
    private boolean worldFlow;

    /** When true, suppress travel/leave and re-pin after {@link #reset()}. */
    boolean pinned;
    /** Portrait (default) pin norms. */
    float pinXNormPort;
    float pinYNormPort;
    /** Landscape pin norms; used when {@link #hasLandNorms}. */
    float pinXNormLand;
    float pinYNormLand;
    boolean hasLandNorms;
    /**
     * Full active-JSON slot index for this pinned pony, or {@code -1}. Stable
     * across Y-sort of the live herd array.
     */
    int tableauSlotIndex = -1;
    String facingPolicy = FACING_RANDOM;
    int lockedDirection;
    PonyAction[] waitBag;

    /** Scene that owns live effect instances; null until {@link Ponies} wires it. */
    private EffectHost effectHost;
    
    private Random random;
    private Point targetPos;
    /** Remaining idle time in milliseconds. */
    private float waitTimerMs;
    /** Countdown before {@link #forceSceneExit()} during a herd drain. */
    private int drainExitDelayMs;
    /** Drag started during drain: leave on {@link #stopDrag()} even off-edge. */
    private boolean drainExitPending;
    /**
     * Pickup during a crossing-only transit. Release resumes
     * {@link #heldCrossingClip} instead of parking the drag sheet as a wait.
     */
    private boolean heldCrossing;
    /** Crossing clip that was playing when {@link #heldCrossing} began. */
    private PonyAction heldCrossingClip;
    
    private int motion;
    private int leavingMode;
    
    private PonyAction currentAction;
    /**
     * Next clip waiting on async decode. World Flow pins only the spawn bag,
     * so drag / one-shot successors load on demand; keep showing
     * {@link #currentAction} until this is ready.
     */
    private PonyAction pendingAction;
    private float posX;
    /**
     * Vertical world position of the pony's feet (ground contact). Sprite sheets
     * are drawn relative to this via each action's anchor (see
     * {@link PonyAction#getAnchorX} / {@link PonyAction#getAnchorY}).
     */
    private float posY;
    /**
     * Last travel step while {@link #MOTION_MOVING} (screen pixels; +x right,
     * +y down). Zero when idle / dragged / special. Used by motion-relative
     * effect placement.
     */
    private float travelX;
    private float travelY;
    private int direction;
    /** Animation clock in centiseconds (same unit as sprite frame timings). */
    private float frameTime = 0;
    
    private Rect screenBounds;
    /**
     * User size multiplier from {@link PonySize} (1 = original
     * {@code min(w,h)/200} scale).
     */
    private float sizeFactor = 1f;
    /**
     * Authoring multiplier from custom XML {@code <scale>} (1 = packed
     * pixels). Built-in ponies stay 1. Composes with {@link #sizeFactor}.
     */
    private float authorScale = 1f;

    /**
     * Receives action-change and leave notifications so the scene can spawn
     * and cull effect sprites.
     */
    interface EffectHost {
        void onPonyActionChanged(Pony pony, PonyAction previous, PonyAction next);
        void onPonyEffectsCleared(Pony pony);
    }
    
    /**
     * Creates a new {@code Pony} object.
     * 
     * @param allActions   all of the actions that this pony is comprised of
     * @param startActions the actions that the pony can enter the screen with
     */
    public Pony(PonyAction[] allActions, PonyAction[] startActions) {
        this(allActions, startActions, null);
    }

    /**
     * Creates a pony with optional effect definitions (custom characters).
     *
     * @param effectDefs may be {@code null} or empty when the character has none
     */
    public Pony(PonyAction[] allActions, PonyAction[] startActions, PonyEffectDef[] effectDefs) {
        this(allActions, startActions, effectDefs, WanderTarget.WANDER_HORIZONTAL);
    }

    /**
     * Creates a pony with optional effects and a soft wander preference
     * (custom characters).
     *
     * @param wander {@link WanderTarget#WANDER_HORIZONTAL},
     *               {@link WanderTarget#WANDER_VERTICAL}, or
     *               {@link WanderTarget#WANDER_BOTH}
     */
    public Pony(PonyAction[] allActions, PonyAction[] startActions,
            PonyEffectDef[] effectDefs, String wander) {
        this.allActions = allActions;
        this.startActions = startActions;
        this.effectDefs = effectDefs != null ? effectDefs : NO_EFFECTS;
        this.wander = WanderTarget.normalizeWander(wander);
        this.random = new Random();
        this.direction = random.nextBoolean() ? PonyAction.LEFT : PonyAction.RIGHT;
    }

    void setEffectHost(EffectHost host) {
        this.effectHost = host;
    }

    PonyEffectDef[] getEffectDefs() {
        return effectDefs;
    }

    boolean hasEffects() {
        return effectDefs.length > 0;
    }

    int getDirection() {
        return direction;
    }

    /**
     * Writes the current travel vector into {@code out} as {@code [dx, dy]}.
     * Zero when not interpolating toward a target.
     */
    void fillTravelVector(float[] out) {
        if (out == null || out.length < 2) {
            return;
        }
        out[0] = travelX;
        out[1] = travelY;
    }

    float getScale() {
        float factor = sizeFactor * authorScale;
        if (screenBounds == null) {
            return factor;
        }
        return Math.min(screenBounds.width(), screenBounds.height()) / 200.0f * factor;
    }

    Random effectRandom() {
        return random;
    }

    /**
     * Current sprite draw bounds (feet at {@link #posX}/{@link #posY}), including
     * any wander drag lift so follow effects track the visible sprite.
     */
    void fillCurrentDrawBounds(RectF out) {
        if (currentAction == null || !currentAction.isReady() || out == null) {
            if (out != null) {
                out.setEmpty();
            }
            return;
        }
        currentAction.fillDrawBounds(posX, posY - dragLiftY(), getScale(), direction, out);
    }

    /**
     * Extra upward shift while dragged so the sprite hangs above an opaque
     * finger. Zero when pinned: Tableau drag is placement and must match the
     * committed feet (WYSIWYG).
     */
    /**
     * Dream finger-down cue: show the drag lift before the finger slides.
     * Cleared on release, or once {@link #startDrag()} takes over.
     */
    private boolean dragLiftPreview;

    private boolean showsDragLift() {
        return !pinned && (motion == MOTION_DRAGGED || dragLiftPreview);
    }

    private float dragLiftY() {
        if (!showsDragLift()) {
            return 0f;
        }
        return 20f * getScale();
    }

    /** Wander screensaver: hang the sprite above the finger before a slide. */
    void setDragLiftPreview(boolean preview) {
        dragLiftPreview = preview && !pinned;
    }

    boolean isDragLiftPreview() {
        return dragLiftPreview;
    }
    
    /**
     * @return the SharedPreferences key for this pony definition, or empty if unset
     */
    public String getPrefKey() {
        return prefKey != null ? prefKey : "";
    }
    
    /**
     * Tags this instance with the preference key that selected it into the pool.
     * 
     * @param prefKey e.g. {@code pref_ts} or {@code pref_custom_name.xml}
     * @return this pony (for chaining at construction sites)
     */
    public Pony withPrefKey(String prefKey) {
        this.prefKey = prefKey != null ? prefKey : "";
        return this;
    }

    /**
     * Sets the user character-size multiplier. {@code 1} is the original scale.
     * Values {@code <= 0} are ignored. Does not change the authoring
     * {@code <scale>} multiplier.
     */
    public void setSizeFactor(float factor) {
        if (factor > 0f) {
            sizeFactor = factor;
        }
    }

    /**
     * Sets the authoring size multiplier from custom XML {@code <scale>}.
     * {@code 1} is packed sheet size. Values {@code <= 0} are ignored;
     * otherwise clamped to [{@link PonyDefinition#SCALE_MIN},
     * {@link PonyDefinition#SCALE_MAX}].
     */
    public void setAuthorScale(float scale) {
        if (scale > 0f) {
            authorScale = PonyDefinition.clampScale(scale);
        }
    }

    PonyAction[] getAllActions() {
        return allActions;
    }

    void setStartActions(PonyAction[] actions) {
        if (actions != null && actions.length > 0) {
            startActions = actions;
        }
    }

    /**
     * Replaces the crossing (enter-and-leave) spawn bag. Empty or {@code null}
     * clears dedicated crossing spawns.
     */
    void setCrossingActions(PonyAction[] actions) {
        crossingActions = actions != null && actions.length > 0 ? actions : NO_ACTIONS;
    }

    /**
     * Enables World Flow policy: crossing-only spawns and no idle. See
     * {@link WorldFlow}.
     */
    void setWorldFlow(boolean enabled) {
        worldFlow = enabled;
    }

    boolean isWorldFlow() {
        return worldFlow;
    }

    public boolean isPinned() {
        return pinned;
    }

    void setPinned(boolean pinned) {
        this.pinned = pinned;
        if (pinned && (motion == MOTION_INIT || currentAction == null)) {
            motion = MOTION_INIT_PINNED;
        }
    }

    /** Portrait-only norms; clears any landscape override. */
    void setPinNorms(float xNorm, float yNorm) {
        setPinNorms(xNorm, yNorm, false, 0f, 0f);
    }

    void setPinNorms(float xPort, float yPort, boolean hasLand,
            float xLand, float yLand) {
        pinXNormPort = clamp01(xPort);
        pinYNormPort = clamp01(yPort);
        hasLandNorms = hasLand;
        pinXNormLand = clamp01(xLand);
        pinYNormLand = clamp01(yLand);
    }

    void setPinNormsFromSlot(PonyScenes.TableauSlot slot) {
        if (slot == null) return;
        setPinNorms(slot.xNorm, slot.yNorm, slot.hasLandNorms, slot.xNormLand,
                slot.yNormLand);
    }

    /** True when the current clip is landscape (width ≥ height). */
    boolean pinClipIsLandscape() {
        return screenBounds != null
                && screenBounds.width() >= screenBounds.height();
    }

    float effectivePinXNorm() {
        return pinClipIsLandscape() && hasLandNorms ? pinXNormLand : pinXNormPort;
    }

    float effectivePinYNorm() {
        return pinClipIsLandscape() && hasLandNorms ? pinYNormLand : pinYNormPort;
    }

    void setTableauSlotIndex(int index) {
        tableauSlotIndex = index;
    }

    int getTableauSlotIndex() {
        return tableauSlotIndex;
    }

    /**
     * Move feet to current pin norms × {@code clip} without resetting wait
     * timer, facing, or action.
     */
    void moveFeetToPin(Rect clip) {
        if (clip != null) {
            if (screenBounds == null) {
                screenBounds = new Rect();
            }
            screenBounds.set(clip);
        }
        if (screenBounds == null) return;
        posX = pinnedFeetX();
        posY = pinnedFeetY();
    }

    PonyAction getCurrentAction() {
        return currentAction;
    }

    /** Switch action without touching {@link #waitTimerMs}. */
    void changeActionKeepingWait(PonyAction action) {
        if (action == null) return;
        changeAction(action);
    }

    /**
     * @param policy {@link #FACING_RANDOM}, {@link #FACING_LEFT}, or {@link #FACING_RIGHT}
     * @param lockedDirectionOrIgnored stored when policy is random (unused by runtime);
     *                                 ignored when left/right (lock comes from {@code policy})
     */
    void setFacingPolicy(String policy, int lockedDirectionOrIgnored) {
        if (FACING_LEFT.equals(policy)) {
            facingPolicy = FACING_LEFT;
            lockedDirection = PonyAction.LEFT;
        } else if (FACING_RIGHT.equals(policy)) {
            facingPolicy = FACING_RIGHT;
            lockedDirection = PonyAction.RIGHT;
        } else {
            facingPolicy = FACING_RANDOM;
            lockedDirection = lockedDirectionOrIgnored;
        }
    }

    void setFacingDirection(int direction) {
        if (this.direction != direction) {
            this.direction = direction;
            frameTime = 0;
        }
    }

    void maybeRandomizeFacing(Random rng) {
        if (rng != null && rng.nextBoolean()) {
            setFacingDirection(direction == PonyAction.LEFT
                    ? PonyAction.RIGHT : PonyAction.LEFT);
        }
    }

    /**
     * Places feet at the given pixels, starts waiting on {@code start}, and
     * clears leave/travel state. Used by Tableau pin and pinned re-entry.
     */
    void pinAt(float feetX, float feetY, PonyAction start, int direction) {
        posX = feetX;
        posY = feetY;
        this.direction = direction;
        targetPos = null;
        travelX = 0;
        travelY = 0;
        leavingMode = LM_NORMAL;
        motion = MOTION_WAITING;
        waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
        changeAction(start);
    }

    private boolean isFacingLocked() {
        return FACING_LEFT.equals(facingPolicy) || FACING_RIGHT.equals(facingPolicy);
    }

    private int resolvePinnedFacing() {
        if (FACING_LEFT.equals(facingPolicy)) {
            return PonyAction.LEFT;
        }
        if (FACING_RIGHT.equals(facingPolicy)) {
            return PonyAction.RIGHT;
        }
        return random.nextBoolean() ? PonyAction.LEFT : PonyAction.RIGHT;
    }

    private void applyFacingAfterWait() {
        if (FACING_RANDOM.equals(facingPolicy)) {
            maybeRandomizeFacing(random);
        } else {
            setFacingDirection(lockedDirection);
        }
    }

    private float pinnedFeetX() {
        return screenBounds.left + effectivePinXNorm() * screenBounds.width();
    }

    private float pinnedFeetY() {
        return screenBounds.top + effectivePinYNorm() * screenBounds.height();
    }

    /**
     * Snap feet to slot norms; restore locked facing or keep current if random.
     * Resumes waiting without the wait-cycle facing re-roll.
     */
    private void snapBackToPin() {
        if (screenBounds != null) {
            posX = pinnedFeetX();
            posY = pinnedFeetY();
        }
        resumePinnedWaiting();
    }

    /**
     * Write current feet into pin norms (clamped 0..1), snap feet to that pin
     * so off-clip releases match JSON, and resume waiting — no leave.
     */
    private void commitDraggedPin() {
        if (screenBounds != null && screenBounds.width() > 0
                && screenBounds.height() > 0) {
            float x = clamp01(
                    (posX - screenBounds.left) / screenBounds.width());
            float y = clamp01(
                    (posY - screenBounds.top) / screenBounds.height());
            if (pinClipIsLandscape()) {
                pinXNormLand = x;
                pinYNormLand = y;
                hasLandNorms = true;
            } else {
                pinXNormPort = x;
                pinYNormPort = y;
            }
            posX = pinnedFeetX();
            posY = pinnedFeetY();
        }
        resumePinnedWaiting();
    }

    /** Locked facing restored; random keeps current. Skips wait-cycle re-roll. */
    private void resumePinnedWaiting() {
        if (isFacingLocked()) {
            setFacingDirection(lockedDirection);
        }
        motion = MOTION_WAITING;
        targetPos = null;
        travelX = 0;
        travelY = 0;
        waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
        setWaiting(false);
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
    
    /**
     * Clears the current state of the pony.
     */
    public void reset() {
        waitTimerMs = 0;
        drainExitDelayMs = 0;
        drainExitPending = false;
        heldCrossing = false;
        heldCrossingClip = null;
        motion = pinned ? MOTION_INIT_PINNED : MOTION_INIT;
        leavingMode = LM_NORMAL;
        currentAction = null;
        pendingAction = null;
        posX = 0;
        posY = 0;
        travelX = 0;
        travelY = 0;
        frameTime = 0;
        if (effectHost != null) {
            effectHost.onPonyEffectsCleared(this);
        }
        unloadActions();
    }

    /**
     * Unpin every action's sheets. Safe when already unloaded. Used by
     * {@link #reset()} and when a host drops the herd.
     */
    public void unloadActions() {
        pendingAction = null;
        for (int i = 0; i < allActions.length; i++) {
            allActions[i].unload();
        }
        for (int i = 0; i < effectDefs.length; i++) {
            effectDefs[i].unload();
        }
    }

    /**
     * Start pinning every action's sheets. Decode is asynchronous; spawn waits
     * on {@link #actionsReady()}.
     */
    public void loadActions() {
        for (int i = 0; i < allActions.length; i++) {
            allActions[i].load();
        }
        for (int i = 0; i < effectDefs.length; i++) {
            effectDefs[i].load();
        }
    }

    /**
     * Start pinning only the Tableau wait/start bag sheets so pinned spawn can
     * finish without decoding the full catalog first. Idempotent.
     */
    void loadWaitBagActions() {
        PonyAction[] bag = pinnedSpawnBag();
        if (bag == null) {
            return;
        }
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] != null) {
                bag[i].load();
            }
        }
    }

    /**
     * Pin World Flow spawn-bag sheets (crossing∪start NORMAL) and effects
     * those clips trigger. Unused catalog actions stay unpinned until
     * {@link #changeAction} needs them.
     */
    void loadWorldFlowBagActions() {
        PonyAction[] bag = worldFlowSpawnBag();
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] != null) {
                bag[i].load();
            }
        }
        for (int i = 0; i < effectDefs.length; i++) {
            if (WorldFlow.effectTriggeredByBag(bag, effectDefs[i].triggerActions())) {
                effectDefs[i].load();
            }
        }
    }

    /**
     * @return true when every action has both facings decoded
     */
    public boolean actionsReady() {
        for (int i = 0; i < allActions.length; i++) {
            if (!allActions[i].isReady()) {
                return false;
            }
        }
        for (int i = 0; i < effectDefs.length; i++) {
            if (!effectDefs[i].isReady()) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return true when every wait/start bag action is decoded
     */
    boolean waitBagReady() {
        PonyAction[] bag = pinnedSpawnBag();
        if (bag == null || bag.length == 0) {
            return false;
        }
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] == null || !bag[i].isReady()) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return true if any started pin failed to decode
     */
    public boolean actionsFailed() {
        for (int i = 0; i < allActions.length; i++) {
            if (allActions[i].loadFailed()) {
                return true;
            }
        }
        for (int i = 0; i < effectDefs.length; i++) {
            if (effectDefs[i].loadFailed()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true if a wait/start bag pin failed to decode
     */
    boolean waitBagFailed() {
        PonyAction[] bag = pinnedSpawnBag();
        if (bag == null) {
            return false;
        }
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] != null && bag[i].loadFailed()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true when every World Flow spawn-bag action (and its triggered
     *         effects) has both facings decoded
     */
    boolean worldFlowBagReady() {
        PonyAction[] bag = worldFlowSpawnBag();
        if (bag.length == 0) {
            return false;
        }
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] == null || !bag[i].isReady() || !effectsReadyFor(bag[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return true if a World Flow spawn-bag pin failed to decode
     */
    boolean worldFlowBagFailed() {
        PonyAction[] bag = worldFlowSpawnBag();
        for (int i = 0; i < bag.length; i++) {
            if (bag[i] != null && (bag[i].loadFailed() || effectsFailedFor(bag[i]))) {
                return true;
            }
        }
        return false;
    }

    private void loadEffectsTriggeredBy(PonyAction action) {
        if (action == null) {
            return;
        }
        for (int i = 0; i < effectDefs.length; i++) {
            if (effectDefs[i].triggersOn(action)) {
                effectDefs[i].load();
            }
        }
    }

    private boolean effectsReadyFor(PonyAction action) {
        for (int i = 0; i < effectDefs.length; i++) {
            if (effectDefs[i].triggersOn(action) && !effectDefs[i].isReady()) {
                return false;
            }
        }
        return true;
    }

    private boolean effectsFailedFor(PonyAction action) {
        for (int i = 0; i < effectDefs.length; i++) {
            if (effectDefs[i].triggersOn(action) && effectDefs[i].loadFailed()) {
                return true;
            }
        }
        return false;
    }

    /**
     * True while a pinned pony is still waiting on sheets before {@link #pinAt}.
     * Failed loads that marked {@link #goneOffScreen()} are not awaiting.
     */
    boolean isAwaitingPinnedSpawn() {
        return motion == MOTION_INIT_PINNED && leavingMode != LM_GONE;
    }

    private PonyAction[] pinnedSpawnBag() {
        if (startActions != null && startActions.length > 0) {
            return startActions;
        }
        return waitBag;
    }

    /**
     * @return true while this pony is traveling off-screen to be replaced
     */
    public boolean isLeavingScene() {
        return leavingMode == LM_GOING;
    }
    
    /**
     * Causes the state of the pony to be updated for the elapsed time.
     * 
     * @param clipBounds the bounds of the screen that the pony will be
     *                   positioned on
     * @param deltaMs    milliseconds since the previous update (may be 0 for a
     *                   pure spawn/layout pass)
     */
    public void doUpdate(Rect clipBounds, long deltaMs) {
        if (screenBounds == null) {
            screenBounds = new Rect();
        }
        screenBounds.set(clipBounds);

        if (leavingMode == LM_GONE) {
            return;
        }
        
        float scale = getScale();
        
        if (motion == MOTION_INIT_PINNED) {
            // Wait-bag only: full-catalog decode would delay the whole Tableau
            // reveal. Warm remaining sheets after pinAt.
            loadWaitBagActions();
            if (waitBagFailed()) {
                leavingMode = LM_GONE;
                return;
            }
            if (!waitBagReady()) {
                return;
            }
            PonyAction[] bag = pinnedSpawnBag();
            if (bag == null || bag.length == 0) {
                leavingMode = LM_GONE;
                return;
            }
            pinAt(pinnedFeetX(), pinnedFeetY(),
                    bag[random.nextInt(bag.length)], resolvePinnedFacing());
            loadActions();
        } else if (motion == MOTION_INIT) {
            if (worldFlow) {
                // Spawn-bag only: unused stand/sit/drag/VFX stay unpinned until
                // changeAction needs them (Tableau wait-bag does the same).
                loadWorldFlowBagActions();
                PonyAction[] bag = worldFlowSpawnBag();
                if (bag.length == 0 || worldFlowBagFailed()) {
                    leavingMode = LM_GONE;
                    return;
                }
                if (!worldFlowBagReady()) {
                    return;
                }
                // Always-leave spawn; NORMAL movers from crossing∪start (see WorldFlow).
                // Position/travel/facing before changeAction so planted effects
                // attach at the enter gutter (same ordering as tryBeginMoving).
                PonyAction start = bag[random.nextInt(bag.length)];
                beginCrossingEnter(start);
                changeAction(start);
            } else {
                loadActions();
                if (actionsFailed()) {
                    leavingMode = LM_GONE;
                    return;
                }
                if (!actionsReady()) {
                    return;
                }
                int startLen = startActions != null ? startActions.length : 0;
                int crossLen = crossingActions != null ? crossingActions.length : 0;
                int total = startLen + crossLen;
                if (total == 0) {
                    leavingMode = LM_GONE;
                    return;
                }
                int pick = random.nextInt(total);
                boolean crossingSpawn = pick >= startLen;
                if (crossingSpawn) {
                    PonyAction start = crossingActions[pick - startLen];
                    beginCrossingEnter(start);
                    changeAction(start);
                } else {
                    PonyAction start = startActions[pick];
                    beginStartEnter(start);
                }
            }
        } else if (deltaMs > 0) {
            flushPendingAction();
            if (currentAction == null || !currentAction.isReady()) {
                return;
            }
            if (drainExitDelayMs > 0) {
                drainExitDelayMs -= (int) deltaMs;
                if (drainExitDelayMs <= 0) {
                    drainExitDelayMs = 0;
                    forceSceneExit();
                }
            }
            if (leavingMode == LM_GONE) {
                return;
            }
            // Animation rate comes from the current action (travel and idle).
            // Drag / teleport keep full-rate playback so one-shot sheets finish
            // on their authored timings.
            float animRate = 1f;
            if (motion == MOTION_MOVING && currentAction.type == PonyAction.NORMAL) {
                animRate = currentAction.speed;
            } else if (motion == MOTION_WAITING) {
                animRate = currentAction.speed;
            }
            frameTime += deltaMs * CS_PER_MS * animRate;
            int animTime = currentAction.getAnimationTime(direction);
            while (animTime > 0 && frameTime >= animTime) {
                frameTime -= animTime;
                switch (currentAction.type) {
                    case PonyAction.PORT_O:
                        if (leavingMode == LM_GOING) {
                            // Scene leave: only the visible half — vanish in
                            // place. Skip off-screen teleport-in so VFX does
                            // not bleed at the gutter.
                            leavingMode = LM_GONE;
                            animTime = currentAction.getAnimationTime(direction);
                            break;
                        }
                        if (targetPos == null) {
                            // No destination (e.g. teleport-out start with no
                            // teleport-in successor). Idle here rather than NPE.
                            if (!tryLandAndWait()) {
                                arriveTarget();
                            }
                            animTime = currentAction.getAnimationTime(direction);
                            break;
                        }
                        moveTo(targetPos);
                        // Teleport-out always continues via next moving (atomic).
                        if (setMoving()) {
                            motion = currentAction.type == PonyAction.NORMAL
                                    ? MOTION_MOVING : MOTION_SPECIAL;
                        }
                        animTime = currentAction.getAnimationTime(direction);
                        break;
                        
                    case PonyAction.PORT_I:
                        // Teleport-in lands into waiting when a real waiter exists.
                        if (!tryLandAndWait()) {
                            arriveTarget();
                        }
                        animTime = currentAction.getAnimationTime(direction);
                        break;

                    case PonyAction.SCREEN_IN:
                        // Appear clip finished — idle at the current point.
                        if (!tryLandAndWait()) {
                            arriveTarget();
                        }
                        animTime = currentAction.getAnimationTime(direction);
                        break;

                    case PonyAction.SCREEN_OUT:
                        // Vanish clip finished — leave the herd slot.
                        leavingMode = LM_GONE;
                        animTime = currentAction.getAnimationTime(direction);
                        break;
                        
                    default:
                        if (!currentAction.loops) {
                            // One-shot: advance via next lists for this motion.
                            // Lists that are only none/- expand empty → fall
                            // through to the other axis (see advanceOneshot).
                            advanceOneshot();
                            animTime = currentAction.getAnimationTime(direction);
                        }
                        // Looping walk/stand cycles: wrap only.
                        break;
                }
            }
            
            // Finger is down for the drag cue; don't walk out from under it.
            if (dragLiftPreview) {
                return;
            }

            switch (motion) {
                case MOTION_WAITING:
                    if (worldFlow) {
                        // World Flow never idles; resume a crossing exit.
                        resumeWorldFlowExit();
                        break;
                    }
                    if (drainExitDelayMs > 0) {
                        // Herd drain already scheduled an exit; do not start a
                        // new on-screen wander trip before forceSceneExit.
                        break;
                    }
                    waitTimerMs -= deltaMs;
                    if (waitTimerMs <= 0) {
                        waitTimerMs = 0;
                        // One-shots own the stage until the sheet finishes
                        // (advanceOneshot above). Defer idle→travel / re-roll so
                        // the timer does not cut a mid-play transition clip.
                        // Timer may sit at 0 until then; setWaiting starts a
                        // fresh wait so stay-or-go cannot immediately replace
                        // the successor with another next-waiting pick.
                        if (!currentAction.loops) {
                            break;
                        }
                        // Stay vs leave is weighted by next-waiting vs
                        // next-moving slot counts. Empty moving always stays
                        // (re-pick waiting). Empty waiting always leaves.
                        if (WaitExpiry.shouldStayIdle(
                                currentAction.nextWaitingCount(),
                                currentAction.nextMovingCount(),
                                random)) {
                            waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
                            setWaiting();
                        } else if (!tryBeginMoving(true)) {
                            waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
                            setWaiting();
                        }
                    }
                    break;
                    
                case MOTION_MOVING:
                    float step = MOVE_SPEED_PER_SECOND * currentAction.speed * scale * (deltaMs / 1000f);
                    moveTowardsTarget(step);
                    break;
            }
        }
    }
    
    public void drawOn(Canvas c, Rect srcScratch, Rect dstScratch) {
        if (currentAction == null || !currentAction.isReady()) {
            return;
        }
        if (currentAction.getAnimationTime(direction) <= 0) {
            return;
        }
        int time = clampedAnimTime();
        // Wander: hang above the finger. Pinned Tableau: WYSIWYG placement.
        currentAction.drawOn(c, direction, time, posX, posY, getScale(),
                showsDragLift(), srcScratch, dstScratch);
    }

    /**
     * Packed visual identity after {@link #doUpdate}: action, facing, sprite
     * frame, and pixel-snapped feet (with wander drag lift). Used to skip
     * identical canvas locks.
     */
    void writeVisualStamp(int[] out, int offset) {
        if (currentAction == null || !currentAction.isReady() || screenBounds == null) {
            out[offset] = 0;
            out[offset + 1] = 0;
            out[offset + 2] = -1;
            out[offset + 3] = 0;
            out[offset + 4] = 0;
            return;
        }
        int animTime = currentAction.getAnimationTime(direction);
        int time = animTime > 0 ? clampedAnimTime() : 0;
        int x = Math.round(posX);
        int y = Math.round(posY - dragLiftY());
        out[offset] = System.identityHashCode(currentAction);
        out[offset + 1] = direction;
        out[offset + 2] = animTime > 0 ? currentAction.getFrameIndex(direction, time) : -1;
        out[offset + 3] = x;
        out[offset + 4] = y;
    }

    /**
     * True when this pony is not interpolating travel or a special clip, so a
     * lower redraw rate is enough until a sprite frame or wait expiry.
     */
    boolean isVisuallyIdle() {
        return motion == MOTION_WAITING || motion == MOTION_INIT
                || motion == MOTION_INIT_PINNED;
    }

    private int clampedAnimTime() {
        int animTime = currentAction.getAnimationTime(direction);
        int time = Math.round(frameTime);
        if (animTime > 0 && time >= animTime) time = animTime - 1;
        if (time < 0) time = 0;
        return time;
    }
    
    /**
     * Determines whether this pony has left the scene to be replaced with
     * another.
     * 
     * @return {@code true} if the pony has completed an exit stage direction
     */
    public boolean goneOffScreen() {
        return leavingMode == LM_GONE;
    }
    
    /**
     * Returns the y-coordinate of the pony's feet (ground contact). This is used
     * to sort ponies that are higher up the screen as being further away.
     * 
     * @return the screen y-coordinate of ground contact
     */
    public int getY() {
        return Math.round(posY);
    }
    
    /**
     * Tests whether a click at the given screen point should be considered to
     * be a click on the pony. Matches {@link PonyAction#drawOn}'s sprite bounds
     * (feet at {@link #posY} via the action's anchor), with a small pad for touch.
     * 
     * @param x the x-coordinate of the click
     * @param y the y-coordinate of the click
     * @return {@code true} iff the point is on top of this pony
     */
    public boolean testHitPoint(float x, float y) {
        if (currentAction == null || !currentAction.isReady()) {
            return false;
        }
        float scale = getScale();
        RectF bounds = currentAction.getDrawBounds(posX, posY, scale, direction);
        // Same pad idea as the old radius (~30 unscaled px), applied outward.
        float pad = 8 * scale;
        return x >= bounds.left - pad && x < bounds.right + pad
                && y >= bounds.top - pad && y < bounds.bottom + pad;
    }
    
    /**
     * Brings the pony into a dragged state. This means the pony will no longer
     * move on its own accord and will only move as directed with
     * {@link #moveTo(Point)} until {@link #stopDrag()} is called.
     *
     * <p>A crossing-only pony already on a crossing clip keeps that clip when
     * the drag successor is another transit sheet (the usual {@code walk}
     * default). Swapping would freeze that sheet as a walk-wait and drop the
     * gutter. A drag pose that is not itself a crossing clip still shows
     * while held; release restores the crossing.
     */
    public void startDrag() {
        dragLiftPreview = false;
        heldCrossing = false;
        heldCrossingClip = null;
        if (currentAction != null && crossingOnly()
                && leavingMode == LM_GOING
                && isCrossingAction(currentAction)) {
            boolean hasDrag = currentAction.hasNextDrag();
            PonyAction drag = hasDrag ? currentAction.getNextDrag(random) : null;
            int policy = CrossingDrag.onPickup(true, true, true, hasDrag,
                    drag != null && isCrossingAction(drag));
            if (policy != CrossingDrag.NORMAL) {
                heldCrossing = true;
                heldCrossingClip = currentAction;
                // Zero travel before a dedicated drag pose so planted effects
                // do not inherit the crossing step.
                motion = MOTION_DRAGGED;
                travelX = 0;
                travelY = 0;
                if (policy == CrossingDrag.HOLD_RESUME) {
                    changeAction(drag);
                }
                return;
            }
        }
        // Only enter drag motion when a real next drag action exists.
        if (setDragged()) {
            motion = MOTION_DRAGGED;
            targetPos = null;
            travelX = 0;
            travelY = 0;
            leavingMode = LM_NORMAL;
        }
    }

    /** True when this pony spawns only from {@link #crossingActions}. */
    private boolean crossingOnly() {
        return (startActions == null || startActions.length == 0)
                && crossingActions != null && crossingActions.length > 0;
    }

    private boolean isCrossingAction(PonyAction action) {
        if (action == null || crossingActions == null) {
            return false;
        }
        for (int i = 0; i < crossingActions.length; i++) {
            if (crossingActions[i] == action) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Brings the pony back out of the dragged state. If the pony has been
     * dragged to any screen edge, it leaves: a clip matching that edge's
     * facing axis walks/flies to that gutter, otherwise the fastest leave
     * clip uses its own nearest legal gutter. Otherwise it resumes normal
     * behaviour. Pinned ponies keep the dragged feet as the new pin (no leave).
     */
    public void stopDrag() {
        if (pinned) {
            commitDraggedPin();
            return;
        }
        if (drainExitPending) {
            drainExitPending = false;
            if (heldCrossing) {
                // Back on the transit clip so the drain sees a crossing walk,
                // not a frozen drag sheet.
                resumeHeldCrossing(DragExit.EDGE_NONE);
            }
            forceSceneExit(true);
            return;
        }
        int s = (int)(30 * getScale());
        int edge = DragExit.nearestEdge(posX, posY,
                screenBounds.left, screenBounds.right,
                screenBounds.top, screenBounds.bottom, s);
        if (heldCrossing) {
            resumeHeldCrossing(edge);
            return;
        }
        if (edge != DragExit.EDGE_NONE) {
            beginForcedExit(edge);
        } else if (worldFlow) {
            resumeWorldFlowExit();
        } else {
            beginWaitingInPlace();
        }
    }

    /**
     * Finish a crossing-only transit after a pickup. Keeps
     * {@link #heldCrossingClip} (not the walk drag sheet). An edge whose
     * facing axis matches that clip walks to that gutter; any other edge
     * uses the clip's own nearer gutter. An interior release continues the
     * original exit.
     */
    private void resumeHeldCrossing(int edge) {
        PonyAction clip = heldCrossingClip != null ? heldCrossingClip : currentAction;
        heldCrossing = false;
        heldCrossingClip = null;
        if (clip == null || screenBounds == null) {
            leavingMode = LM_GONE;
            return;
        }
        boolean normal = clip.type == PonyAction.NORMAL;
        Point exit = normal ? crossingExitAfterDrag(clip, edge) : null;
        motion = normal ? MOTION_MOVING : MOTION_SPECIAL;
        leavingMode = LM_GOING;
        if (normal && exit != null) {
            targetPos = exit;
            travelX = exit.x - posX;
            travelY = exit.y - posY;
            setDirection(exit, clip);
        } else {
            targetPos = null;
            travelX = 0;
            travelY = 0;
        }
        if (clip != currentAction) {
            changeAction(clip);
        }
    }

    /**
     * Off-screen point for {@link #resumeHeldCrossing}. Interior release
     * keeps the gutter chosen when the crossing began.
     */
    private Point crossingExitAfterDrag(PonyAction clip, int edge) {
        if (edge != DragExit.EDGE_NONE
                && DragExit.travelMatchesEdge(wander, clip.getMovement(), edge)) {
            return offScreenForEdge(edge);
        }
        if (edge != DragExit.EDGE_NONE) {
            return worldFlowExitPoint(clip, true);
        }
        if (targetPos != null) {
            return targetPos;
        }
        return worldFlowExitPoint(clip, false);
    }
    
    /**
     * Moves the pony to a position. {@code pos} is the feet / ground-contact point
     * (same space as wander targets).
     * 
     * @param pos the new feet position for the pony
     */
    public void moveTo(Point pos) {
        setDirection(pos);
        posX = pos.x;
        posY = pos.y;
    }
    

    
    /**
     * Picks a next waiting action if the list has real successors.
     *
     * @return true if {@link #currentAction} was changed (or re-selected)
     */
    private boolean setWaiting() {
        return setWaiting(true);
    }

    /**
     * @param applyFacingPolicy when false, skip the pinned wait-cycle facing
     *                          hook (drag snap-back keeps current random facing)
     */
    private boolean setWaiting(boolean applyFacingPolicy) {
        if (!currentAction.hasNextWaiting()) {
            return false;
        }
        changeAction(currentAction.getNextWaiting(random));
        if (pinned && applyFacingPolicy) {
            applyFacingAfterWait();
        }
        // A oneshot can defer wait expiry with the timer at 0. Refresh so the
        // successor is not immediately stay-or-go re-rolled (another waiter
        // from its next-waiting list) on this frame or the next.
        waitTimerMs = WaitExpiry.timerAfterWaitingPick(
                waitTimerMs, WAIT_MIN_MS, WAIT_EXTRA_MS, random);
        return true;
    }
    
    /**
     * Picks a next moving action if the list has real successors.
     *
     * @return true if {@link #currentAction} was changed (or re-selected)
     */
    private boolean setMoving() {
        if (!currentAction.hasNextMoving()) {
            return false;
        }
        changeAction(currentAction.getNextMoving(random));
        return true;
    }
    
    /**
     * Picks a next drag action if the list has real successors.
     *
     * @return true if {@link #currentAction} was changed (or re-selected)
     */
    private boolean setDragged() {
        if (!currentAction.hasNextDrag()) {
            return false;
        }
        changeAction(currentAction.getNextDrag(random));
        return true;
    }
    
    /**
     * Starts travel only when a real next moving action exists. Motion mode is
     * set together with the action pick so a {@code none} moving list can never
     * scoot the pony while still playing a waiting sheet.
     *
     * @param alwaysNewTarget if true, always assign a new destination; if false,
     *                        only assign one when {@link #targetPos} is null
     * @return true if travel began
     */
    private boolean tryBeginMoving(boolean alwaysNewTarget) {
        return tryBeginMoving(alwaysNewTarget, false);
    }

    /**
     * @param forceLeave if true, skip the 1-in-8 roll for {@code screen-out}
     *                   (drag-to-edge already chose to leave)
     */
    private boolean tryBeginMoving(boolean alwaysNewTarget, boolean forceLeave) {
        return tryBeginMoving(alwaysNewTarget, forceLeave, null, DragExit.EDGE_NONE);
    }

    /**
     * @param matchMovement when {@code forceLeave}, prefer this facing axis
     *                      ({@link DragExit#sampleMovementForEdge}); {@code null}
     *                      keeps the unfiltered fastest leave
     * @param edge          drag-to-edge; {@link DragExit#EDGE_NONE} uses the
     *                      clip's nearest legal gutter
     */
    private boolean tryBeginMoving(boolean alwaysNewTarget, boolean forceLeave,
            String matchMovement, int edge) {
        if (pinned) {
            return false;
        }
        if (!currentAction.hasNextMoving()) {
            return false;
        }
        PonyAction next = forceLeave
                ? pickForceLeaveMoving(matchMovement)
                : currentAction.getNextMoving(random);
        if (next == null) {
            return false;
        }
        if (next.type == PonyAction.SCREEN_OUT) {
            if (!forceLeave && !SceneExit.shouldLeaveScene(random)) {
                return false;
            }
            travelX = 0;
            travelY = 0;
            changeAction(next);
            motion = MOTION_SPECIAL;
            leavingMode = LM_GOING;
            targetPos = null;
            return true;
        }
        if (next.type == PonyAction.SCREEN_IN) {
            if (forceLeave) {
                leavingMode = LM_GONE;
                return true;
            }
            // Appear-in-place is not travel; play here then idle.
            travelX = 0;
            travelY = 0;
            changeAction(next);
            motion = MOTION_SPECIAL;
            return true;
        }
        // Seed motion/target/facing before changeAction so planted effects
        // see travel and the incoming clip's facing (not the previous sheet).
        motion = next.type == PonyAction.NORMAL ? MOTION_MOVING : MOTION_SPECIAL;
        if (forceLeave && edge != DragExit.EDGE_NONE
                && DragExit.travelMatchesEdge(wander, next.getMovement(), edge)) {
            targetPos = offScreenForEdge(edge);
        } else if (alwaysNewTarget || targetPos == null) {
            setRandomTarget(next, forceLeave);
        }
        if (forceLeave) {
            leavingMode = LM_GOING;
        }
        if (motion == MOTION_MOVING && targetPos != null) {
            travelX = targetPos.x - posX;
            travelY = targetPos.y - posY;
            // Incoming clip, not the drag/wait sheet: planted effects lock
            // facing at spawn, and a vertical-wander inherit must not treat a
            // left/right gutter leave as back/front.
            setDirection(targetPos, next);
        } else {
            travelX = 0;
            travelY = 0;
        }
        changeAction(next);
        return true;
    }

    /**
     * Fastest leave clip on {@code matchMovement}'s facing axis, or any
     * fastest leave when that axis has no mover (walk the clip's own gutter).
     */
    private PonyAction pickForceLeaveMoving(String matchMovement) {
        if (matchMovement != null) {
            PonyAction axis = currentAction.pickFastestLeaveMoving(
                    random, wander, matchMovement);
            if (axis != null) {
                return axis;
            }
        }
        return currentAction.pickFastestLeaveMoving(random);
    }

    /**
     * Herd drain: leave via the same movers as drag-to-edge / SceneExit.
     * Pinned ponies are skipped. Wander mid-walk keeps the current clip and
     * retargets to the nearest allowed gutter. World Flow mid-crossing keeps
     * its gutter (no U-turn). Drag defers until {@link #stopDrag()}.
     */
    void forceSceneExit() {
        forceSceneExit(false);
    }

    /**
     * @param ignoreDrag when true, treat a still-tagged drag as released
     */
    void forceSceneExit(boolean ignoreDrag) {
        boolean playingLeave = currentAction != null
                && (currentAction.type == PonyAction.SCREEN_OUT
                        || currentAction.type == PonyAction.PORT_O);
        if (playingLeave && leavingMode != LM_GONE) {
            leavingMode = LM_GOING;
        }
        int act = HerdDrain.decideExit(pinned, worldFlow,
                leavingMode == LM_GOING || playingLeave,
                leavingMode == LM_GONE,
                !ignoreDrag && motion == MOTION_DRAGGED,
                isSpawning() || currentAction == null,
                isInterpolatingWalk(),
                screenBounds != null);
        switch (act) {
            case HerdDrain.EXIT_SKIP:
                return;
            case HerdDrain.EXIT_NOOP:
                if (isInterpolatingWalk()) {
                    upgradeDrainGaitIfSlower();
                }
                return;
            case HerdDrain.EXIT_MARK_GONE:
                leavingMode = LM_GONE;
                drainExitDelayMs = 0;
                drainExitPending = false;
                return;
            case HerdDrain.EXIT_DEFER_DRAG:
                drainExitPending = true;
                return;
            case HerdDrain.EXIT_RETARGET:
                upgradeDrainGaitIfSlower();
                retargetOffScreenLeave();
                return;
            case HerdDrain.EXIT_WORLD_FLOW:
                resumeWorldFlowExit(true);
                return;
            case HerdDrain.EXIT_BEGIN_LEAVE:
            default:
                if (!tryBeginMoving(true, true)) {
                    leavingMode = LM_GONE;
                }
                break;
        }
    }

    /**
     * Schedule {@link #forceSceneExit()} after {@code delayMs}. Zero runs now.
     */
    void scheduleForceSceneExit(int delayMs) {
        if (pinned || leavingMode == LM_GONE) {
            return;
        }
        if (delayMs <= 0) {
            drainExitDelayMs = 0;
            forceSceneExit();
            return;
        }
        drainExitDelayMs = delayMs;
    }

    /** Drain timeout / surface abort: slot is done even if the clip is mid-play. */
    void completeExitNow() {
        drainExitDelayMs = 0;
        drainExitPending = false;
        leavingMode = LM_GONE;
    }

    boolean isSpawning() {
        return motion == MOTION_INIT || motion == MOTION_INIT_PINNED;
    }

    boolean isInterpolatingWalk() {
        return motion == MOTION_MOVING && currentAction != null
                && currentAction.type == PonyAction.NORMAL;
    }

    /** True while spawning, walking, or playing a special clip (not idle/drag). */
    boolean isTravelingOrSpawning() {
        return isSpawning() || motion == MOTION_MOVING || motion == MOTION_SPECIAL;
    }

    float remainingWaitMs() {
        return waitTimerMs;
    }

    /**
     * If next-moving has a faster NORMAL gait than the current walk, switch
     * to it in place so a drain/retarget does not stroll off-screen.
     */
    private void upgradeDrainGaitIfSlower() {
        if (currentAction == null || currentAction.type != PonyAction.NORMAL) {
            return;
        }
        String match = currentAction.getMovement();
        PonyAction fast = currentAction.pickFastestLeaveMoving(random, wander, match);
        if (worldFlow) {
            PonyAction bagFast = PonyAction.pickFastestLeave(worldFlowSpawnBag(),
                    random, wander, match);
            if (bagFast != null && WorldFlow.isNormalTransit(bagFast.type)
                    && (fast == null || bagFast.speed > fast.speed)) {
                fast = bagFast;
            }
        }
        if (fast == null || fast.type != PonyAction.NORMAL) {
            return;
        }
        if (fast.speed > currentAction.speed) {
            changeAction(fast);
        }
    }

    /**
     * Keep the current walk clip; send the current movement band to the
     * nearest allowed gutter.
     */
    private void retargetOffScreenLeave() {
        if (screenBounds == null) {
            leavingMode = LM_GONE;
            return;
        }
        String movement = currentAction != null
                ? currentAction.getMovement()
                : WanderTarget.MOVE_INHERIT;
        int band = WanderTarget.resolveBand(wander, movement, random);
        targetPos = closestOffScreenForBand(band);
        leavingMode = LM_GOING;
        if (targetPos != null) {
            travelX = targetPos.x - posX;
            travelY = targetPos.y - posY;
            setDirection(targetPos);
        }
    }

    /**
     * Drag-to-edge: leave now. A {@code screen-out} / teleport-out clip plays
     * in place. Travel clips that match {@code edge}'s facing axis walk to
     * that gutter; otherwise the fastest leave clip uses its nearest legal
     * gutter. Pinned ponies snap back instead of leaving.
     */
    private void beginForcedExit(int edge) {
        if (pinned) {
            snapBackToPin();
            return;
        }
        String match = DragExit.sampleMovementForEdge(edge);
        if (tryBeginMoving(false, true, match, edge)) {
            if (leavingMode == LM_GONE) {
                return;
            }
            leavingMode = LM_GOING;
        } else {
            beginWaitingInPlace();
        }
    }

    /**
     * Off-screen point just past {@code edge}, keeping the other feet axis.
     */
    private Point offScreenForEdge(int edge) {
        int x = Math.round(posX);
        int y = Math.round(posY);
        switch (edge) {
            case DragExit.EDGE_LEFT:
                return new Point(offScreenExitX(true), y);
            case DragExit.EDGE_RIGHT:
                return new Point(offScreenExitX(false), y);
            case DragExit.EDGE_TOP:
                return new Point(x, offScreenExitY(true));
            case DragExit.EDGE_BOTTOM:
                return new Point(x, offScreenExitY(false));
            default:
                return closestOffScreenForBand(WanderTarget.BAND_SOFT_H);
        }
    }
    
    /**
     * Enters idle waiting with a fresh timer, picking a next waiting action when
     * available. Used when travel is not possible (e.g. stop-drag with no mover).
     */
    private void beginWaitingInPlace() {
        if (worldFlow) {
            resumeWorldFlowExit();
            return;
        }
        motion = MOTION_WAITING;
        targetPos = null;
        travelX = 0;
        travelY = 0;
        waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
        setWaiting();
    }
    
    /**
     * After a non-looping action finishes one play: pick the next action for
     * the current motion context. If that list has no real successors
     * ({@code none}/{@code -} only), fall through to the other travel axis
     * (waiting ↔ moving). Drag with an empty list keeps the current action.
     * Fall-through also keeps motion and action picks atomic.
     */
    private void advanceOneshot() {
        switch (motion) {
            case MOTION_WAITING:
                if (!setWaiting()) {
                    // No idle hold after this transition — start traveling only
                    // if a real mover exists (tryBeginMoving is atomic).
                    tryBeginMoving(false);
                }
                break;
                
            case MOTION_MOVING:
                if (!setMoving()) {
                    // No further travel clip — land only if a real waiter exists.
                    tryLandAndWait();
                }
                break;
                
            case MOTION_DRAGGED:
                setDragged();
                break;
                
            default:
                break;
        }
    }
    
    /**
     * Completes an arrival into idle when a real next waiting action exists.
     * Used by oneshot fall-through and by {@link #moveTowardsTarget}.
     *
     * @return true if waiting began
     */
    private boolean tryLandAndWait() {
        if (worldFlow) {
            return false;
        }
        if (!currentAction.hasNextWaiting()) {
            return false;
        }
        // Snapshot next before arriveTarget; setWaiting reads currentAction.
        arriveTarget();
        setWaiting();
        return true;
    }
    
    private void changeAction(PonyAction newAction) {
        if (newAction == null) {
            return;
        }
        newAction.load();
        loadEffectsTriggeredBy(newAction);
        if (newAction != currentAction
                && currentAction != null
                && currentAction.isReady()
                && !actionReadyToCommit(newAction)
                && !newAction.loadFailed()
                && !effectsFailedFor(newAction)) {
            pendingAction = newAction;
            return;
        }
        pendingAction = null;
        commitChangeAction(newAction);
    }

    private boolean actionReadyToCommit(PonyAction action) {
        return action != null && action.isReady() && effectsReadyFor(action);
    }

    private void flushPendingAction() {
        if (pendingAction == null) {
            return;
        }
        pendingAction.load();
        loadEffectsTriggeredBy(pendingAction);
        if (pendingAction.loadFailed() || effectsFailedFor(pendingAction)) {
            pendingAction = null;
            return;
        }
        if (actionReadyToCommit(pendingAction)) {
            PonyAction next = pendingAction;
            pendingAction = null;
            commitChangeAction(next);
        }
    }

    private void commitChangeAction(PonyAction newAction) {
        if (newAction != currentAction) {
            PonyAction previous = currentAction;
            currentAction = newAction;
            frameTime = 0;
            if (effectHost != null && effectDefs.length > 0) {
                effectHost.onPonyActionChanged(this, previous, newAction);
            }
        }
        // Keep mid-drag facing free; re-assert lock on idle / action changes.
        if (pinned && isFacingLocked() && motion != MOTION_DRAGGED) {
            direction = lockedDirection;
        }
    }
    
    /**
     * Snaps into idle-at-destination bookkeeping (timer, clear target, exit flag).
     * Does not pick a next action — callers must call {@link #setWaiting()} when
     * a real waiting successor exists.
     */
    private void arriveTarget() {
        motion = MOTION_WAITING;
        targetPos = null;
        travelX = 0;
        travelY = 0;
        waitTimerMs = WAIT_MIN_MS + random.nextInt(WAIT_EXTRA_MS);
        if (leavingMode == LM_GOING) leavingMode = LM_GONE;
    }
    
    /**
     * Places feet / motion for a normal {@code <startactions>} pick, then
     * calls {@link #changeAction} so effect spawn sees the enter pose.
     */
    private void beginStartEnter(PonyAction start) {
        if (start.type == PonyAction.SCREEN_IN
                || start.type == PonyAction.SCREEN_OUT) {
            // Appear/vanish clips spawn on-screen and do not interpolate.
            Point startOn = randomOnScreen();
            posX = startOn.x;
            posY = startOn.y;
            motion = MOTION_SPECIAL;
            targetPos = null;
            travelX = 0;
            travelY = 0;
            if (start.type == PonyAction.SCREEN_OUT) {
                leavingMode = LM_GOING;
            }
            changeAction(start);
            return;
        }
        if (start.type == PonyAction.PORT_O || start.type == PonyAction.PORT_I) {
            // Scene enter via teleport: only the visible half. Spawning
            // off-screen to play teleport-out lets VFX bleed at the gutter;
            // land on-screen and play teleport-in (or keep in if that was
            // the start pick). Mid-scene teleports still use the full pair.
            Point startOn = randomOnScreen();
            posX = startOn.x;
            posY = startOn.y;
            motion = MOTION_SPECIAL;
            targetPos = null;
            travelX = 0;
            travelY = 0;
            if (start.type == PonyAction.PORT_O && start.hasNextMoving()) {
                changeAction(start.getNextMoving(random));
            } else {
                changeAction(start);
            }
            return;
        }
        Point startOff = randomOffScreenForEnter(start);
        posX = startOff.x;
        posY = startOff.y;
        motion = start.type == PonyAction.NORMAL
                ? MOTION_MOVING : MOTION_SPECIAL;
        setRandomTarget(start);
        if (motion == MOTION_MOVING && targetPos != null) {
            travelX = targetPos.x - posX;
            travelY = targetPos.y - posY;
            setDirection(targetPos, start);
        } else {
            travelX = 0;
            travelY = 0;
        }
        changeAction(start);
    }

    /**
     * Crossing spawn: enter from a gutter and always leave by the opposite
     * gutter (no {@link SceneExit} roll). Special leave movers (screen-out /
     * teleport-out) play in place and mark the pony as going.
     *
     * <p>World Flow always uses this path for NORMAL movers. Soft/hard vertical
     * movers transit top↔bottom at constant X; other bands keep left↔right at
     * constant Y.
     *
     * <p>Sets position, travel, and facing for {@code action} but does not
     * call {@link #changeAction} — callers must do that afterward so effect
     * spawn sees the enter pose.
     */
    private void beginCrossingEnter(PonyAction action) {
        if (action.type == PonyAction.SCREEN_IN
                || action.type == PonyAction.SCREEN_OUT
                || action.type == PonyAction.PORT_O
                || action.type == PonyAction.PORT_I) {
            Point startOn = randomOnScreen();
            posX = startOn.x;
            posY = startOn.y;
            motion = MOTION_SPECIAL;
            targetPos = null;
            travelX = 0;
            travelY = 0;
            // Crossing rejects screen-in / teleport-in at validate time; treat
            // any remaining special as an immediate leave.
            leavingMode = LM_GOING;
            return;
        }
        boolean vertical = WanderTarget.usesVerticalGutters(wander,
                action.getMovement(), random);
        Point startOff = vertical
                ? randomOffScreenVertical()
                : randomOffScreen();
        posX = startOff.x;
        posY = startOff.y;
        motion = action.type == PonyAction.NORMAL
                ? MOTION_MOVING : MOTION_SPECIAL;
        leavingMode = LM_GOING;
        targetPos = vertical
                ? oppositeVerticalOffScreen(startOff)
                : oppositeHorizontalOffScreen(startOff);
        if (motion == MOTION_MOVING && targetPos != null) {
            travelX = targetPos.x - posX;
            travelY = targetPos.y - posY;
            setDirection(targetPos, action);
        } else {
            travelX = 0;
            travelY = 0;
        }
    }

    /**
     * World Flow spawn bag: NORMAL movers from crossing and/or start actions
     * (union when both have any). Empty when the pony has no NORMAL transit.
     */
    private PonyAction[] worldFlowSpawnBag() {
        int[] crossTypes = actionTypes(crossingActions);
        int[] startTypes = actionTypes(startActions);
        int source = WorldFlow.selectBagSource(crossTypes, startTypes);
        if (source == WorldFlow.BAG_UNION) {
            return concatActions(normalMovers(crossingActions),
                    normalMovers(startActions));
        }
        if (source == WorldFlow.BAG_CROSSING) {
            return normalMovers(crossingActions);
        }
        if (source == WorldFlow.BAG_START) {
            return normalMovers(startActions);
        }
        return NO_ACTIONS;
    }

    private static PonyAction[] concatActions(PonyAction[] a, PonyAction[] b) {
        if (a == null || a.length == 0) {
            return b != null ? b : NO_ACTIONS;
        }
        if (b == null || b.length == 0) {
            return a;
        }
        PonyAction[] out = new PonyAction[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static int[] actionTypes(PonyAction[] actions) {
        if (actions == null || actions.length == 0) {
            return new int[0];
        }
        int[] types = new int[actions.length];
        for (int i = 0; i < actions.length; i++) {
            types[i] = actions[i].type;
        }
        return types;
    }

    private static PonyAction[] normalMovers(PonyAction[] src) {
        if (src == null || src.length == 0) {
            return NO_ACTIONS;
        }
        int n = 0;
        for (int i = 0; i < src.length; i++) {
            if (WorldFlow.isNormalTransit(src[i].type)) {
                n++;
            }
        }
        if (n == 0) {
            return NO_ACTIONS;
        }
        if (n == src.length) {
            return src;
        }
        PonyAction[] out = new PonyAction[n];
        int j = 0;
        for (int i = 0; i < src.length; i++) {
            if (WorldFlow.isNormalTransit(src[i].type)) {
                out[j++] = src[i];
            }
        }
        return out;
    }

    /**
     * Continues or starts a crossing exit from the current feet position
     * (drag release / accidental wait under World Flow). Axis follows the
     * chosen clip's movement band (vertical → top/bottom at current X).
     *
     * <p>Reuses the current clip only when already {@link #MOTION_MOVING}:
     * wait and drag actions are also {@link PonyAction#NORMAL} typed, so a
     * type-only check would keep the drag sheet while the pony walks away.
     */
    private void resumeWorldFlowExit() {
        resumeWorldFlowExit(false);
    }

    /**
     * @param preferFastest drain path: pick the fastest NORMAL in the World
     *                      Flow bag (and upgrade an in-flight stroll)
     */
    private void resumeWorldFlowExit(boolean preferFastest) {
        if (screenBounds == null) {
            leavingMode = LM_GONE;
            return;
        }
        PonyAction next = null;
        // Drag/wait clips share NORMAL type with gaits; only keep a mover
        // that is already mid-transit.
        if (motion == MOTION_MOVING
                && currentAction != null
                && WorldFlow.isNormalTransit(currentAction.type)) {
            next = currentAction;
            if (preferFastest) {
                PonyAction fast = PonyAction.pickFastestLeave(worldFlowSpawnBag(),
                        random, wander, currentAction.getMovement());
                if (fast != null && WorldFlow.isNormalTransit(fast.type)
                        && fast.speed > currentAction.speed) {
                    next = fast;
                }
            }
        } else {
            PonyAction[] bag = worldFlowSpawnBag();
            if (bag.length > 0) {
                next = preferFastest
                        ? PonyAction.pickFastestLeave(bag, random)
                        : bag[random.nextInt(bag.length)];
            }
        }
        if (next == null) {
            // No NORMAL transit clip — drop for herd swap rather than idle.
            leavingMode = LM_GONE;
            return;
        }
        Point exit = worldFlowExitPoint(next, preferFastest);
        motion = MOTION_MOVING;
        leavingMode = LM_GOING;
        targetPos = exit;
        travelX = targetPos.x - posX;
        travelY = targetPos.y - posY;
        setDirection(targetPos, next);
        changeAction(next);
    }

    /**
     * Off-screen leave target for a World Flow resume, matching {@code next}'s
     * gutter axis. Prefers continuing current travel when that axis is active
     * unless {@code nearestGutter} (herd drain) is set.
     */
    private Point worldFlowExitPoint(PonyAction next, boolean nearestGutter) {
        boolean vertical = WanderTarget.usesVerticalGutters(wander,
                next.getMovement(), random);
        if (vertical) {
            int x = Math.round(posX);
            boolean leaveTop;
            if (nearestGutter) {
                leaveTop = HerdDrain.nearerFirst(posY, offScreenExitY(true),
                        offScreenExitY(false));
            } else if (Math.abs(travelY) > 0.01f) {
                leaveTop = travelY < 0f;
            } else {
                leaveTop = posY < screenBounds.centerY();
            }
            return new Point(x, offScreenExitY(leaveTop));
        }
        int y = Math.round(posY);
        int leftX = offScreenExitX(true);
        int rightX = offScreenExitX(false);
        boolean leaveLeft;
        if (nearestGutter) {
            leaveLeft = HerdDrain.nearerFirst(posX, leftX, rightX);
        } else if (Math.abs(travelX) > 0.01f) {
            leaveLeft = travelX < 0f;
        } else {
            leaveLeft = posX < screenBounds.centerX();
        }
        return new Point(leaveLeft ? leftX : rightX, y);
    }

    /**
     * Off-screen point on the horizontal gutter opposite {@code start}, at the
     * current feet Y so a crossing reads as a straight transit.
     */
    private Point oppositeHorizontalOffScreen(Point start) {
        int y = Math.round(posY);
        int x = SpawnYBand.oppositeHorizontalGutterX(start.x, screenBounds.centerX(),
                screenBounds.left, screenBounds.right,
                maxUnscaledHorizontalExtent(true),
                maxUnscaledHorizontalExtent(false), getScale());
        return new Point(x, y);
    }

    /**
     * Off-screen point on the vertical gutter opposite {@code start}, at the
     * current feet X so a vertical crossing reads as a straight transit.
     */
    private Point oppositeVerticalOffScreen(Point start) {
        int x = Math.round(posX);
        int y = SpawnYBand.oppositeVerticalGutterY(start.y, screenBounds.centerY(),
                screenBounds.top, screenBounds.bottom, maxUnscaledFrameHeight(),
                getScale());
        return new Point(x, y);
    }

    /**
     * Enter spawn just off-screen. Soft/hard vertical movers use top/bottom
     * gutters; all other bands keep left/right.
     */
    private Point randomOffScreenForEnter(PonyAction action) {
        String movement = action != null
                ? action.getMovement()
                : WanderTarget.MOVE_INHERIT;
        if (WanderTarget.usesVerticalGutters(wander, movement, random)) {
            return randomOffScreenVertical();
        }
        return randomOffScreen();
    }

    private void setRandomTarget() {
        setRandomTarget(currentAction);
    }

    /**
     * Picks a wander destination using {@code forAction}'s movement mode
     * (or free targeting when {@link #motion} is not {@link #MOTION_MOVING}).
     */
    private void setRandomTarget(PonyAction forAction) {
        setRandomTarget(forAction, false);
    }

    /**
     * @param forceLeave skip the 1-in-8 stay roll and always pick the nearest
     *                   allowed gutter (herd drain / drag-to-edge)
     */
    private void setRandomTarget(PonyAction forAction, boolean forceLeave) {
        // Specials (teleport destination, etc.) keep free targeting.
        String movement = forAction != null
                ? forAction.getMovement()
                : WanderTarget.MOVE_INHERIT;
        int band = motion == MOTION_MOVING
                ? WanderTarget.resolveBand(wander, movement, random)
                : WanderTarget.BAND_ANY;
        if (forceLeave) {
            targetPos = closestOffScreenForBand(band);
            leavingMode = LM_GOING;
        } else if (SceneExit.shouldLeaveScene(random)) {
            targetPos = randomOffScreenForBand(band);
            leavingMode = LM_GOING;
        } else {
            targetPos = randomOnScreenForBand(band);
        }
    }
    
    /**
     * Moves the pony towards its target by a given number of pixels.
     * 
     * @param speed the distance to move this frame (pixels)
     */
    private void moveTowardsTarget(float speed) {
        setDirection(targetPos);
        float dX = targetPos.x - posX;
        float dY = targetPos.y - posY;
        float dist = (float)Math.sqrt(dX * dX + dY * dY);
        if (dist == 0 || speed >= dist) {
            travelX = dX;
            travelY = dY;
            posX = targetPos.x;
            posY = targetPos.y;
            // Leaving the scene always completes exit bookkeeping.
            if (leavingMode == LM_GOING) {
                arriveTarget();
                // World Flow skips the off-screen idle frame; herd swap uses
                // goneOffScreen() from LM_GONE set in arriveTarget.
                if (!worldFlow) {
                    setWaiting();
                }
                return;
            }
            if (worldFlow) {
                // Should not land mid-scene; force a crossing exit.
                resumeWorldFlowExit();
                return;
            }
            // Normal arrive: idle only with a real waiter; else keep traveling.
            if (tryLandAndWait()) {
                return;
            }
            if (tryBeginMoving(true)) {
                return;
            }
            // No successors either way — stop in place on the current sheet.
            arriveTarget();
        } else {
            float f = speed / dist;
            travelX = dX * f;
            travelY = dY * f;
            posX += travelX;
            posY += travelY;
        }
    }
    

    
    /**
     * Largest unscaled frame height among this pony's loaded actions. Used so
     * on-screen wander targets keep the full sprite below the top edge under
     * bottom-center (feet) anchoring.
     */
    private int maxUnscaledFrameHeight() {
        int maxH = 0;
        for (int i = 0; i < allActions.length; i++) {
            for (int dir = PonyAction.LEFT; dir <= PonyAction.RIGHT; dir++) {
                int h = allActions[i].isReady() ? allActions[i].getFrameHeight(dir) : 0;
                if (h > maxH) {
                    maxH = h;
                }
            }
        }
        // ~median sheet height if nothing is loaded yet (should not happen after init).
        return maxH > 0 ? maxH : 50;
    }
    
    /**
     * Chooses a random point on the screen. Logical position is feet
     * (bottom-center); top inset keeps the full sprite on-screen (see
     * {@link SpawnYBand#onScreenTopInset}).
     *
     * @return the chosen point
     */
    private Point randomOnScreen() {
        float scale = getScale();
        int side = (int)(30 * scale);
        int top = SpawnYBand.onScreenTopInset(maxUnscaledFrameHeight(), scale);
        int bottom = SpawnYBand.bottomInset(scale);
        int usableW = screenBounds.width() - 2 * side;
        int usableH = SpawnYBand.usableHeight(screenBounds.height(), top, bottom);
        // Transient zero-size surfaces would make nextInt throw IllegalArgumentException.
        if (usableW < 1 || usableH < 1) {
            return new Point(screenBounds.centerX(), screenBounds.centerY());
        }
        return new Point(screenBounds.left + side + random.nextInt(usableW),
                         screenBounds.top + top + random.nextInt(usableH));
    }
    
    /**
     * On-screen destination for the resolved wander/movement band.
     */
    private Point randomOnScreenForBand(int band) {
        switch (band) {
            case WanderTarget.BAND_HARD_H:
                return randomOnScreenHardHorizontal();
            case WanderTarget.BAND_HARD_V:
                return randomOnScreenHardVertical();
            case WanderTarget.BAND_SOFT_V:
                return randomOnScreenSoftVertical();
            case WanderTarget.BAND_ANY:
                return randomOnScreen();
            case WanderTarget.BAND_SOFT_H:
            default:
                return randomOnScreenSoftHorizontal();
        }
    }

    /**
     * Nearest allowed gutter for a drain leave: left/right at current Y for
     * horizontal/{@link WanderTarget#BAND_ANY}, top/bottom at current X for
     * vertical bands. Straight-line so the path is the short hop, not a
     * random far-side Y/X.
     */
    private Point closestOffScreenForBand(int band) {
        if (WanderTarget.usesVerticalGutters(band)) {
            int x = Math.round(posX);
            boolean leaveTop = HerdDrain.nearerFirst(posY, offScreenExitY(true),
                    offScreenExitY(false));
            return new Point(x, offScreenExitY(leaveTop));
        }
        int y = Math.round(posY);
        int leftX = offScreenExitX(true);
        int rightX = offScreenExitX(false);
        boolean leaveLeft = HerdDrain.nearerFirst(posX, leftX, rightX);
        return new Point(leaveLeft ? leftX : rightX, y);
    }

    /**
     * Off-screen leave target for the resolved band. Soft/hard horizontal and
     * {@link WanderTarget#BAND_ANY} use left/right exits; vertical bands use
     * top/bottom.
     */
    private Point randomOffScreenForBand(int band) {
        switch (band) {
            case WanderTarget.BAND_HARD_H:
                return randomOffScreenHardHorizontal();
            case WanderTarget.BAND_HARD_V:
                return randomOffScreenHardVertical();
            case WanderTarget.BAND_SOFT_V:
                return randomOffScreenSoftVertical();
            case WanderTarget.BAND_ANY:
                return randomOffScreen();
            case WanderTarget.BAND_SOFT_H:
            default:
                return randomOffScreenSoftHorizontal();
        }
    }

    /** Soft horizontal: reject-sample until {@code |Δy| < |Δx|}. */
    private Point randomOnScreenSoftHorizontal() {
        Point newPoint = null;
        int curY = Math.round(posY);
        int curX = Math.round(posX);
        for (int i = 0; i < 100; i++) {
            newPoint = randomOnScreen();
            if (WanderTarget.acceptsSoftHorizontal(newPoint.x - curX, newPoint.y - curY)) {
                break;
            }
        }
        return newPoint;
    }

    /** Soft vertical: reject-sample until {@code |Δx| < |Δy|}. */
    private Point randomOnScreenSoftVertical() {
        Point newPoint = null;
        int curY = Math.round(posY);
        int curX = Math.round(posX);
        for (int i = 0; i < 100; i++) {
            newPoint = randomOnScreen();
            if (WanderTarget.acceptsSoftVertical(newPoint.x - curX, newPoint.y - curY)) {
                break;
            }
        }
        return newPoint;
    }

    /** Hard horizontal: same Y, random X in the usable on-screen band. */
    private Point randomOnScreenHardHorizontal() {
        float scale = getScale();
        int side = (int)(30 * scale);
        int usableW = screenBounds.width() - 2 * side;
        int x = usableW < 1
                ? screenBounds.centerX()
                : screenBounds.left + side + random.nextInt(usableW);
        int y = clampOnScreenY(Math.round(posY));
        return new Point(x, y);
    }

    /** Hard vertical: same X, random Y in the usable on-screen band. */
    private Point randomOnScreenHardVertical() {
        float scale = getScale();
        int top = SpawnYBand.onScreenTopInset(maxUnscaledFrameHeight(), scale);
        int bottom = SpawnYBand.bottomInset(scale);
        int usableH = SpawnYBand.usableHeight(screenBounds.height(), top, bottom);
        int y = usableH < 1
                ? screenBounds.centerY()
                : screenBounds.top + top + random.nextInt(usableH);
        int x = clampOnScreenX(Math.round(posX));
        return new Point(x, y);
    }
    
    /**
     * Chooses a random point just to the side of the screen (left/right).
     * Feet Y uses {@link SpawnYBand#crossingTopInset} so crossings may peek
     * over the top while still reaching near the bottom edge.
     *
     * @return the chosen point
     */
    private Point randomOffScreen() {
        float scale = getScale();
        int top = SpawnYBand.crossingTopInset(
                maxUnscaledFrameHeight(), scale, screenBounds.height());
        int bottom = SpawnYBand.bottomInset(scale);
        int usableH = SpawnYBand.usableHeight(screenBounds.height(), top, bottom);
        int y = usableH < 1
                ? screenBounds.centerY()
                : screenBounds.top + top + random.nextInt(usableH);
        return new Point(random.nextBoolean() ? offScreenExitX(true) : offScreenExitX(false), y);
    }

    /** Soft horizontal leave: left/right with {@code |Δy| < |Δx|} bias. */
    private Point randomOffScreenSoftHorizontal() {
        Point newPoint = null;
        int curY = Math.round(posY);
        int curX = Math.round(posX);
        for (int i = 0; i < 100; i++) {
            newPoint = randomOffScreen();
            if (WanderTarget.acceptsSoftHorizontal(newPoint.x - curX, newPoint.y - curY)) {
                break;
            }
        }
        return newPoint;
    }

    /** Soft vertical leave: top/bottom with {@code |Δx| < |Δy|} bias. */
    private Point randomOffScreenSoftVertical() {
        Point newPoint = null;
        int curY = Math.round(posY);
        int curX = Math.round(posX);
        for (int i = 0; i < 100; i++) {
            newPoint = randomOffScreenVertical();
            if (WanderTarget.acceptsSoftVertical(newPoint.x - curX, newPoint.y - curY)) {
                break;
            }
        }
        return newPoint;
    }

    /** Hard horizontal leave: left/right at the current Y. */
    private Point randomOffScreenHardHorizontal() {
        int y = Math.round(posY);
        return new Point(random.nextBoolean() ? offScreenExitX(true) : offScreenExitX(false), y);
    }

    /** Hard vertical leave: top/bottom at the current X. */
    private Point randomOffScreenHardVertical() {
        int x = Math.round(posX);
        return new Point(x, offScreenExitY(random.nextBoolean()));
    }

    /**
     * Chooses a random point just above or below the screen (vertical exits).
     */
    private Point randomOffScreenVertical() {
        int s = (int)(30 * getScale());
        int usableW = screenBounds.width() - 2 * s;
        int x = usableW < 1
                ? screenBounds.centerX()
                : screenBounds.left + s + random.nextInt(usableW);
        return new Point(x, offScreenExitY(random.nextBoolean()));
    }

    /**
     * Feet Y just past the top or bottom edge for a vertical leave/enter.
     * Delegates to {@link SpawnYBand#verticalGutterY}.
     *
     * @param exitTop {@code true} for above the top edge, {@code false} for
     *                below the bottom edge
     */
    private int offScreenExitY(boolean exitTop) {
        return SpawnYBand.verticalGutterY(exitTop, screenBounds.top,
                screenBounds.bottom, maxUnscaledFrameHeight(), getScale());
    }

    /**
     * Largest unscaled on-screen sprite extent from the feet for a left or
     * right gutter. Left exit uses pixels to the right of the feet; right exit
     * uses pixels to the left. Explicit {@code anchorx} is honoured.
     */
    private int maxUnscaledHorizontalExtent(boolean exitLeft) {
        int max = 0;
        for (int i = 0; i < allActions.length; i++) {
            if (!allActions[i].isReady()) {
                continue;
            }
            for (int dir = PonyAction.LEFT; dir <= PonyAction.RIGHT; dir++) {
                int w = allActions[i].getFrameWidth(dir);
                if (w <= 0) {
                    continue;
                }
                float ax = allActions[i].getAnchorX(dir);
                int ext = exitLeft ? (int) (w - ax) : (int) ax;
                if (ext > max) {
                    max = ext;
                }
            }
        }
        return max;
    }

    /**
     * Feet X just past the left or right edge for a horizontal leave/enter.
     * Delegates to {@link SpawnYBand#horizontalGutterX}.
     *
     * @param exitLeft {@code true} for past the left edge, {@code false} for
     *                 past the right edge
     */
    private int offScreenExitX(boolean exitLeft) {
        return SpawnYBand.horizontalGutterX(exitLeft, screenBounds.left,
                screenBounds.right, maxUnscaledHorizontalExtent(exitLeft), getScale());
    }

    private int clampOnScreenX(int x) {
        float scale = getScale();
        int side = (int)(30 * scale);
        int min = screenBounds.left + side;
        int max = screenBounds.right - side;
        if (max < min) {
            return screenBounds.centerX();
        }
        if (x < min) {
            return min;
        }
        if (x > max) {
            return max;
        }
        return x;
    }

    private int clampOnScreenY(int y) {
        float scale = getScale();
        int top = SpawnYBand.onScreenTopInset(maxUnscaledFrameHeight(), scale);
        int bottom = SpawnYBand.bottomInset(scale);
        int min = SpawnYBand.minY(screenBounds.top, screenBounds.height(), top, bottom);
        int max = SpawnYBand.maxY(screenBounds.top, screenBounds.height(), top, bottom);
        if (y < min) {
            return min;
        }
        if (y > max) {
            return max;
        }
        return y;
    }
    
    /**
     * Updates facing from travel toward {@code targetPos} using
     * {@link #currentAction}'s movement band.
     */
    private void setDirection(Point targetPos) {
        setDirection(targetPos, currentAction);
    }

    /**
     * Updates facing from travel toward {@code targetPos}. Normally left/right
     * follow Δx. When {@link WanderTarget#usesVerticalFacing} is true (soft or
     * hard vertical movement), the left/right sheets mean back/front and facing
     * follows Δy (up→left/back, down→right/front). Zero delta on the active
     * axis keeps the current facing.
     *
     * @param forAction clip whose {@code <movement>} chooses the facing axis;
     *                  pass the incoming action when this runs before
     *                  {@link #changeAction} so planted effects match travel
     */
    private void setDirection(Point targetPos, PonyAction forAction) {
        if (targetPos == null) {
            return;
        }
        String movement = forAction != null
                ? forAction.getMovement()
                : WanderTarget.MOVE_INHERIT;
        if (WanderTarget.usesVerticalFacing(wander, movement)) {
            float dY = targetPos.y - posY;
            if (dY < 0) {
                setFacing(PonyAction.LEFT);
            } else if (dY > 0) {
                setFacing(PonyAction.RIGHT);
            }
            return;
        }
        float dX = targetPos.x - posX;
        if (dX > 0) {
            setFacing(PonyAction.RIGHT);
        } else if (dX < 0) {
            setFacing(PonyAction.LEFT);
        }
    }

    /**
     * Change facing. Restarts the clip unless both slots are the same sheet
     * (shared left/right art should not hitch when travel reverses).
     */
    private void setFacing(int newDir) {
        if (direction == newDir) {
            return;
        }
        direction = newDir;
        if (currentAction == null || !currentAction.sharesFacingSheets()) {
            frameTime = 0;
        }
    }
    
}
