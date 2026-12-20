package com.gonz008.savewatch;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Quick checks for the "mGBA saves don't stick" problem, plus a safe fix for a save folder
 * whose letter case doesn't match the core name (e.g. saves/mgba instead of saves/mGBA).
 * Everything except the root extras works with All files access alone.
 */
final class SaveChecks {

    static final File RA = new File("/storage/emulated/0/RetroArch");
    static final File SAVES = new File(RA, "saves");
    static final File STATES = new File(RA, "states");
    /** Folder names RetroArch uses when "sort saves by core" is on (core's library name). */
    static final String[] CORE_DIRS = {"mGBA", "VBA-M", "VBA Next", "gpSP", "Gambatte", "SameBoy",
            "Gearboy", "Snes9x", "Mesen", "Nestopia", "FCEUmm", "Genesis Plus GX", "melonDS",
            "melonDS DS", "DeSmuME", "FinalBurn Neo", "FB Alpha 2012", "Mupen64Plus-Next",
            "PCSX-ReARMed", "SwanStation", "Beetle PSX HW", "Flycast"};
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

    private SaveChecks() {
    }

    // ------------------------------------------------------------------ checks

    static String run(Context ctx) {
        StringBuilder o = new StringBuilder();
        o.append("Firmware build date: ").append(sh("getprop ro.build.date")).append('\n');
        o.append("Build number: ").append(android.os.Build.DISPLAY).append('\n');

        o.append("\n-- Save folders (exact names) --\n");
        folderCheck(o, SAVES);
        o.append("\n-- State folders (exact names) --\n");
        folderCheck(o, STATES);

        o.append("\n-- Apps that touch saves or launches --\n");
        PackageManager pm = ctx.getPackageManager();
        for (String pkg : new String[]{"com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32",
                "dev.retroclassic.insertshim", "rip.moth.cocoonshell", "com.nendo.argosy",
                "com.magneticchen.daijishou", "com.topjohnwu.magisk", "com.termux"}) {
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, 0);
                o.append("  ").append(pkg).append("  ").append(pi.versionName)
                        .append("  updated ").append(FMT.format(new Date(pi.lastUpdateTime))).append('\n');
            } catch (PackageManager.NameNotFoundException e) {
                o.append("  ").append(pkg).append("  not installed\n");
            }
        }
        String acc = null;
        try {
            acc = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Exception ignored) {
        }
        o.append("Accessibility services on: ").append(acc == null || acc.isEmpty() ? "none" : acc).append('\n');
        if (acc != null && acc.contains("insertshim")) {
            o.append("  !! Insert Shim's background watcher is ON\n");
        }

        o.append("\n-- Root extras --\n");
        if (!hasSu()) {
            o.append("  not rooted (skipped)\n");
        } else {
            o.append(su("echo \"magisk: $(magisk -v 2>/dev/null) ($(magisk -V 2>/dev/null))\";"
                    + "echo \"settings:\"; magisk --sqlite \"SELECT key,value FROM settings\" 2>/dev/null;"
                    + "echo \"modules:\"; for m in /data/adb/modules/*; do [ -d \"$m\" ] || continue;"
                    + " n=$(grep -m1 '^name=' \"$m/module.prop\" 2>/dev/null | cut -d= -f2-);"
                    + " v=$(grep -m1 '^version=' \"$m/module.prop\" 2>/dev/null | cut -d= -f2-);"
                    + " s=on; [ -f \"$m/disable\" ] && s=DISABLED; [ -f \"$m/remove\" ] && s=REMOVING;"
                    + " echo \"  $(basename $m): $n $v [$s]\"; done;"
                    + "echo \"denylist:\"; magisk --denylist ls 2>/dev/null | head -40;"
                    + "echo \"running:\"; ps -A -o PID,NAME 2>/dev/null | grep -i -E 'retroarch|shim|argosy|cocoon|savewatch|termux' ;"
                    + "echo \"all user apps running (uid, running time):\"; ps -A -o PID,USER,ETIME,NAME 2>/dev/null | grep ' u0_a' ;"
                    + "echo \"leftover scripts and watchers (shells, logcat, inotify, sleep loops):\";"
                    + " ps -A -o PID,PPID,USER,ETIME,ARGS 2>/dev/null | grep -E 'vrwatch|inotify|logcat|sleep|bash|/sh|sh -c|toybox|busybox|magisk su|su -c|^ *[0-9]+ +[0-9]+ +[a-z0-9_]+ +[0-9:-]+ +su( |$)'"
                    + " | grep -v -E 'grep -E|ps -A -o|lsattr|ueventd|zygote|logd$|/system/bin/logcat -b crash' ;"
                    + "echo \"stop files:\"; ls -la /data/media/0/RetroArch/vrwatch* 2>/dev/null ;"
                    + "echo \"saves folder as stored on disk:\"; ls -la /data/media/0/RetroArch/saves/;"
                    + "echo \"case folding (+F = case-insensitive):\"; lsattr -d /data/media/0/RetroArch/saves 2>&1",
                    20)).append('\n');
        }
        return o.toString();
    }

    private static void folderCheck(StringBuilder o, File dir) {
        String[] names = dir.list();
        if (names == null) {
            o.append("  cannot read ").append(dir).append('\n');
            return;
        }
        Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
        for (String n : names) {
            File d = new File(dir, n);
            if (!d.isDirectory()) continue;
            File[] files = d.listFiles();
            int count = files == null ? 0 : files.length;
            long newest = 0;
            if (files != null) for (File f : files) newest = Math.max(newest, f.lastModified());
            o.append("  ").append(n).append("/  ").append(count).append(" files");
            if (newest > 0) o.append(", newest ").append(FMT.format(new Date(newest)));
            for (String core : CORE_DIRS) {
                if (core.equalsIgnoreCase(n) && !core.equals(n)) {
                    o.append("   !! CASE MISMATCH: RetroArch uses \"").append(core).append("\"");
                }
            }
            o.append('\n');
        }
        boolean insensitive = false;
        for (String n : names) {
            if (new File(dir, n).isDirectory() && !n.equals(n.toUpperCase(Locale.US))) {
                insensitive = new File(dir, n.toUpperCase(Locale.US)).exists();
                break;
            }
        }
        o.append("  storage ignores letter case: ").append(insensitive ? "yes" : "NO").append('\n');
    }

    // ------------------------------------------------------------------ fix

    /** Renames a wrongly cased save folder (e.g. "mgba") to the core's name ("mGBA"), after a backup. */
    static String fixCase(String core) {
        StringBuilder o = new StringBuilder();
        String[] names = SAVES.list();
        if (names == null) return "Cannot read " + SAVES + " (is All files access on?)";
        String wrong = null;
        boolean exact = false;
        for (String n : names) {
            if (!new File(SAVES, n).isDirectory()) continue;
            if (n.equals(core)) exact = true;
            else if (n.equalsIgnoreCase(core)) wrong = n;
        }
        if (wrong == null) {
            return exact ? "saves/" + core + " already has the right name. Nothing to change."
                    : "No saves/" + core + " folder yet. RetroArch will create it on the first save.";
        }
        if (exact) {
            return "Both saves/" + wrong + " and saves/" + core + " exist as separate folders.\n"
                    + "Not changing anything automatically. Send me a report.";
        }
        File from = new File(SAVES, wrong);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File backup = new File(RA, "saves-backup-" + stamp + "/" + wrong);
        int copied;
        try {
            copied = copyDir(from, backup);
        } catch (Exception e) {
            return "Backup failed, nothing changed: " + e;
        }
        o.append("1. Backed up ").append(copied).append(" files to RetroArch/saves-backup-")
                .append(stamp).append('/').append(wrong).append('\n');
        int before = count(from);
        File tmp = new File(SAVES, core + "-rename-" + stamp);
        if (!from.renameTo(tmp)) return o + "2. Rename to a temporary name FAILED. Nothing else changed.";
        File to = new File(SAVES, core);
        if (!tmp.renameTo(to)) {
            boolean back = tmp.renameTo(from);
            return o + "2. Rename to " + core + " FAILED; " + (back ? "put back as " + wrong : "left as " + tmp.getName());
        }
        String[] now = SAVES.list();
        if (now == null) now = new String[0];
        Arrays.sort(now, String.CASE_INSENSITIVE_ORDER);
        o.append("2. Renamed saves/").append(wrong).append(" to saves/").append(core).append('\n');
        o.append("3. Files before ").append(before).append(", after ").append(count(to))
                .append(before == count(to) ? " (all there)" : " (MISMATCH, backup is safe)").append('\n');
        o.append("Save folders now: ").append(String.join(", ", now)).append('\n');
        o.append("\nNext: play V-Rally, save in-game, wait 15 s, Quick Menu > Close Content, relaunch, "
                + "check Load Game. Then press Run save checks again.");
        return o.toString();
    }

    private static int count(File d) {
        String[] l = d.list();
        return l == null ? -1 : l.length;
    }

    private static int copyDir(File from, File to) throws Exception {
        if (!to.mkdirs() && !to.isDirectory()) throw new Exception("cannot create " + to);
        int n = 0;
        File[] files = from.listFiles();
        if (files == null) throw new Exception("cannot read " + from);
        for (File f : files) {
            File t = new File(to, f.getName());
            if (f.isDirectory()) {
                n += copyDir(f, t);
                continue;
            }
            try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(t)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
            if (t.length() != f.length()) throw new Exception("size mismatch on " + f.getName());
            t.setLastModified(f.lastModified());
            n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ shell

    static boolean hasSu() {
        for (String p : new String[]{"/debug_ramdisk/su", "/system/bin/su", "/system/xbin/su", "/sbin/su"}) {
            if (new File(p).exists()) return true;
        }
        return false;
    }

    private static String sh(String cmd) {
        return exec(new String[]{"sh", "-c", cmd}, 5).trim();
    }

    private static String su(String cmd, int timeoutSec) {
        return exec(new String[]{"su", "-c", cmd}, timeoutSec);
    }

    private static String exec(String[] cmd, int timeoutSec) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            Thread t = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (sb) {
                            sb.append(line).append('\n');
                        }
                    }
                } catch (Exception ignored) {
                }
            });
            t.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroy();
                synchronized (sb) {
                    sb.append("(timed out; was the Magisk prompt answered?)\n");
                }
            }
            t.join(1000);
            synchronized (sb) {
                return sb.toString();
            }
        } catch (Exception e) {
            return "(could not run: " + e.getMessage() + ")";
        }
    }
}
