# Auto Fysh Foraging Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An `auto-fysh-foraging` Meteor module that chops Fysh's custom trees with SuperMiner's walker, head, breaker and failsafe stack, skips trees whose hologram says they are regenerating, credits hits from chat, and takes the Mushroom Axe to mushroom trees.

**Architecture:** `AutoFyshForaging extends SuperMiner`. The miner gains a settings profile, a scanner gate and five protected hooks; everything foraging-specific lives in `ru.smole.addon.feature.foraging` (pure, unit-tested policies) and `ru.smole.addon.feature.foraging.runtime` (Minecraft-side glue). The miner's tuned runtime classes (`MinerStateMachine`, `TargetSelector`, `HeadDriver`, `PathPilot`, `Walker`, `BreakDriver`, `PositionBreaker`) are not touched.

**Tech Stack:** Java 25, Fabric loader 0.19.3, Minecraft 26.2 (official names, no remap), meteor-client 26.2-SNAPSHOT, orbit 0.2.4, JUnit Jupiter 5.10.2, Gradle.

**Spec:** `docs/superpowers/specs/2026-09-07-auto-fysh-foraging-design.md`

## Global Constraints

- **Work on a branch in a worktree.** The working tree on `master` carries uncommitted in-flight work (WormAura, breaker arbiter). Task 1 creates `feat/auto-fysh-foraging` from `master` in `.claude/worktrees/foraging` via superpowers:using-git-worktrees; every later task runs there.
- **Pure policy classes carry no Minecraft types.** Everything in `feature/foraging/` (not `runtime/`) imports only `java.*` and `ru.smole.addon.util.TextUtil`. This is the tested surface.
- **The miner's tuned logic is not touched.** The only edits to existing code are Task 8 (`MinerSettings.Profile`, `MinerDiagnostics` tag), Task 9 (`BlockScanner.setGate`), Task 10 (`SuperMiner` hooks and mutual exclusion) and Task 15 (`SmoleAddon` registration). With `Profile.MINER` the miner runs the same code path as before.
- **Hold mode only.** The FORAGER profile defaults `mine-mode` to Hold and hides it.
- **The break signal is chat.** `breakByAir()` returns false in the forager; a hit is credited only by a progress line.
- **Test naming is prose_with_underscores**, package-private test classes, `org.junit.jupiter.api.Test`, matching `WalkTargetExclusionsTest`.
- **Build/test commands:** `./gradlew test --tests "ru.smole.addon.feature.foraging.*"` for the policy suite, `./gradlew test` for everything, `./gradlew build` to compile the runtime.
- **Tunable constants live in their policy as `public static final`**: `MAX_TREE_BLOCKS = 400`, `REGEN_GRACE_MS = 3_000`, `BELOW_SLACK = 1.0`, `ABOVE_SLACK = 4.0`, `PROBE_RADIUS = 4`, `LABEL_SCAN_MARGIN = 8.0`, `HOLOGRAM_SCAN_PERIOD_TICKS = 5`.
- **Commit after every task** with the prefixes used below. End every commit message with:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01VuMsvzQCEA9aUbo5jZq8tn
  ```

---

## File Structure

| File | Responsibility |
|---|---|
| `feature/foraging/TreeKey.java` | packs x/y/z into one long exactly as `BlockPos.asLong` does |
| `feature/foraging/TreeKind.java` | the four kinds: block ids, label words, mushroom flag |
| `feature/foraging/TreeComponents.java` | flood-fill of logs into trees, 26-connected, capped |
| `feature/foraging/TreeLabelParser.java` | `<KIND> TREE <N>% regenerated` → kind + percent |
| `feature/foraging/TreeChatParser.java` | `<Kind> Tree progress: N%` and `TREE REWARD!` |
| `feature/foraging/HologramTreeMatch.java` | a label → the tree it stands at (kind, then distance) |
| `feature/foraging/TreeAvailabilityPolicy.java` | AVAILABLE / REGENERATING / DONE / STALLED from a record's clocks |
| `feature/foraging/TreeCommitPolicy.java` | nearest eligible tree, sticky |
| `feature/foraging/ChopStallPolicy.java` | chop-stall and approach-timeout clocks |
| `feature/foraging/ForagingToolPolicy.java` | which hotbar slot for which kind |
| `feature/foraging/runtime/ForagingSettings.java` | the Foraging group |
| `feature/foraging/runtime/ForagingBlocks.java` | kind ↔ `BlockState` |
| `feature/foraging/runtime/TreeHologramScanner.java` | entities → sightings |
| `feature/foraging/runtime/ForagingToolSwapper.java` | applies `ForagingToolPolicy` to the hotbar |
| `feature/foraging/runtime/TreeBook.java` | trees, states, commitment, the gate's data |
| `feature/foraging/runtime/ForagingDiagnostics.java` | `[AF trees]` line |
| `feature/foraging/runtime/ForagingRenderer.java` | committed / regenerating tree boxes |
| `feature/AutoFyshForaging.java` | the module |
| `feature/SuperMiner.java` (modify) | protected ctor, `profile()`, `afterScan()`, `stuckBreakTicks()`, `breakByAir()`, `recordBreak()`, mutual exclusion |
| `feature/superminer/runtime/MinerSettings.java` (modify) | `Profile` |
| `feature/superminer/runtime/MinerDiagnostics.java` (modify) | log tag from the profile |
| `feature/superminer/runtime/BlockScanner.java` (modify) | `setGate` |
| `SmoleAddon.java` (modify) | registration |

---

### Task 1: Worktree, `TreeKey`, `TreeKind`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeKey.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeKind.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeKeyTest.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeKindTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `TreeKey.pack(int x, int y, int z) → long`, `TreeKey.x/y/z(long) → int`, `TreeKey.offset(long, int dx, int dy, int dz) → long`; `enum TreeKind { OAK, BIRCH, DARK_OAK, MUSHROOM }` with `static TreeKind ofBlockId(String)`, `static TreeKind ofWord(String)`, `String word()`, `String label()`, `boolean mushroom()`, `List<String> blockIds()`.

- [ ] **Step 1: Create the worktree and branch**

```bash
git worktree add .claude/worktrees/foraging -b feat/auto-fysh-foraging master
cd .claude/worktrees/foraging
```

Every later step of every task runs from `.claude/worktrees/foraging`.

- [ ] **Step 2: Write the failing tests**

`src/test/java/ru/smole/addon/feature/foraging/TreeKeyTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TreeKeyTest {

    @Test
    void a_position_survives_the_round_trip() {
        long key = TreeKey.pack(7, 64, -3);
        assertEquals(7, TreeKey.x(key));
        assertEquals(64, TreeKey.y(key));
        assertEquals(-3, TreeKey.z(key));
    }

    @Test
    void negative_and_large_coordinates_survive_too() {
        long key = TreeKey.pack(-1_000_000, -64, 30_000_000);
        assertEquals(-1_000_000, TreeKey.x(key));
        assertEquals(-64, TreeKey.y(key));
        assertEquals(30_000_000, TreeKey.z(key));
    }

    @Test
    void packing_matches_minecrafts_block_pos_layout() {
        // BlockPos.asLong(1, 2, 3): x in the top 26 bits, z in the middle 26, y in the low 12.
        long expected = (1L << 38) | (3L << 12) | 2L;
        assertEquals(expected, TreeKey.pack(1, 2, 3));
    }

    @Test
    void offset_moves_one_axis_at_a_time() {
        long key = TreeKey.pack(10, 70, 10);
        assertEquals(TreeKey.pack(11, 70, 10), TreeKey.offset(key, 1, 0, 0));
        assertEquals(TreeKey.pack(10, 69, 10), TreeKey.offset(key, 0, -1, 0));
        assertEquals(TreeKey.pack(10, 70, 9), TreeKey.offset(key, 0, 0, -1));
        assertNotEquals(key, TreeKey.offset(key, 1, 1, 1));
    }
}
```

`src/test/java/ru/smole/addon/feature/foraging/TreeKindTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeKindTest {

    @Test
    void block_ids_map_to_their_kind() {
        assertEquals(TreeKind.OAK, TreeKind.ofBlockId("minecraft:oak_log"));
        assertEquals(TreeKind.OAK, TreeKind.ofBlockId("minecraft:oak_wood"));
        assertEquals(TreeKind.BIRCH, TreeKind.ofBlockId("minecraft:birch_log"));
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofBlockId("minecraft:dark_oak_log"));
        assertEquals(TreeKind.MUSHROOM, TreeKind.ofBlockId("minecraft:mushroom_stem"));
    }

    @Test
    void leaves_caps_stripped_logs_and_null_are_no_kind() {
        assertNull(TreeKind.ofBlockId("minecraft:oak_leaves"));
        assertNull(TreeKind.ofBlockId("minecraft:red_mushroom_block"));
        assertNull(TreeKind.ofBlockId("minecraft:stripped_oak_log"));
        assertNull(TreeKind.ofBlockId(null));
    }

    @Test
    void words_are_matched_ignoring_case_and_extra_whitespace() {
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofWord("DARK  OAK"));
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofWord(" dark oak "));
        assertEquals(TreeKind.OAK, TreeKind.ofWord("Oak"));
        assertEquals(TreeKind.MUSHROOM, TreeKind.ofWord("mushroom"));
        assertNull(TreeKind.ofWord("spruce"));
        assertNull(TreeKind.ofWord(null));
    }

    @Test
    void only_the_mushroom_kind_is_mushroom() {
        assertTrue(TreeKind.MUSHROOM.mushroom());
        assertFalse(TreeKind.OAK.mushroom());
        assertFalse(TreeKind.BIRCH.mushroom());
        assertFalse(TreeKind.DARK_OAK.mushroom());
    }

    @Test
    void labels_are_the_capitalised_words() {
        assertEquals("Dark Oak", TreeKind.DARK_OAK.label());
        assertEquals("Oak", TreeKind.OAK.label());
    }
}
```

- [ ] **Step 3: Run the tests to verify they fail**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.*"`
Expected: compilation failure, `TreeKey` and `TreeKind` do not exist.

- [ ] **Step 4: Write the implementations**

`src/main/java/ru/smole/addon/feature/foraging/TreeKey.java`:

```java
package ru.smole.addon.feature.foraging;

/**
 * Packs a block position into one long exactly the way Minecraft's {@code BlockPos.asLong}
 * does — 26 bits of x on top, 26 of z in the middle, 12 of y at the bottom — so a key made
 * here and a key made from a {@code BlockPos} are the same number and the policies can be
 * tested without Minecraft on the classpath.
 */
public final class TreeKey {

    private static final int X_BITS = 26;
    private static final int Y_BITS = 12;
    private static final int Z_BITS = 26;
    private static final long X_MASK = (1L << X_BITS) - 1;
    private static final long Y_MASK = (1L << Y_BITS) - 1;
    private static final long Z_MASK = (1L << Z_BITS) - 1;
    private static final int Z_SHIFT = Y_BITS;
    private static final int X_SHIFT = Y_BITS + Z_BITS;

    private TreeKey() {}

    public static long pack(int x, int y, int z) {
        return ((long) x & X_MASK) << X_SHIFT | ((long) z & Z_MASK) << Z_SHIFT | ((long) y & Y_MASK);
    }

    public static int x(long key) {
        return (int) (key << (64 - X_SHIFT - X_BITS) >> (64 - X_BITS));
    }

    public static int y(long key) {
        return (int) (key << (64 - Y_BITS) >> (64 - Y_BITS));
    }

    public static int z(long key) {
        return (int) (key << (64 - Z_SHIFT - Z_BITS) >> (64 - Z_BITS));
    }

    public static long offset(long key, int dx, int dy, int dz) {
        return pack(x(key) + dx, y(key) + dy, z(key) + dz);
    }
}
```

`src/main/java/ru/smole/addon/feature/foraging/TreeKind.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.List;
import java.util.Locale;

/**
 * The four trees Fysh grows, each with the block ids that make up its trunk, the words a
 * hologram or chat line calls it, and whether it is the kind the Mushroom Axe is for.
 *
 * <p>Stripped logs and mushroom caps are deliberately absent: the server's trees are logs
 * and stems, and a stripped log in the forest is decoration.
 */
public enum TreeKind {
    OAK("oak", "Oak", false, "minecraft:oak_log", "minecraft:oak_wood"),
    BIRCH("birch", "Birch", false, "minecraft:birch_log", "minecraft:birch_wood"),
    DARK_OAK("dark oak", "Dark Oak", false, "minecraft:dark_oak_log", "minecraft:dark_oak_wood"),
    MUSHROOM("mushroom", "Mushroom", true, "minecraft:mushroom_stem");

    private final String word;
    private final String label;
    private final boolean mushroom;
    private final List<String> blockIds;

    TreeKind(String word, String label, boolean mushroom, String... blockIds) {
        this.word = word;
        this.label = label;
        this.mushroom = mushroom;
        this.blockIds = List.of(blockIds);
    }

    /** The lower-case words a label or chat line uses: "dark oak", "birch". */
    public String word() {
        return word;
    }

    /** The capitalised words for the info string and the log: "Dark Oak". */
    public String label() {
        return label;
    }

    public boolean mushroom() {
        return mushroom;
    }

    public List<String> blockIds() {
        return blockIds;
    }

    /** The kind whose trunk this block id belongs to, or null. */
    public static TreeKind ofBlockId(String blockId) {
        if (blockId == null) return null;
        for (TreeKind kind : values()) {
            if (kind.blockIds.contains(blockId)) return kind;
        }
        return null;
    }

    /** The kind these words name, ignoring case and runs of whitespace, or null. */
    public static TreeKind ofWord(String words) {
        if (words == null) return null;
        String wanted = words.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        for (TreeKind kind : values()) {
            if (kind.word.equals(wanted)) return kind;
        }
        return null;
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.*"`
Expected: BUILD SUCCESSFUL, 9 tests pass.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/TreeKey.java src/main/java/ru/smole/addon/feature/foraging/TreeKind.java src/test/java/ru/smole/addon/feature/foraging/TreeKeyTest.java src/test/java/ru/smole/addon/feature/foraging/TreeKindTest.java
git commit -m "feat(foraging): the block key and the four tree kinds"
```

---

### Task 2: `TreeComponents`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeComponents.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeComponentsTest.java`

**Interfaces:**
- Consumes: `TreeKey`, `TreeKind`.
- Produces: `TreeComponents.MAX_TREE_BLOCKS = 400`; `interface KindOracle { TreeKind kindAt(long key); }`; `record Tree(long id, TreeKind kind, long[] keys, int minX, int minY, int minZ, int maxX, int maxY, int maxZ)` with `boolean contains(long key)`, `int size()`, `double nearestHorizontalDistSq(double x, double z)`, `double nearestDistSq(double x, double y, double z)`; `static List<Tree> build(Collection<Long> seeds, KindOracle oracle)`. `keys` is sorted ascending and `id == keys[0]`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/foraging/TreeComponentsTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeComponentsTest {

    private final Map<Long, TreeKind> world = new HashMap<>();

    private void log(TreeKind kind, int x, int y, int z) {
        world.put(TreeKey.pack(x, y, z), kind);
    }

    private TreeComponents.KindOracle oracle() {
        return world::get;
    }

    @Test
    void a_trunk_is_one_tree_with_its_lowest_key_as_id_and_sorted_keys() {
        for (int y = 64; y < 70; y++) log(TreeKind.OAK, 0, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(1, trees.size());
        TreeComponents.Tree tree = trees.getFirst();
        assertEquals(6, tree.size());
        assertEquals(TreeKind.OAK, tree.kind());
        assertEquals(tree.keys()[0], tree.id());
        for (int i = 1; i < tree.keys().length; i++) assertTrue(tree.keys()[i - 1] < tree.keys()[i]);
        assertEquals(64, tree.minY());
        assertEquals(69, tree.maxY());
        assertTrue(tree.contains(TreeKey.pack(0, 66, 0)));
        assertFalse(tree.contains(TreeKey.pack(1, 66, 0)));
    }

    @Test
    void a_diagonal_branch_stays_attached_to_its_trunk() {
        for (int y = 64; y < 68; y++) log(TreeKind.DARK_OAK, 0, y, 0);
        log(TreeKind.DARK_OAK, 1, 68, 1);   // diagonal in x, y and z at once
        log(TreeKind.DARK_OAK, 2, 69, 2);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(1, trees.size());
        assertEquals(6, trees.getFirst().size());
    }

    @Test
    void two_trunks_two_blocks_apart_are_two_trees() {
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 0, y, 0);
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 3, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(2, trees.size());
    }

    @Test
    void touching_logs_of_different_kinds_are_different_trees() {
        for (int y = 64; y < 68; y++) log(TreeKind.OAK, 0, y, 0);
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 1, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(2, trees.size());
    }

    @Test
    void the_fill_reaches_logs_that_were_not_seeds() {
        for (int y = 64; y < 70; y++) log(TreeKind.OAK, 0, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle());

        assertEquals(1, trees.size());
        assertEquals(6, trees.getFirst().size());
    }

    @Test
    void seeds_that_are_not_logs_produce_nothing() {
        List<TreeComponents.Tree> trees = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle());

        assertTrue(trees.isEmpty());
    }

    @Test
    void the_id_does_not_depend_on_seed_order() {
        for (int y = 64; y < 68; y++) log(TreeKind.OAK, 0, y, 0);
        long fromTop = TreeComponents.build(List.of(TreeKey.pack(0, 67, 0)), oracle()).getFirst().id();
        long fromBottom = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle()).getFirst().id();

        assertEquals(fromBottom, fromTop);
    }

    @Test
    void a_component_is_capped_and_the_rest_becomes_more_trees() {
        for (int x = 0; x < TreeComponents.MAX_TREE_BLOCKS + 50; x++) log(TreeKind.OAK, x, 64, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        int total = 0;
        for (TreeComponents.Tree tree : trees) {
            assertTrue(tree.size() <= TreeComponents.MAX_TREE_BLOCKS);
            total += tree.size();
        }
        assertEquals(TreeComponents.MAX_TREE_BLOCKS + 50, total);
        assertTrue(trees.size() >= 2);
    }

    @Test
    void nearest_distances_are_measured_to_block_centres() {
        log(TreeKind.OAK, 0, 64, 0);
        log(TreeKind.OAK, 0, 65, 0);
        TreeComponents.Tree tree = TreeComponents.build(world.keySet(), oracle()).getFirst();

        assertEquals(0.0, tree.nearestHorizontalDistSq(0.5, 0.5), 1e-9);
        assertEquals(4.0, tree.nearestHorizontalDistSq(2.5, 0.5), 1e-9);
        assertEquals(1.0, tree.nearestDistSq(0.5, 66.5, 0.5), 1e-9);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.TreeComponentsTest"`
Expected: compilation failure, `TreeComponents` does not exist.

- [ ] **Step 3: Write the implementation**

`src/main/java/ru/smole/addon/feature/foraging/TreeComponents.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Groups logs into trees. A tree is a 26-connected component of logs of ONE kind: a dark
 * oak's diagonal branches stay attached to its 2×2 trunk, and an oak leaning on a birch
 * stays two trees. The fill walks the world through the oracle, so a tree whose trunk is
 * in the scan is found whole even when its crown is not.
 *
 * <p>The fill is capped at {@link #MAX_TREE_BLOCKS}: without it a forest whose canopies
 * touch would become one tree and one label would block all of it. Blocks the cap leaves
 * behind seed further trees on the same pass.
 */
public final class TreeComponents {

    public static final int MAX_TREE_BLOCKS = 400;

    public interface KindOracle {
        /** The kind of log at this key, or null for anything that is not a log. */
        TreeKind kindAt(long key);
    }

    /** One tree. {@code keys} is sorted ascending and {@code id} is its first element. */
    public record Tree(long id, TreeKind kind, long[] keys,
                       int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

        public boolean contains(long key) {
            return Arrays.binarySearch(keys, key) >= 0;
        }

        public int size() {
            return keys.length;
        }

        /** Squared horizontal distance from a point to the nearest log's centre. */
        public double nearestHorizontalDistSq(double x, double z) {
            double best = Double.MAX_VALUE;
            for (long key : keys) {
                double dx = TreeKey.x(key) + 0.5 - x;
                double dz = TreeKey.z(key) + 0.5 - z;
                double d = dx * dx + dz * dz;
                if (d < best) best = d;
            }
            return best;
        }

        /** Squared distance from a point to the nearest log's centre. */
        public double nearestDistSq(double x, double y, double z) {
            double best = Double.MAX_VALUE;
            for (long key : keys) {
                double dx = TreeKey.x(key) + 0.5 - x;
                double dy = TreeKey.y(key) + 0.5 - y;
                double dz = TreeKey.z(key) + 0.5 - z;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < best) best = d;
            }
            return best;
        }
    }

    private TreeComponents() {}

    public static List<Tree> build(Collection<Long> seeds, KindOracle oracle) {
        List<Long> ordered = new ArrayList<>(seeds);
        ordered.sort(null);

        Set<Long> visited = new HashSet<>();
        List<Tree> out = new ArrayList<>();

        for (long seed : ordered) {
            if (visited.contains(seed)) continue;
            TreeKind kind = oracle.kindAt(seed);
            if (kind == null) {
                visited.add(seed);
                continue;
            }
            out.add(fill(seed, kind, oracle, visited));
        }
        return out;
    }

    private static Tree fill(long seed, TreeKind kind, KindOracle oracle, Set<Long> visited) {
        ArrayDeque<Long> queue = new ArrayDeque<>();
        List<Long> members = new ArrayList<>();
        queue.add(seed);
        visited.add(seed);

        while (!queue.isEmpty() && members.size() < MAX_TREE_BLOCKS) {
            long key = queue.poll();
            members.add(key);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        long next = TreeKey.offset(key, dx, dy, dz);
                        if (visited.contains(next)) continue;
                        if (oracle.kindAt(next) != kind) continue;
                        visited.add(next);
                        queue.add(next);
                    }
                }
            }
        }
        // The cap cut the fill short: what is still queued is a log nobody owns yet, and it
        // must be free to seed the next tree rather than sit marked-visited in no tree at all.
        for (long leftover : queue) visited.remove(leftover);

        long[] keys = new long[members.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = members.get(i);
        Arrays.sort(keys);

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : keys) {
            int x = TreeKey.x(key), y = TreeKey.y(key), z = TreeKey.z(key);
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        return new Tree(keys[0], kind, keys, minX, minY, minZ, maxX, maxY, maxZ);
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.TreeComponentsTest"`
Expected: BUILD SUCCESSFUL, 9 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/TreeComponents.java src/test/java/ru/smole/addon/feature/foraging/TreeComponentsTest.java
git commit -m "feat(foraging): logs into trees — 26-connected components of one kind, capped"
```

---

### Task 3: `TreeLabelParser` and `TreeChatParser`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeLabelParser.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeChatParser.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeLabelParserTest.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeChatParserTest.java`

**Interfaces:**
- Consumes: `TreeKind.ofWord`, `ru.smole.addon.util.TextUtil.uncolored`.
- Produces: `TreeLabelParser(String markerRegex, String kindRegex)` (throws `PatternSyntaxException` on a bad regex), `record Label(TreeKind kind, int percent)`, `Label parse(String text)` — null when the marker is absent, `kind` null when no kind word is found, `percent` in 0..100. `TreeLabelParser.DEFAULT_MARKER_REGEX`, `DEFAULT_KIND_REGEX`. `TreeChatParser(String progressRegex, String rewardRegex)`, `record Progress(TreeKind kind, int percent)`, `Progress progress(String line)` (null when not a progress line), `boolean reward(String line)`. `TreeChatParser.DEFAULT_PROGRESS_REGEX`, `DEFAULT_REWARD_REGEX`.

- [ ] **Step 1: Write the failing tests**

`src/test/java/ru/smole/addon/feature/foraging/TreeLabelParserTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TreeLabelParserTest {

    private final TreeLabelParser parser = new TreeLabelParser(
        TreeLabelParser.DEFAULT_MARKER_REGEX, TreeLabelParser.DEFAULT_KIND_REGEX);

    @Test
    void a_regenerating_label_yields_its_kind_and_percent() {
        TreeLabelParser.Label label = parser.parse("DARK OAK TREE 80% regenerated");
        assertEquals(TreeKind.DARK_OAK, label.kind());
        assertEquals(80, label.percent());
    }

    @Test
    void colour_codes_are_stripped_first() {
        TreeLabelParser.Label label = parser.parse("§6BIRCH TREE §a20% §7regenerated");
        assertEquals(TreeKind.BIRCH, label.kind());
        assertEquals(20, label.percent());
    }

    @Test
    void a_marker_without_a_known_kind_keeps_the_percent_and_no_kind() {
        TreeLabelParser.Label label = parser.parse("SPRUCE TREE 34% regenerated");
        assertNull(label.kind());
        assertEquals(34, label.percent());
    }

    @Test
    void a_mushroom_label_is_mushroom() {
        assertEquals(TreeKind.MUSHROOM, parser.parse("MUSHROOM TREE 34% regenerated").kind());
    }

    @Test
    void a_line_without_the_marker_is_not_a_label() {
        assertNull(parser.parse("BIRCH TREE"));
        assertNull(parser.parse("[Lv 1] Bunny 8/8"));
        assertNull(parser.parse(""));
        assertNull(parser.parse(null));
    }

    @Test
    void percent_is_clamped_to_a_hundred() {
        assertEquals(100, parser.parse("OAK TREE 250% regenerated").percent());
    }

    @Test
    void a_broken_regex_is_refused_at_construction() {
        assertThrows(PatternSyntaxException.class,
            () -> new TreeLabelParser("(\\d+", TreeLabelParser.DEFAULT_KIND_REGEX));
    }
}
```

`src/test/java/ru/smole/addon/feature/foraging/TreeChatParserTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeChatParserTest {

    private final TreeChatParser parser = new TreeChatParser(
        TreeChatParser.DEFAULT_PROGRESS_REGEX, TreeChatParser.DEFAULT_REWARD_REGEX);

    @Test
    void a_progress_line_yields_kind_and_percent() {
        TreeChatParser.Progress p = parser.progress("Dark Oak Tree progress: 45%");
        assertEquals(TreeKind.DARK_OAK, p.kind());
        assertEquals(45, p.percent());
    }

    @Test
    void the_trailing_count_at_a_hundred_is_ignored() {
        TreeChatParser.Progress p = parser.progress("§eDark Oak Tree progress: §a100% §7(3)");
        assertEquals(TreeKind.DARK_OAK, p.kind());
        assertEquals(100, p.percent());
    }

    @Test
    void oak_is_not_mistaken_for_dark_oak() {
        assertEquals(TreeKind.OAK, parser.progress("Oak Tree progress: 28%").kind());
    }

    @Test
    void an_unknown_kind_still_reports_the_percent() {
        TreeChatParser.Progress p = parser.progress("Spruce Tree progress: 28%");
        assertNull(p.kind());
        assertEquals(28, p.percent());
    }

    @Test
    void other_chat_is_not_progress() {
        assertNull(parser.progress("[5] MEDIA POSEIDON Wesselreal: who has 64 red sand for me?"));
        assertNull(parser.progress("TREE REWARD! Oak Wood x617"));
        assertNull(parser.progress(null));
    }

    @Test
    void the_reward_line_is_recognised() {
        assertTrue(parser.reward("TREE REWARD! Birch Wood x203"));
        assertTrue(parser.reward("§a§lTREE REWARD! §fOak Wood x617"));
        assertFalse(parser.reward("Oak Tree progress: 100%"));
        assertFalse(parser.reward(null));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.*Parser*"`
Expected: compilation failure, the two parsers do not exist.

- [ ] **Step 3: Write the implementations**

`src/main/java/ru/smole/addon/feature/foraging/TreeLabelParser.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.smole.addon.util.TextUtil;

/**
 * Reads the label a regenerating tree wears — {@code DARK OAK TREE 80% regenerated}. The
 * marker pattern is what makes a line a label at all and yields the percent; the kind
 * pattern names the tree. Both are settings, because the wording is the server's.
 */
public final class TreeLabelParser {

    public static final String DEFAULT_MARKER_REGEX = "(?i)(\\d{1,3})\\s*%\\s*regenerated";
    public static final String DEFAULT_KIND_REGEX = "(?i)\\b(dark\\s+oak|oak|birch|mushroom)\\s+tree\\b";

    /** {@code kind} is null when the marker matched but no kind word did. */
    public record Label(TreeKind kind, int percent) {}

    private final Pattern marker;
    private final Pattern kind;

    public TreeLabelParser(String markerRegex, String kindRegex) {
        this.marker = Pattern.compile(markerRegex);
        this.kind = Pattern.compile(kindRegex);
    }

    /** The label in this text, or null when it carries no marker. */
    public Label parse(String text) {
        if (text == null || text.isEmpty()) return null;
        String plain = TextUtil.uncolored(text);

        Matcher m = marker.matcher(plain);
        if (!m.find()) return null;
        int percent = m.groupCount() >= 1 && m.group(1) != null ? clamp(m.group(1)) : -1;

        Matcher k = kind.matcher(plain);
        TreeKind found = k.find() && k.groupCount() >= 1 ? TreeKind.ofWord(k.group(1)) : null;
        return new Label(found, percent);
    }

    static int clamp(String digits) {
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(digits)));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
```

`src/main/java/ru/smole/addon/feature/foraging/TreeChatParser.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.smole.addon.util.TextUtil;

/**
 * Reads the two chat lines a tree produces: {@code Dark Oak Tree progress: 45%} per hit
 * and {@code TREE REWARD! Oak Wood x617} at the end. The trailing {@code (3)} the server
 * appends at 100% is simply not part of either pattern.
 */
public final class TreeChatParser {

    public static final String DEFAULT_PROGRESS_REGEX =
        "(?i)\\b(dark\\s+oak|oak|birch|mushroom)\\s+tree\\s+progress:\\s*(\\d{1,3})\\s*%";
    public static final String DEFAULT_REWARD_REGEX = "(?i)tree\\s+reward!";

    /** {@code kind} is null when the line is a progress line for a kind we do not know. */
    public record Progress(TreeKind kind, int percent) {}

    private final Pattern progress;
    private final Pattern reward;

    public TreeChatParser(String progressRegex, String rewardRegex) {
        this.progress = Pattern.compile(progressRegex);
        this.reward = Pattern.compile(rewardRegex);
    }

    public Progress progress(String line) {
        if (line == null || line.isEmpty()) return null;
        Matcher m = progress.matcher(TextUtil.uncolored(line));
        if (!m.find() || m.groupCount() < 2) return null;
        return new Progress(TreeKind.ofWord(m.group(1)), TreeLabelParser.clamp(m.group(2)));
    }

    public boolean reward(String line) {
        if (line == null || line.isEmpty()) return false;
        return reward.matcher(TextUtil.uncolored(line)).find();
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.*Parser*"`
Expected: BUILD SUCCESSFUL, 13 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/TreeLabelParser.java src/main/java/ru/smole/addon/feature/foraging/TreeChatParser.java src/test/java/ru/smole/addon/feature/foraging/TreeLabelParserTest.java src/test/java/ru/smole/addon/feature/foraging/TreeChatParserTest.java
git commit -m "feat(foraging): read the regeneration label and the progress and reward lines"
```

---

### Task 4: `HologramTreeMatch`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/HologramTreeMatch.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/HologramTreeMatchTest.java`

**Interfaces:**
- Consumes: `TreeComponents.Tree`, `TreeKind`.
- Produces: `record Sighting(TreeKind kind, int percent, double x, double y, double z)`; `HologramTreeMatch.BELOW_SLACK = 1.0`, `ABOVE_SLACK = 4.0`; `static Tree match(Sighting sighting, List<Tree> trees, double radius)` — null when nothing qualifies.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/foraging/HologramTreeMatchTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HologramTreeMatchTest {

    private final Map<Long, TreeKind> world = new HashMap<>();

    private void trunk(TreeKind kind, int x, int z) {
        for (int y = 64; y < 70; y++) world.put(TreeKey.pack(x, y, z), kind);
    }

    private List<TreeComponents.Tree> trees() {
        return TreeComponents.build(world.keySet(), world::get);
    }

    private static HologramTreeMatch.Sighting at(TreeKind kind, double x, double y, double z) {
        return new HologramTreeMatch.Sighting(kind, 50, x, y, z);
    }

    @Test
    void the_label_goes_to_the_nearest_tree_of_its_kind() {
        trunk(TreeKind.BIRCH, 0, 0);
        trunk(TreeKind.BIRCH, 6, 0);

        TreeComponents.Tree hit = HologramTreeMatch.match(at(TreeKind.BIRCH, 5.5, 67, 0.5), trees(), 6.0);

        assertEquals(6, TreeKey.x(hit.id()));
    }

    @Test
    void kind_is_checked_before_distance() {
        trunk(TreeKind.DARK_OAK, 0, 0);       // right under the label
        trunk(TreeKind.MUSHROOM, 4, 0);       // further away, but the label says mushroom

        TreeComponents.Tree hit = HologramTreeMatch.match(at(TreeKind.MUSHROOM, 0.5, 67, 0.5), trees(), 6.0);

        assertEquals(TreeKind.MUSHROOM, hit.kind());
    }

    @Test
    void a_label_beyond_the_radius_matches_nothing() {
        trunk(TreeKind.OAK, 0, 0);

        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 8.5, 67, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_above_the_crown_still_counts_and_far_above_does_not() {
        trunk(TreeKind.OAK, 0, 0);   // logs at y 64..69, tops out at 70.0

        assertEquals(TreeKind.OAK, HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 73.5, 0.5), trees(), 6.0).kind());
        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 75.0, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_just_under_the_base_counts_and_deep_under_does_not() {
        trunk(TreeKind.OAK, 0, 0);

        assertEquals(TreeKind.OAK, HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 63.5, 0.5), trees(), 6.0).kind());
        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 62.0, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_without_a_kind_matches_nothing() {
        trunk(TreeKind.OAK, 0, 0);

        assertNull(HologramTreeMatch.match(at(null, 0.5, 67, 0.5), trees(), 6.0));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.HologramTreeMatchTest"`
Expected: compilation failure, `HologramTreeMatch` does not exist.

- [ ] **Step 3: Write the implementation**

`src/main/java/ru/smole/addon/feature/foraging/HologramTreeMatch.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.List;

import ru.smole.addon.feature.foraging.TreeComponents.Tree;

/**
 * Which tree a floating label stands at. Kind first, distance second: a birch grove puts
 * four labels within a few blocks of each other, and a {@code MUSHROOM TREE} label has been
 * seen standing between a mushroom stem and a dark oak. Distance alone misfiles both; a
 * label may only ever claim a tree of the kind it names.
 *
 * <p>Vertically the label sits anywhere from mid-trunk to a few blocks over the crown, so
 * the window runs from just under the lowest log to {@link #ABOVE_SLACK} over the highest.
 */
public final class HologramTreeMatch {

    public record Sighting(TreeKind kind, int percent, double x, double y, double z) {}

    public static final double BELOW_SLACK = 1.0;
    public static final double ABOVE_SLACK = 4.0;

    private HologramTreeMatch() {}

    /** The tree this label belongs to, or null. {@code radius} is horizontal, to the nearest log. */
    public static Tree match(Sighting sighting, List<Tree> trees, double radius) {
        if (sighting.kind() == null) return null;
        double radiusSq = radius * radius;

        Tree best = null;
        double bestSq = Double.MAX_VALUE;
        for (Tree tree : trees) {
            if (tree.kind() != sighting.kind()) continue;
            if (sighting.y() < tree.minY() - BELOW_SLACK) continue;
            if (sighting.y() > tree.maxY() + 1 + ABOVE_SLACK) continue;

            double d = tree.nearestHorizontalDistSq(sighting.x(), sighting.z());
            if (d > radiusSq || d >= bestSq) continue;
            best = tree;
            bestSq = d;
        }
        return best;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.HologramTreeMatchTest"`
Expected: BUILD SUCCESSFUL, 6 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/HologramTreeMatch.java src/test/java/ru/smole/addon/feature/foraging/HologramTreeMatchTest.java
git commit -m "feat(foraging): a label claims the nearest tree of the kind it names"
```

---

### Task 5: `TreeAvailabilityPolicy` and `TreeCommitPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicy.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/TreeCommitPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicyTest.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/TreeCommitPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `TreeAvailabilityPolicy.NEVER = Long.MIN_VALUE`, `REGEN_GRACE_MS = 3_000L`, `enum State { AVAILABLE, REGENERATING, DONE, STALLED }`, `static State state(long nowMs, long lastRegenSeenMs, boolean nearLabelScan, long doneAtMs, long stalledAtMs, long memoryMs, long stallExcludeMs)`. `TreeCommitPolicy.NONE = Long.MIN_VALUE`, `record Candidate(long id, double horizontalDistSq, boolean eligible)`, `static long choose(long currentId, List<Candidate> candidates)`.

- [ ] **Step 1: Write the failing tests**

`src/test/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicyTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.NEVER;
import static ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;

class TreeAvailabilityPolicyTest {

    private static final long MEMORY = 240_000L;
    private static final long STALL = 120_000L;

    @Test
    void a_tree_with_no_history_is_available() {
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(1_000_000L, NEVER, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void a_label_seen_just_now_means_regenerating() {
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(10_000L, 9_000L, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void near_the_scan_a_label_gone_for_the_grace_frees_the_tree() {
        long seen = 10_000L;
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(seen + TreeAvailabilityPolicy.REGEN_GRACE_MS - 1, seen, true, NEVER, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(seen + TreeAvailabilityPolicy.REGEN_GRACE_MS, seen, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void far_from_the_scan_the_memory_holds_the_tree_regenerating() {
        long seen = 10_000L;
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(seen + MEMORY - 1, seen, false, NEVER, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(seen + MEMORY, seen, false, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void done_holds_for_the_memory_and_then_frees() {
        long done = 10_000L;
        assertEquals(State.DONE,
            TreeAvailabilityPolicy.state(done + MEMORY - 1, NEVER, true, done, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(done + MEMORY, NEVER, true, done, NEVER, MEMORY, STALL));
    }

    @Test
    void a_label_outranks_done() {
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(10_000L, 9_500L, true, 9_000L, NEVER, MEMORY, STALL));
    }

    @Test
    void stalled_outranks_everything_until_its_exclusion_expires() {
        long stalled = 10_000L;
        assertEquals(State.STALLED,
            TreeAvailabilityPolicy.state(stalled + STALL - 1, stalled + STALL - 2, true, stalled, stalled, MEMORY, STALL));
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(stalled + STALL, stalled + STALL - 1, true, stalled, stalled, MEMORY, STALL));
    }
}
```

`src/test/java/ru/smole/addon/feature/foraging/TreeCommitPolicyTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.foraging.TreeCommitPolicy.Candidate;
import static ru.smole.addon.feature.foraging.TreeCommitPolicy.NONE;

class TreeCommitPolicyTest {

    @Test
    void with_nothing_held_the_nearest_eligible_tree_wins() {
        long chosen = TreeCommitPolicy.choose(NONE, List.of(
            new Candidate(1L, 25.0, true),
            new Candidate(2L, 9.0, true),
            new Candidate(3L, 4.0, false)));

        assertEquals(2L, chosen);
    }

    @Test
    void a_held_tree_is_kept_even_when_a_nearer_one_appears() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(
            new Candidate(1L, 25.0, true),
            new Candidate(2L, 9.0, true)));

        assertEquals(1L, chosen);
    }

    @Test
    void a_held_tree_that_stopped_being_eligible_is_replaced() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(
            new Candidate(1L, 25.0, false),
            new Candidate(2L, 9.0, true)));

        assertEquals(2L, chosen);
    }

    @Test
    void a_held_tree_that_vanished_is_replaced() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(new Candidate(2L, 9.0, true)));

        assertEquals(2L, chosen);
    }

    @Test
    void nothing_eligible_means_nothing_held() {
        assertEquals(NONE, TreeCommitPolicy.choose(1L, List.of(new Candidate(1L, 1.0, false))));
        assertEquals(NONE, TreeCommitPolicy.choose(NONE, List.of()));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.Tree*Policy*"`
Expected: compilation failure, the two policies do not exist.

- [ ] **Step 3: Write the implementations**

`src/main/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicy.java`:

```java
package ru.smole.addon.feature.foraging;

/**
 * Whether a tree may be worked, from the clocks its record carries. Precedence is
 * STALLED, then REGENERATING, then DONE, then AVAILABLE.
 *
 * <p>A label is an entity and unloads with distance, so "no label seen" means two
 * different things: near the scan it means the tree is ready (after a short grace for a
 * scan that missed a tick); far from it, it means nothing, and the last sighting is
 * trusted for {@code memoryMs}. Without that, a tree the module walked away from would
 * look ready the moment its label dropped out of tracking range.
 */
public final class TreeAvailabilityPolicy {

    public static final long NEVER = Long.MIN_VALUE;
    public static final long REGEN_GRACE_MS = 3_000L;

    public enum State { AVAILABLE, REGENERATING, DONE, STALLED }

    private TreeAvailabilityPolicy() {}

    public static State state(long nowMs, long lastRegenSeenMs, boolean nearLabelScan,
                              long doneAtMs, long stalledAtMs, long memoryMs, long stallExcludeMs) {
        if (stalledAtMs != NEVER && nowMs - stalledAtMs < stallExcludeMs) return State.STALLED;
        if (lastRegenSeenMs != NEVER) {
            long hold = nearLabelScan ? REGEN_GRACE_MS : memoryMs;
            if (nowMs - lastRegenSeenMs < hold) return State.REGENERATING;
        }
        if (doneAtMs != NEVER && nowMs - doneAtMs < memoryMs) return State.DONE;
        return State.AVAILABLE;
    }
}
```

`src/main/java/ru/smole/addon/feature/foraging/TreeCommitPolicy.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.List;

/**
 * Which tree to work. The nearest eligible one — and, once chosen, that one until it
 * stops being eligible or vanishes, however near a newcomer is. Sticky on purpose: the
 * server's progress is per tree, and two trees side by side would otherwise split the hits.
 */
public final class TreeCommitPolicy {

    public static final long NONE = Long.MIN_VALUE;

    public record Candidate(long id, double horizontalDistSq, boolean eligible) {}

    private TreeCommitPolicy() {}

    public static long choose(long currentId, List<Candidate> candidates) {
        for (Candidate c : candidates) {
            if (c.id() == currentId && c.eligible()) return currentId;
        }
        Candidate best = null;
        for (Candidate c : candidates) {
            if (!c.eligible()) continue;
            if (best == null || c.horizontalDistSq() < best.horizontalDistSq()) best = c;
        }
        return best == null ? NONE : best.id();
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.Tree*Policy*"`
Expected: BUILD SUCCESSFUL, 12 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicy.java src/main/java/ru/smole/addon/feature/foraging/TreeCommitPolicy.java src/test/java/ru/smole/addon/feature/foraging/TreeAvailabilityPolicyTest.java src/test/java/ru/smole/addon/feature/foraging/TreeCommitPolicyTest.java
git commit -m "feat(foraging): when a tree may be worked, and which one to hold"
```

---

### Task 6: `ChopStallPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/ChopStallPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/ChopStallPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `ChopStallPolicy` (stateful, one per module): `NEVER = Long.MIN_VALUE`; `enum Verdict { NONE, CHOP_STALL, APPROACH_TIMEOUT }`; `void commit(long nowMs)`, `void release()`, `boolean committed()`, `void chopping(long nowMs)`, `void progress(long nowMs)`, `Verdict verdict(long nowMs, boolean chopping, long chopStallMs, long approachTimeoutMs)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/foraging/ChopStallPolicyTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.feature.foraging.ChopStallPolicy.Verdict;

class ChopStallPolicyTest {

    private static final long CHOP = 15_000L;
    private static final long APPROACH = 45_000L;

    @Test
    void nothing_committed_never_stalls() {
        ChopStallPolicy p = new ChopStallPolicy();
        assertFalse(p.committed());
        assertEquals(Verdict.NONE, p.verdict(1_000_000L, true, CHOP, APPROACH));
    }

    @Test
    void a_tree_never_reached_times_out_on_the_approach_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        assertTrue(p.committed());
        assertEquals(Verdict.NONE, p.verdict(APPROACH - 1, false, CHOP, APPROACH));
        assertEquals(Verdict.APPROACH_TIMEOUT, p.verdict(APPROACH, false, CHOP, APPROACH));
    }

    @Test
    void chopping_without_progress_stalls_on_the_chop_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        assertEquals(Verdict.NONE, p.verdict(10_000L + CHOP - 1, true, CHOP, APPROACH));
        assertEquals(Verdict.CHOP_STALL, p.verdict(10_000L + CHOP, true, CHOP, APPROACH));
    }

    @Test
    void progress_resets_the_chop_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        p.progress(20_000L);
        assertEquals(Verdict.NONE, p.verdict(20_000L + CHOP - 1, true, CHOP, APPROACH));
        assertEquals(Verdict.CHOP_STALL, p.verdict(20_000L + CHOP, true, CHOP, APPROACH));
    }

    @Test
    void reaching_the_tree_stops_the_approach_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(APPROACH - 1);
        assertEquals(Verdict.NONE, p.verdict(APPROACH + 1, true, CHOP, APPROACH));
    }

    @Test
    void walking_away_after_chopping_restarts_the_approach_clock_from_the_last_chop() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        assertEquals(Verdict.NONE, p.verdict(10_000L + APPROACH - 1, false, CHOP, APPROACH));
        assertEquals(Verdict.APPROACH_TIMEOUT, p.verdict(10_000L + APPROACH, false, CHOP, APPROACH));
    }

    @Test
    void release_and_recommit_start_fresh() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(5_000L);
        p.release();
        assertFalse(p.committed());
        assertEquals(Verdict.NONE, p.verdict(1_000_000L, true, CHOP, APPROACH));
        p.commit(1_000_000L);
        assertEquals(Verdict.NONE, p.verdict(1_000_000L + APPROACH - 1, false, CHOP, APPROACH));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.ChopStallPolicyTest"`
Expected: compilation failure, `ChopStallPolicy` does not exist.

- [ ] **Step 3: Write the implementation**

`src/main/java/ru/smole/addon/feature/foraging/ChopStallPolicy.java`:

```java
package ru.smole.addon.feature.foraging;

/**
 * Two clocks against the committed tree. While chopping, no progress line for
 * {@code chopStallMs} means the server is refusing this tree — wrong tool, protected, a
 * log the client can reach and the server disagrees. While not chopping, {@code
 * approachTimeoutMs} since the commit (or since the last chop) means the pathfinder cannot
 * get there. Either verdict is the caller's cue to mark the tree stalled and move on.
 */
public final class ChopStallPolicy {

    public static final long NEVER = Long.MIN_VALUE;

    public enum Verdict { NONE, CHOP_STALL, APPROACH_TIMEOUT }

    private long committedAt = NEVER;
    private long firstChopAt = NEVER;
    private long lastChopAt = NEVER;
    private long lastProgressAt = NEVER;

    public void commit(long nowMs) {
        committedAt = nowMs;
        firstChopAt = NEVER;
        lastChopAt = NEVER;
        lastProgressAt = NEVER;
    }

    public void release() {
        committedAt = NEVER;
        firstChopAt = NEVER;
        lastChopAt = NEVER;
        lastProgressAt = NEVER;
    }

    public boolean committed() {
        return committedAt != NEVER;
    }

    /** Call once per tick spent in MINING against the committed tree. */
    public void chopping(long nowMs) {
        if (firstChopAt == NEVER) firstChopAt = nowMs;
        lastChopAt = nowMs;
    }

    public void progress(long nowMs) {
        lastProgressAt = nowMs;
    }

    public Verdict verdict(long nowMs, boolean chopping, long chopStallMs, long approachTimeoutMs) {
        if (committedAt == NEVER) return Verdict.NONE;
        if (chopping && firstChopAt != NEVER) {
            long base = Math.max(firstChopAt, lastProgressAt);
            return nowMs - base >= chopStallMs ? Verdict.CHOP_STALL : Verdict.NONE;
        }
        long base = firstChopAt == NEVER ? committedAt : Math.max(lastChopAt, lastProgressAt);
        return nowMs - base >= approachTimeoutMs ? Verdict.APPROACH_TIMEOUT : Verdict.NONE;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.ChopStallPolicyTest"`
Expected: BUILD SUCCESSFUL, 7 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/ChopStallPolicy.java src/test/java/ru/smole/addon/feature/foraging/ChopStallPolicyTest.java
git commit -m "feat(foraging): the chop-stall and approach-timeout clocks"
```

---

### Task 7: `ForagingToolPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/ForagingToolPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/foraging/ForagingToolPolicyTest.java`

**Interfaces:**
- Consumes: `TreeKind.mushroom()`, `TextUtil.uncolored`.
- Produces: `ForagingToolPolicy.NONE = -1`; `static boolean nameMatches(String text, String needle)`; `static int slotFor(TreeKind kind, List<String> hotbarNames, float[] speeds, int currentSlot, String mushroomAxeName, String axeName)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/foraging/ForagingToolPolicyTest.java`:

```java
package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.feature.foraging.ForagingToolPolicy.NONE;

class ForagingToolPolicyTest {

    private static final String MUSHROOM = "Mushroom Axe";
    private static final String AXE = "Axe";

    private static final List<String> HOTBAR = List.of(
        "Stone Axe", "§bMushroom Axe", "Iron Pickaxe", "Diamond Axe", "", "", "", "", "");
    private static final float[] SPEEDS = {4f, 8f, 1f, 8f, 1f, 1f, 1f, 1f, 1f};

    @Test
    void names_match_as_a_colour_stripped_case_insensitive_substring() {
        assertTrue(ForagingToolPolicy.nameMatches("§bMushroom Axe", "mushroom axe"));
        assertTrue(ForagingToolPolicy.nameMatches("Diamond Axe", "Axe"));
        assertTrue(ForagingToolPolicy.nameMatches("Iron Pickaxe", "Axe"));   // substring: the word test is isAxeName
        assertFalse(ForagingToolPolicy.isAxeName("Iron Pickaxe", "Axe"));
        assertTrue(ForagingToolPolicy.isAxeName("Diamond Axe", "Axe"));
        assertFalse(ForagingToolPolicy.nameMatches(null, "Axe"));
        assertFalse(ForagingToolPolicy.nameMatches("Diamond Axe", " "));
    }

    @Test
    void a_mushroom_tree_takes_the_mushroom_axe() {
        assertEquals(1, ForagingToolPolicy.slotFor(TreeKind.MUSHROOM, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void a_mushroom_tree_without_the_mushroom_axe_has_no_tool() {
        List<String> hotbar = List.of("Stone Axe", "Diamond Axe", "", "", "", "", "", "", "");
        assertEquals(NONE, ForagingToolPolicy.slotFor(TreeKind.MUSHROOM, hotbar, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void an_oak_takes_the_fastest_axe_that_is_not_the_mushroom_axe() {
        // slot 1 (Mushroom Axe, 8f) and slot 3 (Diamond Axe, 8f) tie on speed; the mushroom
        // axe is excluded by name, so the diamond axe wins over the stone one.
        assertEquals(3, ForagingToolPolicy.slotFor(TreeKind.OAK, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void a_pickaxe_is_not_an_axe_even_though_the_word_is_inside_it() {
        List<String> hotbar = List.of("Iron Pickaxe", "", "", "", "", "", "", "", "");
        float[] speeds = {6f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f};
        assertEquals(NONE, ForagingToolPolicy.slotFor(TreeKind.OAK, hotbar, speeds, 0, MUSHROOM, AXE));
    }

    @Test
    void a_tie_keeps_the_slot_already_held() {
        List<String> hotbar = List.of("Diamond Axe", "Diamond Axe", "", "", "", "", "", "", "");
        float[] speeds = {8f, 8f, 1f, 1f, 1f, 1f, 1f, 1f, 1f};
        assertEquals(1, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 1, MUSHROOM, AXE));
        assertEquals(0, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 0, MUSHROOM, AXE));
        assertEquals(0, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 5, MUSHROOM, AXE));
    }

    @Test
    void no_kind_means_no_tool() {
        assertEquals(NONE, ForagingToolPolicy.slotFor(null, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.ForagingToolPolicyTest"`
Expected: compilation failure, `ForagingToolPolicy` does not exist.

- [ ] **Step 3: Write the implementation**

`src/main/java/ru/smole/addon/feature/foraging/ForagingToolPolicy.java`:

```java
package ru.smole.addon.feature.foraging;

import java.util.List;
import java.util.Locale;

import ru.smole.addon.util.TextUtil;

/**
 * Which hotbar slot to hold for a kind of tree. A mushroom tree takes the Mushroom Axe and
 * nothing else — the axe "only harvests connected mushroom stems". Every other kind takes
 * the fastest axe that is NOT the Mushroom Axe, a tie keeping the slot already held so the
 * hotbar does not flicker between equals. No suitable slot means the kind is not eligible.
 *
 * <p>"Pickaxe" contains "axe"; the word boundary in {@link #isAxeName} is what keeps the
 * pickaxe out.
 */
public final class ForagingToolPolicy {

    public static final int NONE = -1;

    private ForagingToolPolicy() {}

    /** True when {@code text}, stripped of colour codes, contains {@code needle} in any case. */
    public static boolean nameMatches(String text, String needle) {
        if (text == null || text.isEmpty() || needle == null) return false;
        String wanted = needle.trim();
        if (wanted.isEmpty()) return false;
        return TextUtil.uncolored(text).toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT));
    }

    /** {@link #nameMatches} on a whole word, so "Pickaxe" does not answer to "Axe". */
    static boolean isAxeName(String text, String needle) {
        if (text == null || text.isEmpty() || needle == null) return false;
        String wanted = needle.trim().toLowerCase(Locale.ROOT);
        if (wanted.isEmpty()) return false;
        String plain = TextUtil.uncolored(text).toLowerCase(Locale.ROOT);
        int at = plain.indexOf(wanted);
        while (at >= 0) {
            boolean startOk = at == 0 || !Character.isLetter(plain.charAt(at - 1));
            int end = at + wanted.length();
            boolean endOk = end == plain.length() || !Character.isLetter(plain.charAt(end));
            if (startOk && endOk) return true;
            at = plain.indexOf(wanted, at + 1);
        }
        return false;
    }

    public static int slotFor(TreeKind kind, List<String> hotbarNames, float[] speeds, int currentSlot,
                              String mushroomAxeName, String axeName) {
        if (kind == null) return NONE;
        int slots = Math.min(hotbarNames.size(), speeds.length);

        if (kind.mushroom()) {
            for (int i = 0; i < slots; i++) {
                if (nameMatches(hotbarNames.get(i), mushroomAxeName)) return i;
            }
            return NONE;
        }

        int best = NONE;
        float bestSpeed = -Float.MAX_VALUE;
        for (int i = 0; i < slots; i++) {
            String name = hotbarNames.get(i);
            if (!isAxeName(name, axeName) || nameMatches(name, mushroomAxeName)) continue;
            float speed = speeds[i];
            if (speed > bestSpeed || (speed == bestSpeed && i == currentSlot)) {
                best = i;
                bestSpeed = speed;
            }
        }
        return best;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.foraging.ForagingToolPolicyTest"`
Expected: BUILD SUCCESSFUL, 7 tests pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/ForagingToolPolicy.java src/test/java/ru/smole/addon/feature/foraging/ForagingToolPolicyTest.java
git commit -m "feat(foraging): the mushroom axe for mushroom trees, the fastest other axe for the rest"
```

---

### Task 8: `MinerSettings.Profile` and the diagnostics tag

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java:304` and `:659`

**Interfaces:**
- Consumes: nothing new.
- Produces: `enum MinerSettings.Profile { MINER, FORAGER }` with `public final String diagTag`, `public final MineMode mineMode`, `public final boolean minerKnobs`; `public final Profile profile` on `MinerSettings`; constructor `MinerSettings(Settings settings, Profile profile)`; the old `MinerSettings(Settings)` delegates with `Profile.MINER`.

The profile changes two defaults and nine visibilities and nothing else. Under MINER every value is what it is today.

- [ ] **Step 1: Add the enum, the field and the constructor**

In `MinerSettings.java`, directly after `public final class MinerSettings {`, add:

```java
    /**
     * Which module this panel belongs to. The miner shows every knob; the forager is a
     * SuperMiner in Hold mode with the block filter replaced by tree kinds, so it hides the
     * knobs that would contradict that and defaults the two that matter. No logic reads the
     * profile — only defaults and visibility do.
     */
    public enum Profile {
        MINER("SM", MineMode.Sweep, true),
        FORAGER("AF", MineMode.Hold, false);

        /** The two letters in front of every diagnostics line: {@code [SM diag]}, {@code [AF diag]}. */
        public final String diagTag;
        public final MineMode mineMode;
        /** Whether the mining-only knobs (mode, tools, block filter, scan band) are shown. */
        public final boolean minerKnobs;

        Profile(String diagTag, MineMode mineMode, boolean minerKnobs) {
            this.diagTag = diagTag;
            this.mineMode = mineMode;
            this.minerKnobs = minerKnobs;
        }
    }

    public final Profile profile;
```

Replace the constructor head

```java
    public MinerSettings(Settings settings) {
        compiledFailsafeKeywords = ChatKeywords.NONE;
```

with

```java
    public MinerSettings(Settings settings) {
        this(settings, Profile.MINER);
    }

    public MinerSettings(Settings settings, Profile profile) {
        this.profile = profile;
        compiledFailsafeKeywords = ChatKeywords.NONE;
```

- [ ] **Step 2: Apply the profile to the two defaults and nine visibilities**

Each edit is one builder chain in the constructor. Find the setting by its `.name(...)` string.

`mine-mode`: replace `.defaultValue(MineMode.Sweep)` with

```java
            .defaultValue(profile.mineMode)
            .visible(() -> profile.minerKnobs)
```

`debug-observe-manual`: after `.defaultValue(false)` add `.visible(() -> profile.minerKnobs)`.

`scan-height`: after `.sliderRange(3, 24)` add `.visible(() -> profile.minerKnobs)`.

`auto-tool`: after `.defaultValue(false)` add `.visible(() -> profile.minerKnobs)`.

`only-pickaxe`: replace

```java
            .defaultValue(true)
            .visible(() -> !autoTool.get())
```

with

```java
            .defaultValue(profile.minerKnobs)
            .visible(() -> profile.minerKnobs && !autoTool.get())
```

`list-mode`: after `.defaultValue(ListMode.Blacklist)` add `.visible(() -> profile.minerKnobs)`.

`blacklist`: replace `.visible(() -> listMode.get() == ListMode.Blacklist)` with `.visible(() -> profile.minerKnobs && listMode.get() == ListMode.Blacklist)`.

`whitelist`: replace `.visible(() -> listMode.get() == ListMode.Whitelist)` with `.visible(() -> profile.minerKnobs && listMode.get() == ListMode.Whitelist)`.

`select-block-bind`: after `.defaultValue(Keybind.none())` add `.visible(() -> profile.minerKnobs)`.

- [ ] **Step 3: Tag the diagnostics lines**

In `MinerDiagnostics.java` line 304, replace

```java
            "[SM cfg] mode %s | area %s | range %.1f near %.1f | "
```

with

```java
            "[" + cfg.profile.diagTag + " cfg] mode %s | area %s | range %.1f near %.1f | "
```

and at line 659 replace

```java
        SmoleAddon.LOG.info(String.format("[SM diag %.1fs] %.1f BPS%s (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
```

with

```java
        SmoleAddon.LOG.info(String.format("[" + cfg.profile.diagTag + " diag %.1fs] %.1f BPS%s (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
```

- [ ] **Step 4: Build and run the whole suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL; every existing test still passes (`MinerDiagnosticsFormatTest` included — if it pins the literal `[SM diag` prefix it still matches, because MINER's tag is `SM`).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java
git commit -m "refactor(superminer): a settings profile — the forager is a miner with nine knobs hidden and two defaults moved"
```

---

### Task 9: `BlockScanner.setGate`

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java` (`wantedAt` at ~line 112, `collect` at ~line 258)

**Interfaces:**
- Produces: `public void setGate(java.util.function.LongPredicate gate)` on `BlockScanner`; the gate is consulted with `BlockPos.asLong`-packed keys in `collect()` and `wantedAt()`; default passes everything.

- [ ] **Step 1: Add the field and the setter**

After `private final BreakGrantWatch grants = new BreakGrantWatch();` add:

```java
    /**
     * A veto over positions the list and the area would otherwise want. The forager puts
     * its trees behind it — a regenerating tree's logs are ordinary logs to the filter.
     * Keys are {@code BlockPos.asLong}. Consulted by the scan AND by {@link #wantedAt},
     * because the break driver holds the attack on whatever wanted block the crosshair
     * rests on, and the head crosses neighbours on its way to the target.
     */
    private LongPredicate gate = key -> true;

    public void setGate(LongPredicate gate) {
        this.gate = gate == null ? key -> true : gate;
    }
```

Add `import java.util.function.LongPredicate;` to the imports.

- [ ] **Step 2: Consult it in `wantedAt`**

Replace

```java
    public boolean wantedAt(BlockPos pos) {
        if (blockSet.contains(pos)) return true;
```

with

```java
    public boolean wantedAt(BlockPos pos) {
        if (!gate.test(pos.asLong())) return false;
        if (blockSet.contains(pos)) return true;
```

- [ ] **Step 3: Consult it in `collect`**

In `collect(...)`, replace

```java
                    if (!listAllows(mode, wl, bl, blockState.getBlock())) continue;

                    blocks.add(probe.immutable());
```

with

```java
                    if (!listAllows(mode, wl, bl, blockState.getBlock())) continue;
                    if (!gate.test(probe.asLong())) continue;

                    blocks.add(probe.immutable());
```

- [ ] **Step 4: Build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java
git commit -m "refactor(superminer): a gate in front of the scanner, consulted by the scan and by wantedAt"
```

---

### Task 10: `SuperMiner` hooks and mutual exclusion

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Produces, for a subclass in package `ru.smole.addon.feature`: `protected SuperMiner(String name, String description)`; `protected MinerSettings.Profile profile()` (MINER); `protected void afterScan()` (no-op, called right after `scanner.tickScan()`); `protected int stuckBreakTicks()` (20); `protected boolean breakByAir()` (true); `protected void recordBreak(BlockPos w, boolean named)` (null-safe `w`); package-private `stateMachine`; the existing package-private `cfg`, `scanner`, `selector`, `diag`, and static `nowMs()`.

The reference points below are line numbers in the file as it is on `master`; use the quoted code, not the numbers, to find them.

- [ ] **Step 1: The profile and the settings field (line 77)**

Replace

```java
    final MinerSettings cfg = new MinerSettings(settings);
```

with

```java
    /**
     * Built through {@link #profile()} from a field initialiser, so a subclass can pick its
     * profile without every field that depends on {@code cfg} moving into the constructor.
     * Calling an overridable method from an initialiser is safe here for one reason only:
     * the override returns a constant and reads no field of its own. Keep it that way.
     */
    final MinerSettings cfg = new MinerSettings(settings, profile());

    protected MinerSettings.Profile profile() {
        return MinerSettings.Profile.MINER;
    }
```

- [ ] **Step 2: The position breaker's callback (line 147) and the state machine's visibility (line 149)**

Replace

```java
    final PositionBreaker positionBreaker =
        new PositionBreaker(cfg, scanner, exclusions, diag, breakRate, this::onPositionBreak);

    private final MinerStateMachine stateMachine = new MinerStateMachine(
```

with

```java
    final PositionBreaker positionBreaker =
        new PositionBreaker(cfg, scanner, exclusions, diag, breakRate, w -> recordBreak(w, true));

    final MinerStateMachine stateMachine = new MinerStateMachine(
```

- [ ] **Step 3: The constructors (line 153)**

Replace

```java
    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
        descent.bindAscent(ascent::ascendNow);
```

with

```java
    public SuperMiner() {
        this("super-miner", "Mines blocks with realistic head movement pattern like a real player.");
    }

    protected SuperMiner(String name, String description) {
        super(SmoleAddon.CATEGORY, name, description);
        descent.bindAscent(ascent::ascendNow);
```

- [ ] **Step 4: Mutual exclusion and the session flag (onActivate / onDeactivate, lines 196–260)**

Add a field next to `private String lastScreenName = null;`:

```java
    /**
     * Set once onActivate got past the mutual-exclusion check. onDeactivate is reachable
     * for a session that never began — the check toggles the module back off from inside
     * onActivate — and must not tear down a failsafe, a path service or a session limiter
     * that were never started.
     */
    private boolean sessionBegan = false;
```

Replace the head of `onActivate`

```java
    @Override
    public void onActivate() {
        stateMachine.reset();
```

with

```java
    @Override
    public void onActivate() {
        for (Module other : Modules.get().getAll()) {
            if (other != this && other instanceof SuperMiner && other.isActive()) {
                warning(other.name + " is already driving the head and the body — turn it off first.");
                toggle();
                return;
            }
        }
        sessionBegan = true;
        stateMachine.reset();
```

Replace the head of `onDeactivate`

```java
    @Override
    public void onDeactivate() {
        sessionLimiter.onDeactivate(nowMs());
```

with

```java
    @Override
    public void onDeactivate() {
        if (!sessionBegan) return;
        sessionBegan = false;
        sessionLimiter.onDeactivate(nowMs());
```

Add `import meteordevelopment.meteorclient.systems.modules.Modules;` to the imports (`Module` is already imported).

- [ ] **Step 5: The block-turned-to-air branch and the stuck limit (onTick, lines 361–421)**

Replace

```java
            if (mc.level.getBlockState(w).isAir()) {
                brokeThisTick = true;
                // The break itself, against what the tool claimed: on a mine that takes the
                // block off the start packet these disagree by an order of magnitude, and
                // every policy keyed on break time needs to hear it. See BreakGrantWatch.
                if (bpsWatchType >= 0 && bpsWatchPredicted > 0) {
```

with

```java
            if (mc.level.getBlockState(w).isAir()) {
                brokeThisTick = true;
            }
            if (brokeThisTick && breakByAir()) {
                // The break itself, against what the tool claimed: on a mine that takes the
                // block off the start packet these disagree by an order of magnitude, and
                // every policy keyed on break time needs to hear it. See BreakGrantWatch.
                if (bpsWatchType >= 0 && bpsWatchPredicted > 0) {
```

(The closing brace of the original `if (...isAir())` block now closes the `if (brokeThisTick && breakByAir())` block; nothing else in that block changes.)

Replace

```java
                int stuckLimit = Math.max(STUCK_BREAK_TICKS, held.breakTicks * STUCK_BREAK_SLACK);
```

with

```java
                int stuckLimit = Math.max(stuckBreakTicks(), held.breakTicks * STUCK_BREAK_SLACK);
```

- [ ] **Step 6: The hook after the scan (onTick, line 459)**

Replace

```java
        scanner.tickScan();
        if (cfg.diagnostics.get()) diag.sampleScan(scanner.blocks.size());
```

with

```java
        scanner.tickScan();
        afterScan();
        if (cfg.diagnostics.get()) diag.sampleScan(scanner.blocks.size());
```

- [ ] **Step 7: The hooks themselves and `recordBreak` (replace `onPositionBreak`, lines 704–722)**

Replace the whole `onPositionBreak` method

```java
    private void onPositionBreak(BlockPos w) {
        if (mc.player == null || mc.level == null) return;
        notifications.recordBreak(nowMs());
        breakRate.record(BreakRateLimiter.tickOf(nowMs()));
        if (cfg.diagnostics.get()) diag.recordBreakAim(breakOffAxisDeg(w), true);
        stateMachine.onBlockBroke();
        BlockPos feet = mc.player.blockPosition();
        diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(), w.getZ() - feet.getZ());
        selector.onGenuineBreak();

        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        if (bpsWatchId == w.asLong()) {
            bpsWatchId = Long.MIN_VALUE;
            bpsWatchDoor = false;
            bpsWatchDoorId = null;
            stuckWatchTicks = 0;
        }
    }
```

with

```java
    /**
     * A break that did not come from watching a block turn to air: a named break the
     * position breaker sent ({@code named}), or a hit the server credited in chat (the
     * forager, {@code !named}). Same bookkeeping either way; {@code w} may be null when the
     * credit arrives between targets, in which case only the per-block figures are skipped.
     */
    protected void recordBreak(BlockPos w, boolean named) {
        if (mc.player == null || mc.level == null) return;
        notifications.recordBreak(nowMs());
        breakRate.record(BreakRateLimiter.tickOf(nowMs()));
        if (cfg.diagnostics.get() && w != null) diag.recordBreakAim(breakOffAxisDeg(w), named);
        stateMachine.onBlockBroke();
        if (w != null) {
            BlockPos feet = mc.player.blockPosition();
            diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(), w.getZ() - feet.getZ());
        }
        selector.onGenuineBreak();

        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        if (!named || (w != null && bpsWatchId == w.asLong())) {
            bpsWatchId = Long.MIN_VALUE;
            bpsWatchDoor = false;
            bpsWatchDoorId = null;
            stuckWatchTicks = 0;
        }
    }

    /** Runs every tick right after the scan and before the state machine. The forager's seam. */
    protected void afterScan() { }

    /** Ticks a held, unbroken block may sit under the crosshair before it is excluded as stuck. */
    protected int stuckBreakTicks() {
        return STUCK_BREAK_TICKS;
    }

    /**
     * Whether a watched block turning to air counts as a break. True on a mine. False where
     * the server credits hits some other way and restores the block — counting the client's
     * own air prediction there would count every hit twice.
     */
    protected boolean breakByAir() {
        return true;
    }
```

- [ ] **Step 8: Build and run the whole suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, every existing test passes.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "refactor(superminer): a protected constructor, five hooks and mutual exclusion between miner flavours"
```

---

### Task 11: `ForagingSettings` and `ForagingBlocks`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingSettings.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingBlocks.java`

**Interfaces:**
- Consumes: `TreeKind`, `TreeLabelParser.DEFAULT_*`, `TreeChatParser.DEFAULT_*`.
- Produces: `ForagingSettings(Settings settings)` with public `Setting<Boolean> chopOak, chopBirch, chopDarkOak, chopMushroom, renderTrees`; `Setting<String> mushroomAxeName, axeName, hologramRegex, kindRegex, progressRegex, rewardRegex`; `Setting<Double> hologramRadius`; `Setting<Integer> treeMemorySeconds, hitTimeoutTicks, chopStallSeconds, approachTimeoutSeconds, stallExcludeSeconds`; `boolean kindEnabled(TreeKind)`. `ForagingBlocks.stateOf(TreeKind) → BlockState`, `ForagingBlocks.kindOf(BlockState) → TreeKind` (null for non-logs).

No unit test: both classes are Minecraft-typed. Verification is `./gradlew build`.

- [ ] **Step 1: Write `ForagingSettings`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingSettings.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.Settings;
import meteordevelopment.meteorclient.settings.StringSetting;
import ru.smole.addon.feature.foraging.TreeChatParser;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.feature.foraging.TreeLabelParser;

/**
 * The Foraging group. Every pattern is a setting for the same reason the failsafe keywords
 * are: the wording is the server's, and it changes without a rebuild.
 */
public final class ForagingSettings {

    public final Setting<Boolean> chopOak;
    public final Setting<Boolean> chopBirch;
    public final Setting<Boolean> chopDarkOak;
    public final Setting<Boolean> chopMushroom;
    public final Setting<String> mushroomAxeName;
    public final Setting<String> axeName;
    public final Setting<String> hologramRegex;
    public final Setting<String> kindRegex;
    public final Setting<String> progressRegex;
    public final Setting<String> rewardRegex;
    public final Setting<Double> hologramRadius;
    public final Setting<Integer> treeMemorySeconds;
    public final Setting<Integer> hitTimeoutTicks;
    public final Setting<Integer> chopStallSeconds;
    public final Setting<Integer> approachTimeoutSeconds;
    public final Setting<Integer> stallExcludeSeconds;
    public final Setting<Boolean> renderTrees;

    public ForagingSettings(Settings settings) {
        SettingGroup sg = settings.createGroup("Foraging");

        chopOak = sg.add(new BoolSetting.Builder()
            .name("chop-oak")
            .description("Work oak trees (oak_log / oak_wood).")
            .defaultValue(true)
            .build());
        chopBirch = sg.add(new BoolSetting.Builder()
            .name("chop-birch")
            .description("Work birch trees (birch_log / birch_wood).")
            .defaultValue(true)
            .build());
        chopDarkOak = sg.add(new BoolSetting.Builder()
            .name("chop-dark-oak")
            .description("Work dark oak trees (dark_oak_log / dark_oak_wood).")
            .defaultValue(true)
            .build());
        chopMushroom = sg.add(new BoolSetting.Builder()
            .name("chop-mushroom")
            .description("Work mushroom trees (mushroom_stem). Needs the Mushroom Axe on the hotbar; without it mushroom trees are simply not eligible.")
            .defaultValue(true)
            .build());
        mushroomAxeName = sg.add(new StringSetting.Builder()
            .name("mushroom-axe-name")
            .description("Item name of the axe that harvests mushroom stems, and ONLY mushroom stems. Matched as a substring, colours ignored. It is held for mushroom trees and never for the other kinds.")
            .defaultValue("Mushroom Axe")
            .build());
        axeName = sg.add(new StringSetting.Builder()
            .name("axe-name")
            .description("Word that marks an ordinary axe on the hotbar, matched as a whole word so a pickaxe does not count. Among the matches the fastest against the tree's log is held; a tie keeps the slot already held.")
            .defaultValue("Axe")
            .build());
        hologramRegex = sg.add(new StringSetting.Builder()
            .name("hologram-regex")
            .description("Java regex that marks a floating label as a regenerating tree; group 1 is the percent. Applied to every text display and named armor stand within search-range + 8.")
            .defaultValue(TreeLabelParser.DEFAULT_MARKER_REGEX)
            .build());
        kindRegex = sg.add(new StringSetting.Builder()
            .name("kind-regex")
            .description("Java regex that names the tree kind on a label; group 1 must be one of: dark oak, oak, birch, mushroom. Try 'dark oak' before 'oak'.")
            .defaultValue(TreeLabelParser.DEFAULT_KIND_REGEX)
            .build());
        progressRegex = sg.add(new StringSetting.Builder()
            .name("progress-regex")
            .description("Java regex for the per-hit chat line; group 1 the kind, group 2 the percent. Each match on the committed tree's kind is one credited hit.")
            .defaultValue(TreeChatParser.DEFAULT_PROGRESS_REGEX)
            .build());
        rewardRegex = sg.add(new StringSetting.Builder()
            .name("reward-regex")
            .description("Java regex for the chat line that pays the tree out. Marks the committed tree done.")
            .defaultValue(TreeChatParser.DEFAULT_REWARD_REGEX)
            .build());
        hologramRadius = sg.add(new DoubleSetting.Builder()
            .name("hologram-radius")
            .description("How far, horizontally, a label may stand from the nearest log of a tree of its kind and still belong to it. Too small and a regenerating tree looks ready; too large and a ready tree inherits a neighbour's label. Unmatched labels are counted in [AF trees] and dumped to the log.")
            .defaultValue(6.0)
            .min(1.0)
            .max(16.0)
            .sliderRange(1.0, 12.0)
            .build());
        treeMemorySeconds = sg.add(new IntSetting.Builder()
            .name("tree-memory-seconds")
            .description("How long a tree stays blocked after it paid out, or after its label was last seen while out of label range. A label is an entity and unloads with distance; without this memory a tree walked away from would look ready again at once.")
            .defaultValue(240)
            .min(10)
            .max(1800)
            .sliderRange(30, 600)
            .build());
        hitTimeoutTicks = sg.add(new IntSetting.Builder()
            .name("hit-timeout-ticks")
            .description("Ticks a log may sit under the held attack with no chat credit before it is excluded as stuck (SuperMiner's per-block stuck watch, with the mine's 20 replaced). Nobody has measured a Fysh hit yet; this is the first number the log will move.")
            .defaultValue(60)
            .min(20)
            .max(400)
            .sliderRange(20, 200)
            .build());
        chopStallSeconds = sg.add(new IntSetting.Builder()
            .name("chop-stall-seconds")
            .description("Seconds of chopping the committed tree with no progress line before it is marked stalled — the server refusing it, a protected log, the wrong tool.")
            .defaultValue(15)
            .min(3)
            .max(120)
            .sliderRange(5, 60)
            .build());
        approachTimeoutSeconds = sg.add(new IntSetting.Builder()
            .name("approach-timeout-seconds")
            .description("Seconds committed to a tree without ever chopping it before it is marked stalled — the pathfinder cannot get there.")
            .defaultValue(45)
            .min(5)
            .max(300)
            .sliderRange(10, 120)
            .build());
        stallExcludeSeconds = sg.add(new IntSetting.Builder()
            .name("stall-exclude-seconds")
            .description("How long a stalled tree stays out of the running.")
            .defaultValue(120)
            .min(10)
            .max(1800)
            .sliderRange(30, 600)
            .build());
        renderTrees = sg.add(new BoolSetting.Builder()
            .name("render-trees")
            .description("Draw the committed tree's box in green and every regenerating or paid-out tree's box in grey.")
            .defaultValue(true)
            .build());

        // Field-initialisation order puts this group after Session; the user looks for it
        // right after General.
        if (settings.groups.remove(sg)) settings.groups.add(Math.min(1, settings.groups.size()), sg);
    }

    public boolean kindEnabled(TreeKind kind) {
        if (kind == null) return false;
        return switch (kind) {
            case OAK -> chopOak.get();
            case BIRCH -> chopBirch.get();
            case DARK_OAK -> chopDarkOak.get();
            case MUSHROOM -> chopMushroom.get();
        };
    }
}
```

- [ ] **Step 2: Write `ForagingBlocks`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingBlocks.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.foraging.TreeKind;

/** The Minecraft side of {@link TreeKind}: a representative block per kind, and a kind per block. */
public final class ForagingBlocks {

    private ForagingBlocks() {}

    /** The block whose destroy speed stands for the whole kind when scoring a tool. */
    public static BlockState stateOf(TreeKind kind) {
        return switch (kind) {
            case OAK -> Blocks.OAK_LOG.defaultBlockState();
            case BIRCH -> Blocks.BIRCH_LOG.defaultBlockState();
            case DARK_OAK -> Blocks.DARK_OAK_LOG.defaultBlockState();
            case MUSHROOM -> Blocks.MUSHROOM_STEM.defaultBlockState();
        };
    }

    /** The kind this block belongs to, or null for anything that is not a trunk block. */
    public static TreeKind kindOf(BlockState state) {
        if (state == null || state.isAir()) return null;
        return TreeKind.ofBlockId(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }
}
```

- [ ] **Step 3: Build**

Run: `./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingSettings.java src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingBlocks.java
git commit -m "feat(foraging): the Foraging settings group and the kind-to-block mapping"
```

---

### Task 12: `TreeHologramScanner` and `ForagingToolSwapper`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/TreeHologramScanner.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingToolSwapper.java`

**Interfaces:**
- Consumes: `TreeLabelParser`, `HologramTreeMatch.Sighting`, `ForagingToolPolicy`, `ForagingBlocks`, `ForagingSettings`, `ru.smole.addon.mixin.IMultiPlayerGameModeAccessor` (exists, used by `ToolSwapper`).
- Produces: `TreeHologramScanner`: `List<Sighting> scan(double radius, TreeLabelParser parser)`, public counters `seen`, `noKind`, `List<String> noKindSamples`. `ForagingToolSwapper(ForagingSettings)`: `int slotFor(TreeKind)`, `boolean hasToolFor(TreeKind)`, `void tick(TreeKind)`, public counter `swaps`, `String heldName()`.

- [ ] **Step 1: Write `TreeHologramScanner`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/TreeHologramScanner.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeLabelParser;

/**
 * Reads every floating label in reach and keeps the ones that say a tree is regenerating.
 * A label is a text display's text or any other entity's custom name — the same two shapes
 * BossTimer and WormAura read — and one text display may carry several lines.
 */
public final class TreeHologramScanner {

    private static final int SAMPLE_LIMIT = 4;

    private final Minecraft mc = Minecraft.getInstance();

    /** Lines that carried the marker, on the last scan. */
    public int seen;
    /** Of those, lines whose kind could not be read. */
    public int noKind;
    public final List<String> noKindSamples = new ArrayList<>();

    public List<Sighting> scan(double radius, TreeLabelParser parser) {
        List<Sighting> out = new ArrayList<>();
        seen = 0;
        noKind = 0;
        noKindSamples.clear();
        if (mc.player == null || mc.level == null) return out;

        double radiusSq = radius * radius;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity == mc.player) continue;
            if (entity.distanceToSqr(mc.player) > radiusSq) continue;

            String text = labelText(entity);
            if (text == null || text.isEmpty()) continue;

            for (String line : text.split("\n")) {
                TreeLabelParser.Label label = parser.parse(line);
                if (label == null) continue;
                seen++;
                if (label.kind() == null) {
                    noKind++;
                    if (noKindSamples.size() < SAMPLE_LIMIT) noKindSamples.add(line);
                    continue;
                }
                out.add(new Sighting(label.kind(), label.percent(), entity.getX(), entity.getY(), entity.getZ()));
            }
        }
        return out;
    }

    static String labelText(Entity entity) {
        if (entity instanceof Display.TextDisplay display) {
            Display.TextDisplay.TextRenderState state = display.textRenderState();
            return state == null || state.text() == null ? null : state.text().getString();
        }
        if (!entity.hasCustomName()) return null;
        Component name = entity.getCustomName();
        return name == null ? null : name.getString();
    }
}
```

- [ ] **Step 2: Write `ForagingToolSwapper`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingToolSwapper.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.foraging.ForagingToolPolicy;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

/**
 * Holds the axe the committed tree's kind wants. Like the miner's ToolSwapper it never swaps
 * while a grind is in flight: vanilla compares the held stack when deciding whether a break
 * is the same break, so a mid-grind swap throws the progress away and puts an item-change
 * packet inside a dig sequence.
 */
public final class ForagingToolSwapper {

    private final Minecraft mc = Minecraft.getInstance();
    private final ForagingSettings fcfg;
    private final List<String> names = new ArrayList<>(9);
    private final float[] speeds = new float[9];

    public int swaps;

    public ForagingToolSwapper(ForagingSettings fcfg) {
        this.fcfg = fcfg;
    }

    /** The hotbar slot for this kind, or {@link ForagingToolPolicy#NONE}. */
    public int slotFor(TreeKind kind) {
        if (kind == null || mc.player == null) return ForagingToolPolicy.NONE;

        Inventory inventory = mc.player.getInventory();
        int hotbar = Math.min(Inventory.getSelectionSize(), speeds.length);
        BlockState state = ForagingBlocks.stateOf(kind);

        names.clear();
        for (int slot = 0; slot < hotbar; slot++) {
            ItemStack stack = inventory.getItem(slot);
            names.add(stack.getHoverName().getString());
            speeds[slot] = stack.getDestroySpeed(state);
        }
        return ForagingToolPolicy.slotFor(kind, names, Arrays.copyOf(speeds, hotbar),
            inventory.getSelectedSlot(), fcfg.mushroomAxeName.get(), fcfg.axeName.get());
    }

    public boolean hasToolFor(TreeKind kind) {
        return slotFor(kind) != ForagingToolPolicy.NONE;
    }

    public void tick(TreeKind kind) {
        int pick = slotFor(kind);
        if (pick == ForagingToolPolicy.NONE || mc.player == null) return;
        if (pick == mc.player.getInventory().getSelectedSlot()) return;
        if (breakInProgress()) return;
        InvUtils.swap(pick, false);
        swaps++;
    }

    public String heldName() {
        if (mc.player == null) return "-";
        return mc.player.getMainHandItem().getHoverName().getString();
    }

    private boolean breakInProgress() {
        if (mc.gameMode == null) return false;
        return ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyProgress() > 0f;
    }
}
```

- [ ] **Step 3: Build**

Run: `./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/runtime/TreeHologramScanner.java src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingToolSwapper.java
git commit -m "feat(foraging): read the labels off the entities, and hold the axe the tree wants"
```

---

### Task 13: `TreeBook`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/TreeBook.java`

**Interfaces:**
- Consumes: `TreeComponents`, `HologramTreeMatch`, `TreeAvailabilityPolicy`, `TreeCommitPolicy`, `ForagingBlocks`.
- Produces: `interface TreeBook.Config { long nowMs(); double hologramRadius(); long memoryMs(); long stallExcludeMs(); double labelScanRadius(); boolean kindEnabled(TreeKind); boolean toolFor(TreeKind); }`; `TreeBook(Config)`; `record Refresh(boolean gateChanged, boolean commitChanged)`; `Refresh refresh(Collection<BlockPos> scanned, List<Sighting> sightings)`; `boolean gate(long key)`; `long committedId()`; `Record committed()`; `TreeKind committedKind()`; `boolean creditProgress(TreeKind kind, int percent)`; `void markDone()`; `void markStalled()`; `void reset()`; `Collection<Record> records()`; public counters `known, eligible, regenerating, done, stalled, matched, unmatched`, `List<String> unmatchedSamples`. `TreeBook.Record` has public `id`, `tree`, `state`, `eligible`, `lastPercent`, `hits`.

The book is the seam between the pure policies and the scanner. Everything it decides goes out through `gate(long)`, which the scanner consults, and `committedId()`, which the module reads.

- [ ] **Step 1: Write `TreeBook`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/TreeBook.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import ru.smole.addon.feature.foraging.HologramTreeMatch;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;
import ru.smole.addon.feature.foraging.TreeCommitPolicy;
import ru.smole.addon.feature.foraging.TreeComponents;
import ru.smole.addon.feature.foraging.TreeComponents.Tree;
import ru.smole.addon.feature.foraging.TreeKind;

/**
 * Every tree the module knows: its blocks, its clocks, its state, and which one is being
 * worked. Rebuilt from the gated scan plus a probe around every label — the scan cannot
 * show a blocked tree, so blocked trees are remembered here by id with their keys cached,
 * and a regenerating tree the scan never saw is found from its label.
 *
 * <p>What leaves this class: {@link #gate(long)} for the scanner and {@link #committedId()}
 * for the module. A key passes the gate when no non-eligible tree owns it and, once a tree
 * is committed, when that tree owns it.
 */
public final class TreeBook {

    public static final long NEVER = TreeAvailabilityPolicy.NEVER;
    public static final long NONE = TreeCommitPolicy.NONE;
    /** Blocks probed around a label so a regenerating tree outside the gated scan is still found. */
    public static final int PROBE_RADIUS = 4;
    private static final int SAMPLE_LIMIT = 4;

    public interface Config {
        long nowMs();
        double hologramRadius();
        long memoryMs();
        long stallExcludeMs();
        /** How far labels are scanned; inside it "no label" means "ready", outside it means nothing. */
        double labelScanRadius();
        boolean kindEnabled(TreeKind kind);
        boolean toolFor(TreeKind kind);
    }

    public static final class Record {
        public final long id;
        public Tree tree;
        public State state = State.AVAILABLE;
        public boolean eligible;
        public long lastRegenSeenMs = NEVER;
        public long doneAtMs = NEVER;
        public long stalledAtMs = NEVER;
        public long lastSeenInScanMs = NEVER;
        public int lastPercent = -1;
        public int hits;

        Record(Tree tree) {
            this.id = tree.id();
            this.tree = tree;
        }
    }

    public record Refresh(boolean gateChanged, boolean commitChanged) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final Config cfg;
    private final Map<Long, Record> records = new HashMap<>();
    private final Set<Long> seeds = new HashSet<>();
    private Set<Long> blocked = new HashSet<>();
    private long[] committedKeys = null;
    private long committedId = NONE;

    public int known, eligible, regenerating, done, stalled, matched, unmatched;
    public final List<String> unmatchedSamples = new ArrayList<>();

    public TreeBook(Config cfg) {
        this.cfg = cfg;
    }

    public void reset() {
        records.clear();
        blocked = new HashSet<>();
        committedKeys = null;
        committedId = NONE;
        known = eligible = regenerating = done = stalled = matched = unmatched = 0;
        unmatchedSamples.clear();
    }

    public boolean gate(long key) {
        if (blocked.contains(key)) return false;
        return committedKeys == null || Arrays.binarySearch(committedKeys, key) >= 0;
    }

    public long committedId() {
        return committedId;
    }

    public Record committed() {
        return committedId == NONE ? null : records.get(committedId);
    }

    public TreeKind committedKind() {
        Record r = committed();
        return r == null ? null : r.tree.kind();
    }

    public Collection<Record> records() {
        return Collections.unmodifiableCollection(records.values());
    }

    public Refresh refresh(Collection<BlockPos> scanned, List<Sighting> sightings) {
        if (mc.player == null || mc.level == null) return new Refresh(false, false);
        long now = cfg.nowMs();

        seeds.clear();
        for (BlockPos p : scanned) seeds.add(p.asLong());
        for (Sighting s : sightings) probeAround(s);
        List<Tree> trees = TreeComponents.build(seeds, this::kindAt);

        for (Tree tree : trees) {
            Record r = records.get(tree.id());
            if (r == null) {
                r = new Record(tree);
                records.put(tree.id(), r);
            } else {
                r.tree = tree;
            }
            r.lastSeenInScanMs = now;
        }

        matched = unmatched = 0;
        unmatchedSamples.clear();
        for (Sighting s : sightings) {
            Tree tree = HologramTreeMatch.match(s, trees, cfg.hologramRadius());
            if (tree == null) {
                unmatched++;
                if (unmatchedSamples.size() < SAMPLE_LIMIT) {
                    unmatchedSamples.add(String.format(java.util.Locale.ROOT, "%s %d%% @%.1f,%.1f,%.1f",
                        s.kind(), s.percent(), s.x(), s.y(), s.z()));
                }
                continue;
            }
            Record r = records.get(tree.id());
            r.lastRegenSeenMs = now;
            r.lastPercent = s.percent();
            r.doneAtMs = NEVER;   // a label supersedes "done": the server has taken over the clock
            matched++;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double scanSq = cfg.labelScanRadius() * cfg.labelScanRadius();
        long memory = cfg.memoryMs();
        long stallExclude = cfg.stallExcludeMs();

        known = eligible = regenerating = done = stalled = 0;
        List<TreeCommitPolicy.Candidate> candidates = new ArrayList<>();
        Set<Long> newBlocked = new HashSet<>();

        Iterator<Record> it = records.values().iterator();
        while (it.hasNext()) {
            Record r = it.next();
            boolean forgotten = now - r.lastSeenInScanMs >= memory
                && (r.lastRegenSeenMs == NEVER || now - r.lastRegenSeenMs >= memory)
                && (r.doneAtMs == NEVER || now - r.doneAtMs >= memory)
                && (r.stalledAtMs == NEVER || now - r.stalledAtMs >= stallExclude);
            if (forgotten && r.id != committedId) {
                it.remove();
                continue;
            }
            known++;

            boolean near = r.tree.nearestDistSq(px, py, pz) <= scanSq;
            r.state = TreeAvailabilityPolicy.state(now, r.lastRegenSeenMs, near,
                r.doneAtMs, r.stalledAtMs, memory, stallExclude);
            switch (r.state) {
                case REGENERATING -> regenerating++;
                case DONE -> done++;
                case STALLED -> stalled++;
                case AVAILABLE -> { }
            }

            TreeKind kind = r.tree.kind();
            boolean workable = r.state == State.AVAILABLE && cfg.kindEnabled(kind) && cfg.toolFor(kind);
            r.eligible = workable && r.lastSeenInScanMs == now;
            if (r.eligible) eligible++;
            if (!workable) {
                for (long key : r.tree.keys()) newBlocked.add(key);
            }
            candidates.add(new TreeCommitPolicy.Candidate(r.id, r.tree.nearestHorizontalDistSq(px, pz), r.eligible));
        }

        long chosen = TreeCommitPolicy.choose(committedId, candidates);
        boolean commitChanged = chosen != committedId;
        if (commitChanged) {
            committedId = chosen;
            Record r = committed();
            if (r != null) r.hits = 0;
        }
        long[] newCommitted = chosen == NONE ? null : records.get(chosen).tree.keys();

        boolean gateChanged = !newBlocked.equals(blocked) || !Arrays.equals(newCommitted, committedKeys);
        blocked = newBlocked;
        committedKeys = newCommitted;
        return new Refresh(gateChanged, commitChanged);
    }

    /** A progress line for {@code kind}: credited to the committed tree when the kinds agree. */
    public boolean creditProgress(TreeKind kind, int percent) {
        Record r = committed();
        if (r == null || kind == null || r.tree.kind() != kind) return false;
        r.hits++;
        r.lastPercent = percent;
        return true;
    }

    /** The committed tree paid out. It is released on the next refresh, when its state reads DONE. */
    public void markDone() {
        Record r = committed();
        if (r != null) r.doneAtMs = cfg.nowMs();
    }

    public void markStalled() {
        Record r = committed();
        if (r != null) r.stalledAtMs = cfg.nowMs();
    }

    private TreeKind kindAt(long key) {
        return ForagingBlocks.kindOf(mc.level.getBlockState(BlockPos.of(key)));
    }

    private void probeAround(Sighting s) {
        int cx = (int) Math.floor(s.x()), cy = (int) Math.floor(s.y()), cz = (int) Math.floor(s.z());
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        for (int dx = -PROBE_RADIUS; dx <= PROBE_RADIUS; dx++) {
            for (int dy = -PROBE_RADIUS; dy <= PROBE_RADIUS; dy++) {
                for (int dz = -PROBE_RADIUS; dz <= PROBE_RADIUS; dz++) {
                    probe.set(cx + dx, cy + dy, cz + dz);
                    if (ForagingBlocks.kindOf(mc.level.getBlockState(probe)) == s.kind()) {
                        seeds.add(probe.asLong());
                    }
                }
            }
        }
    }
}
```

- [ ] **Step 2: Build**

Run: `./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/runtime/TreeBook.java
git commit -m "feat(foraging): the tree book — blocks, clocks, states, the committed tree and the gate's data"
```

---

### Task 14: `ForagingDiagnostics` and `ForagingRenderer`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingDiagnostics.java`
- Create: `src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingRenderer.java`

**Interfaces:**
- Consumes: `TreeBook`, `TreeHologramScanner`, `ForagingToolSwapper`, `ForagingSettings`, `SmoleAddon.LOG`.
- Produces: `ForagingDiagnostics`: public counters `progressCredited, progressOrphan, rewards, chopStalls, approachTimeouts, gateChanges`; `void reset()`; `void logConfig(ForagingSettings)`; `void tick(long nowMs, boolean enabled, TreeBook book, TreeHologramScanner holograms, ForagingToolSwapper tools)`. `ForagingRenderer`: `void render(Render3DEvent event, TreeBook book, ShapeMode shape)`.

- [ ] **Step 1: Write `ForagingDiagnostics`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingDiagnostics.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import java.util.Locale;

import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.foraging.TreeKind;

/**
 * The line the tuning pass reads. Every five seconds while diagnostics are on: what the
 * book knows, what is committed and how it is going, what the labels did, what the hotbar
 * did, and how the chat lines were spent. The miner's own [AF diag] line keeps printing
 * beside it with hits per second in the BPS slot.
 */
public final class ForagingDiagnostics {

    private static final long PERIOD_MS = 5_000L;

    public int progressCredited, progressOrphan, rewards, chopStalls, approachTimeouts, gateChanges;
    private long lastLogMs = Long.MIN_VALUE;
    private long lastSwaps = 0;

    public void reset() {
        progressCredited = progressOrphan = rewards = chopStalls = approachTimeouts = gateChanges = 0;
        lastLogMs = Long.MIN_VALUE;
        lastSwaps = 0;
    }

    public void logConfig(ForagingSettings f) {
        SmoleAddon.LOG.info(String.format(Locale.ROOT,
            "[AF foraging cfg] kinds oak %s birch %s darkOak %s mushroom %s | mushroomAxe '%s' axe '%s' | "
                + "holoRadius %.1f memory %ds hitTimeout %dt chopStall %ds approach %ds stallExclude %ds | "
                + "holo /%s/ kind /%s/ progress /%s/ reward /%s/",
            f.chopOak.get(), f.chopBirch.get(), f.chopDarkOak.get(), f.chopMushroom.get(),
            f.mushroomAxeName.get(), f.axeName.get(),
            f.hologramRadius.get(), f.treeMemorySeconds.get(), f.hitTimeoutTicks.get(),
            f.chopStallSeconds.get(), f.approachTimeoutSeconds.get(), f.stallExcludeSeconds.get(),
            f.hologramRegex.get(), f.kindRegex.get(), f.progressRegex.get(), f.rewardRegex.get()));
    }

    public void tick(long nowMs, boolean enabled, TreeBook book, TreeHologramScanner holograms,
                     ForagingToolSwapper tools) {
        if (!enabled) return;
        if (lastLogMs != Long.MIN_VALUE && nowMs - lastLogMs < PERIOD_MS) return;
        lastLogMs = nowMs;

        TreeBook.Record c = book.committed();
        String commit = c == null ? "none"
            : String.format(Locale.ROOT, "%s@%d,%d,%d %s hits %d prog %d%% %s",
                kindWord(c.tree.kind()), c.tree.minX(), c.tree.minY(), c.tree.minZ(),
                c.state, c.hits, c.lastPercent, c.eligible ? "eligible" : "held");

        StringBuilder sb = new StringBuilder(256);
        sb.append(String.format(Locale.ROOT,
            "[AF trees] known %d elig %d regen %d done %d stalled %d | commit %s | "
                + "holo seen %d matched %d unmatched %d noKind %d | lines credited %d orphan %d reward %d | "
                + "stalls chop %d approach %d | tool '%s' swaps %d | gate changes %d",
            book.known, book.eligible, book.regenerating, book.done, book.stalled, commit,
            holograms.seen, book.matched, book.unmatched, holograms.noKind,
            progressCredited, progressOrphan, rewards,
            chopStalls, approachTimeouts, tools.heldName(), tools.swaps - lastSwaps, gateChanges));
        if (!book.unmatchedSamples.isEmpty()) sb.append(" | unmatched: ").append(book.unmatchedSamples);
        if (!holograms.noKindSamples.isEmpty()) sb.append(" | noKind: ").append(holograms.noKindSamples);
        SmoleAddon.LOG.info(sb.toString());

        lastSwaps = tools.swaps;
        progressCredited = progressOrphan = rewards = chopStalls = approachTimeouts = gateChanges = 0;
    }

    private static String kindWord(TreeKind kind) {
        return kind == null ? "?" : kind.name().toLowerCase(Locale.ROOT);
    }
}
```

- [ ] **Step 2: Write `ForagingRenderer`**

`src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingRenderer.java`:

```java
package ru.smole.addon.feature.foraging.runtime;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;

/** The committed tree's box in green, every regenerating, paid-out or stalled tree's in grey. */
public final class ForagingRenderer {

    private static final SettingColor COMMITTED_SIDE = new SettingColor(0, 255, 0, 25);
    private static final SettingColor COMMITTED_LINE = new SettingColor(0, 255, 0, 200);
    private static final SettingColor BLOCKED_SIDE = new SettingColor(160, 160, 160, 15);
    private static final SettingColor BLOCKED_LINE = new SettingColor(160, 160, 160, 120);

    public void render(Render3DEvent event, TreeBook book, ShapeMode shape) {
        long committed = book.committedId();
        for (TreeBook.Record r : book.records()) {
            boolean isCommitted = r.id == committed;
            if (!isCommitted && r.state == State.AVAILABLE) continue;
            event.renderer.box(
                r.tree.minX(), r.tree.minY(), r.tree.minZ(),
                r.tree.maxX() + 1, r.tree.maxY() + 1, r.tree.maxZ() + 1,
                isCommitted ? COMMITTED_SIDE : BLOCKED_SIDE,
                isCommitted ? COMMITTED_LINE : BLOCKED_LINE,
                shape, 0);
        }
    }
}
```

- [ ] **Step 3: Build**

Run: `./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingDiagnostics.java src/main/java/ru/smole/addon/feature/foraging/runtime/ForagingRenderer.java
git commit -m "feat(foraging): the [AF trees] line the tuning pass reads, and the tree boxes"
```

---

### Task 15: `AutoFyshForaging` and registration

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/AutoFyshForaging.java`
- Modify: `src/main/java/ru/smole/addon/SmoleAddon.java:49`

**Interfaces:**
- Consumes: everything above; from `SuperMiner` the protected constructor, `profile()`, `afterScan()`, `stuckBreakTicks()`, `breakByAir()`, `recordBreak(BlockPos, boolean)`, and the package-private `cfg`, `scanner`, `selector`, `stateMachine`, `nowMs()`.
- Produces: the module `auto-fysh-foraging`.

- [ ] **Step 1: Write the module**

`src/main/java/ru/smole/addon/feature/AutoFyshForaging.java`:

```java
package ru.smole.addon.feature;

import java.util.List;
import java.util.regex.PatternSyntaxException;

import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.feature.foraging.ChopStallPolicy;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeChatParser;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.feature.foraging.TreeLabelParser;
import ru.smole.addon.feature.foraging.runtime.ForagingDiagnostics;
import ru.smole.addon.feature.foraging.runtime.ForagingRenderer;
import ru.smole.addon.feature.foraging.runtime.ForagingSettings;
import ru.smole.addon.feature.foraging.runtime.ForagingToolSwapper;
import ru.smole.addon.feature.foraging.runtime.TreeBook;
import ru.smole.addon.feature.foraging.runtime.TreeHologramScanner;
import ru.smole.addon.feature.superminer.MinerState;
import ru.smole.addon.feature.superminer.runtime.MinerSettings;

/**
 * SuperMiner pointed at Fysh's trees. Everything that walks, aims, holds the attack and
 * watches for staff is the miner's; what this class adds is the three rules the miner has
 * no words for. A tree wearing a "% regenerated" label is kept out of the scan. A hit is
 * credited by the chat line the server writes, not by the block turning to air. A mushroom
 * tree takes the Mushroom Axe and nothing else does.
 *
 * <p>The seam is {@link #afterScan()}: between the miner's scan and its state machine, the
 * book rebuilds its trees, reads the labels, picks the tree to work and hands the scanner
 * the gate. By the time the machine runs, the only logs it can see belong to that tree.
 */
public class AutoFyshForaging extends SuperMiner {

    /** How often the labels are read and the book refreshed. Between refreshes the gate stands. */
    private static final int HOLOGRAM_SCAN_PERIOD_TICKS = 5;
    /** Labels are read this much further than the scan, so a tree at the edge is still judged. */
    private static final double LABEL_SCAN_MARGIN = 8.0;

    final ForagingSettings fcfg = new ForagingSettings(settings);
    private final TreeHologramScanner holograms = new TreeHologramScanner();
    private final ForagingToolSwapper axes = new ForagingToolSwapper(fcfg);
    private final TreeBook book = new TreeBook(new TreeBook.Config() {
        @Override public long nowMs() { return SuperMiner.nowMs(); }
        @Override public double hologramRadius() { return fcfg.hologramRadius.get(); }
        @Override public long memoryMs() { return fcfg.treeMemorySeconds.get() * 1000L; }
        @Override public long stallExcludeMs() { return fcfg.stallExcludeSeconds.get() * 1000L; }
        @Override public double labelScanRadius() { return cfg.searchRange.get() + LABEL_SCAN_MARGIN; }
        @Override public boolean kindEnabled(TreeKind kind) { return fcfg.kindEnabled(kind); }
        @Override public boolean toolFor(TreeKind kind) { return axes.hasToolFor(kind); }
    });
    private final ChopStallPolicy stall = new ChopStallPolicy();
    private final ForagingDiagnostics fdiag = new ForagingDiagnostics();
    private final ForagingRenderer frenderer = new ForagingRenderer();

    private List<Sighting> sightings = List.of();
    private int holoTicks = 0;

    private TreeLabelParser labelParser;
    private String labelParserKey;
    private TreeChatParser chatParser;
    private String chatParserKey;

    public AutoFyshForaging() {
        super("auto-fysh-foraging",
            "Chops Fysh's trees the way Super Miner mines: walks to a tree, holds the axe on a log until chat credits the hit, "
                + "skips trees whose hologram says they are regenerating, and takes the Mushroom Axe to mushroom trees.");
        scanner.setGate(book::gate);
    }

    @Override
    protected MinerSettings.Profile profile() {
        return MinerSettings.Profile.FORAGER;
    }

    @Override
    protected boolean breakByAir() {
        return false;
    }

    @Override
    protected int stuckBreakTicks() {
        return fcfg.hitTimeoutTicks.get();
    }

    @Override
    public void onActivate() {
        super.onActivate();
        if (!isActive()) return;   // the mutual-exclusion check toggled us back off
        book.reset();
        stall.release();
        sightings = List.of();
        holoTicks = 0;
        fdiag.reset();
        fdiag.logConfig(fcfg);
    }

    @Override
    public void onDeactivate() {
        super.onDeactivate();
        book.reset();
        stall.release();
    }

    @Override
    protected void afterScan() {
        long now = nowMs();

        if (++holoTicks >= HOLOGRAM_SCAN_PERIOD_TICKS) {
            holoTicks = 0;
            TreeLabelParser parser = labelParser();
            if (parser != null) sightings = holograms.scan(cfg.searchRange.get() + LABEL_SCAN_MARGIN, parser);

            TreeBook.Refresh refresh = book.refresh(scanner.blocks, sightings);
            if (refresh.commitChanged()) {
                if (book.committedId() == TreeBook.NONE) stall.release();
                else stall.commit(now);
                selector.clearWalkTargetCache();
            }
            if (refresh.gateChanged()) {
                scanner.blocks.removeIf(p -> !book.gate(p.asLong()));
                scanner.blockSet.removeIf(p -> !book.gate(p.asLong()));
                selector.clearWalkTargetCache();
                fdiag.gateChanges++;
            }
        }

        boolean chopping = book.committedId() != TreeBook.NONE && stateMachine.state() == MinerState.MINING;
        if (chopping) stall.chopping(now);
        switch (stall.verdict(now, chopping,
                fcfg.chopStallSeconds.get() * 1000L, fcfg.approachTimeoutSeconds.get() * 1000L)) {
            case CHOP_STALL -> {
                fdiag.chopStalls++;
                book.markStalled();
                stall.release();
            }
            case APPROACH_TIMEOUT -> {
                fdiag.approachTimeouts++;
                book.markStalled();
                stall.release();
            }
            case NONE -> { }
        }

        axes.tick(book.committedKind());
        fdiag.tick(now, cfg.diagnostics.get(), book, holograms, axes);
    }

    /**
     * Runs beside the miner's own chat handler, not instead of it: orbit registers both.
     * A progress line for the committed tree's kind is a hit; 100% or the reward line is
     * the tree paying out.
     */
    @EventHandler
    private void onForagingChat(ReceiveMessageEvent event) {
        if (!isActive() || mc.player == null) return;
        TreeChatParser parser = chatParser();
        if (parser == null) return;

        String line = event.getMessage().getString();
        long now = nowMs();

        TreeChatParser.Progress progress = parser.progress(line);
        if (progress != null) {
            if (book.creditProgress(progress.kind(), progress.percent())) {
                fdiag.progressCredited++;
                stall.progress(now);
                recordBreak(stateMachine.targetBlock(), false);
                if (progress.percent() >= 100) {
                    fdiag.rewards++;
                    book.markDone();
                }
            } else {
                fdiag.progressOrphan++;
            }
            return;
        }

        if (parser.reward(line)) {
            fdiag.rewards++;
            book.markDone();
        }
    }

    @EventHandler
    private void onForagingRender(Render3DEvent event) {
        if (cfg.render.get() && fcfg.renderTrees.get()) frenderer.render(event, book, cfg.shapeMode.get());
    }

    @Override
    public String getInfoString() {
        String state = switch (stateMachine.state()) {
            case IDLE -> "Idle";
            case MINING -> "Chop";
            case WALKING -> "Walk";
            case RETURNING -> "Return";
        };
        TreeBook.Record c = book.committed();
        String tree = c == null ? ""
            : " " + c.tree.kind().label() + (c.lastPercent >= 0 ? " " + c.lastPercent + "%" : "");
        return state + tree + " [" + book.eligible + "/" + book.known + "]";
    }

    private TreeLabelParser labelParser() {
        String key = fcfg.hologramRegex.get() + " " + fcfg.kindRegex.get();
        if (!key.equals(labelParserKey)) {
            labelParserKey = key;
            try {
                labelParser = new TreeLabelParser(fcfg.hologramRegex.get(), fcfg.kindRegex.get());
            } catch (PatternSyntaxException e) {
                labelParser = null;
                warning("Foraging: hologram-regex or kind-regex does not compile - " + e.getDescription());
            }
        }
        return labelParser;
    }

    private TreeChatParser chatParser() {
        String key = fcfg.progressRegex.get() + " " + fcfg.rewardRegex.get();
        if (!key.equals(chatParserKey)) {
            chatParserKey = key;
            try {
                chatParser = new TreeChatParser(fcfg.progressRegex.get(), fcfg.rewardRegex.get());
            } catch (PatternSyntaxException e) {
                chatParser = null;
                warning("Foraging: progress-regex or reward-regex does not compile - " + e.getDescription());
            }
        }
        return chatParser;
    }
}
```

- [ ] **Step 2: Register the module**

In `src/main/java/ru/smole/addon/SmoleAddon.java`, after

```java
        Modules.get().add(new SuperMiner());
```

add

```java
        Modules.get().add(new AutoFyshForaging());
```

- [ ] **Step 3: Build everything and run every test**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL; the foraging suite (63 tests) and every existing test pass.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/AutoFyshForaging.java src/main/java/ru/smole/addon/SmoleAddon.java
git commit -m "feat(foraging): the module - Super Miner pointed at Fysh's trees"
```

- [ ] **Step 5: Live check, by log**

Deploy the jar by rename, never by overwrite over a running client (see the memory note `read-26-2-logs-directly`):

```bash
MODS="$HOME/Library/Application Support/PrismLauncher/instances/26.2/minecraft/mods"
cp build/libs/*.jar "$MODS/.smole-new.jar.tmp" && mv -f "$MODS/.smole-new.jar.tmp" "$MODS/smole-meteor-addon-1.2.0+mc26.2.jar"
```

Then, in the forest on Fysh with `diagnostics` on and `auto-fysh-foraging` enabled, read back from `latest.log`:

```bash
grep -E "\[AF (trees|diag|cfg|foraging cfg)\]" "$HOME/Library/Application Support/PrismLauncher/instances/26.2/minecraft/logs/latest.log" | tail -40
```

What to look for, and what each means:
- `holo seen N matched N unmatched 0`: the label radius is right. `unmatched > 0` with samples: raise `hologram-radius` or fix `kind-regex`.
- `lines credited > 0, orphan 0`: hits are being credited to the committed tree. `orphan > 0`: the kind in chat and the kind in the book disagree; read the samples.
- `stalls chop 0 approach 0`: trees are reached and chopped. `chop > 0` with `credited 0`: the server refuses the hits; check the tool in `tool '...'`.
- `[AF diag] N BPS`: hits per second; the number to tune `hit-timeout-ticks` against.

---

## Self-review

**Spec coverage.** Regenerating trees excluded via label: Tasks 3, 4, 12, 13, 9. Chat-credited hits: Tasks 3, 10 (`recordBreak`, `breakByAir`), 15. Mushroom axe rule: Tasks 7, 12. Components, identity, cap: Task 2. Availability states, memory, stall: Tasks 5, 6, 13. Commitment, sticky: Tasks 5, 13. The gate in scan and `wantedAt`: Task 9. Profile, hidden knobs, Hold: Task 8. Mutual exclusion over `instanceof SuperMiner`: Task 10. Diag tag, `[AF trees]` line, renderer, info string: Tasks 8, 14, 15. Foraging group after General: Task 11. Registration: Task 15. Every spec section has a task.

**Placeholder scan.** No TBD/TODO; every code step carries its code; no task refers to a type another task does not define.

**Type consistency.** `TreeComponents.Tree` (record, sorted `keys`, `id == keys[0]`) is what `HologramTreeMatch.match` returns and what `TreeBook.Record.tree` holds. `HologramTreeMatch.Sighting` is produced by `TreeHologramScanner.scan` and consumed by `TreeBook.refresh`. `TreeAvailabilityPolicy.State` is read by `ForagingRenderer` and `TreeBook`. `TreeCommitPolicy.NONE == TreeBook.NONE == Long.MIN_VALUE`. `ForagingToolPolicy.NONE == -1` is what `ForagingToolSwapper.slotFor` returns. `SuperMiner.recordBreak(BlockPos, boolean)`, `afterScan()`, `stuckBreakTicks()`, `breakByAir()`, `profile()` in Task 10 are the exact overrides in Task 15; `stateMachine`, `scanner`, `selector`, `cfg` and `nowMs()` are package-private there and the module lives in the same package. `MinerSettings.Profile.FORAGER` (Task 8) is what `profile()` returns. `BlockScanner.setGate(LongPredicate)` (Task 9) takes `book::gate` whose signature is `boolean gate(long)`.
