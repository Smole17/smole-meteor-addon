# SuperMiner Chat Keyword Regex Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every entry in SuperMiner's `chat-keywords` setting is compiled as a Java regular expression instead of being matched as a plain substring.

**Architecture:** A new immutable `ChatKeywords` value type owns compilation, matching and the recompile-on-change cache. `ChatWatch.isAboutMe` takes it instead of a `List<String>`, and `WebhookSettings.chatKeywords()` returns it, recompiling only when the setting's content actually changes. Self-name matching is untouched.

**Tech Stack:** Java 21, `java.util.regex`, JUnit 5, log4j-api, Meteor Client settings.

**Spec:** `docs/superpowers/specs/2026-07-26-superminer-chat-keyword-regex-design.md`

## Global Constraints

- **Build with JDK 21.** The machine's default `java` is JDK 25 and the project's Lombok 1.18.30 fails its annotation processor on it. Every Gradle command in this plan therefore carries `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"`. Run the commands exactly as written.
- **No `SmoleAddon.LOG` in unit-tested classes.** That field shares a class with `CATEGORY`, whose initialiser needs a bootstrapped Minecraft registry; referencing it from a plain JUnit test fails on class initialisation. Declare a class-local `LogManager.getLogger(X.class)`, as `WebhookNotifier.java:35-39` already does.
- **Regex flags are always `Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE`.** Servers do not agree on case, and chat is routinely Cyrillic, which the ASCII-only default would not fold.
- **Matching is `Matcher.find()` against the raw line** — partial match, never `matches()`, never a pre-lowercased haystack.
- Test method names are lowercase snake_case sentences, matching every existing test in `src/test/java/ru/smole/addon/feature/superminer/webhook/`.

---

### Task 1: `ChatKeywords` — compilation, matching, recompile cache

The whole regex unit, testable without Minecraft on the classpath.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/ChatKeywords.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/ChatKeywordsTest.java`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces:
  - `public static final ChatKeywords ChatKeywords.NONE`
  - `public static ChatKeywords ChatKeywords.of(List<String> sources)`
  - `public ChatKeywords updatedFor(List<String> sources)`
  - `public boolean matches(String line)`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/ChatKeywordsTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatKeywordsTest {

    // === matching ==========================================================

    @Test
    void a_regex_entry_matches_as_a_regex() {
        ChatKeywords k = ChatKeywords.of(List.of("\\bban(ned)?\\b"));
        assertTrue(k.matches("You have been banned"));
    }

    @Test
    void a_word_boundary_keeps_a_longer_word_from_firing() {
        // The reason this feature exists: "ban" must not alert on "banner".
        ChatKeywords k = ChatKeywords.of(List.of("\\bban(ned)?\\b"));
        assertFalse(k.matches("<Bob> selling a nice banner"));
    }

    @Test
    void a_plain_word_still_matches_as_a_substring() {
        // Every pre-regex configuration is a list of plain words. They must keep working.
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertTrue(k.matches("You have been banned"));
    }

    @Test
    void matching_ignores_case() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertTrue(k.matches("BANNED"));
    }

    @Test
    void matching_ignores_case_in_cyrillic_too() {
        // UNICODE_CASE: the ASCII-only default would not fold these.
        ChatKeywords k = ChatKeywords.of(List.of("бан"));
        assertTrue(k.matches("ты БАН получил"));
    }

    @Test
    void anchors_apply_to_the_whole_line() {
        ChatKeywords k = ChatKeywords.of(List.of("^\\[Admin\\]"));
        assertTrue(k.matches("[Admin] hey"));
        assertFalse(k.matches("<Bob> [Admin] hey"));
    }

    @Test
    void any_one_entry_matching_is_enough() {
        ChatKeywords k = ChatKeywords.of(List.of("staff", "^\\[Admin\\]"));
        assertTrue(k.matches("a staff member is watching"));
    }

    @Test
    void an_unrelated_line_does_not_match() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertFalse(k.matches("<Bob> selling diamonds"));
    }

    @Test
    void an_empty_list_matches_nothing() {
        assertFalse(ChatKeywords.of(List.of()).matches("anything at all"));
        assertFalse(ChatKeywords.NONE.matches("anything at all"));
    }

    @Test
    void a_null_or_blank_line_never_matches() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertFalse(k.matches(null));
        assertFalse(k.matches(""));
    }

    // === bad input =========================================================

    @Test
    void an_invalid_pattern_falls_back_to_literal_text() {
        // Dropping it would silently turn the alert off, which is the one failure
        // this feature must not have.
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertTrue(k.matches("say (unclosed now"));
    }

    @Test
    void the_literal_fallback_still_ignores_case() {
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertTrue(k.matches("say (UNCLOSED now"));
    }

    @Test
    void the_literal_fallback_is_not_reinterpreted_as_a_regex() {
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertFalse(k.matches("say unclosed now"));
    }

    @Test
    void one_invalid_entry_does_not_disable_the_valid_ones() {
        ChatKeywords k = ChatKeywords.of(Arrays.asList("(unclosed", "staff"));
        assertTrue(k.matches("a staff member is watching"));
    }

    @Test
    void blank_and_null_entries_are_skipped_rather_than_matching_everything() {
        ChatKeywords k = ChatKeywords.of(Arrays.asList("", "   ", null));
        assertFalse(k.matches("<Bob> hi"));
    }

    @Test
    void a_null_source_list_compiles_to_nothing() {
        assertSame(ChatKeywords.NONE, ChatKeywords.of(null));
    }

    // === the recompile cache ===============================================

    @Test
    void unchanged_sources_return_the_same_instance() {
        // Chat is spammy; recompiling per line is work the feature does not need.
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertSame(k, k.updatedFor(List.of("banned")));
    }

    @Test
    void changed_sources_recompile() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        ChatKeywords next = k.updatedFor(List.of("staff"));
        assertNotSame(k, next);
        assertTrue(next.matches("a staff member is watching"));
        assertFalse(next.matches("You have been banned"));
    }

    @Test
    void a_source_list_mutated_in_place_is_still_seen_as_changed() {
        // StringListSetting.load() clears and refills the *same* list instance, so an
        // instance holding that reference would compare equal to itself forever and
        // never pick up a config loaded from disk.
        List<String> sources = new ArrayList<>(List.of("banned"));
        ChatKeywords k = ChatKeywords.of(sources);

        sources.clear();
        sources.add("staff");

        ChatKeywords next = k.updatedFor(sources);
        assertNotSame(k, next);
        assertTrue(next.matches("a staff member is watching"));
    }

    @Test
    void emptying_the_sources_compiles_to_nothing() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertSame(ChatKeywords.NONE, k.updatedFor(List.of()));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```bash
./gradlew test --tests "*ChatKeywordsTest*" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: compilation failure — `cannot find symbol: class ChatKeywords`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/webhook/ChatKeywords.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The compiled form of the {@code chat-keywords} setting: every entry is a regular
 * expression, found anywhere in a chat line, case-insensitively.
 *
 * <p>Compilation happens when the list changes rather than per chat line — chat is
 * spammy, and a {@code Pattern.compile} per entry per line is work this feature does not
 * need to do. {@link #updatedFor(List)} is the whole cache: it hands back the same
 * instance until the operator actually edits the setting.
 *
 * <p><b>Known limitation.</b> A pathological pattern — {@code (a+)+$} and relatives —
 * can stall the calling thread on a long line through catastrophic backtracking. There
 * is no guard: the pattern is the operator's own, written in their own client.
 */
public final class ChatKeywords {

    /** A dedicated logger rather than {@code SmoleAddon.LOG}: that field shares a class
     *  with {@code CATEGORY}, whose initialiser needs a bootstrapped Minecraft registry,
     *  so touching it from a unit test would fail on class initialisation. */
    private static final Logger LOG = LogManager.getLogger(ChatKeywords.class);

    /** Servers do not agree on case, and chat is routinely Cyrillic — which the
     *  ASCII-only {@code CASE_INSENSITIVE} would not fold on its own. */
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    public static final ChatKeywords NONE = new ChatKeywords(List.of(), List.of());

    private final List<String> sources;
    private final List<Pattern> patterns;

    private ChatKeywords(List<String> sources, List<Pattern> patterns) {
        this.sources = sources;
        this.patterns = patterns;
    }

    /**
     * @param sources raw setting entries; blank ones are skipped, because an empty
     *                pattern finds itself in every line and would alert on all chat
     */
    public static ChatKeywords of(List<String> sources) {
        if (sources == null || sources.isEmpty()) return NONE;

        List<Pattern> compiled = new ArrayList<>(sources.size());
        for (String source : sources) {
            if (source == null || source.isBlank()) continue;
            compiled.add(compile(source));
        }
        // An unmodifiable copy, not List.copyOf: the setting's list may hold nulls,
        // which List.copyOf rejects.
        List<String> ownSources = Collections.unmodifiableList(new ArrayList<>(sources));
        return new ChatKeywords(ownSources, Collections.unmodifiableList(compiled));
    }

    /**
     * @return {@code this} when {@code sources} still describes this instance, so the
     *         common case — an unchanged list, once per received chat line — costs one
     *         list comparison over short strings and no allocation
     */
    public ChatKeywords updatedFor(List<String> sources) {
        if (this.sources.equals(sources)) return this;
        return of(sources);
    }

    public boolean matches(String line) {
        if (line == null || line.isEmpty()) return false;
        for (Pattern pattern : patterns) {
            if (pattern.matcher(line).find()) return true;
        }
        return false;
    }

    /** An unparseable entry matches literally rather than not at all: a typo must not
     *  silently switch the alert off, which is the one failure this feature cannot have. */
    private static Pattern compile(String source) {
        try {
            return Pattern.compile(source, FLAGS);
        } catch (PatternSyntaxException e) {
            LOG.warn(
                "SuperMiner webhook: chat keyword \"{}\" is not a valid regex, matching it literally",
                source, e);
            return Pattern.compile(Pattern.quote(source), FLAGS);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run:

```bash
./gradlew test --tests "*ChatKeywordsTest*" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, 20 tests.

If `emptying_the_sources_compiles_to_nothing` fails, check that `of` returns `NONE` for an empty list *before* building a copy — the `assertSame` depends on it.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/ChatKeywords.java \
        src/test/java/ru/smole/addon/feature/superminer/webhook/ChatKeywordsTest.java
git commit -m "feat(superminer): ChatKeywords — chat keywords compiled as regular expressions"
```

---

### Task 2: `ChatWatch` takes compiled keywords

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/webhook/ChatWatch.java:55-84`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/ChatWatchTest.java:105-136`

**Interfaces:**
- Consumes: `ChatKeywords.of(List<String>)`, `ChatKeywords.matches(String)`, `ChatKeywords.NONE` from Task 1.
- Produces: `public static boolean ChatWatch.isAboutMe(String line, String selfName, ChatKeywords keywords)` — the `List<String>` parameter is replaced outright, not overloaded. There is one call site, and an overload taking a raw list would be an open invitation to compile per line.

- [ ] **Step 1: Write the failing tests**

In `ChatWatchTest.java`, replace everything from line 105 to the end of the class — the six tests `a_keyword_fires_even_when_my_name_is_absent`, `keywords_ignore_case_too`, `an_unrelated_line_is_not_a_mention`, `a_blank_self_name_does_not_match_everything`, `blank_keywords_are_ignored_rather_than_matching_everything` and `a_null_line_is_never_a_mention` — with these:

```java
    @Test
    void a_keyword_fires_even_when_my_name_is_absent() {
        assertTrue(ChatWatch.isAboutMe("You have been banned", "Steve",
            ChatKeywords.of(List.of("banned", "staff"))));
    }

    @Test
    void keywords_ignore_case_too() {
        assertTrue(ChatWatch.isAboutMe("BANNED", "Steve", ChatKeywords.of(List.of("banned"))));
    }

    @Test
    void a_keyword_is_a_regex() {
        assertTrue(ChatWatch.isAboutMe("[Admin] get off", "Steve",
            ChatKeywords.of(List.of("^\\[Admin\\]"))));
    }

    @Test
    void a_regex_keyword_that_does_not_match_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> nice banner", "Steve",
            ChatKeywords.of(List.of("\\bban(ned)?\\b"))));
    }

    @Test
    void a_keyword_matches_against_the_raw_line_not_a_lowercased_one() {
        // (?-i) switches folding back off for the rest of the pattern, so this only
        // fires if the raw line reaches the matcher. Note that a plain uppercase class
        // would prove nothing here: CASE_INSENSITIVE makes [A-Z] match lowercase too.
        ChatKeywords k = ChatKeywords.of(List.of("(?-i)STOP"));
        assertTrue(ChatWatch.isAboutMe("<Admin> STOP mining", "Steve", k));
        assertFalse(ChatWatch.isAboutMe("<Admin> stop mining", "Steve", k));
    }

    @Test
    void an_unrelated_line_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> selling diamonds", "Steve",
            ChatKeywords.of(List.of("banned"))));
    }

    @Test
    void a_blank_self_name_does_not_match_everything() {
        // "".contains-style logic would make every line a mention.
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "", ChatKeywords.NONE));
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", null, ChatKeywords.NONE));
    }

    @Test
    void blank_keywords_are_ignored_rather_than_matching_everything() {
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "Steve",
            ChatKeywords.of(List.of("", "   "))));
    }

    @Test
    void no_keywords_at_all_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "Steve", null));
    }

    @Test
    void a_null_line_is_never_a_mention() {
        assertFalse(ChatWatch.isAboutMe(null, "Steve", ChatKeywords.of(List.of("x"))));
    }
```

Then replace the `List.of()` argument in the six self-name tests at lines 70-103 —
`my_own_name_anywhere_in_a_line_is_a_mention`, `the_match_ignores_case_because_servers_do_not_agree_on_it`,
`my_own_vanilla_chat_message_is_not_a_mention_of_me`, `someone_else_saying_my_name_still_counts`,
`our_tag_appearing_mid_line_in_someone_elses_message_still_counts`, and
`leading_whitespace_before_our_own_tag_is_still_our_own_message` — with `ChatKeywords.NONE`. For example:

```java
    @Test
    void my_own_name_anywhere_in_a_line_is_a_mention() {
        assertTrue(ChatWatch.isAboutMe("[Admin] hey Steve come here", "Steve", ChatKeywords.NONE));
    }
```

The `import java.util.List;` at line 3 stays — the ring tests still use it.

- [ ] **Step 2: Run the tests to verify they fail**

Run:

```bash
./gradlew test --tests "*ChatWatchTest*" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: compilation failure — `incompatible types: ChatKeywords cannot be converted to List<String>`.

- [ ] **Step 3: Change the signature**

In `ChatWatch.java`, replace the javadoc `@param keywords` line and the method body's keyword loop. The whole method becomes:

```java
    /**
     * @param selfName our player name; blank disables name matching entirely rather
     *                 than matching every line. A line is treated as our own outgoing
     *                 message — and so not a mention of us — only when the vanilla
     *                 speaker tag {@code <selfName>} appears at the very start of the
     *                 line (leading whitespace aside); the same tag appearing later in
     *                 the line, e.g. inside someone else's message about us, still
     *                 counts as a mention.
     * @param keywords extra triggers, already compiled. Unlike the name, these are
     *                 regular expressions and are matched against the raw line: the
     *                 folding is the pattern's job now.
     */
    public static boolean isAboutMe(String line, String selfName, ChatKeywords keywords) {
        if (line == null || line.isBlank()) return false;
        String haystack = line.toLowerCase(Locale.ROOT);

        if (selfName != null && !selfName.isBlank()) {
            String self = selfName.toLowerCase(Locale.ROOT);
            // The vanilla speaker tag only counts as "ours" when it leads the line;
            // the same text later in the line is someone else talking about us.
            boolean ownMessage = haystack.stripLeading().startsWith("<" + self + ">");
            if (!ownMessage && haystack.contains(self)) return true;
        }

        return keywords != null && keywords.matches(line);
    }
```

The imports in this file do not change. `java.util.List` is still used by `lastLines`, and `ChatKeywords` is in the same package, so it needs no import.

- [ ] **Step 4: Run the tests to verify they pass**

Run:

```bash
./gradlew test --tests "*ChatWatchTest*" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, 23 tests — 7 ring tests, 6 self-name tests, 10 keyword tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/ChatWatch.java \
        src/test/java/ru/smole/addon/feature/superminer/webhook/ChatWatchTest.java
git commit -m "refactor(superminer): ChatWatch matches compiled keyword patterns"
```

---

### Task 3: Wire the setting through

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookSettings.java:179-184` (the setting's description) and `:284-286` (the accessor)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:5228` (no textual change needed — verify it compiles)

**Interfaces:**
- Consumes: `ChatKeywords.NONE`, `ChatKeywords.updatedFor(List<String>)` from Task 1; the new `ChatWatch.isAboutMe(String, String, ChatKeywords)` from Task 2.
- Produces: `public ChatKeywords WebhookSettings.chatKeywords()` — the return type changes from `List<String>`.

There is no unit test for this task: `WebhookSettings` constructs Meteor `Setting` objects, which need a bootstrapped client. The compiler is the check that the wiring is right, and Tasks 1 and 2 cover the behaviour.

- [ ] **Step 1: Add the cache field**

In `WebhookSettings.java`, add the field immediately after the `chatContextLines` setting declaration at line 73, inside the `// --- chat ---` block:

```java
    private final Setting<List<String>> chatKeywords;
    private final Setting<Integer> chatContextLines;

    /** Compiled from {@link #chatKeywords}, recompiled only when the operator edits it. */
    private ChatKeywords compiledKeywords = ChatKeywords.NONE;
```

- [ ] **Step 2: Rewrite the setting description**

Replace the `chatKeywords` builder at lines 179-184 with:

```java
        chatKeywords = sg.add(new StringListSetting.Builder()
            .name("chat-keywords")
            .description("Extra triggers, each a Java regular expression matched anywhere in a line, ignoring case. Characters like [ ] ( ) ? * . are syntax, not text. Your own name always counts and does not need listing.")
            .defaultValue(List.of())
            .visible(() -> !url.get().isBlank() && notifyChat.get())
            .build());
```

- [ ] **Step 3: Change the accessor**

Replace the accessor at lines 284-286 with:

```java
    /** Recompiles on read rather than through the setting's {@code onChanged} callback:
     *  a syntax error thrown from that callback would land in Meteor's GUI and
     *  config-load paths instead of ours. */
    public ChatKeywords chatKeywords() {
        compiledKeywords = compiledKeywords.updatedFor(chatKeywords.get());
        return compiledKeywords;
    }
```

- [ ] **Step 4: Compile the whole addon**

`SuperMiner.java:5228` already reads
`ChatWatch.isAboutMe(line, self, webhookSettings.chatKeywords())` and needs no edit — both
sides of it changed type together. Verify that:

```bash
./gradlew compileJava \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL. A failure here means some other caller of `chatKeywords()` or
`isAboutMe` exists; fix it to pass `ChatKeywords` through rather than re-compiling per call.

- [ ] **Step 5: Run the full test suite**

Run:

```bash
./gradlew test \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, every test passing. Report the total count.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookSettings.java
git commit -m "feat(superminer): chat-keywords entries are regular expressions"
```

---

## Verification

After Task 3, the change is complete in code. Two things remain outside it:

1. **In-game check.** Set `chat-keywords` to `^\[Admin\]` and `\bban(ned)?\b`, have a line matching each appear in chat, and confirm one webhook alert per line. Then enter a deliberately broken entry such as `(unclosed`, confirm the log carries the warning and the alert still fires on the literal text. Then set `chat-keywords` to `[VIP]` — a valid-but-over-broad entry, not an invalid one — and confirm it matches lines it obviously should not (any line containing a "v", "i" or "p"), and that the log carries the "read as a regular expression, not literal text" notice for it.
2. **Tell the operator their existing entries changed meaning.** Any entry containing `[ ] ( ) ? * . + \ | ^ $` is now read as syntax. This is the accepted cost of the format, recorded in the spec.
