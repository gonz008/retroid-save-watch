package com.gonz008.savewatch;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Builds a plain-text device report without root: device and firmware, emulator apps
 * and their signing keys, matching ROM/save files with checksums, RetroArch's shared
 * folders (saves, BIOS, overrides, core options) and the newest RetroArch logs.
 * Needs "All files access" for the file sections.
 */
final class ReportBuilder {

    private static final String[] APP_KEYWORDS = {
            "retroarch", "cocoon", "daijish", "argosy", "retroid", "mgba", "launcher", "obtainium",
            "insertshim", "magisk", "termux"};
    private static final String[] LOG_KEYWORDS = {
            "sram", "save", "eeprom", "flash", "mgba", "core", "version", "content",
            "config", "override", "bios", "error", "warn", "libretro"};
    private static final long MAX_HASH_BYTES = 64L * 1024 * 1024;
    private static final int MAX_FILES_WALKED = 200_000;

    private final Context ctx;
    private final StringBuilder out = new StringBuilder();
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private int walked;

    private ReportBuilder(Context ctx) {
        this.ctx = ctx;
    }

    static String build(Context ctx, String unitName, String query) {
        ReportBuilder r = new ReportBuilder(ctx);
        r.run(unitName, query == null ? "" : query.trim().toLowerCase(Locale.US));
        return r.out.toString();
    }

    private void run(String unitName, String query) {
        h("RETROID REPORT");
        line("Unit name:    " + unitName);
        line("Created:      " + fmt.format(new Date()));
        line("Search word:  " + query);
        boolean files = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
        line("All files access: " + (files ? "granted" : "NOT granted - file sections skipped"));

        if (files) {
            section("try checks", () -> {
                h("SAVE CHECKS (summary)");
                out.append(SaveChecks.run(ctx));
            });
        }
        section("try device", this::device);
        section("try apps", this::apps);
        if (files) {
            section("try storage", this::storage);
            section("try search", () -> search(query));
            section("try retroarch", this::retroarch);
            section("try logs", this::logs);
            section("try private", this::privateConfig);
        }
        h("END OF REPORT");
    }

    // ---------------------------------------------------------------- sections

    private void device() {
        h("DEVICE");
        line("Manufacturer: " + Build.MANUFACTURER);
        line("Model:        " + Build.MODEL + "  (device " + Build.DEVICE + ", product " + Build.PRODUCT + ")");
        line("Android:      " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
        line("Build number: " + Build.DISPLAY);
        line("Fingerprint:  " + Build.FINGERPRINT);
        line("Security patch: " + Build.VERSION.SECURITY_PATCH);
        line("Kernel:       " + System.getProperty("os.version"));
        line("ABIs:         " + Arrays.toString(Build.SUPPORTED_ABIS));
        List<String> su = new ArrayList<>();
        for (String p : new String[]{"/system/bin/su", "/system/xbin/su", "/sbin/su",
                "/data/adb/magisk", "/debug_ramdisk/su", "/system/bin/magisk"}) {
            if (new File(p).exists()) su.add(p);
        }
        line("Root signs:   " + (su.isEmpty() ? "none found (probably not rooted)" : su));
    }

    private void apps() {
        h("EMULATOR AND LAUNCHER APPS");
        PackageManager pm = ctx.getPackageManager();
        ResolveInfo home = pm.resolveActivity(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        line("Default Home app: " + (home == null || home.activityInfo == null
                ? "none set / chooser" : home.activityInfo.packageName));
        List<PackageInfo> pkgs = pm.getInstalledPackages(PackageManager.GET_SIGNING_CERTIFICATES);
        int n = 0;
        for (PackageInfo pi : pkgs) {
            String pkg = pi.packageName.toLowerCase(Locale.US);
            String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
            String hay = pkg + " " + label.toLowerCase(Locale.US);
            boolean match = false;
            for (String k : APP_KEYWORDS) if (hay.contains(k)) { match = true; break; }
            if (!match) continue;
            n++;
            line("");
            line("* " + label + "  [" + pi.packageName + "]");
            line("  version:   " + pi.versionName + " (code " + pi.getLongVersionCode() + ")");
            boolean sys = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean upd = (pi.applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            line("  system app: " + sys + (upd ? " (updated)" : ""));
            line("  installed: " + fmt.format(new Date(pi.firstInstallTime))
                    + "   updated: " + fmt.format(new Date(pi.lastUpdateTime)));
            line("  installer: " + installer(pm, pi.packageName));
            line("  signer:    " + signer(pi));
            line("  apk:       " + pi.applicationInfo.sourceDir);
        }
        if (n == 0) line("No matching apps found.");
    }

    private void storage() {
        h("STORAGE VOLUMES");
        File[] vols = new File("/storage").listFiles();
        if (vols != null) {
            for (File v : vols) {
                if (v.getName().equals("self")) continue;
                File root = v.getName().equals("emulated") ? new File(v, "0") : v;
                line(root.getAbsolutePath() + "  readable=" + root.canRead()
                        + "  free=" + (root.getFreeSpace() / (1024 * 1024)) + " MB");
            }
        }
    }

    private void search(String query) {
        h("FILES MATCHING \"" + query + "\" (ROMs, saves, states, anything)");
        if (query.isEmpty()) {
            line("No search word given.");
            return;
        }
        walked = 0;
        for (File root : storageRoots()) walk(root, query, 0);
        line("(" + walked + " files scanned)");
    }

    private void retroarch() {
        for (File root : storageRoots()) {
            File ra = new File(root, "RetroArch");
            if (!ra.isDirectory()) continue;
            h("RETROARCH FOLDER " + ra.getAbsolutePath());
            listDirs(ra);

            File saves = new File(ra, "saves");
            if (saves.isDirectory()) {
                h("SAVES (data = non-0xFF bytes; 0 means blank)");
                for (File f : filesRecursive(saves, 3)) {
                    line(rel(saves, f) + "  size=" + f.length() + "  data=" + dataBytes(f)
                            + "  md5=" + md5(f) + "  " + fmt.format(new Date(f.lastModified())));
                }
            }
            File states = new File(ra, "states");
            if (states.isDirectory()) {
                h("SAVE STATES");
                for (File f : filesRecursive(states, 3)) {
                    line(rel(states, f) + "  size=" + f.length() + "  " + fmt.format(new Date(f.lastModified())));
                }
            }
            File system = new File(ra, "system");
            if (system.isDirectory()) {
                h("SYSTEM / BIOS FOLDER (top level)");
                File[] fs = system.listFiles();
                if (fs != null) {
                    Arrays.sort(fs);
                    for (File f : fs) {
                        if (f.isFile()) line(f.getName() + "  size=" + f.length() + "  md5=" + md5(f));
                        else line(f.getName() + "/");
                    }
                }
            }
            File config = new File(ra, "config");
            if (config.isDirectory()) {
                h("CONFIG FOLDER: OVERRIDES (.cfg) AND CORE OPTIONS (.opt), FULL CONTENTS");
                for (File f : filesRecursive(config, 4)) {
                    String nm = f.getName().toLowerCase(Locale.US);
                    if (nm.endsWith(".cfg") || nm.endsWith(".opt") || nm.endsWith(".slangp")) {
                        line("--- " + rel(config, f) + "  (" + fmt.format(new Date(f.lastModified())) + ")");
                        cat(f, 400);
                    }
                }
            }
            File[] rootCfgs = ra.listFiles((d, nm) -> nm.toLowerCase(Locale.US).contains(".cfg"));
            if (rootCfgs != null && rootCfgs.length > 0) {
                h("CONFIG FILES IN RETROARCH ROOT (save-related lines)");
                for (File f : rootCfgs) {
                    line("--- " + f.getName());
                    grep(f, new String[]{"save", "sram", "state", "autosave", "directory", "core_options", "config"}, 200);
                }
            }
        }
    }

    private void logs() {
        List<File> logs = new ArrayList<>();
        for (File root : storageRoots()) {
            File dir = new File(root, "RetroArch/logs");
            File[] fs = dir.listFiles();
            if (fs != null) logs.addAll(Arrays.asList(fs));
        }
        logs.removeIf(f -> !f.isFile());
        logs.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        h("RETROARCH LOGS (" + logs.size() + " found in RetroArch/logs)");
        if (logs.isEmpty()) {
            line("None. Turn on RetroArch Settings > Logging > Log to File, play, quit, then run this again.");
            return;
        }
        for (int i = 0; i < Math.min(3, logs.size()); i++) {
            File f = logs.get(i);
            h("LOG " + (i + 1) + ": " + f.getName() + "  (" + fmt.format(new Date(f.lastModified()))
                    + ", " + f.length() + " bytes) - relevant lines");
            grep(f, LOG_KEYWORDS, 600);
        }
    }

    private void privateConfig() {
        h("RETROARCH MAIN CONFIG (private app folder)");
        String[] pkgs = {"com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32"};
        for (String p : pkgs) {
            File cfg = new File(Environment.getExternalStorageDirectory(), "Android/data/" + p + "/files/retroarch.cfg");
            if (cfg.canRead()) {
                line("--- " + cfg.getAbsolutePath() + " (save-related lines)");
                grep(cfg, new String[]{"save", "sram", "state", "autosave", "directory", "sort_", "block_"}, 200);
            } else {
                line(p + ": not readable without root (normal on Android 11+)");
            }
        }
    }

    // ---------------------------------------------------------------- file helpers

    private List<File> storageRoots() {
        List<File> roots = new ArrayList<>();
        roots.add(Environment.getExternalStorageDirectory());
        File[] vols = new File("/storage").listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if (n.equals("emulated") || n.equals("self")) continue;
                if (v.canRead()) roots.add(v);
            }
        }
        return roots;
    }

    private void walk(File dir, String query, int depth) {
        if (depth > 8 || walked > MAX_FILES_WALKED) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Arrays.sort(fs);
        for (File f : fs) {
            String nm = f.getName();
            if (f.isDirectory()) {
                if (depth == 0 && nm.equals("Android")) continue;
                if (nm.startsWith(".")) continue;
                walk(f, query, depth + 1);
            } else {
                walked++;
                if (nm.toLowerCase(Locale.US).contains(query)) describe(f);
            }
        }
    }

    private void describe(File f) {
        String nm = f.getName().toLowerCase(Locale.US);
        line("");
        line(f.getAbsolutePath());
        line("  size=" + f.length() + "  modified=" + fmt.format(new Date(f.lastModified())));
        if (nm.endsWith(".zip")) {
            try (ZipFile z = new ZipFile(f)) {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    line(String.format(Locale.US, "  zip entry: %s  size=%d  crc32=%08x",
                            e.getName(), e.getSize(), e.getCrc()));
                    if (e.getName().toLowerCase(Locale.US).endsWith(".gba")) {
                        try (InputStream is = z.getInputStream(e)) {
                            line("  save type marker: " + saveMarker(is));
                        }
                    }
                }
            } catch (Exception ex) {
                line("  zip read error: " + ex);
            }
        } else if (nm.endsWith(".gba") || nm.endsWith(".gb") || nm.endsWith(".gbc")) {
            line("  crc32=" + crc32(f) + "  md5=" + md5(f));
            if (nm.endsWith(".gba")) {
                try (InputStream is = new FileInputStream(f)) {
                    line("  save type marker: " + saveMarker(is));
                } catch (Exception ex) {
                    line("  read error: " + ex);
                }
            }
        } else if (nm.endsWith(".srm") || nm.endsWith(".sav")) {
            line("  data=" + dataBytes(f) + " (non-0xFF bytes; 0 = blank)  md5=" + md5(f));
        }
    }

    /** Finds GBA save-type strings such as EEPROM_V122 or FLASH1M_V103 in a ROM. */
    private static String saveMarker(InputStream is) throws Exception {
        String[] keys = {"EEPROM_V", "SRAM_F_V", "SRAM_V", "FLASH1M_V", "FLASH512_V", "FLASH_V"};
        byte[] buf = new byte[1 << 16];
        StringBuilder found = new StringBuilder();
        String carry = "";
        int n;
        long total = 0;
        while ((n = is.read(buf)) > 0 && total < MAX_HASH_BYTES) {
            total += n;
            String chunk = carry + new String(buf, 0, n, "ISO-8859-1");
            for (String k : keys) {
                int i = chunk.indexOf(k);
                while (i >= 0 && i + k.length() + 3 <= chunk.length()) {
                    String hit = chunk.substring(i, i + k.length() + 3);
                    if (found.indexOf(hit) < 0) found.append(hit).append(' ');
                    i = chunk.indexOf(k, i + 1);
                }
            }
            carry = chunk.substring(Math.max(0, chunk.length() - 16));
        }
        return found.length() == 0 ? "none found" : found.toString().trim();
    }

    private void listDirs(File ra) {
        File[] fs = ra.listFiles();
        if (fs == null) return;
        Arrays.sort(fs);
        StringBuilder sb = new StringBuilder("Contains: ");
        for (File f : fs) sb.append(f.getName()).append(f.isDirectory() ? "/ " : " ");
        line(sb.toString());
    }

    private static List<File> filesRecursive(File dir, int maxDepth) {
        List<File> list = new ArrayList<>();
        collect(dir, maxDepth, list);
        list.sort((a, b) -> a.getPath().compareToIgnoreCase(b.getPath()));
        return list;
    }

    private static void collect(File dir, int depth, List<File> list) {
        if (depth < 0) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, depth - 1, list);
            else list.add(f);
        }
    }

    private static String rel(File base, File f) {
        String b = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        return p.startsWith(b) ? p.substring(b.length() + 1) : p;
    }

    private static long dataBytes(File f) {
        if (f.length() > MAX_HASH_BYTES) return -1;
        long n = 0;
        try (InputStream is = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) > 0) {
                for (int i = 0; i < r; i++) if ((buf[i] & 0xFF) != 0xFF) n++;
            }
        } catch (Exception e) {
            return -1;
        }
        return n;
    }

    private static String md5(File f) {
        if (f.length() > MAX_HASH_BYTES) return "(too large)";
        try (InputStream is = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) > 0) md.update(buf, 0, r);
            return hex(md.digest()).substring(0, 8);
        } catch (Exception e) {
            return "(unreadable)";
        }
    }

    private static String crc32(File f) {
        if (f.length() > MAX_HASH_BYTES) return "(too large)";
        try (InputStream is = new FileInputStream(f)) {
            CRC32 c = new CRC32();
            byte[] buf = new byte[8192];
            int r;
            while ((r = is.read(buf)) > 0) c.update(buf, 0, r);
            return String.format(Locale.US, "%08x", c.getValue());
        } catch (Exception e) {
            return "(unreadable)";
        }
    }

    private void cat(File f, int maxLines) {
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String l;
            int n = 0;
            while ((l = br.readLine()) != null && n++ < maxLines) line("  " + l);
        } catch (Exception e) {
            line("  (unreadable: " + e.getMessage() + ")");
        }
    }

    private void grep(File f, String[] keys, int maxLines) {
        int n = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String l;
            while ((l = br.readLine()) != null && n < maxLines) {
                String low = l.toLowerCase(Locale.US);
                for (String k : keys) {
                    if (low.contains(k)) {
                        line("  " + l);
                        n++;
                        break;
                    }
                }
            }
            if (n >= maxLines) line("  ... (truncated)");
            if (n == 0) line("  (no matching lines)");
        } catch (Exception e) {
            line("  (unreadable: " + e.getMessage() + ")");
        }
    }

    // ---------------------------------------------------------------- app helpers

    private static String installer(PackageManager pm, String pkg) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                InstallSourceInfo info = pm.getInstallSourceInfo(pkg);
                String i = info.getInstallingPackageName();
                return i == null ? "unknown / preinstalled" : i;
            }
            String i = pm.getInstallerPackageName(pkg);
            return i == null ? "unknown / preinstalled" : i;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String signer(PackageInfo pi) {
        try {
            if (pi.signingInfo == null) return "unknown";
            Signature[] sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length == 0) return "unknown";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return "sha256 " + hex(md.digest(sigs[0].toByteArray())).substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
        return sb.toString();
    }

    // ---------------------------------------------------------------- output

    private void section(String name, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            line("!! section failed (" + name + "): " + t);
        }
    }

    private void h(String title) {
        out.append('\n').append("===== ").append(title).append(" =====\n");
    }

    private void line(String s) {
        out.append(s).append('\n');
    }
}
