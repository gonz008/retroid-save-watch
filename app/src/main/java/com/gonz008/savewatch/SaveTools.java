package com.gonz008.savewatch;

import android.content.SharedPreferences;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Save-breaking settings check, content-based save test, save timeline, logging switch. */
final class SaveTools {

    private static final SimpleDateFormat FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

    private SaveTools() {
    }

    // ------------------------------------------------------------------ save-breaking settings

    /**
     * Settings that roll the game back to a save state behind the scenes, which can undo
     * in-game saves (found Dec 21, 2026: single-instance Run-Ahead undid every V-Rally save).
     * Looks in the main retroarch.cfg and every core / content-folder / game override.
     */
    static String saveBreaking() {
        StringBuilder o = new StringBuilder();
        List<String[]> files = new ArrayList<>(); // name, text
        File mainCfg = Backup.rootFiles().get("Android-data/retroarch.cfg");
        byte[] main = Backup.root.available() ? Backup.root.read(mainCfg) : Backup.readFile(mainCfg);
        if (main != null) files.add(new String[]{"retroarch.cfg (main)", new String(main, StandardCharsets.UTF_8)});
        else o.append("  (main retroarch.cfg not readable without root; checking overrides only)\n");
        File config = new File(Backup.storage, "RetroArch/config");
        addCfgs(config, config, files);

        int problems = 0;
        for (String[] f : files) {
            Map<String, String> k = Backup.keys(f[1].getBytes(StandardCharsets.UTF_8));
            List<String> bad = new ArrayList<>();
            if (on(k, "run_ahead_enabled") && !on(k, "run_ahead_secondary_instance")) {
                bad.add("Run-Ahead is ON without Second Instance: reloads a state every frame and can UNDO in-game saves");
            } else if (on(k, "run_ahead_enabled")) {
                bad.add("Run-Ahead is on (Second Instance) - run the Save test once to be sure saves stick");
            }
            if (on(k, "preemptive_frames_enable")) bad.add("Preemptive Frames is ON: reloads states every frame, can undo in-game saves");
            if (on(k, "rewind_enable")) bad.add("Rewind is ON: works by reloading states, can roll back in-game saves");
            if (on(k, "savestate_auto_load") && on(k, "block_sram_overwrite")) {
                bad.add("Auto Load State + Don't Overwrite SaveRAM both on: test saves before relying on them");
            }
            if (!bad.isEmpty()) {
                problems += bad.size();
                o.append("  !! ").append(f[0]).append('\n');
                for (String b : bad) o.append("       - ").append(b).append('\n');
            }
        }
        o.insert(0, problems == 0
                ? "  OK: no save-breaking settings found in " + files.size() + " config files\n"
                : "  " + problems + " warning(s) in " + files.size() + " config files checked:\n");
        return o.toString();
    }

    private static boolean on(Map<String, String> k, String key) {
        String v = k.get(key);
        return v != null && v.replace("\"", "").trim().equalsIgnoreCase("true");
    }

    private static void addCfgs(File base, File dir, List<String[]> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                addCfgs(base, f, out);
            } else if (f.getName().toLowerCase(Locale.US).endsWith(".cfg")) {
                byte[] b = Backup.readFile(f);
                if (b != null) out.add(new String[]{"config/" + base.toURI().relativize(f.toURI()).getPath(),
                        new String(b, StandardCharsets.UTF_8)});
            }
        }
    }

    // ------------------------------------------------------------------ save test (content, not time)

    /** Fingerprint of a save's real content: md5 with the blank 0xFF padding at the end trimmed. */
    static String fingerprint(File f) {
        byte[] b = Backup.readFile(f);
        if (b == null) return "missing";
        int end = b.length;
        while (end > 0 && b[end - 1] == (byte) 0xFF) end--;
        return Backup.md5(Arrays.copyOf(b, end)) + "|" + Backup.dataCount(b);
    }

    /** Newest saves first, for the picker. */
    static List<File> recentSaves(int max) {
        List<File> all = new ArrayList<>();
        File saves = new File(Backup.storage, "RetroArch/saves");
        File[] cores = saves.listFiles();
        if (cores != null) for (File c : cores) {
            File[] fs = c.isDirectory() ? c.listFiles() : new File[]{c};
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName().toLowerCase(Locale.US);
                if (f.isFile() && (n.endsWith(".srm") || n.endsWith(".sav") || n.endsWith(".dsv"))) all.add(f);
            }
        }
        all.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return all.size() > max ? all.subList(0, max) : all;
    }

    static String startTest(SharedPreferences prefs, File save) {
        String fp = fingerprint(save);
        prefs.edit().putString("test_path", save.getAbsolutePath()).putString("test_fp", fp)
                .putLong("test_time", System.currentTimeMillis()).apply();
        return "Save test started for:\n  " + save.getName() + "  (" + save.getParentFile().getName() + ")\n"
                + "  data now: " + fp.substring(fp.indexOf('|') + 1) + " bytes\n\n"
                + "Now: play, make an IN-GAME save, wait 15 s, Quick Menu > Close Content.\n"
                + "Then press  Save test: check.";
    }

    static String checkTest(SharedPreferences prefs) {
        String path = prefs.getString("test_path", null);
        if (path == null) return "No save test running. Press Save test: start first.";
        File f = new File(path);
        String before = prefs.getString("test_fp", "missing");
        String now = fingerprint(f);
        String when = FMT.format(new Date(prefs.getLong("test_time", 0)));
        StringBuilder o = new StringBuilder("Save test: " + f.getName() + "\nStarted " + when + "\n");
        if (before.equals("missing") && !now.equals("missing")) {
            o.append("\n>>> SAVED: the save file was created (data ").append(now.substring(now.indexOf('|') + 1)).append(")");
        } else if (!before.equals(now)) {
            o.append("\n>>> SAVED: the game data changed\n    data before ")
                    .append(before.substring(before.indexOf('|') + 1)).append(", now ").append(now.substring(now.indexOf('|') + 1));
        } else {
            o.append("\n>>> NOT SAVED: same game data as before.\n");
            o.append("    (The file time may still change: RetroArch rewrites saves on every quit.)\n\n");
            o.append("Save-breaking settings:\n").append(saveBreaking());
        }
        return o.toString();
    }

    // ------------------------------------------------------------------ timeline + uptime

    /** Per core: newest save, and newest save with real data (not blank). */
    static String timeline() {
        StringBuilder o = new StringBuilder();
        File saves = new File(Backup.storage, "RetroArch/saves");
        File[] cores = saves.listFiles();
        if (cores == null) return "  (no saves folder)\n";
        Arrays.sort(cores, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File c : cores) {
            if (!c.isDirectory()) continue;
            File[] fs = c.listFiles();
            if (fs == null || fs.length == 0) continue;
            File newest = null, newestGood = null;
            int blank = 0;
            for (File f : fs) {
                if (!f.isFile()) continue;
                if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
                byte[] b = Backup.readFile(f);
                boolean good = b != null && Backup.dataCount(b) > 0 && !allZero(b);
                if (!good) blank++;
                if (good && (newestGood == null || f.lastModified() > newestGood.lastModified())) newestGood = f;
            }
            if (newest == null) continue;
            o.append("  ").append(c.getName()).append(": newest ").append(FMT.format(new Date(newest.lastModified())))
                    .append(" (").append(newest.getName()).append(")");
            if (newestGood != null && newestGood != newest) {
                o.append("\n      last save with data ").append(FMT.format(new Date(newestGood.lastModified())))
                        .append(" (").append(newestGood.getName()).append(")");
            }
            if (blank > 0) o.append("\n      ").append(blank).append(" blank save(s) in this folder");
            o.append('\n');
        }
        return o.toString();
    }

    private static boolean allZero(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    static String uptime() {
        long up = android.os.SystemClock.elapsedRealtime();
        long boot = System.currentTimeMillis() - up;
        long h = up / 3_600_000, m = (up / 60_000) % 60;
        return "Up " + h + " h " + m + " min (booted " + FMT.format(new Date(boot)) + ")";
    }

    // ------------------------------------------------------------------ RetroArch logging switch

    /** Turns RetroArch's log file on or off in the main config (root; RetroArch is closed first). */
    static String setLogging(boolean on) {
        if (!Backup.root.available()) {
            return "Needs root. Without root: RetroArch > Settings > Logging > Logging Verbosity ON, "
                    + "Log to File ON, then quit RetroArch so it saves the setting.";
        }
        File cfg = Backup.rootFiles().get("Android-data/retroarch.cfg");
        Backup.root.stopRetroArch();
        byte[] b = Backup.root.read(cfg);
        if (b == null) return "Couldn't read retroarch.cfg.";
        String text = new String(b, StandardCharsets.UTF_8);
        String v = on ? "\"true\"" : "\"false\"";
        text = setKey(text, "log_to_file", v);
        text = setKey(text, "log_verbosity", v);
        text = setKey(text, "log_to_file_timestamp", "\"true\"");
        if (on) text = setKey(text, "log_dir", "\"/storage/emulated/0/RetroArch/logs\"");
        if (!Backup.root.write(cfg, text.getBytes(StandardCharsets.UTF_8))) return "Couldn't write retroarch.cfg.";
        new File(Backup.storage, "RetroArch/logs").mkdirs();
        return on ? "RetroArch logging ON. Logs go to RetroArch/logs. Play, quit, then make a device report "
                + "(its LOGS section shows the save-related lines)."
                : "RetroArch logging OFF.";
    }

    static String setKey(String text, String key, String value) {
        String line = key + " = " + value;
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith(key + " =") || lines[i].startsWith(key + "=")) {
                lines[i] = line;
                return String.join("\n", lines);
            }
        }
        return text.endsWith("\n") ? text + line + "\n" : text + "\n" + line + "\n";
    }
}
