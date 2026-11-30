package dev.sulfurframe.idea;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.sulfurframe.idea.profile.Workspace;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.function.LongConsumer;
import java.util.zip.GZIPInputStream;

/**
 * The JetBrains Runtime for the game without the IDE: `sf jbr [version]`. The same public feed and the same install
 * folder as the IDE's download ({@link JbrDownloader}): the plain JBR SDK for this OS and CPU, its SHA-256 checked,
 * unpacked into ~/.jdks/&lt;install folder&gt; where {@link Jbr#find} looks. SulfurFrame does not redistribute the
 * runtime: it comes from JetBrains (GPLv2 with the Classpath Exception).
 *
 * No IntelliJ classes (the terminal host uses it): Java's HttpClient and a small tar reader instead of the IDE's.
 * Asked only at a terminal a person types into (about 230 MB); run by an agent, it says what it would get and stops.
 */
final class JbrFetch {
    private JbrFetch() {}

    static final String FEED = "https://download.jetbrains.com/jdk/feed/v1/jdks.json";

    /** A JBR SDK package from the feed. */
    record Pkg(String version, String url, String sha256, long size, String rootPrefix, String folder) {}

    /** Java versions JetBrains publishes a JBR SDK for, of those Minecraft needs. */
    static boolean available(int major) { return major == 17 || major == 21 || major == 25; }

    /** Where IntelliJ's own JDK download puts them, and where {@link Jbr#find} looks. */
    static Path jdksDir() { return Path.of(System.getProperty("user.home"), ".jdks"); }

    /** The feed's OS names. */
    static String os() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return n.startsWith("windows") ? "windows" : n.startsWith("mac") ? "macOS" : "linux";
    }

    /** The feed's CPU names. */
    static String arch() {
        String a = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return a.equals("amd64") || a.equals("x86_64") ? "x86_64" : a.equals("aarch64") || a.equals("arm64") ? "aarch64" : a;
    }

    /** The plain JBR SDK (tar.gz) of this Java version for this OS and CPU in the feed's JSON, newest first; null if none. */
    static Pkg pick(String feedJson, int major, String os, String arch) {
        JsonObject root = JsonParser.parseString(feedJson).getAsJsonObject();
        for (JsonElement e : root.getAsJsonArray("jdks")) {
            JsonObject j = e.getAsJsonObject();
            if (!"JetBrains".equals(str(j, "vendor")) || !"Runtime".equals(str(j, "product"))) continue;
            if (!str(j, "flavour").isEmpty() || j.has("preview") && j.get("preview").getAsBoolean()) continue;   // JCEF, DCEVM; previews
            if (!j.has("jdk_version_major") || j.get("jdk_version_major").getAsInt() != major) continue;
            for (JsonElement pe : j.getAsJsonArray("packages")) {
                JsonObject p = pe.getAsJsonObject();
                if (!os.equals(str(p, "os")) || !arch.equals(str(p, "arch")) || !"targz".equals(str(p, "package_type"))) continue;
                return new Pkg(str(j, "jdk_vendor_version"), str(p, "url"), str(p, "sha256"),
                        p.has("archive_size") ? p.get("archive_size").getAsLong() : -1, str(p, "package_root_prefix"), str(p, "install_folder_name"));
            }
        }
        return null;
    }

    private static String str(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }

    private static HttpClient http() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20))
                .proxy(java.net.ProxySelector.getDefault()).build();
    }

    private static HttpRequest get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "SulfurFrame").timeout(Duration.ofMinutes(30)).GET().build();
    }

    static Pkg find(int major) throws IOException, InterruptedException {
        var r = http().send(get(FEED), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (r.statusCode() != 200) throw new IOException("the JetBrains feed answered " + r.statusCode());
        return pick(r.body(), major, os(), arch());
    }

    /**
     * Download, check the SHA-256 and unpack into {@code dir}/&lt;install folder&gt; (through a ".part" folder, so a
     * broken download never looks installed). An existing folder that already is this JBR is kept.
     */
    static Path install(Pkg p, Path dir, LongConsumer progress) throws IOException, InterruptedException {
        String folder = p.folder();
        if (folder.isEmpty() || folder.contains("/") || folder.contains("\\") || folder.contains(".."))
            throw new IOException("unexpected install folder name: " + folder);
        int major = major(p.version());
        Files.createDirectories(dir);
        Path target = dir.resolve(folder);
        if (Files.isDirectory(target)) {
            if (Jbr.isJbr(target, major)) return target;
            target = dir.resolve(folder + "-sulfurframe");
        }
        Path tmp = Files.createTempFile(dir, "sf-jbr-", ".tar.gz");
        Path part = dir.resolve(target.getFileName() + ".part");
        try {
            var r = http().send(get(p.url()), HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() != 200) throw new IOException("the download answered " + r.statusCode());
            try (InputStream in = r.body(); OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                long done = 0;
                for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); done += n; progress.accept(done); }
            }
            String got = sha256(tmp);
            if (!got.equalsIgnoreCase(p.sha256())) throw new IOException("checksum mismatch (expected " + p.sha256() + ", got " + got + ")");
            deleteTree(part);
            untar(tmp, part, p.rootPrefix());
            if (!Jbr.isJbr(part, major)) throw new IOException("the archive did not unpack into a JetBrains Runtime");
            Files.move(part, target);
            return target;
        } finally {
            Files.deleteIfExists(tmp);
            deleteTree(part);
        }
    }

    /**
     * A .tar.gz into {@code into}, without {@code prefix} at the front of each name: plain files, folders and symbolic
     * links; ustar names, GNU long names and pax paths; the executable bit where the file system has one. A name
     * that would land outside {@code into} stops it.
     */
    static void untar(Path archive, Path into, String prefix) throws IOException {
        Files.createDirectories(into);
        Path base = into.toAbsolutePath().normalize();
        String pre = prefix == null ? "" : prefix.replace('\\', '/');
        if (!pre.isEmpty() && !pre.endsWith("/")) pre += "/";
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        var links = new ArrayList<String[]>();   // {path, target}: made last, so a link to a later file works
        try (InputStream in = new BufferedInputStream(new GZIPInputStream(Files.newInputStream(archive), 1 << 16))) {
            byte[] h = new byte[512];
            String longName = null, longLink = null;
            while (true) {
                if (in.readNBytes(h, 0, 512) < 512) break;
                boolean zero = true;
                for (byte b : h) if (b != 0) { zero = false; break; }
                if (zero) break;
                String name = text(h, 0, 100), linkName = text(h, 157, 100), ustarPrefix = text(h, 345, 155);
                int mode = (int) octal(h, 100, 8);
                long size = octal(h, 124, 12);
                char type = (char) h[156];
                if (type == 'L' || type == 'K' || type == 'x' || type == 'g') {   // metadata for the next entry
                    byte[] data = in.readNBytes((int) size);
                    pad(in, size);
                    if (type == 'L') longName = cString(data);
                    else if (type == 'K') longLink = cString(data);
                    else if (type == 'x') for (var kv : pax(data).entrySet()) {
                        if (kv.getKey().equals("path")) longName = kv.getValue();
                        if (kv.getKey().equals("linkpath")) longLink = kv.getValue();
                    }
                    continue;
                }
                String path = longName != null ? longName : (ustarPrefix.isEmpty() ? name : ustarPrefix + "/" + name);
                String link = longLink != null ? longLink : linkName;
                longName = null; longLink = null;
                path = path.replace('\\', '/');
                if (!pre.isEmpty() && path.startsWith(pre)) path = path.substring(pre.length());
                else if (!pre.isEmpty() && (path + "/").equals(pre)) path = "";
                Path out = base.resolve(path).normalize();
                if (!out.startsWith(base)) throw new IOException("archive entry outside the folder: " + path);
                switch (type) {
                    case '5' -> Files.createDirectories(out);
                    case '2' -> links.add(new String[]{out.toString(), link});
                    case '0', '\0', '7' -> {
                        if (out.equals(base)) { skipPad(in, size); continue; }
                        Files.createDirectories(out.getParent());
                        try (OutputStream o = Files.newOutputStream(out)) { copy(in, o, size); }
                        pad(in, size);
                        if (posix && (mode & 0111) != 0) {
                            var perms = new HashSet<>(Files.getPosixFilePermissions(out));
                            perms.add(PosixFilePermission.OWNER_EXECUTE);
                            if ((mode & 0010) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE);
                            if ((mode & 0001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE);
                            Files.setPosixFilePermissions(out, perms);
                        }
                        continue;
                    }
                    default -> { }   // hard links, devices, fifos: not in a JBR
                }
                skipPad(in, size);
            }
        }
        for (String[] l : links) {
            Path at = Path.of(l[0]);
            Path to = at.getParent().resolve(l[1]).normalize();
            if (!to.startsWith(base)) continue;   // a link out of the folder: left out
            Files.createDirectories(at.getParent());
            try { Files.createSymbolicLink(at, Path.of(l[1])); }
            catch (IOException | UnsupportedOperationException noLinks) {   // Windows without the right: a copy instead
                if (Files.isRegularFile(to)) Files.copy(to, at, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[1 << 16];
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new EOFException("archive ends inside a file");
            out.write(buf, 0, n);
            left -= n;
        }
    }

    /** After a file's data: up to the next 512-byte boundary. */
    private static void pad(InputStream in, long size) throws IOException { skip(in, (512 - size % 512) % 512); }

    /** The data of an entry that is not read (size bytes) and its padding. */
    private static void skipPad(InputStream in, long unread) throws IOException { skip(in, unread + (512 - unread % 512) % 512); }

    private static void skip(InputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) { if (in.read() < 0) throw new EOFException("archive ends early"); s = 1; }
            n -= s;
        }
    }

    private static String text(byte[] h, int off, int len) {
        int end = off;
        while (end < off + len && h[end] != 0) end++;
        return new String(h, off, end - off, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] h, int off, int len) {
        if ((h[off] & 0x80) != 0) {   // GNU base-256 for big sizes
            long v = 0;
            for (int i = off + 1; i < off + len; i++) v = (v << 8) | (h[i] & 0xff);
            return v;
        }
        String s = text(h, off, len).trim();
        return s.isEmpty() ? 0 : Long.parseLong(s, 8);
    }

    private static String cString(byte[] b) {
        int end = 0;
        while (end < b.length && b[end] != 0) end++;
        return new String(b, 0, end, StandardCharsets.UTF_8);
    }

    /** pax records: "len key=value\n". */
    static Map<String, String> pax(byte[] data) {
        var out = new LinkedHashMap<String, String>();
        int i = 0;
        while (i < data.length) {
            int sp = i;
            while (sp < data.length && data[sp] != ' ') sp++;
            if (sp >= data.length) break;
            int len;
            try { len = Integer.parseInt(new String(data, i, sp - i, StandardCharsets.US_ASCII)); } catch (NumberFormatException e) { break; }
            if (len <= 0 || i + len > data.length) break;
            String rec = new String(data, sp + 1, i + len - sp - 2, StandardCharsets.UTF_8);   // without the newline
            int eq = rec.indexOf('=');
            if (eq > 0) out.put(rec.substring(0, eq), rec.substring(eq + 1));
            i += len;
        }
        return out;
    }

    static int major(String version) {
        String v = version.split("[.\\-_+]")[0];
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return -1; }
    }

    private static String sha256(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return;
        try (var s = Files.walk(p)) {
            for (Path f : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
        }
    }

    /**
     * `sf jbr [version]`: the version the project in this folder needs (else 21). Says if it is there already; asks the
     * person before downloading.
     */
    static int main(List<String> args) throws Exception {
        int major;
        String why;
        if (!args.isEmpty() && args.get(0).matches("\\d+")) { major = Integer.parseInt(args.get(0)); why = "asked for"; }
        else if (!args.isEmpty()) { System.err.println("usage: sf jbr [java version, e.g. 21]"); return 2; }
        else {
            var found = Workspace.scan(Path.of("").toAbsolutePath());
            if (found.isEmpty()) { major = 21; why = "no mod project in this folder: Minecraft 1.20.5-1.21.x's"; }
            else { major = found.get(0).profile().javaMajor(); why = "what " + found.get(0).profile() + " needs"; }
        }
        if (!available(major)) {
            System.out.println("sf jbr: there is no JetBrains Runtime for Java " + major + " (only 17, 21 and 25); the game runs on a regular JDK"
                    + " and hotswap changes method bodies only");
            return 1;
        }
        Path have = Jbr.find(major);
        if (have != null) {
            System.out.println("sf jbr: JetBrains Runtime " + major + " is installed already: " + have.getParent().getParent());
            return 0;
        }
        var p = find(major);
        if (p == null) { System.out.println("sf jbr: no JetBrains Runtime " + major + " for " + os() + "/" + arch() + " in the JetBrains feed"); return 1; }
        Path dir = jdksDir();
        System.out.println("JetBrains Runtime " + p.version() + " (Java " + major + ", " + why + ") for " + os() + "/" + arch()
                + (p.size() > 0 ? ", " + p.size() / (1024 * 1024) + " MB" : "") + "\n  from " + p.url() + "\n  into " + dir.resolve(p.folder()));
        System.out.println("With it, hotswap can also add and remove fields and methods while the game runs; sf run and Run client use it from the next start.");
        if (!IssueReport.personAtTerminal()) {
            System.out.println("Not downloaded: a download of this size is the user's decision. Ask them to run `sf jbr"
                    + (args.isEmpty() ? "" : " " + major) + "` in their own terminal.");
            return 1;
        }
        System.out.print("Download it from JetBrains? [y/N] ");
        System.out.flush();
        String answer = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        if (answer == null || !answer.strip().toLowerCase(Locale.ROOT).startsWith("y")) { System.out.println("Not downloaded."); return 1; }
        long total = p.size();
        int[] shown = {-1};
        Path home = install(p, dir, done -> {
            if (total <= 0) return;
            int pct = (int) (done * 100 / total);
            if (pct / 5 != shown[0] / 5) { shown[0] = pct; System.out.print("\r  " + pct + "%"); System.out.flush(); }
        });
        System.out.println("\rJetBrains Runtime " + p.version() + " installed in " + home + ". The game uses it from its next start.");
        return 0;
    }
}
