# PonyPaper Custom Pony XML Specification

This document details the XML format and engine logic used by PonyPaper to define custom ponies, as well as the command-line interface for the Custom Pony Editor.

## Standalone CLI Tools

The editor JAR contains several standalone utilities for processing assets.

### GIF → spritesheet converter

Converts a GIF into a packed PNG strip with timings.

```bash
java -jar custom/build/libs/customponies.jar \
  -gif-to-sheet walk_left.gif walk_left.png

# Options: -q (quiet), -t timings.txt, --scale 200|100|50|25|12.5|6.25|fit|2x|double, --half, -h (help)
```

### PNG frames → spritesheet packer

Packs individual PNG frames into a single strip.

```bash
java -jar custom/build/libs/customponies.jar \
  -pack-sheet walk_left.png walk_left_frames/

# Options: --timing-cs N, --strict-size, --scale 200|100|50|25|12.5|6.25|fit|2x|double, --lifts N,N,..., --nudges N,N,...
```

### CLI Pony Creation

You can build or modify XML files entirely from the command line. A bare path is treated as `-load`:

```bash
java -jar custom/build/libs/customponies.jar oc.xml
# same as: … -load oc.xml

java -jar custom/build/libs/customponies.jar \
  -action walk \
  -scale 50 \
  -sprite left walk_left.gif \
  -mirror-facing left \
  -save oc.xml

# Same art both ways (no flop):
java -jar custom/build/libs/customponies.jar \
  -action sit \
  -sprite left sit.gif \
  -copy-facing left \
  -save oc.xml
```

`-scale` is nearest-neighbour for the next GIF/`-sprite-frames` import (`200`/`2x`/`double` pixel-doubles; bare `2` is ÷2 / 50%). Fit never selects 200%. Herd-relative size is pony `<scale>` / CLI `-size`, not a 150% pack.

### Pony visual scale

Optional pony-level `<scale>` is a linear draw multiplier relative to packed sheet pixels (`1` omitted). Range `0.25`–`2`. Runtime compose: `min(w,h)/200 × user Character size × scale`. Effects, drag lift, edge pads, and spawn gutters use that combined scale. Horizontal leave/enter X clears the on-screen half of the cell (or the real feet-to-edge extent when `anchorx` is set), floored at `30×scale` and capped at 45% of screen width, so wide walk/fly sheets finish off-screen before despawn. The editor Size field and `-size 75` / `-size 75%` / `-size 0.75` write the same tag.

```xml
<scale>0.75</scale>
```

Pack tiny pixel art at 200% when you need more texels; set `<scale>0.75</scale>` if 2× looks too big next to stock ponies.

## Engine Logic & Behaviors

### Wander preference and action movement

Destination picking for traveling actions is controlled by two layers:

1. **Pony `<wander>`** (default / authoring mode): `horizontal` (default), `vertical`, or `both`. `horizontal` / `vertical` decide how omitted/`inherit` movement resolves (see compat below). `both` is for mixed-axis OCs authored with per-action soft bands.
2. **Action `<movement>`**:
   - `inherit` (default, omitted in XML) → soft horizontal (`|Δy| < |Δx|`)
   - `soft_vertical` → soft vertical (`|Δx| < |Δy|`) with back/front facing
   - `horizontal` / `vertical` → **hard-lock** the other axis (pin Y or X)
   - `any` → free 2D, classic left/right facing
   Desktop Ponies aliases (`Horizontal_Only`, `All`, …) are accepted on parse.

**Compat:** on a pony with `<wander>vertical</wander>`, omitted/`inherit` movement still resolves as soft vertical (and the editor save path rewrites it to `soft_vertical`).

Teleport and `screen-in` / `screen-out` specials ignore `<movement>` and keep free / in-place targeting. Built-in ponies are unchanged (soft horizontal via defaults).

### Vertical facing (back/front sheets)

XML still uses only `direction="left"` / `direction="right"` sprite slots. When `WanderTarget.usesVerticalFacing` is true (`soft_vertical` or hard `vertical` movement, including vertical-pony + omitted inherit), those slots are treated as **back** / **front** at runtime:

| Slot | Meaning | Travel that selects it |
|------|---------|------------------------|
| `left` | Back (away from camera) | Moving **up** (Δy &lt; 0) |
| `right` | Front (toward camera) | Moving **down** (Δy &gt; 0) |

Hard-horizontal and `any` keep classic left/right by Δx. A **Both**-wander pony can mix Horizontal wander (L/R) and Vertical wander (back/front) actions. Effects still share left/right indices; effect editor chrome follows pony Wander (`vertical` → Back/Front).

```xml
<wander>both</wander>
<action name="trot"><!-- omitted movement = soft horizontal, L/R -->…</action>
<action name="climb">
  <movement>soft_vertical</movement>
  …
</action>
```

### Shared left/right (or back/front) sheets

An action or effect that uses the **same pixels** on both facings does not need two copies of the strip in XML. Omit `direction` (or use `direction="both"`) on `<image>` and `<timings>`:

```xml
<action name="sit">
  <image>…one strip…</image>
  <timings>10,10,10</timings>
  …
</action>
```

Directed `left` / `right` tags still override one side (bare image + `<image direction="right">` is valid). A file with only one directed image is still an error — missing the other side is not treated as share. On save, identical non-empty sides are written as one bare element. Runtime pins that sheet once; reversing travel does not restart the animation. Effects can share image/timings the same way; placement and centering stay per-facing.

This is not a flop: for opposite side views, keep `-mirror-facing` / **Mirror to right** (baked horizontal flip). `spritesfrom` remains an action-to-action alias, not a way to share one facing of the same action.

### Herd drain (mix shuffle / roster reload)

Wander (and World Flow) roster changes — mix shuffle, Load mix, checkbox edits, Reload herd — do not wipe the live herd. On-screen ponies are forced to leave with existing exit movers (`screen-out`, teleport-out, walk/fly to a gutter). The inactive pool does not refill. Incoming sprite pin/decode does **not** overlap that walk-off. When the stage is empty (or after **15 s**), the old herd unloads, then the new mix is decoded and spawned on an empty screen. Reload herd syncs/bumps library generation so every host drains once; the host that wrote the bump ignores the echo so the incoming herd is not drained a second time.

Drain leave picks the **fastest** leave-capable next-moving slot (uniform among ties) so the default gait bag cannot roll stroll/walk for the exit. In Wander, the destination is the **nearest allowed gutter** (left/right at current Y for horizontal/`any`; top/bottom at current X for vertical) rather than a coin-flip that can send a pony across the screen; a mid-walk is retargeted to that nearer gutter. World Flow ponies are already crossing to a gutter — drain does **not** flip them to the nearer edge (that U-turns an enter into a second leave); they keep the current crossing and only upgrade gait. Gait upgrades stay **on the same facing axis** (back/front vertical clips stay vertical; they are not swapped for a faster left/right trot). Incidental 1-in-8 scene exits still pick a random gutter. Tableau reloads still hold the posed scene until the incoming herd is ready.

### Drag to edge

Releasing a dragged pony within `30×scale` of any screen edge forces a leave (same pad on all four sides; corners pick the deeper margin). The fastest leave-capable next-moving clip whose facing axis matches that edge walks to that gutter (left/right at current Y, top/bottom at current X). `screen-out` / `teleport-out` vanish in place on any edge. If no clip matches the thrown axis, the fastest leave clip still exits via **its** nearest legal gutter (a vertical-only OC dragged to the left climbs off the nearer top/bottom; a horizontal-only OC dragged to the top walks off the nearer side) rather than sliding sideways on a back/front sheet. `any` movement matches left/right only. World Flow off-edge release still resumes the current crossing.

### Speed, aliases, and gaits

Custom ponies can handle discrete speeds in two ways:

1.  **Named aliases** (`<spritesfrom>`): Define one action with images, then create variants that reuse them with different speeds and next-action lists.
2.  **Load-time gait bag** (`<gaits>`): A single action expands into weighted speed variants (e.g. `0.5:1,0.7:3,1:1`) at load time.

### One-shot / transition actions

By default every action **loops**. Set `<loop>false</loop>` for clips that play once and then hand off to a successor from the next-action lists. The idle timer expiry is deferred until a one-shot finishes; the successor then gets a fresh wait so stay-or-go cannot immediately replace it with another next-waiting pick.

### The `none` / `-` token

Use **`none`** or **`-`** when a next-action list should be empty.
- A waiting clip with `moving=none` will not start travel when the timer expires.
- `screen-out` clips use `none` for both lists as they remove the pony from the scene.
- **Note**: Drag actions must always resolve to a real action. Start and/or Crossing must list at least one real action between them.

### Teleporting

Teleporting requires a pair of actions with special types `teleport-out` and `teleport-in`.
1.  The `teleport-out` action plays in place.
2.  The pony instantly moves to the destination.
3.  The `teleport-in` action plays at the new location.

**Scene enter / leave:** only the on-screen half of the pair runs. Entering with a teleport start plays `teleport-in` on-screen (skipping an off-screen `teleport-out`). Leaving via teleport plays `teleport-out` in place and then removes the pony (skipping an off-screen `teleport-in`). This avoids VFX bleeding in from just past the viewport edge. Mid-scene teleports still use the full out → jump → in chain.

Use `<anchory>` to ensure the body doesn't "jump" if the teleport VFX makes the sheet taller than standard poses.

### Stationary enter / exit

For characters that don't walk:
- `screen-in`: Use on **Start actions** to appear on-screen in place.
- `screen-out`: Use on **Next moving** to vanish in place (triggered by a 1-in-8 roll or drag-to-edge).

### Crossing actions

`<crossingactions>` is a pony-level bag parallel to `<startactions>`. Entries use the same `name:N` weighting. On spawn, the engine picks from the **combined** start + crossing bags (each expanded entry keeps equal weight).

- **Start pick**: off-screen enter for movers (left/right for horizontal/`any` bands; top/bottom for soft/hard vertical), then a 1-in-8 chance the first destination is also off-screen — the incidental “walk straight across” path.
- **Crossing pick**: force leave. Normal movers spawn in one gutter and target the **opposite** gutter (no SceneExit roll): horizontal bands use left↔right at the same feet Y; soft/hard vertical bands use top↔bottom at the same feet X. `teleport-out` / `screen-out` crossing entries play in place and leave.

Crossing entries must be leave movers (walk/fly, `teleport-out`, or `screen-out` — not `screen-in` / `teleport-in`). Transit-only clips listed here may use `waiting=none` / `moving=none`. A pony is valid with only crossing actions (no start list), or only start actions (empty crossing = legacy behaviour). Empty `<crossingactions>` is omitted on save.

A crossing-only pony (crossing bag, empty start) that is picked up mid-cross keeps the clip already playing when the drag successor is itself a crossing clip — the usual `<defaultdrag>walk</defaultdrag>`, including a walk-speed gait. Swapping would freeze that sheet as a walk-wait and drop the gutter. Release inside the screen continues the original exit; release on a matching edge walks that same clip to that gutter. A drag pose that is not in the crossing bag still shows while held, then the crossing clip resumes. Ponies that also have start actions keep the ordinary drag pose.

### Effects (spawned sprites)

Effects are Desktop Ponies–compatible prop/VFX sprites spawned when a named action starts. They are **not** a physics or projectile system: apparent motion (falling apples, shaking trees) belongs in the spritesheet. Placement aligns a point on the pony’s current draw bounds with a point on the effect image.

```xml
<effect name="Hurdle">
  <action>Hurdle</action>
  <action>Buck</action>
  <duration>0.6</duration>
  <repeatdelay>1.32</repeatdelay>
  <follow>false</follow>
  <noloop>false</noloop>
  <placementmode>bounds</placementmode>
  <placement direction="right">Right</placement>
  <centering direction="right">Top_Left</centering>
  <placement direction="left">Left</placement>
  <centering direction="left">Top_Right</centering>
  <image direction="left">…base64 PNG strip…</image>
  <timings direction="left">10,10</timings>
  <image direction="right">…</image>
  <timings direction="right">10,10</timings>
</effect>
```

| Field | Meaning |
|-------|---------|
| `action` | Trigger: when this action becomes current, the effect starts. Repeat the tag for additional named actions (not a `name:N` list). Each listed action’s `<gaits>` bag is included. A `spritesfrom` alias is not an implicit trigger of its owner — list it if it should fire. Switching between two triggers of the same effect still restarts `duration=0` instances (same as gait-bag handoff). |
| `duration` | Seconds to keep the instance. `0` = until the triggering action ends. Timed effects may outlive the action (e.g. a tree after a short buck) |
| `repeatdelay` | Seconds between additional spawns while the trigger action is still current. `0` / omitted = spawn once |
| `follow` | `true` = re-attach each frame; `false` = plant at spawn and stay |
| `layer` | `front` (default) = paint after the parent sprite; `back` = paint before it. Applies to follow effects and planted effects that still overlap the parent. Written only when `back`. |
| `noloop` | `true` = play the sheet once even if it would loop |
| `placementmode` | `bounds` (default) = Desktop Ponies AABB attach. `motion` = rotate Left/Right/Top/Bottom cells with travel so diagonal movers keep side attaches in the wake / lead. Idle and pure-horizontal travel match `bounds`. Written only when `motion`. |
| `placement` | Point on the **pony** image (`Top_Left` … `Bottom_Right`, or `Any` / `Any-Not_Center`) |
| `centering` | Point on the **effect** image (same 9-cell set; not `Any`) |

Defaults when omitted: `duration=0`, `repeatdelay=0`, `follow=false`, `noloop=false`, `layer=front`, `placementmode=bounds`, placement/centering `Center`. Duration and repeat delay must be in `[0, 300]`. Images and timings use the same Base64 strip + centisecond format as actions.

Runtime note: effect instances are scene-owned (they do not consume pony herd slots). Action change stops repeats and expires `duration=0` instances; pony leave/reset expires all of that pony’s effects. Draw order keeps the herd Y-sorted. Each pony is a group: back-layer follow and overlapping planted effects, then the sprite, then front-layer follow and overlapping planted (character VFX). Planted effects that no longer overlap Y-sort with the herd as world props; ponies in front still cover the group.

**Desktop Ponies import:** `Effect,*Name*,*Behavior*,*Right*,*Left*,*Duration*,*RepeatDelay*,*PlaceR*,*CenterR*,*PlaceL*,*CenterL*,*Follow*[,*NoLoop*]` lines map onto `<effect>` entries. Placement tokens are normalized to the canonical set above. Behaviors that are `Skip=True` are still imported when an Effect names them as its trigger. Behavior Allowed Moves map onto action `<movement>` (`Horizontal_Only` → `horizontal`, `Vertical_Only` → `vertical`, `All` / diagonals / `Horizontal_Vertical` → `any`); pony `<wander>` stays at the default `horizontal` (set it by hand for vertical-preferring OCs).
