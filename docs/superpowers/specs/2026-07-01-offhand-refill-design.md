# OffhandRefill — design

**Date:** 2026-07-01
**Status:** Approved (pending implementation plan)

## Goal

A Smole-addon module that automatically keeps a user-specified item in the
off-hand (second hand) by topping it up from the inventory.

## Registration

- New module class `ru.smole.addon.feature.OffhandRefill` extending
  `meteordevelopment.meteorclient.systems.modules.Module`.
- Constructor: `super(SmoleAddon.CATEGORY, "offhand-refill", "Automatically refills a chosen item into the off-hand from the inventory.")`.
- Registered by appending `Modules.get().add(new OffhandRefill());` to
  `SmoleAddon.onInitialize()`.

## Settings

Single default `SettingGroup` (`settings.getDefaultGroup()`).

| Name | Type | Default | Range | Description |
|---|---|---|---|---|
| `item` | `ItemSetting` | `Items.AIR` | any item | Item to keep in the off-hand. While `AIR`, the module does nothing. |
| `min-count` | `IntSetting` | `1` | min `1`, sliderMax `64` | Refill while the off-hand holds fewer than this many of the item. |
| `delay` | `IntSetting` | `4` | min `0`, sliderMax `20` | Ticks to wait between refill attempts (avoids click spam and lets the server sync). |

## Behavior

Reacts to `TickEvent.Post` via `@EventHandler`:

1. **Cooldown.** If the internal tick timer `> 0`, decrement it and return.
2. **Target.** `Item target = item.get();` if `target == Items.AIR`, return.
3. **Container safety.** If `mc.player.currentScreenHandler != mc.player.playerScreenHandler`, return. The module therefore runs during normal gameplay and while the player's own inventory (E) is open, but is skipped while a foreign container (chest/shop/menu) is open — the off-hand slot is not part of that screen handler, and forcing a click there could disturb a container slot.
4. **Decide.** Read `ItemStack off = mc.player.getOffHandStack();`. Refill is needed when the off-hand item is not `target` (empty or wrong item) **or** its count is below `min-count`.
5. If no refill needed, return.
6. **Source & move.** `FindItemResult res = InvUtils.find(s -> s.getItem() == target);` if `res.found() && !res.isOffhand()`, run `InvUtils.move().from(res.slot()).toOffhand();` and set the timer to `delay`.

`onActivate()` resets the timer to `0`.

An optional `getInfoString()` returns the selected item's name for the module list; it returns `null` when `item` is `AIR`.

## Pure logic (unit-testable)

Extract the refill decision into a static helper with no Minecraft-registry
references, so tests need no registry bootstrap:

```java
static boolean shouldRefill(boolean offhandHasTarget, int offhandCount, int minCount) {
    if (!offhandHasTarget) return true; // empty or wrong item
    return offhandCount < minCount;
}
```

The module computes `offhandHasTarget = !off.isEmpty() && off.getItem() == target`
and `offhandCount = off.getCount()` before calling the helper. (The `AIR`
guard lives in the module, not the helper.)

## Testing

`src/test/java/ru/smole/addon/feature/OffhandRefillTest.java` (JUnit 5), covering
`shouldRefill`:

- empty off-hand (`offhandHasTarget=false`) → refill.
- wrong item (`offhandHasTarget=false`) → refill.
- correct item but `count < minCount` → refill.
- correct item and `count >= minCount` → no refill.
- boundary `count == minCount` → no refill.

## Known limitations

- No refill while a foreign container GUI is open (see Behavior step 3). This
  mirrors Meteor's built-in `Offhand`/`AutoTotem` modules and is a
  Minecraft/Meteor constraint, not a bug.

## Out of scope (YAGNI)

- Multiple/prioritized items (single `ItemSetting` only).
- Refilling into a container's off-hand equivalent.
- Anti-break / durability filtering.
