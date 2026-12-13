# Arena AI — Real-time Strategy Assistant

## Goal
Extend the existing Android app from hand recognition and command execution into a real-time match assistant. The first release is advisory: it observes the match and recommends a card and deployment region. Automatic placement remains a separately gated capability.

## Existing code discovered
- capture/ScreenCaptureService.kt provides MediaProjection frames.
- detection/HandDetector.kt scans the player's four hand slots plus next-card slot at about 5 FPS.
- detection/CardClassifier.kt classifies card crops against the loaded deck. This is hand recognition, not battlefield troop detection.
- util/Coordinates.kt contains screen-relative card-slot and arena-zone coordinates.
- strategy/OpusCoach.kt already creates a deck-specific playbook with a defense table and placement defaults.
- overlay/OverlayManager.kt is the existing floating HUD integration point.
- The README currently lists elixir tracking as unsupported.

Important distinction: current capture uses Android MediaProjection. Capturing a Windows BlueStacks desktop session is a separate integration path (desktop capture/ADB bridge); it must not be assumed to work just because Android screen capture exists.

## Target architecture
ScreenCaptureService
  -> Frame normalizer and match-state gate
  -> ArenaObjectDetector -> temporal tracker -> opponent card/event history
  -> HandDetector -> available player cards
  -> ElixirReader -> temporal estimator -> player/opponent elixir ranges
  -> MatchClock and tower/arena state
  -> BattleState snapshot
  -> Counter and Placement Engine
  -> confidence/safety gate
  -> OverlayManager HUD

Keep vision on-device where possible. Cloud reasoning is optional and secondary; live recommendations need a deterministic local fallback and must not block on network latency.

## Feature requirements

### 1. Opponent card recognition
Build a battlefield object detector; do not reuse the hand classifier as if it were an arena detector.
- Detect troop/building/spell evidence in the arena crop, with bounding boxes, class, confidence, and frame timestamp.
- Track detections across adjacent frames so one troop is not counted repeatedly.
- Convert an observation into a card-play event only after temporal confirmation.
- Handle mirrored/rotated sprites, effects, overlapping troops, spell animations, and partial occlusion.
- Keep an unknown result when confidence is insufficient; never invent a card identity.
- Store card key, estimated elixir cost, lane/region, timestamp, confidence, and evidence source.
- Maintain opponent card cycle and cards seen this match.

A model trained for object detection (bounding boxes) is required for battlefield units. The current 103-class card-art classifier recognizes card artwork in the player's hand and is not a substitute.

### 2. Elixir estimation
- Maintain a range (minimum/maximum) rather than pretending every estimate is exact.
- Apply correct regeneration for the current match phase and double/triple elixir.
- Subtract cost only for confirmed opponent plays; account for uncertainty when a play is ambiguous.
- Reconcile estimates against visible elixir-bar readings when reliable.
- Smooth readings over multiple frames and reject impossible jumps.
- Track player and opponent elixir separately.
- Display confidence and mark stale estimates rather than silently showing a false exact value.

### 3. Counter recommendation engine
Input is an immutable BattleState snapshot containing player hand/next card, player elixir, opponent elixir range, confirmed enemy units and positions, opponent card history, tower health/lane pressure, match phase, and current deck.

Recommendation pipeline:
1. Identify immediate threats (win-condition units, support troops, swarm, air, building-targeting units).
2. Filter counters to cards actually in hand and affordable now (or soon, if timing permits).
3. Score candidates using matchup effectiveness, target compatibility, splash/single-target damage, air/ground capability, range, survivability, spell value, elixir trade, and synergy with surviving friendly troops.
4. Penalize overcommitment and recommendations that expose the opposite lane.
5. Return the best option plus one alternative, a short reason, and confidence.
6. If no safe counter exists, recommend damage minimization or explicitly say “no reliable counter in hand”.

Use a local rules/data table for known card mechanics and matchup priors. The deck-specific playbook from OpusCoach can add strategy context, but an LLM must not be the sole source of live tactical decisions.

### 4. Placement engine
- Represent the arena as normalized coordinates (0..1) and named tactical regions.
- Convert detected enemy positions and lane into candidate deployment points.
- Score placements for pull/kiting value, tower activation risk, splash spacing, spell exposure, range, and travel time.
- Respect card-specific placement constraints (building, melee, ranged, spell, air-targeting).
- Map the selected normalized point to existing Coordinates only at the final UI/action boundary.
- Show a highlighted region/marker and concise instruction; do not tap automatically in advisory mode.

### 5. Overlay and user experience
Extend OverlayManager with a compact recommendation panel:
- enemy card and confidence;
- recommended counter card;
- deployment region;
- player elixir and opponent elixir range;
- one-line explanation;
- freshness indicator (live / uncertain / stale).

The overlay must not cover the player's hand or critical arena areas. Add settings for recommendation-only mode, sound/vibration, confidence threshold, and optional automatic execution. Default to recommendation-only.

### 6. Match memory and learning
For each match, record timestamped observations and outcomes locally:
- detected card events and confidence;
- elixir estimates and uncertainty;
- recommendation, chosen action, and placement;
- whether the defense succeeded (only when outcome can be measured reliably).

Use match logs to evaluate detector precision and recommendation quality. Do not label an action successful solely because a troop disappeared; it may have been defeated, expired, or moved out of view.

## Suggested implementation sequence

### Phase A — reliable state and event foundation
- Define BattleState, CardPlayEvent, TrackedUnit, ElixirEstimate, and Recommendation data models.
- Add temporal deduplication/event tracking.
- Add unit tests for event deduplication, card-cycle history, elixir regeneration, and uncertainty.

### Phase B — battlefield vision
- Add a true arena object-detection model and label map.
- Build crop/resize/coordinate transforms for actual captured frame dimensions.
- Validate against recorded match frames at target phone resolution.
- Measure precision/recall per card and false event rate before enabling recommendations.

### Phase C — elixir
- Add bar reader plus time/event-based estimator.
- Add double/triple elixir phase handling.
- Test no-play regeneration, single play, ambiguous detection, and phase transitions.

### Phase D — local strategy and placement
- Add deterministic counter scoring and placement scoring.
- Start with a curated set of common win conditions and expand only after validation.
- Use the deck playbook as supporting context, not a replacement for verified state.

### Phase E — HUD and match history
- Add recommendation UI and confidence labels.
- Add match logs and a simple post-match diagnostic summary.
- Run advisory-only tests before considering optional tap execution.

### Phase F — BlueStacks desktop bridge (only if desktop emulator support is required)
- Android MediaProjection does not capture the Windows desktop by itself.
- Add a separate desktop capture/ADB integration and normalize its frames to the same vision input contract.
- Keep strategy and recommendation models shared between phone and emulator paths.

## Acceptance criteria
- Repeated frames of one troop create one opponent card event, not multiple elixir deductions.
- Low-confidence detections are shown as uncertain and do not trigger confident counter recommendations.
- Elixir never jumps to an impossible value from a single bad frame.
- Recommendations only use cards confirmed in the player's current hand.
- Placement output is inside the player's legal deployment area for troop/building cards.
- HUD remains readable and does not obscure the hand.
- Existing voice/hand features continue when the new detector is unavailable.
- No claim of model accuracy or strategic improvement is made until measured on held-out match footage.

## Immediate next engineering task
Implement Phase A data models and deterministic event/elixir unit tests first. This creates a testable state contract before adding a new vision model and avoids repeating false-positive/double-counting problems in elixir tracking.
