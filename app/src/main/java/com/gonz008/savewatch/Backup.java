package com.gonz008.savewatch;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * One backup of RetroArch's saves, states, configs and BIOS, kept OUTSIDE the RetroArch folder
 * (RetroidBackup/backup) so RetroArch can't touch it. Restore shows the differences first and
 * keeps the replaced files as a one-level undo (RetroidBackup/before-restore).
 *
 * The main retroarch.cfg lives in Android/data, which apps can't read on Android 11+, so it is
 * read and written with root. Files are restored by writing into the existing file (same path),
 * so RetroArch keeps ownership.
 */
final class Backup {

    static File storage = new File("/storage/emulated/0");

    static File base() { return new File(storage, "RetroidBackup"); }
    static File current() { return new File(base(), "backup"); }
    static File undo() { return new File(base(), "before-restore"); }
    static File logFile() { return new File(base(), "backup-log.txt"); }

    /** Backup-relative path -> live path. Folders are copied recursively. */
    static Map<String, File> sources() {
        Map<String, File> m = new LinkedHashMap<>();
        File ra = new File(storage, "RetroArch");
        for (String d : new String[]{"saves", "states", "config", "system"}) {
            m.put("RetroArch/" + d, new File(ra, d));
        }
        m.put("RetroArch/retroarch-core-options.cfg", new File(ra, "retroarch-core-options.cfg"));
        return m;
    }

    /** Files only reachable with root (backup-relative name -> live path on shared storage). */
    static Map<String, File> rootFiles() {
        Map<String, File> m = new LinkedHashMap<>();
        File files = new File(storage, "Android/data/com.retroarch.aarch64/files");
        m.put("Android-data/retroarch.cfg", new File(files, "retroarch.cfg"));
        m.put("Android-data/retroarch-core-options.cfg", new File(files, "retroarch-core-options.cfg"));
        return m;
    }

    /** Overridable for the desktop test. */
    interface Root {
        boolean available();
        /** File contents, or null if missing / unreadable. */
        byte[] read(File f);
        /** Writes into the existing file (keeps owner). */
        boolean write(File f, byte[] data);
        void stopRetroArch();
    }

    static Root root = new AndroidRoot();

    private static final SimpleDateFormat FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    // ------------------------------------------------------------------ back up

    static String backUp() {
        StringBuilder o = new StringBuilder("===== BACK UP " + FMT.format(new Date()) + " =====\n");
        boolean r = root.available();
        if (r) {
            root.stopRetroArch();
            o.append("Closed RetroArch first (so it can't rewrite retroarch.cfg on exit).\n");
        } else {
            o.append("No root: close RetroArch yourself before backing up. The main retroarch.cfg "
                    + "(in Android/data) can't be read without root and is skipped.\n");
        }
        File tmp = new File(base(), "backup-new");
        deleteTree(tmp);
        if (!tmp.mkdirs()) return o + "!! Can't create " + tmp + " (is All files access on?)\n";
        int files = 0;
        long bytes = 0;
        try {
            for (Map.Entry<String, File> e : sources().entrySet()) {
                File src = e.getValue();
                if (!src.exists()) {
                    o.append("  - ").append(e.getKey()).append(": not present, skipped\n");
                    continue;
                }
                long[] c = copy(src, new File(tmp, e.getKey()));
                files += c[0];
                bytes += c[1];
                o.append("  + ").append(e.getKey()).append(": ").append(c[0]).append(" files, ")
                        .append(Inventory.size(c[1])).append('\n');
            }
            if (r) {
                for (Map.Entry<String, File> e : rootFiles().entrySet()) {
                    byte[] data = root.read(e.getValue());
                    if (data == null) continue;
                    File dst = new File(tmp, e.getKey());
                    dst.getParentFile().mkdirs();
                    try (OutputStream os = new FileOutputStream(dst)) {
                        os.write(data);
                    }
                    dst.setLastModified(e.getValue().lastModified() > 0 ? e.getValue().lastModified() : System.currentTimeMillis());
                    files++;
                    bytes += data.length;
                    o.append("  + ").append(e.getKey()).append(" (read with root)\n");
                }
            }
            writeManifest(tmp);
        } catch (Exception ex) {
            deleteTree(tmp);
            return o + "!! Backup failed, the previous backup is untouched: " + ex + "\n";
        }
        deleteTree(current());
        if (!tmp.renameTo(current())) return o + "!! Couldn't move the new backup into place; it's in " + tmp + "\n";
        o.append("Done: ").append(files).append(" files, ").append(Inventory.size(bytes))
                .append(", in ").append(current()).append(" (the previous backup was replaced).\n");
        log(o.toString());
        return o.toString();
    }

    // ------------------------------------------------------------------ compare

    /** Differences between the backup and what's on the device now. */
    static String compare() {
        if (!current().isDirectory()) return "No backup yet. Press Back up first.\n";
        StringBuilder o = new StringBuilder("===== BACKUP vs NOW " + FMT.format(new Date()) + " =====\n");
        o.append("Backup made: ").append(FMT.format(new Date(new File(current(), "manifest.txt").lastModified()))).append('\n');
        TreeMap<String, Entry> backup = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        TreeMap<String, Entry> live = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        collectBackup(backup);
        collectLive(live);
        TreeSet<String> all = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        all.addAll(backup.keySet());
        all.addAll(live.keySet());
        int added = 0, removed = 0, changed = 0, same = 0;
        StringBuilder a = new StringBuilder(), rm = new StringBuilder(), ch = new StringBuilder();
        for (String k : all) {
            Entry b = backup.get(k), l = live.get(k);
            if (b != null && l == null) {
                removed++;
                rm.append("  - ").append(k).append("  (").append(b.describe()).append(")\n");
            } else if (b == null) {
                added++;
                a.append("  + ").append(k).append("  (").append(l.describe()).append(")\n");
            } else if (!b.md5().equals(l.md5())) {
                changed++;
                ch.append("  * ").append(k).append("\n      backup: ").append(b.describe())
                        .append("\n      now:    ").append(l.describe()).append('\n');
                if (k.endsWith(".cfg") || k.endsWith(".opt")) ch.append(keyDiff(b.bytes(), l.bytes()));
            } else {
                same++;
            }
        }
        o.append("\nChanged since the backup (").append(changed).append("):\n").append(changed == 0 ? "  none\n" : ch);
        o.append("\nNew since the backup, not in it (").append(added).append("):\n").append(added == 0 ? "  none\n" : a);
        o.append("\nIn the backup but gone now (").append(removed).append("):\n").append(removed == 0 ? "  none\n" : rm);
        o.append("\nUnchanged: ").append(same).append(" files\n");
        o.append("\nRestore puts back every changed and gone file. New files are left alone.\n");
        log(o.toString());
        return o.toString();
    }

    // ------------------------------------------------------------------ restore

    static String restore() {
        return restoreFrom(current(), true);
    }

    static String undoRestore() {
        if (!undo().isDirectory()) return "Nothing to undo: no restore has been done yet.\n";
        return restoreFrom(undo(), false);
    }

    private static String restoreFrom(File from, boolean keepUndo) {
        if (!from.isDirectory()) return "No backup yet. Press Back up first.\n";
        StringBuilder o = new StringBuilder("===== " + (keepUndo ? "RESTORE" : "UNDO RESTORE") + " "
                + FMT.format(new Date()) + " =====\n");
        boolean r = root.available();
        if (r) root.stopRetroArch();
        else o.append("No root: make sure RetroArch is closed. Android-data files are skipped.\n");

        TreeMap<String, Entry> want = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        collectDir(from, from, want);
        want.remove("manifest.txt");
        TreeMap<String, Entry> live = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        collectLive(live);

        // One-level undo: save what's about to be replaced.
        if (keepUndo) {
            File u = undo();
            deleteTree(u);
            u.mkdirs();
            for (Map.Entry<String, Entry> e : want.entrySet()) {
                Entry l = live.get(e.getKey());
                if (l == null || l.md5().equals(e.getValue().md5())) continue;
                try {
                    File dst = new File(u, e.getKey());
                    dst.getParentFile().mkdirs();
                    try (OutputStream os = new FileOutputStream(dst)) {
                        os.write(l.bytes());
                    }
                } catch (Exception ex) {
                    return o + "!! Couldn't save the undo copy of " + e.getKey() + "; nothing restored: " + ex + "\n";
                }
            }
            try {
                writeManifest(u);
            } catch (Exception ignored) {
            }
        }

        int put = 0, same = 0, failed = 0, skipped = 0;
        for (Map.Entry<String, Entry> e : want.entrySet()) {
            String k = e.getKey();
            Entry l = live.get(k);
            if (l != null && l.md5().equals(e.getValue().md5())) {
                same++;
                continue;
            }
            File target = livePath(k);
            if (target == null) {
                skipped++;
                continue;
            }
            byte[] data = e.getValue().bytes();
            boolean ok;
            if (k.startsWith("Android-data/")) {
                ok = r && root.write(target, data);
                if (!r) {
                    skipped++;
                    continue;
                }
            } else {
                ok = writeInPlace(target, data);
            }
            if (ok) {
                put++;
                o.append("  restored ").append(k).append('\n');
            } else {
                failed++;
                o.append("  !! FAILED ").append(k).append('\n');
            }
        }
        o.append("\nRestored ").append(put).append(", already the same ").append(same)
                .append(", skipped ").append(skipped).append(", failed ").append(failed).append(".\n");
        if (keepUndo) o.append("The files that were replaced are kept in ").append(undo())
                .append(". Press Undo last restore to put them back.\n");
        log(o.toString());
        return o.toString();
    }

    // ------------------------------------------------------------------ helpers

    /** Backup-relative path -> live file. */
    static File livePath(String rel) {
        for (Map.Entry<String, File> e : rootFiles().entrySet()) {
            if (e.getKey().equalsIgnoreCase(rel)) return e.getValue();
        }
        for (Map.Entry<String, File> e : sources().entrySet()) {
            if (rel.equals(e.getKey())) return e.getValue();
            if (rel.startsWith(e.getKey() + "/")) return new File(e.getValue(), rel.substring(e.getKey().length() + 1));
        }
        return null;
    }

    static final class Entry {
        final File file;
        final boolean viaRoot;
        private byte[] cache;
        private String md5;

        Entry(File file, boolean viaRoot) {
            this.file = file;
            this.viaRoot = viaRoot;
        }

        byte[] bytes() {
            if (cache == null) {
                cache = viaRoot ? root.read(file) : readFile(file);
                if (cache == null) cache = new byte[0];
            }
            return cache;
        }

        String md5() {
            if (md5 == null) md5 = Backup.md5(bytes());
            return md5;
        }

        String describe() {
            byte[] b = bytes();
            String s = Inventory.size(b.length) + ", " + FMT.format(new Date(file.lastModified())) + ", md5 " + md5().substring(0, 8);
            String n = file.getName().toLowerCase(Locale.US);
            if (n.endsWith(".srm") || n.endsWith(".sav") || n.endsWith(".dsv")) s += ", data " + dataCount(b);
            return s;
        }
    }

    private static void collectBackup(Map<String, Entry> out) {
        collectDir(current(), current(), out);
        out.remove("manifest.txt");
    }

    private static void collectLive(Map<String, Entry> out) {
        for (Map.Entry<String, File> e : sources().entrySet()) {
            File f = e.getValue();
            if (f.isDirectory()) collectDir(f, f, out, e.getKey());
            else if (f.isFile()) out.put(e.getKey(), new Entry(f, false));
        }
        if (root.available()) {
            for (Map.Entry<String, File> e : rootFiles().entrySet()) {
                Entry en = new Entry(e.getValue(), true);
                if (root.read(e.getValue()) != null) out.put(e.getKey(), en);
            }
        }
    }

    private static void collectDir(File base, File dir, Map<String, Entry> out) {
        collectDir(base, dir, out, null);
    }

    private static void collectDir(File base, File dir, Map<String, Entry> out, String prefix) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                collectDir(base, f, out, prefix);
            } else {
                String rel = base.toURI().relativize(f.toURI()).getPath();
                out.put(prefix == null ? rel : prefix + "/" + rel, new Entry(f, false));
            }
        }
    }

    /** Changed key = value lines between two .cfg / .opt files. */
    static String keyDiff(byte[] a, byte[] b) {
        Map<String, String> ka = keys(a), kb = keys(b);
        TreeSet<String> all = new TreeSet<>(ka.keySet());
        all.addAll(kb.keySet());
        StringBuilder o = new StringBuilder();
        int n = 0;
        for (String k : all) {
            String va = ka.get(k), vb = kb.get(k);
            if (va != null && va.equals(vb)) continue;
            if (++n > 60) {
                o.append("        ... more settings differ\n");
                break;
            }
            o.append("        ").append(k).append(": backup ").append(va == null ? "(not set)" : va)
                    .append("  ->  now ").append(vb == null ? "(not set)" : vb).append('\n');
        }
        return o.toString();
    }

    static Map<String, String> keys(byte[] data) {
        Map<String, String> m = new TreeMap<>();
        for (String line : new String(data, StandardCharsets.UTF_8).split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0 || line.trim().startsWith("#")) continue;
            m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return m;
    }

    static int dataCount(byte[] b) {
        int n = 0;
        for (byte x : b) if (x != (byte) 0xFF) n++;
        return n;
    }

    private static long[] copy(File src, File dst) throws Exception {
        long[] r = new long[2];
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory()) throw new Exception("can't create " + dst);
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) {
                long[] c = copy(k, new File(dst, k.getName()));
                r[0] += c[0];
                r[1] += c[1];
            }
            return r;
        }
        dst.getParentFile().mkdirs();
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (dst.length() != src.length()) throw new Exception("size mismatch on " + src);
        dst.setLastModified(src.lastModified());
        r[0] = 1;
        r[1] = src.length();
        return r;
    }

    /** Writes into the existing file at the same path (creates it if missing). */
    static boolean writeInPlace(File target, byte[] data) {
        try {
            File p = target.getParentFile();
            if (p != null) p.mkdirs();
            try (OutputStream os = new FileOutputStream(target, false)) {
                os.write(data);
            }
            return target.length() == data.length;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeManifest(File dir) throws Exception {
        TreeMap<String, Entry> m = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        collectDir(dir, dir, m);
        m.remove("manifest.txt");
        try (FileWriter w = new FileWriter(new File(dir, "manifest.txt"))) {
            w.write("# path\tsize\tmodified\tmd5\tsave data bytes\n");
            for (Map.Entry<String, Entry> e : m.entrySet()) {
                byte[] b = e.getValue().bytes();
                String n = e.getKey().toLowerCase(Locale.US);
                w.write(e.getKey() + "\t" + b.length + "\t" + FMT.format(new Date(e.getValue().file.lastModified()))
                        + "\t" + e.getValue().md5() + "\t"
                        + (n.endsWith(".srm") || n.endsWith(".sav") ? String.valueOf(dataCount(b)) : "") + "\n");
            }
        }
    }

    static byte[] readFile(File f) {
        try (InputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    static String md5(byte[] b) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte x : MessageDigest.getInstance("MD5").digest(b)) sb.append(String.format(Locale.US, "%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void log(String text) {
        try {
            base().mkdirs();
            try (FileWriter w = new FileWriter(logFile(), true)) {
                w.write(text);
                w.write('\n');
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ root on the device

    /** /storage/emulated/0/... -> /data/media/0/... for root commands. */
    static String rootPath(File f) {
        String p = f.getAbsolutePath();
        return p.startsWith("/storage/emulated/0") ? "/data/media/0" + p.substring(19) : p;
    }

    static final class AndroidRoot implements Root {
        @Override
        public boolean available() {
            return SaveChecks.hasSu();
        }

        @Override
        public byte[] read(File f) {
            // Copy to shared storage with root, then read it as a normal file (binary-safe).
            File tmp = new File(base(), ".root-read.tmp");
            base().mkdirs();
            tmp.delete();
            String out = SaveChecks.su("[ -f '" + rootPath(f) + "' ] && cat '" + rootPath(f) + "' > '"
                    + rootPath(tmp) + "' && echo OK", 15);
            if (!out.contains("OK")) return null;
            byte[] b = readFile(tmp);
            tmp.delete();
            return b;
        }

        @Override
        public boolean write(File f, byte[] data) {
            File tmp = new File(base(), ".root-write.tmp");
            if (!writeInPlace(tmp, data)) return false;
            String out = SaveChecks.su("cat '" + rootPath(tmp) + "' > '" + rootPath(f) + "' && echo OK", 15);
            tmp.delete();
            return out.contains("OK");
        }

        @Override
        public void stopRetroArch() {
            SaveChecks.su("am force-stop com.retroarch.aarch64; am force-stop com.retroarch; am force-stop com.retroarch.ra32", 10);
        }
    }
}
