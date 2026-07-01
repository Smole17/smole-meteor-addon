# SuperMiner Rewrite Design

> **Superseded by** `2026-07-01-superminer-sweep-mining-and-navigation-design.md`.
> The state-machine rewrite described here was implemented; the newer spec fixes
> its mining and navigation behavior. Restored from orphaned commit `2ff6a70`.

## Goal

Rewrite SuperMiner in place with a state machine architecture to fix all existing bugs: target flickering, pathfinding failures, stuck states, movement duplication, and rotation issues. Keep all settings backward-compatible.

## State Machine

### States

```java
enum MinerState {
    IDLE,       // No blocks to mine
    SCANNING,   // Finding and prioritizing blocks
    MINING,     // Actively breaking a target block
    WALKING,    // Moving to a block via pathfinder or simple movement
    RETURNING   // Walking back to mining area
}
```

### Transitions

| From | To | Condition |
|------|----|-----------|
| IDLE | SCANNING | On activate, or periodic rescan finds blocks |
| SCANNING | MINING | Found reachable block within range |
| SCANNING | WALKING | Blocks exist but none reachable from current position |
| SCANNING | IDLE | No blocks found in area or scan range |
| MINING | SCANNING | Block broken (air), unreachable, or stuck timeout |
| WALKING | SCANNING | Arrived at destination, or stuck timeout |
| Any | RETURNING | Player outside mining area + returnToArea enabled + no reachable blocks |
| RETURNING | SCANNING | Player back inside mining area |

### State Entry/Exit

Each state transition:
1. Calls `exitState(oldState)` - releases keys, resets sub-state
2. Calls `enterState(newState)` - initializes state-specific vars

## Components

### 1. Block Scanner

- Runs every 10 ticks (configurable via constant), not every tick
- Populates `blocksToMine` list with valid blocks
- Applies area bounds, layer bounds, whitelist/blacklist filters
- Sorts by distance with jump penalty when `allowJump` is off
- Same scanning logic as current, just decoupled from tick

### 2. Target Manager

Committed targeting - prevents flickering:

- `targetBlock` - the block we're committed to mining
- `targetLockTicks` - how long we've been on this target
- `MAX_TARGET_TICKS = 100` - force switch after 5 seconds

Rules:
1. Once a target is set, keep it until: block is air, block is unreachable, or timeout
2. When target breaks, immediately pick next closest reachable block
3. Track `nextTarget` for smooth transitions and render preview

### 3. Unified Movement Controller

Single `moveToward(BlockPos target)` method replacing 3 duplicated methods:

```
moveToward(target):
  1. Calculate yaw to target
  2. Smooth turn toward target
  3. If not facing target (>60 deg off): just turn, don't walk
  4. If obstacle in front:
     a. Try strafe left/right
     b. If both blocked, back up
  5. Else: walk forward
  6. Jump only if allowJump AND (obstacle at feet level with air above)
  7. Sprint if allowSprint AND far enough AND moving forward
  8. Apply sneak if useSneak enabled
```

### 4. State-Dependent Rotation

| State | Rotation Behavior |
|-------|-------------------|
| IDLE | No rotation changes |
| SCANNING | No rotation changes |
| MINING | Pattern rotation (ellipse, etc.) around target block |
| WALKING | Direct rotation toward movement destination |
| RETURNING | Direct rotation toward area center / return target |

During MINING, client yaw/pitch are set to server values (so Minecraft mines the right block). During WALKING/RETURNING, rotation is applied to move the player toward the destination.

### 5. Mining Action

Same hold/click logic, cleaned up:

- **Hold mode**: Keep attack key pressed. Optional periodic release/re-press (holdReset).
- **Click mode**: Increment `timesPressed` + set pressed per tick.

Only active in MINING state. Attack key released on state exit.

### 6. Pathfinding Integration

- Only calculates paths in WALKING and RETURNING states
- Exponential backoff on failures: cooldown doubles each failure (10 -> 20 -> 40 ticks)
- After 3 failures, falls back to simple movement via `moveToward()`
- Resets failure count when target changes or path succeeds
- `PathExecutor.tick()` called only in WALKING/RETURNING states

## Tick Flow

```
onTick:
  1. Guard checks (null player, creative mode, pickaxe check)
  2. Periodic block scan (every 10 ticks)
  3. Check RETURNING priority (outside area? no reachable blocks?)
  4. State-specific tick:
     - IDLE: check if blocks appeared -> SCANNING
     - SCANNING: find target -> MINING or WALKING
     - MINING: handle rotation + attack key + check block status
     - WALKING: handle pathfinding/movement + check if block now reachable
     - RETURNING: handle pathfinding/movement + check if back in area
  5. Update render state (currentTarget, nextTarget)
```

## Files Changed

- `SuperMiner.java` - full rewrite of logic, same settings
- `superminer/MinerState.java` - new enum (or inner enum)

## Files Unchanged

- All pattern classes (EllipsePattern, etc.)
- PatternType, MineMode, ListMode enums
- PathExecutor, AStarPathfinder, PathNode, MovementHelper
- All mixin classes
- SmoleAddon.java

## Settings

All existing settings kept with identical names, types, and defaults. No new user-facing settings added.
