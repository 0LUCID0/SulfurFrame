package dev.sulfurframe.idea;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

/**
 * sf jbr without the network: the package picked from a feed, and the tar reader on an archive written here (root
 * prefix, pax and GNU long names, a symbolic link, the executable bit, an entry trying to leave the folder).
 *   java -cp out dev.sulfurframe.idea.JbrFetchSelfTest
 */
public class JbrFetchSelfTest {
    public static void main(String[] a) throws Exception {
        var failures = new ArrayList<String>();

        String feed = """
                {"jdks": [
                  {"vendor": "JetBrains", "product": "Runtime", "flavour": "JCEF", "jdk_version_major": 21, "jdk_vendor_version": "21.0.9-jcef",
                   "packages": [{"os": "windows", "arch": "x86_64", "package_type": "targz", "url": "u-jcef", "sha256": "s", "install_folder_name": "jbr-jcef"}]},
                  {"vendor": "JetBrains", "product": "Runtime", "jdk_version_major": 21, "jdk_vendor_version": "21.0.9", "preview": true,
                   "packages": [{"os": "windows", "arch": "x86_64", "package_type": "targz", "url": "u-preview", "sha256": "s", "install_folder_name": "jbr-p"}]},
                  {"vendor": "JetBrains", "product": "Runtime", "jdk_version_major": 21, "jdk_vendor_version": "21.0.8",
                   "packages": [{"os": "windows", "arch": "x86_64", "package_type": "zip", "url": "u-zip", "sha256": "s", "install_folder_name": "jbr-zip"},
                                {"os": "linux", "arch": "aarch64", "package_type": "targz", "url": "u-arm", "sha256": "s", "install_folder_name": "jbr-arm"},
                                {"os": "windows", "arch": "x86_64", "package_type": "targz", "url": "u-ok", "sha256": "abc", "archive_size": 1000,
                                 "package_root_prefix": "jbrsdk-21.0.8/", "install_folder_name": "jbr-21.0.8"}]},
                  {"vendor": "Eclipse", "product": "Temurin", "jdk_version_major": 21, "packages": []}
                ]}""";
        var p = JbrFetch.pick(feed, 21, "windows", "x86_64");
        expect(failures, "plain JBR SDK tar.gz for this OS/CPU (no JCEF, no preview, no zip)", p == null ? null : p.url(), "u-ok");
        expect(failures, "its install folder and root prefix", p == null ? null : p.folder() + " " + p.rootPrefix(), "jbr-21.0.8 jbrsdk-21.0.8/");
        expect(failures, "other CPU", JbrFetch.pick(feed, 21, "linux", "aarch64").url(), "u-arm");
        expect(failures, "no package for this Java", JbrFetch.pick(feed, 25, "windows", "x86_64"), null);
        expect(failures, "JBR exists for 17, 21, 25 only", List.of(JbrFetch.available(17), JbrFetch.available(21), JbrFetch.available(25), JbrFetch.available(8)),
                List.of(true, true, true, false));
        expect(failures, "major of a vendor version", JbrFetch.major("21.0.8b1163.69"), 21);

        // a JBR-shaped archive
        Path dir = Files.createTempDirectory("sf-jbr-test");
        Path tgz = dir.resolve("jbr.tar.gz");
        String longName = "jbrsdk-21.0.8/legal/" + "java.desktop/".repeat(10) + "LICENSE";   // > 100 bytes: needs pax
        String gnuLong = "jbrsdk-21.0.8/lib/" + "x".repeat(110) + ".dat";                  // > 100 bytes: GNU 'L' entry
        var tar = new ByteArrayOutputStream();
        entry(tar, "jbrsdk-21.0.8/", '5', 0755, new byte[0], "");
        entry(tar, "jbrsdk-21.0.8/release", '0', 0644, "IMPLEMENTOR=\"JetBrains s.r.o.\"\nJAVA_VERSION=\"21.0.8\"\n".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "jbrsdk-21.0.8/bin/java", '0', 0755, "#!java".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "jbrsdk-21.0.8/bin/java.exe", '0', 0755, "MZ".getBytes(StandardCharsets.UTF_8), "");
        byte[] paxBody = paxRecord("path", longName);
        entry(tar, "PaxHeaders/x", 'x', 0644, paxBody, "");
        entry(tar, "ignored-by-pax", '0', 0644, "the license".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "././@LongLink", 'L', 0644, (gnuLong + "\0").getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "ignored-by-gnu", '0', 0644, "data".getBytes(StandardCharsets.UTF_8), "");
        entry(tar, "jbrsdk-21.0.8/lib/link.txt", '2', 0777, new byte[0], "../release");
        tar.write(new byte[1024]);   // end of archive
        try (var gz = new GZIPOutputStream(Files.newOutputStream(tgz))) { gz.write(tar.toByteArray()); }

        Path out = dir.resolve("jbr-21.0.8");
        JbrFetch.untar(tgz, out, "jbrsdk-21.0.8/");
        expect(failures, "prefix taken off: release at the top", Files.isRegularFile(out.resolve("release")), true);
        expect(failures, "recognised as JBR 21", Jbr.isJbr(out, 21), true);
        expect(failures, "pax long name", Files.exists(out.resolve(longName.substring("jbrsdk-21.0.8/".length()))), true);
        expect(failures, "pax name's data", Files.exists(out.resolve(longName.substring("jbrsdk-21.0.8/".length())))
                ? Files.readString(out.resolve(longName.substring("jbrsdk-21.0.8/".length()))) : "", "the license");
        expect(failures, "GNU long name", Files.exists(out.resolve(gnuLong.substring("jbrsdk-21.0.8/".length()))), true);
        expect(failures, "no entry under its short header name", Files.exists(out.resolve("ignored-by-pax")) || Files.exists(out.resolve("ignored-by-gnu")), false);
        Path link = out.resolve("lib/link.txt");
        expect(failures, "symbolic link (or a copy where links are not allowed)", Files.exists(link) ? Files.readString(link).contains("JAVA_VERSION") : false, true);
        if (Files.getFileStore(out).supportsFileAttributeView("posix"))
            expect(failures, "executable bit", Files.isExecutable(out.resolve("bin/java")), true);

        // an entry that tries to leave the folder stops the unpacking
        Path evil = dir.resolve("evil.tar.gz");
        var t2 = new ByteArrayOutputStream();
        entry(t2, "jbrsdk/../../outside.txt", '0', 0644, "x".getBytes(StandardCharsets.UTF_8), "");
        t2.write(new byte[1024]);
        try (var gz = new GZIPOutputStream(Files.newOutputStream(evil))) { gz.write(t2.toByteArray()); }
        String evilResult;
        try { JbrFetch.untar(evil, dir.resolve("evil"), "jbrsdk/"); evilResult = "unpacked"; }
        catch (IOException e) { evilResult = e.getMessage().contains("outside") ? "refused" : e.toString(); }
        expect(failures, "entry leaving the folder", evilResult, "refused");
        expect(failures, "nothing written outside", Files.exists(dir.resolve("outside.txt")), false);

        JbrFetch.deleteTree(dir);
        if (failures.isEmpty()) System.out.println("sf jbr checks passed");
        else { failures.forEach(x -> System.out.println("FAIL " + x)); System.exit(1); }
    }

    /** One ustar entry: 512-byte header, the data, padding to 512. */
    private static void entry(ByteArrayOutputStream out, String name, char type, int mode, byte[] data, String link) throws IOException {
        byte[] h = new byte[512];
        put(h, 0, 100, name.length() > 100 ? name.substring(0, 100) : name);
        put(h, 100, 8, String.format("%07o", mode));
        put(h, 108, 8, "0000000");
        put(h, 116, 8, "0000000");
        put(h, 124, 12, String.format("%011o", data.length));
        put(h, 136, 12, "00000000000");
        for (int i = 148; i < 156; i++) h[i] = ' ';
        h[156] = (byte) type;
        put(h, 157, 100, link);
        put(h, 257, 6, "ustar");
        put(h, 263, 2, "00");
        long sum = 0;
        for (byte b : h) sum += b & 0xff;
        put(h, 148, 8, String.format("%06o", sum) + "\0 ");
        out.write(h);
        out.write(data);
        int pad = (512 - data.length % 512) % 512;
        out.write(new byte[pad]);
    }

    private static void put(byte[] h, int off, int len, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(b, 0, h, off, Math.min(len, b.length));
    }

    /** "len key=value\n", where len counts the whole record including itself. */
    private static byte[] paxRecord(String key, String value) {
        String body = " " + key + "=" + value + "\n";
        int len = body.getBytes(StandardCharsets.UTF_8).length;
        int total = len + String.valueOf(len).length();
        if (String.valueOf(total).length() != String.valueOf(len).length()) total++;
        return (total + body).getBytes(StandardCharsets.UTF_8);
    }

    private static void expect(List<String> failures, String what, Object got, Object want) {
        if (!Objects.equals(got, want)) failures.add(what + ": got " + got + ", want " + want);
    }
}
