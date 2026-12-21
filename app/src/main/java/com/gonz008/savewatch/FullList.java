package com.gonz008.savewatch;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Everything the inventory leaves out: artwork and media folders, thumbnails, RetroArch's
 * downloads and other app folders, Android's own folders, hidden files and folders, save
 * states and in-game saves. Plus the device's serial number and firmware.
 */
final class FullList {

    private static final Set<String> ARTWORK = new HashSet<>(Arrays.asList(
            "downloadedmedia", "media", "thumbnails", "screenshots", "covers", "boxart", "box2dfront",
            "box3d", "snaps", "snap", "videos", "manuals", "wheel", "wheels", "marquees", "fanart",
            "images", "logos", "logo", "hero", "icon", "icons", "screenshotgameplay", "screenshottitle",
            "titlescreens", "miximages", "physicalmedia", "backcovers", "artwork", "art", "dcim",
            "pictures", "movies", "music"));
    private static final Set<String> APP_DIRS = new HashSet<>(Arrays.asList(
            "overlays", "shaders", "cheats", "assets", "cores", "playlists", "logs", "temp", "lostfound",
            "autoconfig", "database", "filters", "info", "layouts", "remaps", "config", "retroidbackup"));
    private static final int MAX_FILES = 600_000;

    private final StringBuilder out = new StringBuilder();
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
    private final boolean root;
    private int walked;

    // per-volume buckets
    private final List<String> hidden = new ArrayList<>();
    private final List<String> artwork = new ArrayList<>();
    private final List<String> downloads = new ArrayList<>();
    private final List<String> appDirs = new ArrayList<>();
    private final List<String> states = new ArrayList<>();
    private final List<String> saves = new ArrayList<>();
    private long hiddenBytes, artBytes, dlBytes, appBytes, stateBytes, saveBytes;

    private FullList(boolean root) {
        this.root = root;
    }

    static String build(Context ctx, String unit) {
        FullList f = new FullList(SaveChecks.hasSu());
        f.out.append("===== RETROID FULL FILE LIST =====\n");
        f.out.append("Unit:     ").append(unit).append('\n');
        f.out.append("Created:  ").append(f.fmt.format(new Date())).append('\n');
        f.out.append(deviceInfo());
        f.out.append("\nThis list covers what the inventory skips. HIDDEN = name starts with a dot "
                + "(Android hides it). SAVE STATE = RetroArch snapshot. IN-GAME SAVE = the game's own save.\n");
        for (Inventory.Vol v : Inventory.volumes(ctx)) {
            try {
                f.volume(v);
            } catch (Throwable t) {
                f.out.append("!! ").append(v.label).append(" failed: ").append(t).append('\n');
            }
        }
        f.out.append("\n===== END OF FULL FILE LIST =====\n");
        return f.out.toString();
    }

    /** Serial number and firmware; the serial needs root on Android 10+. */
    static String deviceInfo() {
        StringBuilder o = new StringBuilder();
        String serial = "";
        boolean root = SaveChecks.hasSu();
        if (root) {
            serial = SaveChecks.su("s=$(getprop ro.serialno); [ -z \"$s\" ] && s=$(getprop ro.boot.serialno); echo $s", 15).trim();
        }
        if (bad(serial)) {
            String s = SaveChecks.sh("getprop ro.serialno");
            serial = bad(s) ? "" : s;
        }
        if (bad(serial)) {
            serial = root ? "not found (Magisk prompt not answered?)"
                    : "needs root; see Settings > About handheld > Status, or the box label";
        }
        o.append("Model:    ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        o.append("Serial:   ").append(serial).append('\n');
        o.append("Firmware: ").append(Build.DISPLAY).append('\n');
        o.append("Built:    ").append(SaveChecks.sh("getprop ro.build.date")).append('\n');
        o.append("Android:  ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT)
                .append("), security patch ").append(Build.VERSION.SECURITY_PATCH).append('\n');
        o.append("Fingerprint: ").append(Build.FINGERPRINT).append('\n');
        return o.toString();
    }

    private static boolean bad(String s) {
        return s == null || s.isEmpty() || s.contains("timed out") || s.contains("could not run")
                || s.contains("not found") || s.contains("denied") || s.contains("unknown") || s.contains("\n");
    }

    // ------------------------------------------------------------------ one volume

    private void volume(Inventory.Vol v) {
        hidden.clear(); artwork.clear(); downloads.clear(); appDirs.clear(); states.clear(); saves.clear();
        hiddenBytes = artBytes = dlBytes = appBytes = stateBytes = saveBytes = 0;
        walk(v, v.root, 0, false, false);

        out.append("\n\n######## ").append(v.label).append("  (").append(v.root).append(") ########\n");
        android(v);
        section("ARTWORK, MEDIA AND THUMBNAIL FOLDERS", artwork, artBytes);
        section("RETROARCH DOWNLOADS", downloads, dlBytes);
        section("OTHER APP FOLDERS (cores, shaders, overlays, playlists, logs, config...)", appDirs, appBytes);
        section("HIDDEN FILES AND FOLDERS", hidden, hiddenBytes);
        section("SAVE STATES", states, stateBytes);
        section("IN-GAME SAVES", saves, saveBytes);
    }

    private void section(String title, List<String> lines, long bytes) {
        out.append("\n== ").append(title).append(" - ").append(lines.size()).append(" entries, ")
                .append(Inventory.size(bytes)).append(" ==\n");
        if (lines.isEmpty()) out.append("  (none)\n");
        for (String l : lines) out.append(l);
    }

    private void walk(Inventory.Vol v, File dir, int depth, boolean inStates, boolean inSaves) {
        if (depth > 14 || walked >= MAX_FILES) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : kids) {
            if (walked >= MAX_FILES) return;
            String name = f.getName();
            String key = Inventory.norm(name);
            File parent = f.getParentFile();
            boolean inRa = parent != null && parent.getName().equals("RetroArch");
            if (f.isDirectory()) {
                if (depth == 0 && name.equals("Android")) continue; // own section
                if (name.startsWith(".")) {
                    long[] s = summarize(f);
                    hiddenBytes += s[1];
                    hidden.add(folderLine("HIDDEN folder", v, f, s));
                    continue;
                }
                if (inRa && key.equals("downloads")) {
                    long[] s = summarize(f);
                    dlBytes += s[1];
                    downloads.add(folderLine("folder", v, f, s));
                    subfolders(v, f, downloads);
                    continue;
                }
                if (key.equals("states")) {
                    walk(v, f, depth + 1, true, false);
                    continue;
                }
                if (key.equals("saves")) {
                    walk(v, f, depth + 1, false, true);
                    continue;
                }
                if (!inStates && !inSaves && ARTWORK.contains(key)) {
                    long[] s = summarize(f);
                    artBytes += s[1];
                    artwork.add(folderLine("folder", v, f, s));
                    subfolders(v, f, artwork);
                    continue;
                }
                if (!inStates && !inSaves && (inRa || key.equals("lostfound") || key.equals("retroidbackup"))
                        && APP_DIRS.contains(key)) {
                    long[] s = summarize(f);
                    appBytes += s[1];
                    appDirs.add(folderLine("folder", v, f, s));
                    continue;
                }
                walk(v, f, depth + 1, inStates, inSaves);
                continue;
            }
            walked++;
            String lower = name.toLowerCase(Locale.US);
            if (name.startsWith(".")) {
                hiddenBytes += f.length();
                hidden.add(fileLine("HIDDEN file", v, f));
            } else if (inStates || isState(lower)) {
                stateBytes += f.length();
                states.add(fileLine(lower.endsWith(".png") ? "SAVE STATE picture" : "SAVE STATE", v, f));
            } else if (isSave(lower, inSaves)) {
                saveBytes += f.length();
                saves.add(fileLine("IN-GAME SAVE", v, f));
            }
        }
    }

    static boolean isState(String lower) {
        return lower.matches(".*\\.state(\\d+|\\.auto)?(\\.png)?$") || lower.endsWith(".ss0")
                || lower.matches(".*\\.ss[1-9]$") || lower.endsWith(".sstate");
    }

    static boolean isSave(String lower, boolean inSaves) {
        if (lower.matches(".*\\.(srm|dsv|mcr|mcd|eep|sra|fla|mpk|rtc|fs|nv|ldci)$")) return true;
        return inSaves || lower.endsWith(".sav");
    }

    /** One line per subfolder (one level), so big media folders show where the space goes. */
    private void subfolders(Inventory.Vol v, File dir, List<String> into) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File k : kids) {
            if (!k.isDirectory()) continue;
            long[] s = summarize(k);
            into.add("      - " + k.getName() + "/  " + s[0] + " files, " + Inventory.size(s[1])
                    + (k.getName().startsWith(".") ? "  HIDDEN" : "") + '\n');
        }
    }

    /** [files, bytes, newest mtime] for a folder, recursively. */
    private long[] summarize(File dir) {
        long[] r = new long[3];
        sum(dir, r, 0);
        return r;
    }

    private void sum(File dir, long[] r, int depth) {
        if (depth > 20 || walked >= MAX_FILES) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                sum(f, r, depth + 1);
            } else {
                walked++;
                r[0]++;
                r[1] += f.length();
                r[2] = Math.max(r[2], f.lastModified());
            }
        }
    }

    private String folderLine(String kind, Inventory.Vol v, File f, long[] s) {
        return "  [" + kind + "] " + f.getName() + "/  " + s[0] + " files, " + Inventory.size(s[1])
                + (s[2] > 0 ? ", newest " + fmt.format(new Date(s[2])) : "")
                + "\n      " + v.label + "  " + f.getAbsolutePath() + '\n';
    }

    private String fileLine(String kind, Inventory.Vol v, File f) {
        return "  [" + kind + "] " + f.getName() + "  " + Inventory.size(f.length()) + ", "
                + fmt.format(new Date(f.lastModified()))
                + "\n      " + v.label + "  " + f.getAbsolutePath() + '\n';
    }

    // ------------------------------------------------------------------ Android/ folders

    private void android(Inventory.Vol v) {
        File and = new File(v.root, "Android");
        out.append("\n== ANDROID'S OWN FOLDERS (Android/data, obb, media: one folder per app) ==\n");
        if (!and.exists()) {
            out.append("  (none on this storage)\n");
            return;
        }
        boolean any = false;
        for (String sub : new String[]{"data", "obb", "media"}) {
            File[] apps = new File(and, sub).listFiles();
            if (apps == null || apps.length == 0) continue;
            any = true;
            Arrays.sort(apps, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File a : apps) {
                long[] s = summarize(a);
                out.append("  [Android/").append(sub).append("] ").append(a.getName()).append("  ")
                        .append(s[0]).append(" files, ").append(Inventory.size(s[1]))
                        .append("\n      ").append(v.label).append("  ").append(a.getAbsolutePath()).append('\n');
            }
        }
        if (any) return;
        // Android 11+ hides other apps' Android/data and obb even with All files access.
        if (!root) {
            out.append("  Android hides these folders from apps on Android 11+. Root is needed to list them.\n");
            return;
        }
        String path = v.root.getAbsolutePath();
        String real = path.equals("/storage/emulated/0") ? "/data/media/0"
                : path.startsWith("/storage/") ? "/mnt/media_rw/" + path.substring(9) : path;
        String r = SaveChecks.su("cd '" + real + "/Android' 2>/dev/null || { echo '(cannot open)'; exit; };"
                + " for d in data/* obb/* media/*; do [ -d \"$d\" ] || continue;"
                + " n=$(find \"$d\" -type f 2>/dev/null | wc -l); k=$(du -sk \"$d\" 2>/dev/null | cut -f1);"
                + " echo \"$d|$n|$k\"; done", 60);
        for (String line : r.split("\n")) {
            String[] p = line.split("\\|");
            if (p.length != 3) {
                if (!line.trim().isEmpty()) out.append("  ").append(line.trim()).append('\n');
                continue;
            }
            long kb;
            try {
                kb = Long.parseLong(p[2].trim());
            } catch (NumberFormatException e) {
                kb = 0;
            }
            int slash = p[0].indexOf('/');
            out.append("  [Android/").append(p[0], 0, slash).append("] ").append(p[0].substring(slash + 1))
                    .append("  ").append(p[1].trim()).append(" files, ").append(Inventory.size(kb * 1024))
                    .append("\n      ").append(v.label).append("  ").append(path).append("/Android/")
                    .append(p[0]).append("  (read with root)\n");
        }
    }
}
