# SuperMiner: the player-nearby failsafe ignores Meteor friends

**Date:** 2026-08-06
**Status:** design approved, implementation pending
**Field report:** «Добавь игнорирование friends из метеора при failsafe player»

## What is being added

A `failsafe-ignore-friends` toggle, on by default. While it is on, a player in
Meteor's friends list does not count toward `failsafe-player-nearby`: they are
dropped before the dwell clock ever sees them, so a friend can stand on the miner
indefinitely without arming anything.

The proximity detector exists to catch somebody *watching*. A friend standing in the
shared mine is the one nearby player who is not that, and today they trip it exactly
like staff would. The operator already keeps that list — Meteor's friends system is
addon-wide, and `RightAura` reads it for the same "not a stranger" judgement.

## Decisions taken with the user

| Question | Decision |
|---|---|
| Unconditional, or a toggle? | **A toggle**, `failsafe-ignore-friends`, default on. The first answer was unconditional — in the spirit of the 2026-08-03 settings collapse — and was revised: Meteor's friends list is shared with combat modules, so an operator may well have people on it whom they still want the alarm to see. |
| Match by name or by UUID? | **Whatever Meteor matches by**, which is the *name* — see the caveat below. |
| Does the chat-mention failsafe get the same exemption? | **No.** `onChatMention` receives only the matched line, never the author; exempting friends there is sender parsing, and it is not what was asked for. |
| Where does the filter live? | **In `SuperMinerFailsafe.checkProximity`**, the Minecraft-facing half. `ProximityProbe` is documented as pure precisely so the entity list and the distance test stay on the other side of the boundary; the friend test is one more predicate on that same list. |

## Architecture

### `MinerSettings.failsafeIgnoreFriends` — new

A `BoolSetting` in `sgFailsafe`, declared and registered immediately after
`failsafeProximityCheck` so it reads as a rider on the check it modifies.

```java
failsafeIgnoreFriends = sgFailsafe.add(new BoolSetting.Builder()
    .name("failsafe-ignore-friends")
    .defaultValue(true)
    .visible(() -> failsafe.get() && failsafeProximityCheck.get())
    .build()
);
```

The visibility predicate is deliberately stricter than the `.visible(failsafe::get)`
every other row in the group uses. Those rows are independent detectors; this one is
a modifier on a single detector that is **off by default**, so showing it while
`failsafe-player-nearby` is off would advertise a knob that changes nothing.

The description states the name-matching caveat, because that is where an operator
would look for it.

### `SuperMinerFailsafe.Config.ignoreFriends` — new field

Added directly after `proximityCheck`, keeping the flag adjacent to the check it
qualifies, plus the corresponding line in `SuperMiner.failsafeConfig()`. `Config` is
a positional record with twenty-odd components, so this is only safe because no test
constructs one — verified: the sole test that even names `SuperMinerFailsafe`
(`ChatNoisePolicyTest`) mentions it in a comment.

### `SuperMinerFailsafe.checkProximity` — one predicate

```java
if (other == self) continue;
if (other.squaredDistanceTo(self) > radiusSq) continue;
// Cheap test first: getPlayers() is every player on the server, while isFriend
// is a linear scan of the friends list with a string compare per entry. Only
// the handful actually inside the 4-block radius pay for it.
if (cfg.ignoreFriends() && Friends.get().isFriend(other)) continue;
nearby.add(other.getId());
```

Ordering is load-bearing, not stylistic: the distance test must gate the friends
lookup, not the reverse.

`isFriend` is used rather than `RightAura`'s `shouldAttack` — the same call with the
sense flipped — because the question being asked here is "is this person a friend",
and the double negative in `!shouldAttack` would read as combat logic in a detector
that has nothing to do with combat.

## What deliberately does not change

**`ProximityProbe` is untouched.** Its `tick` opens with
`firstSeenMs.keySet().retainAll(present)`, and that one line already gives the
feature its whole state story for free:

- a player added to the friends list mid-dwell drops out of the supplied list, is
  evicted, and their accumulated seconds are discarded;
- turning the toggle off starts a friend's dwell from zero rather than crediting
  time they spent exempt;
- a crowd of nothing but friends yields an empty list, which resets everyone — the
  same path as an empty mine.

None of that needs new code, and all of it follows from the eviction rule the probe
already documents and tests.

## Testing

**No new unit test, as a decision rather than an omission.** The filter lives in the
class whose own javadoc calls it "deliberately only plumbing"; it cannot be
instantiated without a `MinecraftClient`, and the only pure fragment inside it —
`!isFriend` — is a tautology that a test would restate rather than check. The
behaviour the filter leans on, continuous dwell and eviction on absence, is already
covered by `ProximityProbeTest`.

Verification is `./gradlew build` (the existing suite must stay green, since `Config`
gained a component) and an in-game check: with `failsafe-player-nearby` on, a friend
standing on the miner past the 6-second hold must not trip it, and a non-friend
beside them still must.

## Caveat: Meteor matches friends by name

`Friends.get(PlayerEntity)` resolves through `get(player.getName().getString())` —
the name string, not the UUID. On a server with nick or disguise plugins, a stranger
wearing a friend's name inherits the exemption.

This is adopted rather than worked around. The operator's mental model is "who is in
my Meteor friends list", and a UUID-based reimplementation here would silently
disagree with the list Meteor itself shows them — a worse failure than the one it
would prevent. An operator on such a server has `failsafe-ignore-friends` to turn
off, which is one of the reasons the toggle exists.
