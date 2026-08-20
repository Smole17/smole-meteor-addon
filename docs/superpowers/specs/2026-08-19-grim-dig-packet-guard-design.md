# Digging packets GrimAC reads as "breaking air" — 2026-08-19

## The report

```
[20:38:32 INFO]: Grim » NeSmole failed AirLiquidBreak (x49) block=air, type=FINISHED_DIGGING
[20:38:38 INFO]: Grim » NeSmole failed AirLiquidBreak (x54) block=air, type=FINISHED_DIGGING
...
[20:39:36 INFO]: Grim » NeSmole failed AirLiquidBreak (x79) block=air, type=FINISHED_DIGGING
```

Five violations per alert (the server's alert interval), roughly one violation a
second while mining. Attributed to SuperMiner by the reporter.

## What Grim is actually checking

`GrimAnticheat/Grim@9eaf917`,
`common/src/main/java/ac/grim/grimac/events/packets/CheckManagerListener.java`:

```java
final BlockBreak blockBreak = new BlockBreak(..., player.compensatedWorld.getBlock(packet.getBlockPosition()));
player.checkManager.onBlockBreak(blockBreak);          // <- AirLiquidBreak runs here
...
if (action == FINISHED_DIGGING && isBreakable(blockBreak.block.getType())) {
    player.compensatedWorld.updateBlock(pos, 0);        // air
}
if (action == START_DIGGING) {
    double damage = BlockBreakSpeed.getBlockDamage(player, blockBreak.block);
    if (damage >= 1) player.compensatedWorld.updateBlock(pos, 0);   // air, on the START
}
```

and `checks/impl/breaking/AirLiquidBreak.java` flags when that block `isAir()`.

Two packet shapes therefore flag every single time, independently of the world:

1. **A repeated finish.** The first `FINISHED_DIGGING` empties the position in
   Grim's copy; every later one at that position is a break aimed at air.
2. **A start/finish pair on a block the tool one-shots.** The start alone empties
   the position, so the finish behind it is aimed at air. Vanilla never emits
   this pair — `MultiPlayerGameMode.startDestroyBlock` destroys outright when
   `getDestroyProgress(...) >= 1.0F` and sends the start on its own, and the
   `continueDestroyBlock` path cannot reach `destroyProgress >= 1` in the same
   tick it started (verified against the 26.2 bytecode).

## Where this client produced them

- `mixin/network/ClientPlayerInteractionManagerMixin` — BetterMine's neighbour
  burst sent `START` + `STOP` for every extra block, filtered on
  `breakingDelta >= 1.0F`, i.e. exactly shape 2, once per extra block.
- `feature/SmoleInstaMine` — re-sent `STOP_DESTROY_BLOCK` at the last
  `StartBreakingBlockEvent` position every `delay` ticks (default 0) whether or
  not anything was still there: shape 1, twenty times a second.
- `feature/SuperNuker` with `include-air` — raw action packets over a region,
  air included.
- Meteor's own `SpeedMine` instamine writes shape 2 as well
  (`MultiPlayerGameModeMixin.onStartDestroyBlock`, `destroyProgress > 0.5f`).

SuperMiner itself writes no digging packets — it drives the vanilla attack key —
and its sweep traffic (start / abort+start churn / finish) is clean. It was
named in the report because it was what was running, not what was sending.

## The fix

`ru.smole.addon.protocol`:

- `BreakPacketGuard` — pure, stateful, mirrors the "what does the server think is
  at this position" half of Grim's model. Drops only packets the server would
  have discarded anyway: liquids, hitboxless blocks, a finish on an unbreakable
  block, a packet aimed at air outside a prediction, a repeat finish, a finish
  behind a one-shot start, a same-tick start/finish pair, and any dig sent with a
  piercing weapon in hand (Grim's 1.21.11+ clause).
- `DigPacketFilter` — installs it on `PacketEvent.Send` at `EventPriority.LOWEST`,
  keyed off `BlockStatePredictionHandler.isPredicting()` to tell vanilla's own
  break flow (which has already emptied the position client-side) from a module
  writing a raw packet. Not a module: five emitters, none of which can see what
  the others already told the server.

Plus the two emitters fixed at source (BetterMine's finish removed and its burst
moved after the prediction; SmoleInstaMine's target parked when the block goes).

## Tests

`src/test/java/ru/smole/addon/protocol/grim/` is a port of Grim's breaking checks
— `AirLiquidBreak`, `WrongBreak`, `InvalidBreak`, `PositionBreakB`, `MultiBreak`,
`NoSwingBreak`, `FastBreak`'s delay half, and the `handleDigging` world model,
including `Check.flag()` returning false for `experimental` checks a stock server
leaves off. `GrimBreakingChecksTest` holds the port to Grim's source;
`DigStreamTest` runs each emitter's wire traffic through it, before and after the
guard, and reproduces the reported alert line exactly.

Not ported: `FarBreak`, `RotationBreak`, `PositionBreakA`. All three are
ray-trace/eye-position checks that cannot be decided from a packet stream; the
aim controller's own tests cover that ground.

## Left open

The reported alerts continued for about a minute after SuperMiner was toggled off
(client log, 20:38:21), with BetterMine, SpeedMine and SmoleInstaMine all
inactive in the saved Meteor config. That points at a second cause this build
does not address: Grim computing `getBlockDamage(...) >= 1` where the client does
not — a Haste or attribute desync would do it, and the server hands out
"Слиток Спешки" — after which the client's ordinary slow break sends a finish
into a position Grim has already emptied.

If the flag survives this build, that is the remaining hypothesis, and the drop
counters tell the two apart: `[dig-guard] dropped ...` lines in the client log
mean packets of ours were still being written; silence there means the pairs are
legitimate client-side and the disagreement is upstream of the packet.
