package ru.smole.addon.mixin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks that every name-based mixin reference actually exists in its target class.
 *
 * <p>Nothing else does. javac cannot: a {@code @Shadow} declaration is self-contained, and
 * {@code @Inject(method = "...")} / {@code @Accessor("...")} are plain strings. Mixin resolves
 * them when the target class is first loaded — which for {@code MultiPlayerGameMode} is world
 * join — so a name left over from a mapping change builds and ships clean, then takes the
 * client down mid-connect:
 *
 * <pre>
 * InvalidMixinException: &#64;Shadow method sendSequencedPacket(...) was not located in the
 *   target class net.minecraft.client.multiplayer.MultiPlayerGameMode. No refMap loaded.
 * </pre>
 *
 * <p>That is exactly what the 26.2 port hit: the injector target had been renamed but all
 * thirteen shadows still carried yarn names. 26.x ships unobfuscated and this addon builds
 * without a refmap, so names must match the target literally — which also means they can be
 * verified here, by reflecting on the real classes from the test classpath.
 */
@DisplayName("mixin @Shadow/@Accessor/@Inject names resolve against the real target classes")
class MixinTargetNamesTest {

    private static final Path MIXIN_ROOT = Path.of("src/main/java/ru/smole/addon/mixin");

    private static final Pattern MIXIN_TARGET = Pattern.compile("@Mixin\\(\\s*([\\w.]+)\\.class");
    private static final Pattern SHADOW = Pattern.compile("@Shadow\\b([^;{}]*);", Pattern.DOTALL);
    private static final Pattern ACCESSOR = Pattern.compile("@Accessor\\(\"([^\"]+)\"\\)");
    private static final Pattern INVOKER = Pattern.compile("@Invoker\\(\"([^\"]+)\"\\)");
    private static final Pattern INJECT_METHOD = Pattern.compile("method\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern AT_TARGET = Pattern.compile("target\\s*=\\s*\"L([\\w/$]+);(\\w+)\\(");

    @Test
    void every_referenced_member_exists_in_its_target() throws IOException {
        assertTrue(Files.isDirectory(MIXIN_ROOT), "mixin sources not found at " + MIXIN_ROOT.toAbsolutePath());

        List<String> problems = new ArrayList<>();
        int checked = 0;

        try (Stream<Path> files = Files.walk(MIXIN_ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = stripComments(Files.readString(file));
                Matcher target = MIXIN_TARGET.matcher(source);
                if (!target.find()) continue;

                String name = file.getFileName().toString();
                Class<?> mixed = resolve(target.group(1), source);
                if (mixed == null) {
                    problems.add(name + ": cannot load @Mixin target " + target.group(1));
                    continue;
                }

                Set<String> fields = fieldsOf(mixed);
                Set<String> methods = methodsOf(mixed);

                Matcher shadow = SHADOW.matcher(source);
                while (shadow.find()) {
                    String decl = shadow.group(1).replaceAll("@\\w+", " ").trim();
                    checked++;
                    if (decl.contains("(")) {
                        String member = lastToken(decl.substring(0, decl.indexOf('(')));
                        if (!methods.contains(member))
                            problems.add(name + ": @Shadow method '" + member + "' is not in " + mixed.getName());
                    } else {
                        String member = lastToken(decl);
                        if (!fields.contains(member))
                            problems.add(name + ": @Shadow field '" + member + "' is not in " + mixed.getName());
                    }
                }

                checked += check(ACCESSOR.matcher(source), fields, problems, name, mixed, "@Accessor");
                checked += check(INVOKER.matcher(source), methods, problems, name, mixed, "@Invoker");

                Matcher injected = INJECT_METHOD.matcher(source);
                while (injected.find()) {
                    String member = injected.group(1);
                    if (member.equals("<init>")) continue; // constructors are not reflected as methods
                    checked++;
                    if (!methods.contains(member))
                        problems.add(name + ": injector method = \"" + member + "\" is not in " + mixed.getName());
                }

                Matcher at = AT_TARGET.matcher(source);
                while (at.find()) {
                    Class<?> owner = load(at.group(1).replace('/', '.'));
                    if (owner == null) continue; // descriptor references a type we cannot see here
                    checked++;
                    if (!methodsOf(owner).contains(at.group(2)))
                        problems.add(name + ": @At target " + owner.getName() + "." + at.group(2) + "() does not exist");
                }
            }
        }

        assertTrue(checked > 0, "no mixin references were checked — the scanner is broken, not the mixins");
        assertFalse(!problems.isEmpty(),
            "Mixin resolves these by name at class-load time, so each one is a crash on world join:\n  "
                + String.join("\n  ", problems));
    }

    private static int check(Matcher m, Set<String> pool, List<String> problems,
                             String file, Class<?> target, String kind) {
        int checked = 0;
        while (m.find()) {
            checked++;
            if (!pool.contains(m.group(1)))
                problems.add(file + ": " + kind + "(\"" + m.group(1) + "\") is not in " + target.getName());
        }
        return checked;
    }

    /** Members may be declared anywhere up the hierarchy, so walk it. */
    private static Set<String> fieldsOf(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass())
            for (var f : c.getDeclaredFields()) names.add(f.getName());
        return names;
    }

    private static Set<String> methodsOf(Class<?> type) {
        Set<String> names = new LinkedHashSet<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass())
            for (var m : c.getDeclaredMethods()) names.add(m.getName());
        for (Class<?> i : type.getInterfaces())
            for (var m : i.getDeclaredMethods()) names.add(m.getName());
        return names;
    }

    private static Class<?> resolve(String simple, String source) {
        Matcher imported = Pattern.compile("^import\\s+((?:\\w+\\.)+)" + Pattern.quote(simple) + "\\s*;",
            Pattern.MULTILINE).matcher(source);
        return imported.find() ? load(imported.group(1) + simple) : load(simple);
    }

    /** Loads without running static initializers — these are Minecraft classes off a real jar. */
    private static Class<?> load(String fqn) {
        try {
            return Class.forName(fqn, false, MixinTargetNamesTest.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static String lastToken(String decl) {
        String[] parts = decl.trim().split("[\\s.]+");
        return parts[parts.length - 1];
    }

    private static String stripComments(String source) {
        // a javadoc quoting "@Shadow method sendSequencedPacket" is prose, not a declaration
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
    }
}
