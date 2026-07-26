# SuperMiner — regex chat keywords

**Date:** 2026-07-26
**Status:** design approved, not implemented

## Problem

`chat-keywords` (Webhook group, `WebhookSettings`) is matched with a case-insensitive
`String.contains` in `ChatWatch.isAboutMe`. A substring cannot express what an operator
actually wants to be woken up for: a whole word (`ban`, not `banner`), a line that starts
with a staff tag (`[Admin]`), or one of several spellings in a single entry.

## Decision

**Every entry is a regular expression.** No `re:` prefix, no per-list toggle — the format
is regex from the start. Plain words keep working because a plain word is a valid regex
that finds itself as a substring.

The cost is deliberate and accepted: entries containing regex metacharacters change
meaning. `[VIP]` becomes a character class matching `V`, `I` or `P`; `what?` becomes
`wha` followed by an optional `t`. Existing configurations with such entries must be
rewritten by the operator. The setting description carries this warning.

## Matching semantics

| Aspect | Choice | Why |
| --- | --- | --- |
| Match kind | `Matcher.find()` | Partial match — preserves today's substring behaviour for plain words. `matches()` would require every entry to be anchored to the whole line. |
| Case | `CASE_INSENSITIVE \| UNICODE_CASE` compiled into the pattern | Servers do not agree on case. `UNICODE_CASE` because chat is routinely Cyrillic and the ASCII-only default would not fold it. |
| Input | The raw line | Not the lowercased line. Folding is the pattern's job now; pre-lowercasing would silently break `[A-Z]` and friends. |
| Blank entries | Skipped | Unchanged: an empty pattern matches every line, which would alert on all chat. |

Self-name matching is **not** affected. `selfName` is a player name, not a pattern: it
stays a literal lowercased `contains`, and the leading-`<Name>` own-message rejection is
untouched.

## Components

### `ChatKeywords` — `ru.smole.addon.feature.superminer.webhook`

```java
public final class ChatKeywords {
    public static final ChatKeywords NONE;
    public static ChatKeywords of(List<String> sources);   // compiles
    public ChatKeywords updatedFor(List<String> sources);  // this, when the content is unchanged
    public boolean matches(String line);
}
```

Compilation happens when the list changes, not per chat line. Chat is spammy; a
`Pattern.compile` per entry per line is work the feature does not need to do.

The instance stores `List.copyOf(sources)`. This is load-bearing, not hygiene:
`StringListSetting.load()` mutates the *same* list instance in place (`get().clear()`
then `get().add(...)`), so a cache holding the setting's own list reference would compare
equal to itself forever and never pick up a config loaded from disk.

`updatedFor` returns `this` when the new sources equal the stored copy, so the common
case — an unchanged list, once per received chat line — costs one `List.equals` over
short strings and no allocation.

### `WebhookSettings`

`chatKeywords()` returns `ChatKeywords` instead of `List<String>`:

```java
private ChatKeywords keywords = ChatKeywords.NONE;

public ChatKeywords chatKeywords() {
    keywords = keywords.updatedFor(chatKeywords.get());
    return keywords;
}
```

Deliberately **not** wired through the setting's `onChanged` callback. `AutoGGTrigger`
takes that route and calls `Pattern.compile` inside the callback, where a syntax error
throws straight into Meteor's GUI and config-load paths. Recompiling on read keeps every
failure inside our own code.

The setting description is rewritten to state: entries are Java regular expressions,
matched case-insensitively anywhere in the line, and characters such as `[ ] ( ) ? * .`
are now syntax rather than literal text.

### `ChatWatch`

`isAboutMe(String line, String selfName, ChatKeywords keywords)` — the `List<String>`
parameter is replaced outright rather than overloaded. There is one call site
(`SuperMiner.onReceiveMessage`), and an overload taking a raw list would be an open
invitation to compile per line.

## Invalid patterns

`ChatKeywords.of` catches `PatternSyntaxException` per entry and compiles that entry as a
literal via `Pattern.quote`, logging one warning naming the entry and the syntax error.
Case folding survives quoting, so the literal fallback still matches in any case.

The warning goes to a logger `ChatKeywords` declares itself, not to `SmoleAddon.LOG`:
that field shares a class with `CATEGORY`, whose initialiser needs a bootstrapped
Minecraft registry, so a unit test touching it would fail on class initialisation.
`WebhookNotifier` already carries a dedicated logger for exactly this reason.

Silently dropping a bad entry is the wrong failure: the whole point of chat keywords is
to not miss a staff member talking to you, and a typo would turn the alert off without
telling anyone. Falling back to the literal text keeps the alert firing for the plain
reading of what the operator typed. Log volume is not a concern — compilation only runs
when the list changes.

## Known limitation

A pathological pattern (`(a+)+$` and relatives) can stall the client thread on a long
chat line through catastrophic backtracking. No guard is implemented: the pattern is the
operator's own, written in their own client, so the blast radius is a client they control.
A timeout would mean matching off-thread or with an interruptible `CharSequence`, which is
more machinery than the risk justifies.

## Tests

`ChatKeywordsTest`:

- a regex entry matches (`\bban(ned)?\b` hits `banned`, misses `banner`)
- a plain word still matches as a substring
- case folds, Latin and Cyrillic
- `^` and `$` anchor against the whole line
- an invalid pattern falls back to literal text and still matches
- blank and `null` entries are skipped
- an empty list matches nothing
- `updatedFor` returns the same instance for equal content, a new one for changed content
- `updatedFor` picks up a change made by mutating the caller's list in place

`ChatWatchTest`: the four `isAboutMe(..., List.of(...))` call sites move to
`ChatKeywords.of(...)`; regex cases added alongside the existing keyword cases.
