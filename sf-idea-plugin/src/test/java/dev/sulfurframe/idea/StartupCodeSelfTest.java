package dev.sulfurframe.idea;

import javax.tools.*;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.*;

/**
 * The decisions behind running changed startup code again (0.3.0), on classes compiled here in memory: which change is
 * run again and how (registration copy, enum, switch map, entry point) or left to a restart; which hierarchy changes
 * are held back; what a mixin targets; what a mixins.json change adds. The game side (does it work in Minecraft) is
 * the sandbox self-test's job; this catches a decision that changes by accident.
 *   java -cp out dev.sulfurframe.idea.StartupCodeSelfTest
 */
public class StartupCodeSelfTest {
    static final List<String> failures = new ArrayList<>();

    // stand-ins with the names the decisions look for
    static final String REGISTRY = "package net.minecraft.registry; public interface Registry<T> { static <T> T register(Registry<? super T> r, String id, T v) { return v; } }";
    static final String MIXIN = "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }";

    public static void main(String[] a) throws Exception {
        // registration code: a holder whose static initializer calls Registry.register
        String holder = "package t; import net.minecraft.registry.Registry; public class Blocks {"
                + " static Registry<Object> R; public static final Object A = Registry.register(R, \"a\", new Object()); %s"
                + " static void register() { %s } static Object helper(String id) { return Registry.register(R, id, new Object()); } }";
        var b1 = compile("t.Blocks", String.format(holder, "", ""), REGISTRY);
        var b2 = compile("t.Blocks", String.format(holder, "public static final Object B = Registry.register(R, \"b\", new Object());", ""), REGISTRY);
        expect("new field registered in the static initializer -> copy runs <clinit> and the register method", plan(b1, b2, "t/Blocks"), "statics=[<clinit>, register] entries=[] mode=");
        var b3 = compile("t.Blocks", String.format(holder, "", "helper(\"c\");"), REGISTRY);
        expect("register() changed -> copy runs <clinit> and register", plan(b1, b3, "t/Blocks"), "statics=[<clinit>, register] entries=[] mode=");

        // static change in a class that registers nothing: nothing to run again, a restart
        String plain = "package t; public class Plain { static int N = %s; static void initialize() { N++; } }";
        expect("static initializer without Registry.register -> restart", plan(compile("t.Plain", String.format(plain, "1")), compile("t.Plain", String.format(plain, "2")), "t/Plain"), "null");

        // entry point: onInitialize changed, the project classes it calls are owners
        String entry = "package t; public class Mod { public void onInitialize() { Helper.go(); %s } } class Helper { static void go() {} }";
        var e1 = compile("t.Mod", String.format(entry, ""));
        var e2 = compile("t.Mod", String.format(entry, "System.out.println(1);"));
        var ep = StartupCode.rerunPlan(e1.get("t/Mod"), e2.get("t/Mod"));
        expect("onInitialize changed -> entry point run again", ep == null ? null : ep.entries() + " " + ep.mode(), "[onInitialize] ");
        expect("onInitialize's called classes include its helper", ep != null && ep.called().contains("t/Helper"), true);

        // an instance register method: no object to run it on
        String inst = "package t; import net.minecraft.registry.Registry; public class Reg { Registry<Object> r; void register() { Registry.register(r, \"%s\", new Object()); } }";
        expect("instance register method changed -> restart", plan(compile("t.Reg", String.format(inst, "a"), REGISTRY), compile("t.Reg", String.format(inst, "b"), REGISTRY), "t/Reg"), "null");

        // enum: a constant added; a switch over it (javac's $SwitchMap$ holder) computed again
        String kind = "package t; public enum Kind { A, B%s }";
        String user = "package t; public class Use { static String of(Kind k) { switch (k) { case A: return \"a\"; case B: return \"b\"; %s default: return \"?\"; } } }";
        var k1 = compile("t.Use", String.format(user, ""), String.format(kind, ""));
        var k2 = compile("t.Use", String.format(user, "case C: return \"c\";"), String.format(kind, ", C"));
        expect("enum constant added -> enum mode", plan(k1, k2, "t/Kind"), "statics=[<clinit>] entries=[] mode=enum");
        expect("switch over the enum changed -> switchmap mode", plan(k1, k2, "t/Use$1"), "statics=[<clinit>] entries=[] mode=switchmap");

        // hierarchy: what changed, and what is held back
        String h = "package t; public class H %s { }";
        var h0 = compile("t.H", String.format(h, ""), "package t; public interface Face {}", "package t; public class Base {}");
        var h1 = compile("t.H", String.format(h, "implements Face"), "package t; public interface Face {}", "package t; public class Base {}");
        var h2 = compile("t.H", String.format(h, "extends Base"), "package t; public interface Face {}", "package t; public class Base {}");
        var h3 = compile("t.H", "package t; public class H implements java.util.function.Supplier<String> { public String get() { return null; } }");
        expect("interface added", StartupCode.supertypeChanges(h0.get("t/H"), h1.get("t/H")), Set.of("t/Face"));
        expect("superclass changed", StartupCode.supertypeChanges(h0.get("t/H"), h2.get("t/H")), new TreeSet<>(Set.of("java/lang/Object", "t/Base")));
        Set<String> own = Set.of("t/H", "t/Face", "t/Base");
        expect("project types only -> sent", Hotswapper.foreignSupertypes(StartupCode.supertypeChanges(h0.get("t/H"), h2.get("t/H")), own), List.of());
        expect("JDK interface -> held back", Hotswapper.foreignSupertypes(StartupCode.supertypeChanges(h0.get("t/H"), h3.get("t/H")), own), List.of("java.util.function.Supplier"));
        expect("no change", StartupCode.supertypeChanges(h1.get("t/H"), h1.get("t/H")), Set.of());

        // mixin targets: classes and names
        var m = compile("t.M", "package t; import org.spongepowered.asm.mixin.Mixin; @Mixin(value = String.class, targets = \"a.b.C$D\") class M {}", MIXIN);
        expect("@Mixin targets", StartupCode.mixinTargets(m.get("t/M")), List.of("java.lang.String", "a.b.C$D"));

        // mixins.json: added, removed, other keys
        var before = json("{\"package\":\"p\",\"client\":[\"A\",\"B\"],\"injectors\":{\"defaultRequire\":1}}");
        var live = new LinkedHashSet<>(Hotswapper.mixinEntries(before));
        expect("live from the start", live, Set.of("client:A", "client:B"));
        var added = new LinkedHashMap<String, List<String>>();
        var removed = new ArrayList<String>();
        expect("mixin added to client", Hotswapper.mixinChanges(before, json("{\"package\":\"p\",\"client\":[\"A\",\"B\",\"C\"],\"mixins\":[\"S\"],\"injectors\":{\"defaultRequire\":1}}"), live, added, removed), null);
        expect("  what was added", added, Map.of("client", List.of("C"), "mixins", List.of("S")));
        expect("  nothing removed", removed, List.of());
        added.clear();
        live.add("client:C");
        expect("already added to this game -> nothing again", Hotswapper.mixinChanges(before, json("{\"package\":\"p\",\"client\":[\"A\",\"B\",\"C\"],\"injectors\":{\"defaultRequire\":1}}"), live, added, removed) == null && added.isEmpty(), true);
        removed.clear();
        expect("mixin removed", Hotswapper.mixinChanges(before, json("{\"package\":\"p\",\"client\":[\"A\"],\"injectors\":{\"defaultRequire\":1}}"), live, added, removed), null);
        expect("  what was removed (one from the start, one added live)", removed, List.of("client:B", "client:C"));
        live.removeAll(removed); removed.clear(); added.clear();
        expect("removed, then back", Hotswapper.mixinChanges(before, json("{\"package\":\"p\",\"client\":[\"A\",\"B\"],\"injectors\":{\"defaultRequire\":1}}"), live, added, removed) == null
                && added.equals(Map.of("client", List.of("B"))) && removed.isEmpty(), true);
        added.clear(); live.add("client:B");   // B went back in
        expect("moved to another list", Hotswapper.mixinChanges(before, json("{\"package\":\"p\",\"client\":[\"B\"],\"mixins\":[\"A\"],\"injectors\":{\"defaultRequire\":1}}"), live, added, removed) == null
                && added.equals(Map.of("mixins", List.of("A"))) && removed.equals(List.of("client:A")), true);
        expect("package changed -> restart", Hotswapper.mixinChanges(before, json("{\"package\":\"q\",\"client\":[\"A\",\"B\"],\"injectors\":{\"defaultRequire\":1}}"), live, new HashMap<>(), new ArrayList<>()), "package: only added or removed mixins apply while the game runs");

        // the interfaces a mixin puts on its targets
        var acc = compile("t.Acc", "package t; import org.spongepowered.asm.mixin.Mixin; @Mixin(String.class) public interface Acc {}", MIXIN);
        expect("accessor mixin: itself", StartupCode.mixinInterfaces(acc.get("t/Acc")), List.of("t/Acc"));
        var impl = compile("t.Impl", "package t; import org.spongepowered.asm.mixin.Mixin; @Mixin(String.class) abstract class Impl implements Runnable {}", MIXIN);
        expect("mixin class: what it implements", StartupCode.mixinInterfaces(impl.get("t/Impl")), List.of("java/lang/Runnable"));

        // anonymous class names: one added in front of another renumbers it ($1 becomes $2); the old one keeps $1, the new
        // one gets a fresh name, and the outer class refers to them by those names
        try {
            String anon = "package t; public class An { %s static final Object F = new Object() { public String toString() { return \"a\"; } }; }";
            var a1 = compile("t.An", String.format(anon, ""));
            var a2 = compile("t.An", String.format(anon, "static final Object Z = new Object() { public String toString() { return \"z\"; } };"));
            java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("sf-anon").resolve("t");
            java.nio.file.Files.createDirectories(dir);
            var game = new HashMap<java.nio.file.Path, byte[]>();
            var snap = new HashMap<java.nio.file.Path, Long>();
            for (var e : a1.entrySet()) {
                var f = dir.resolve(e.getKey().substring(2) + ".class");
                java.nio.file.Files.write(f, e.getValue());
                game.put(f, e.getValue()); snap.put(f, 1000L);
            }
            var now = new HashMap<java.nio.file.Path, Long>();
            for (var e : a2.entrySet()) { var f = dir.resolve(e.getKey().substring(2) + ".class"); java.nio.file.Files.write(f, e.getValue()); now.put(f, 2000L); }
            var renamed = AnonNames.align(now, snap, game);
            expect("anonymous class added in front -> renames", renamed, Map.of("t.An$2", "t.An$1", "t.An$1", "t.An$sf1"));
            expect("  $1 keeps the old class's code", AnonNames.print(java.nio.file.Files.readAllBytes(dir.resolve("An$1.class")), "t/An$1"), AnonNames.print(a1.get("t/An$1"), "t/An$1"));
            expect("  the new one under its fresh name", java.nio.file.Files.exists(dir.resolve("An$sf1.class")) && !java.nio.file.Files.exists(dir.resolve("An$2.class")), true);
            String outer = new String(java.nio.file.Files.readAllBytes(dir.resolve("An.class")), java.nio.charset.StandardCharsets.ISO_8859_1);
            expect("  the outer class refers to both by those names", outer.contains("t/An$sf1") && outer.contains("t/An$1") && !outer.contains("t/An$2"), true);
            // an edited anonymous class (same place): its name stays, nothing renamed
            var a3 = compile("t.An", String.format(anon, "").replace("\"a\"", "\"a2\""));
            var game3 = new HashMap<java.nio.file.Path, byte[]>(); var snap3 = new HashMap<java.nio.file.Path, Long>(); var now3 = new HashMap<java.nio.file.Path, Long>();
            java.nio.file.Path dir3 = java.nio.file.Files.createTempDirectory("sf-anon3").resolve("t");
            java.nio.file.Files.createDirectories(dir3);
            for (var e : a1.entrySet()) { var f = dir3.resolve(e.getKey().substring(2) + ".class"); game3.put(f, e.getValue()); snap3.put(f, 1000L); }
            for (var e : a3.entrySet()) { var f = dir3.resolve(e.getKey().substring(2) + ".class"); java.nio.file.Files.write(f, e.getValue()); now3.put(f, 2000L); }
            expect("anonymous class edited in place -> nothing renamed", AnonNames.align(now3, snap3, game3), Map.of());
        } catch (java.io.IOException e) { failures.add("anonymous names: " + e); }

        // a module the game loads as a jar (<project>/build/libs/x.jar) older than its compiled classes: a direct
        // restart would run the old jar, so it goes through Gradle; a swap of its classes names the jar
        try {
            java.nio.file.Path root = java.nio.file.Files.createTempDirectory("sf-jar");
            java.nio.file.Path build = root.resolve("core/logic/build");
            java.nio.file.Path cls = build.resolve("classes/java/main/x/Maze.class");
            java.nio.file.Path jar = build.resolve("libs/logic-0.1.jar");
            java.nio.file.Path other = root.resolve("lib/minecraft.jar");
            for (var f : List.of(cls, jar, other)) { java.nio.file.Files.createDirectories(f.getParent()); java.nio.file.Files.write(f, new byte[]{1}); }
            // the class path in a java argument file, as Gradle writes it: quoted, backslashes escaped
            java.nio.file.Path argFile = root.resolve("args.txt");
            String cp = jar + java.io.File.pathSeparator + other;
            java.nio.file.Files.writeString(argFile, "-Dx=1 -cp \"" + cp.replace("\\", "\\\\") + "\"\n");
            var spec = new QuickRelaunch.Spec("k", "java", "", List.of("@" + argFile), "Main", List.of(), 0, root, Map.of(), 1L);
            expect("class path read from an argument file", QuickRelaunch.classpath(spec), List.of(jar, other));
            long t = System.currentTimeMillis() - 60_000;
            java.nio.file.Files.setLastModifiedTime(jar, java.nio.file.attribute.FileTime.fromMillis(t));
            java.nio.file.Files.setLastModifiedTime(cls, java.nio.file.attribute.FileTime.fromMillis(t + 10_000));
            String stale = QuickRelaunch.staleJar(spec);
            expect("project jar older than its classes -> restart through Gradle", stale != null && stale.contains("logic-0.1.jar") && stale.contains("logic"), true);
            java.nio.file.Files.setLastModifiedTime(cls, java.nio.file.attribute.FileTime.fromMillis(t - 10_000));
            expect("project jar newer than its classes -> the direct restart", QuickRelaunch.staleJar(spec), null);
            expect("a swap of its classes names the jar", QuickRelaunch.jarsOf(spec, List.of(cls)), Set.of(jar));
            expect("a jar that is not a project's own (no build/classes) -> ignored", QuickRelaunch.buildDirOfJar(other), null);
        } catch (java.io.IOException e) { failures.add("project jars: " + e); }

        // lambda names: javac numbers lambdas per enclosing method; one added in front of another renumbers it, and an
        // existing object of the old lambda$a$0 would run the new lambda's body. The old ones keep their names.
        String lam = "package t; public class L { public static Runnable a() { %s return () -> System.out.print(\"%s\"); }"
                + " public static Runnable b() { return () -> System.out.print(\"b\"); } }";
        String front = "Runnable z = () -> System.out.print(\"z\"); z.run();";
        byte[] l1 = compile("t.L", String.format(lam, "", "a")).get("t/L");
        byte[] l2 = compile("t.L", String.format(lam, front, "a")).get("t/L");
        expect("javac renumbered (the hazard): lambda$a$0 is now z", body(l2, "lambda$a$0").contains("ldc z"), true);
        byte[] s2 = LambdaNames.stabilize(l1, l2);
        expect("lambda added in front -> the old one keeps lambda$a$0, the new one a fresh name", sortedNames(s2), List.of("lambda$a$0", "lambda$a$sf0", "lambda$b$0"));
        expect("  lambda$a$0 still has its body", body(s2, "lambda$a$0").contains("ldc a"), true);
        expect("renamed class runs each lambda's own body (z, then a, b)", runAll(s2, "t.L", "a", "b"), "zab");
        byte[] l3 = compile("t.L", String.format(lam, "", "a2")).get("t/L");
        expect("edited lambda keeps its name (existing objects run the edit)", LambdaNames.stabilize(l1, l3) == l3, true);
        byte[] l4 = compile("t.L", String.format(lam, "", "a") + "").get("t/L");
        expect("nothing changed -> same bytes", LambdaNames.stabilize(l1, l4) == l4, true);

        // a removed lambda: an object made from it before the swap still calls its method (NoSuchMethodError crashed a
        // settings screen that was open). The old method stays, with the field and helper of the class it uses.
        String rem = "package t; public class R { static String TAG = \"t\"; private static String h(String s) { return s + TAG; }"
                + " public static Runnable a() { %s return () -> System.out.print(\"a\"); } }";
        byte[] r1 = compile("t.R", String.format(rem, "Runnable d = () -> System.out.print(h(\"d\")); d.run();")).get("t/R");
        byte[] r2 = compile("t.R", String.format(rem, "").replace("static String TAG = \"t\"; private static String h(String s) { return s + TAG; }", "")).get("t/R");
        var kept = new ArrayList<String>();
        byte[] kr = LambdaNames.keepRemoved(r1, LambdaNames.stabilize(r1, r2), kept);
        expect("removed lambda kept (with the helper it calls)", kept, List.of("lambda$a$0", "h"));
        // loaded fresh here, TAG has no initializer any more (null); in the game the JVM keeps the value it had
        expect("  the field it reads kept, and the kept lambda runs (old objects call it)", runStatic(kr, "t.R", "lambda$a$0"), "dnull");
        expect("nothing removed -> same bytes", LambdaNames.keepRemoved(r1, r1, new ArrayList<>()) == r1, true);
        // the next swap (or the callers' recompile in the same swap) compares against the class with the kept method,
        // where no call site refers to it any more: it must stay all the same (the game crashed on a loot listener)
        var again = new ArrayList<String>();
        byte[] kr2 = LambdaNames.keepRemoved(kr, LambdaNames.stabilize(kr, r2), again);
        expect("a kept lambda stays at the next swap", again, List.of("lambda$a$0", "h"));
        expect("  and still runs", runStatic(kr2, "t.R", "lambda$a$0"), "dnull");

        if (failures.isEmpty()) System.out.println("startup code checks passed");
        else { failures.forEach(f -> System.out.println("FAIL " + f)); System.exit(1); }
    }

    private static String plan(Map<String, byte[]> before, Map<String, byte[]> after, String cls) {
        var p = StartupCode.rerunPlan(before.get(cls), after.get(cls));
        return p == null ? "null" : "statics=" + p.statics() + " entries=" + p.entries() + " mode=" + p.mode();
    }

    private static List<String> sortedNames(byte[] cls) {
        return LambdaNames.lambdas(cls).stream().map(LambdaNames.Lambda::name).sorted().toList();
    }

    private static String body(byte[] cls, String lambda) {
        return LambdaNames.lambdas(cls).stream().filter(l -> l.name().equals(lambda)).map(LambdaNames.Lambda::body).findFirst().orElse("");
    }

    /** Load the class on its own and run the Runnables its static methods return, capturing what they print. */
    private static String runAll(byte[] cls, String name, String... methods) throws Exception {
        var loader = new ClassLoader(StartupCodeSelfTest.class.getClassLoader()) {
            @Override protected Class<?> findClass(String n) throws ClassNotFoundException {
                if (!n.equals(name)) throw new ClassNotFoundException(n);
                return defineClass(n, cls, 0, cls.length);
            }
        };
        Class<?> c = loader.loadClass(name);
        var buf = new java.io.ByteArrayOutputStream();
        var was = System.out;
        System.setOut(new java.io.PrintStream(buf, true));
        try { for (String m : methods) ((Runnable) c.getMethod(m).invoke(null)).run(); }
        finally { System.setOut(was); }
        return buf.toString();
    }

    /** Load the class on its own and call one of its static methods (private too), capturing what it prints. */
    private static String runStatic(byte[] cls, String name, String method) throws Exception {
        var loader = new ClassLoader(StartupCodeSelfTest.class.getClassLoader()) {
            @Override protected Class<?> findClass(String n) throws ClassNotFoundException {
                if (!n.equals(name)) throw new ClassNotFoundException(n);
                return defineClass(n, cls, 0, cls.length);
            }
        };
        var m = loader.loadClass(name).getDeclaredMethod(method);
        m.setAccessible(true);
        var buf = new java.io.ByteArrayOutputStream();
        var was = System.out;
        System.setOut(new java.io.PrintStream(buf, true));
        try { m.invoke(null); }
        finally { System.setOut(was); }
        return buf.toString();
    }

    private static com.google.gson.JsonObject json(String s) { return com.google.gson.JsonParser.parseString(s).getAsJsonObject(); }

    private static void expect(String what, Object got, Object want) {
        if (Objects.equals(got, want)) System.out.println("PASS " + what + " -> " + got);
        else failures.add(what + ": got " + got + ", want " + want);
    }

    /** Compile the sources (the first is named {@code main}) in memory; internal name -> class bytes. */
    static Map<String, byte[]> compile(String main, String... sources) {
        var javac = ToolProvider.getSystemJavaCompiler();
        var out = new HashMap<String, ByteArrayOutputStream>();
        var units = new ArrayList<JavaFileObject>();
        for (int i = 0; i < sources.length; i++) {
            String src = sources[i];
            String name = i == 0 ? main : name(src);
            units.add(new SimpleJavaFileObject(URI.create("string:///" + name.replace('.', '/') + ".java"), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignore) { return src; }
            });
        }
        var fm = new ForwardingJavaFileManager<>(javac.getStandardFileManager(null, null, null)) {
            @Override public JavaFileObject getJavaFileForOutput(Location l, String className, JavaFileObject.Kind k, FileObject sibling) {
                return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + ".class"), k) {
                    @Override public OutputStream openOutputStream() { var b = new ByteArrayOutputStream(); out.put(className.replace('.', '/'), b); return b; }
                };
            }
        };
        var diag = new DiagnosticCollector<JavaFileObject>();
        if (!javac.getTask(null, fm, diag, List.of("--release", "21", "-proc:none"), null, units).call())
            throw new IllegalStateException("compile failed: " + diag.getDiagnostics());
        var bytes = new HashMap<String, byte[]>();
        out.forEach((k, v) -> bytes.put(k, v.toByteArray()));
        return bytes;
    }

    /** "package p; ... class|interface|enum|@interface Name" -> "p.Name". */
    private static String name(String src) {
        var m = java.util.regex.Pattern.compile("package\\s+([\\w.]+);.*?(?:class|interface|enum)\\s+(\\w+)", java.util.regex.Pattern.DOTALL).matcher(src);
        if (!m.find()) throw new IllegalArgumentException(src);
        return m.group(1) + "." + m.group(2);
    }
}
