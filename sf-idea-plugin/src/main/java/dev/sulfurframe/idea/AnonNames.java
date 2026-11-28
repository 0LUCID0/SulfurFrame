package dev.sulfurframe.idea;

import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.ClassWriter;
import org.jetbrains.org.objectweb.asm.commons.ClassRemapper;
import org.jetbrains.org.objectweb.asm.commons.SimpleRemapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps anonymous class names stable across a hotswap, as LambdaNames does for lambda methods.
 *
 * javac numbers a class's anonymous classes Outer$1, Outer$2... in source order, so one added in front of another
 * renumbers it. An object made before the swap belongs to its class by name: after the redefinition Outer$1 holds the
 * new class's code and the old object runs it (seen in the headless test: "anonZ+anonZ"). Before the classes are sent,
 * the anonymous classes javac just wrote are renamed:
 *   1. the same code as an old one (compared without its own name and line numbers): that one's name
 *   2. otherwise its javac name, if no class of rule 1 took it (an edited class keeps its name and objects run the edit)
 *   3. otherwise (a new class whose javac name is taken) a name no old or new class has, Outer$sfN
 * Every class file of the source file is rewritten with the new names (references, InnerClasses, nest attributes).
 */
final class AnonNames {
    private static final Pattern ANON = Pattern.compile("(.+)\\$(\\d+|sf\\d+)");

    /**
     * Renames the anonymous classes of the source files whose class files changed since {@code snapshot}, against the
     * bytes the game has ({@code gameBytes}); the class files are rewritten on disk. Returns old javac name -> new name,
     * dotted (empty: nothing renamed).
     */
    static Map<String, String> align(Map<Path, Long> now, Map<Path, Long> snapshot, Map<Path, byte[]> gameBytes) throws IOException {
        var renamedAll = new LinkedHashMap<String, String>();
        var families = new LinkedHashSet<Path>();   // dir/TopName (no extension)
        for (var e : now.entrySet()) {
            Long before = snapshot.get(e.getKey());
            if (before != null && before >= e.getValue()) continue;
            String n = stem(e.getKey());
            int d = n.indexOf('$');
            families.add(e.getKey().resolveSibling(d < 0 ? n : n.substring(0, d)));
        }
        for (Path family : families) {
            Path dir = family.getParent();
            String top = family.getFileName().toString();
            var fresh = new ArrayList<Path>();   // this compile's class files of the source file
            for (var e : now.entrySet()) {
                Path p = e.getKey();
                if (!p.getParent().equals(dir)) continue;
                String n = stem(p);
                if (!(n.equals(top) || n.startsWith(top + "$"))) continue;
                Long before = snapshot.get(p);
                if (before == null || before < e.getValue()) fresh.add(p);
            }
            // per enclosing class X: its anonymous classes X$N, javac's new ones against the game's
            var byParent = new TreeMap<String, List<Path>>();
            for (Path p : fresh) {
                Matcher m = ANON.matcher(stem(p));
                if (m.matches() && !m.group(2).startsWith("sf")) byParent.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(p);
            }
            var mapping = new HashMap<String, String>();   // internal names
            String pkg = internalPackage(fresh.isEmpty() ? null : fresh.get(0));
            if (pkg == null) continue;
            for (var pe : byParent.entrySet()) {
                String parent = pe.getKey();
                var oldNames = new TreeMap<String, byte[]>();   // simple name -> game's bytes
                for (var g : gameBytes.entrySet()) {
                    if (!g.getKey().getParent().equals(dir)) continue;
                    Matcher m = ANON.matcher(stem(g.getKey()));
                    if (m.matches() && m.group(1).equals(parent) && g.getValue() != null) oldNames.put(stem(g.getKey()), g.getValue());
                }
                if (oldNames.isEmpty()) continue;
                var news = new ArrayList<>(pe.getValue());
                news.sort(Comparator.comparingInt(p -> Integer.parseInt(ANON.matcher(stem(p)).replaceFirst("$2"))));
                var oldPrints = new HashMap<String, String>();
                for (var o : oldNames.entrySet()) oldPrints.put(o.getKey(), print(o.getValue(), pkg + o.getKey()));
                var target = new LinkedHashMap<String, String>();   // new simple name -> name it gets
                var claimed = new HashSet<String>();
                var bytesOf = new HashMap<String, byte[]>();
                for (Path p : news) {
                    String n = stem(p);
                    byte[] b = Files.readAllBytes(p);
                    bytesOf.put(n, b);
                    String fp = print(b, pkg + n);
                    for (var o : oldPrints.entrySet())
                        if (!claimed.contains(o.getKey()) && o.getValue().equals(fp)) { target.put(n, o.getKey()); claimed.add(o.getKey()); break; }
                }
                var taken = new HashSet<String>(oldNames.keySet());
                for (Path p : news) taken.add(stem(p));
                int k = 1;
                for (Path p : news) {
                    String n = stem(p);
                    if (target.containsKey(n)) continue;
                    if (!claimed.contains(n)) { target.put(n, n); claimed.add(n); continue; }
                    String f;
                    do { f = parent + "$sf" + k++; } while (taken.contains(f) || claimed.contains(f) || Files.exists(dir.resolve(f + ".class")));
                    target.put(n, f); claimed.add(f);
                }
                for (var t : target.entrySet())
                    if (!t.getKey().equals(t.getValue())) mapping.put(pkg + t.getKey(), pkg + t.getValue());
            }
            if (mapping.isEmpty()) continue;
            // rewrite the whole source file's classes with the new names, then put the renamed ones in place
            var writes = new LinkedHashMap<Path, byte[]>();
            var sources = new HashSet<Path>();
            for (Path p : fresh) {
                String internal = pkg + stem(p);
                String to = mapping.getOrDefault(internal, internal);
                ClassWriter w = new ClassWriter(0);
                new ClassReader(Files.readAllBytes(p)).accept(new ClassRemapper(w, new SimpleRemapper(mapping)), 0);
                Path dest = dir.resolve(to.substring(pkg.length()) + ".class");
                writes.put(dest, w.toByteArray());
                if (!to.equals(internal)) sources.add(p);
            }
            for (var wr : writes.entrySet()) Files.write(wr.getKey(), wr.getValue());
            for (Path s : sources) if (!writes.containsKey(s)) Files.deleteIfExists(s);
            for (var m : mapping.entrySet()) renamedAll.put(m.getKey().replace('/', '.'), m.getValue().replace('/', '.'));
        }
        return renamedAll;
    }

    /** The class's code without its own name and debug information (line numbers move when code is added above). */
    static String print(byte[] bytes, String ownInternal) {
        ClassWriter w = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassRemapper(w, new SimpleRemapper(ownInternal, "sf/Anon")), ClassReader.SKIP_DEBUG);
        return Base64.getEncoder().encodeToString(w.toByteArray());
    }

    private static String stem(Path p) {
        String n = p.getFileName().toString();
        return n.endsWith(".class") ? n.substring(0, n.length() - ".class".length()) : n;
    }

    /** "dev/x/" for a class file of package dev.x (from the file itself), null if unreadable. */
    private static String internalPackage(Path classFile) {
        if (classFile == null) return null;
        try {
            String name = new ClassReader(Files.readAllBytes(classFile)).getClassName();
            int slash = name.lastIndexOf('/');
            return slash < 0 ? "" : name.substring(0, slash + 1);
        } catch (Exception e) { return null; }
    }

    private AnonNames() {}
}
