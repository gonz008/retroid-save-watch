package com.gonz008.savewatch;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Lists every installed app, ROM and BIOS file, and says for each whether it lives on the
 * Retroid's internal storage or the SD card. Needs All files access for the file part.
 */
final class Inventory {

    /** A storage volume: where it is mounted and what to call it in the report. */
    static final class Vol {
        final File root;
        final String label;

        Vol(File root, String label) {
            this.root = root;
            this.label = label;
        }
    }

    static final class Item {
        final String system, path, extra;
        final long size;

        Item(String system, String path, long size, String extra) {
            this.system = system;
            this.path = path;
            this.size = size;
            this.extra = extra;
        }
    }

    private static final int MAX_FILES = 400_000;
    private static final long MAX_MD5 = 64L * 1024 * 1024;

    /** Folder-name aliases (lowercase, letters and digits only) to a system name. */
    private static final Map<String, String> ALIAS = new HashMap<>();
    /** Extensions that belong to exactly one system. */
    private static final Map<String, String> EXT_SYSTEM = new HashMap<>();
    /** Extensions that are ROMs only when the folder says which system. */
    private static final Set<String> NEED_FOLDER = new HashSet<>();
    /** Known BIOS file names (lowercase) and what they are for. */
    private static final Map<String, String> BIOS = new HashMap<>();
    /** Folders never worth walking. */
    private static final Set<String> SKIP_DIRS = new HashSet<>();

    static {
        alias("NES", "nes", "famicom", "fc", "fds", "nintendo", "nintendoentertainmentsystem");
        alias("SNES", "snes", "sfc", "superfamicom", "supernintendo", "supernintendoentertainmentsystem");
        alias("Game Boy", "gb", "gameboy");
        alias("Game Boy Color", "gbc", "gameboycolor");
        alias("Game Boy Advance", "gba", "gameboyadvance");
        alias("Nintendo 64", "n64", "nintendo64");
        alias("Nintendo DS", "nds", "ds", "nintendods");
        alias("Nintendo 3DS", "3ds", "n3ds", "nintendo3ds");
        alias("Virtual Boy", "virtualboy", "vb");
        alias("Pokemon Mini", "pokemini");
        alias("Genesis / Mega Drive", "genesis", "megadrive", "md", "segagenesis", "segamegadrive");
        alias("Sega CD", "segacd", "megacd");
        alias("32X", "32x", "sega32x");
        alias("Master System", "mastersystem", "sms", "segamastersystem");
        alias("Game Gear", "gamegear", "gg", "segagamegear");
        alias("SG-1000", "sg1000");
        alias("Saturn", "saturn", "segasaturn");
        alias("Dreamcast", "dreamcast", "dc", "segadreamcast");
        alias("PlayStation", "psx", "ps1", "playstation", "sonyplaystation");
        alias("PSP", "psp", "playstationportable");
        alias("PlayStation 2", "ps2", "playstation2");
        alias("Neo Geo", "neogeo", "neogeomvs", "neogeoaes", "mvs", "aes");
        alias("Neo Geo Pocket", "ngp", "ngpc", "neogeopocket", "neogeopocketcolor");
        alias("Neo Geo CD", "neogeocd", "neocd");
        alias("Arcade", "arcade", "mame", "fbneo", "fba", "finalburn", "finalburnneo", "cps1", "cps2", "cps3");
        alias("PC Engine / TG-16", "pce", "pcengine", "tg16", "turbografx16", "turbografx");
        alias("PC Engine CD", "pcecd", "pcenginecd", "tgcd", "turbografxcd");
        alias("WonderSwan", "wonderswan", "ws", "wsc", "wonderswancolor");
        alias("Atari 2600", "atari2600", "a2600", "2600");
        alias("Atari 7800", "atari7800", "a7800", "7800");
        alias("Atari Lynx", "lynx", "atarilynx");
        alias("ColecoVision", "colecovision", "coleco");
        alias("Intellivision", "intellivision");
        alias("MSX", "msx", "msx2");
        alias("PICO-8", "pico8", "pico");
        alias("DOS", "dos", "pc");
        alias("ScummVM", "scummvm");

        ext("Game Boy Advance", "gba");
        ext("Game Boy", "gb");
        ext("Game Boy Color", "gbc");
        ext("NES", "nes", "fds", "unf");
        ext("SNES", "sfc", "smc", "fig", "swc");
        ext("Nintendo 64", "n64", "z64", "v64");
        ext("Nintendo DS", "nds");
        ext("Nintendo 3DS", "3ds", "cia", "cci", "cxi");
        ext("Virtual Boy", "vb");
        ext("Pokemon Mini", "min");
        ext("Genesis / Mega Drive", "md", "gen", "smd");
        ext("32X", "32x");
        ext("Master System", "sms");
        ext("Game Gear", "gg");
        ext("SG-1000", "sg");
        ext("PC Engine / TG-16", "pce");
        ext("WonderSwan", "ws", "wsc");
        ext("Neo Geo Pocket", "ngp", "ngc");
        ext("Atari 2600", "a26");
        ext("Atari 7800", "a78");
        ext("Atari Lynx", "lnx");
        ext("ColecoVision", "col");
        ext("PSP", "cso");
        ext("Dreamcast", "gdi", "cdi");
        ext("PICO-8", "p8");

        for (String e : new String[]{"zip", "7z", "rar", "bin", "iso", "img", "cue", "chd", "pbp", "m3u",
                "ccd", "mds", "ecm", "rvz", "wbfs", "neo", "rom", "mx1", "mx2", "dsk", "a52", "int"}) {
            NEED_FOLDER.add(e);
        }

        bios("scph1001.bin", "PlayStation (US)");
        bios("scph5501.bin", "PlayStation (US)");
        bios("scph7001.bin", "PlayStation (US)");
        bios("scph5500.bin", "PlayStation (JP)");
        bios("scph5502.bin", "PlayStation (EU)");
        bios("scph101.bin", "PlayStation (PS one)");
        bios("psxonpsp660.bin", "PlayStation (PSP dump)");
        bios("gba_bios.bin", "Game Boy Advance");
        bios("gb_bios.bin", "Game Boy");
        bios("gbc_bios.bin", "Game Boy Color");
        bios("sgb_bios.bin", "Super Game Boy");
        bios("sgb2_bios.bin", "Super Game Boy 2");
        bios("bios7.bin", "Nintendo DS (ARM7)");
        bios("bios9.bin", "Nintendo DS (ARM9)");
        bios("firmware.bin", "Nintendo DS firmware");
        bios("dsi_bios7.bin", "Nintendo DSi");
        bios("dsi_bios9.bin", "Nintendo DSi");
        bios("dsi_firmware.bin", "Nintendo DSi");
        bios("dsi_nand.bin", "Nintendo DSi");
        bios("disksys.rom", "Famicom Disk System");
        bios("neogeo.zip", "Neo Geo");
        bios("neocdz.zip", "Neo Geo CD");
        bios("dc_boot.bin", "Dreamcast");
        bios("dc_flash.bin", "Dreamcast");
        bios("dc_bios.bin", "Dreamcast");
        bios("naomi.zip", "NAOMI");
        bios("awbios.zip", "Atomiswave");
        bios("sega_101.bin", "Saturn (JP)");
        bios("mpr-17933.bin", "Saturn (US/EU)");
        bios("saturn_bios.bin", "Saturn");
        bios("bios_cd_u.bin", "Sega CD (US)");
        bios("bios_cd_e.bin", "Sega CD (EU)");
        bios("bios_cd_j.bin", "Sega CD (JP)");
        bios("bios_md.bin", "Genesis");
        bios("bios_e.sms", "Master System (EU)");
        bios("bios_u.sms", "Master System (US)");
        bios("bios_j.sms", "Master System (JP)");
        bios("bios.gg", "Game Gear");
        bios("syscard3.pce", "PC Engine CD");
        bios("syscard2.pce", "PC Engine CD");
        bios("syscard1.pce", "PC Engine CD");
        bios("gexpress.pce", "PC Engine Games Express");
        bios("lynxboot.img", "Atari Lynx");
        bios("7800 bios (u).rom", "Atari 7800");
        bios("colecovision.rom", "ColecoVision");
        bios("exec.bin", "Intellivision");
        bios("grom.bin", "Intellivision");
        bios("ps2-0230a-20080220.bin", "PlayStation 2");
        bios("bios.min", "Pokemon Mini");
        bios("panafz10.bin", "3DO");
        bios("kick34005.a500", "Amiga");
        bios("kick40068.a1200", "Amiga");

        for (String d : new String[]{"downloaded_media", "media", "thumbnails", "screenshots", "covers",
                "boxart", "snaps", "videos", "manuals", "wheel", "marquees", "fanart", "images",
                "overlays", "shaders", "cheats", "assets", "cores", "playlists", "logs", "temp",
                "lost.found", "lostfound", "retroidbackup", "savewatch", "saves", "states"}) {
            SKIP_DIRS.add(d);
        }
    }

    private static void alias(String system, String... names) {
        for (String n : names) ALIAS.put(n, system);
    }

    private static void ext(String system, String... exts) {
        for (String e : exts) EXT_SYSTEM.put(e, system);
    }

    private static void bios(String name, String what) {
        BIOS.put(name, what);
    }

    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
    private final StringBuilder out = new StringBuilder();
    private int walked;

    // ------------------------------------------------------------------ entry points

    static String build(Context ctx, String unit) {
        Inventory inv = new Inventory();
        inv.out.append("===== RETROID INVENTORY =====\n");
        inv.out.append("Unit:     ").append(unit).append('\n');
        inv.out.append("Created:  ").append(inv.fmt.format(new Date())).append('\n');
        inv.out.append("Firmware: ").append(android.os.Build.DISPLAY).append('\n');
        List<Vol> vols = volumes(ctx);
        inv.out.append("Storage:\n");
        for (Vol v : vols) {
            inv.out.append("  ").append(v.label).append("  = ").append(v.root)
                    .append("  (").append(gb(v.root.getTotalSpace() - v.root.getFreeSpace()))
                    .append(" used of ").append(gb(v.root.getTotalSpace())).append(")\n");
        }
        try {
            inv.apps(ctx);
        } catch (Throwable t) {
            inv.out.append("!! apps section failed: ").append(t).append('\n');
        }
        try {
            inv.files(vols);
        } catch (Throwable t) {
            inv.out.append("!! files section failed: ").append(t).append('\n');
        }
        inv.out.append("\n===== END OF INVENTORY =====\n");
        return inv.out.toString();
    }

    /** For the desktop test: files only, with volumes given directly. */
    static String filesOnly(List<Vol> vols) {
        Inventory inv = new Inventory();
        inv.files(vols);
        return inv.out.toString();
    }

    static List<Vol> volumes(Context ctx) {
        List<Vol> vols = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            for (StorageVolume sv : sm.getStorageVolumes()) {
                File dir = sv.getDirectory();
                if (dir == null || !seen.add(dir.getAbsolutePath())) continue;
                String label = sv.isPrimary() && !sv.isRemovable() ? "Retroid (internal)"
                        : (sv.isRemovable() ? "SD card" : "Other storage")
                        + " (" + dir.getName() + ")";
                vols.add(new Vol(dir, label));
            }
        } catch (Throwable ignored) {
        }
        if (vols.isEmpty()) {
            vols.add(new Vol(new File("/storage/emulated/0"), "Retroid (internal)"));
        }
        return vols;
    }

    // ------------------------------------------------------------------ apps

    private void apps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        List<ApplicationInfo> list = pm.getInstalledApplications(0);
        TreeMap<String, String> user = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        TreeMap<String, String> sys = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int onSd = 0;
        for (ApplicationInfo ai : list) {
            String label = String.valueOf(ai.loadLabel(pm));
            String ver = "";
            try {
                PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                ver = pi.versionName == null ? "" : pi.versionName;
            } catch (Exception ignored) {
            }
            String where = appLocation(ai);
            if (where.startsWith("SD")) onSd++;
            boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean updated = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            String line = label + "  [" + ai.packageName + "]  v" + ver + "\n      "
                    + where + "  " + ai.sourceDir + (updated ? "  (updated system app)" : "");
            (system && !updated ? sys : user).put(label + "\u0000" + ai.packageName, line);
        }
        out.append("\n===== APPS (").append(list.size()).append(" installed: ")
                .append(user.size()).append(" installed by you or updated, ")
                .append(sys.size()).append(" built in; ").append(onSd).append(" on the SD card) =====\n");
        out.append("\n-- Installed by you / updated --\n");
        for (String l : user.values()) out.append("  ").append(l).append('\n');
        out.append("\n-- Built into the firmware --\n");
        for (String l : sys.values()) out.append("  ").append(l).append('\n');
    }

    private static String appLocation(ApplicationInfo ai) {
        String dir = ai.sourceDir == null ? "" : ai.sourceDir;
        if (dir.startsWith("/mnt/expand/")) return "SD card (adopted)";
        if ((ai.flags & ApplicationInfo.FLAG_EXTERNAL_STORAGE) != 0) return "SD card";
        try {
            if (ai.storageUuid != null && !StorageManager.UUID_DEFAULT.equals(ai.storageUuid)) {
                return "SD card (adopted)";
            }
        } catch (Throwable ignored) {
        }
        return "Retroid (internal)";
    }

    // ------------------------------------------------------------------ files

    private void files(List<Vol> vols) {
        // location label -> system -> items
        Map<String, TreeMap<String, List<Item>>> roms = new HashMap<>();
        Map<String, List<Item>> bios = new HashMap<>();
        for (Vol v : vols) {
            roms.put(v.root.getAbsolutePath(), new TreeMap<>(String.CASE_INSENSITIVE_ORDER));
            bios.put(v.root.getAbsolutePath(), new ArrayList<>());
            walk(v, v.root, 0, null, false, roms.get(v.root.getAbsolutePath()), bios.get(v.root.getAbsolutePath()));
        }

        out.append("\n===== ROMS =====\n");
        out.append("(Archives and disc files are counted only inside a folder named after a system.)\n");
        for (Vol v : vols) {
            TreeMap<String, List<Item>> bySystem = roms.get(v.root.getAbsolutePath());
            int n = 0;
            long bytes = 0;
            for (List<Item> l : bySystem.values()) {
                n += l.size();
                for (Item i : l) bytes += i.size;
            }
            out.append("\n#### ").append(v.label).append(" - ").append(n).append(" ROMs, ")
                    .append(gb(bytes)).append(" ####\n");
            for (Map.Entry<String, List<Item>> e : bySystem.entrySet()) {
                long sb = 0;
                for (Item i : e.getValue()) sb += i.size;
                out.append("\n  ").append(e.getKey()).append(" (").append(e.getValue().size())
                        .append(", ").append(gb(sb)).append(")\n");
                for (Item i : e.getValue()) {
                    out.append("    ").append(new File(i.path).getName()).append("  ")
                            .append(size(i.size)).append("\n      ").append(v.label).append("  ")
                            .append(i.path).append('\n');
                }
            }
        }

        out.append("\n===== BIOS AND SYSTEM FILES =====\n");
        out.append("(Everything in RetroArch/system or a bios folder, plus known BIOS names anywhere. "
                + "md5 lets you compare units.)\n");
        for (Vol v : vols) {
            List<Item> l = bios.get(v.root.getAbsolutePath());
            out.append("\n#### ").append(v.label).append(" - ").append(l.size()).append(" files ####\n");
            for (Item i : l) {
                out.append("  ").append(new File(i.path).getName()).append("  ").append(size(i.size))
                        .append(i.system.isEmpty() ? "" : "  [" + i.system + "]")
                        .append(i.extra.isEmpty() ? "" : "  md5 " + i.extra)
                        .append("\n      ").append(v.label).append("  ").append(i.path).append('\n');
            }
        }

        out.append("\n===== TOTALS =====\n");
        for (Vol v : vols) {
            int n = 0;
            long bytes = 0;
            for (List<Item> l : roms.get(v.root.getAbsolutePath()).values()) {
                n += l.size();
                for (Item i : l) bytes += i.size;
            }
            out.append("  ").append(v.label).append(": ").append(n).append(" ROMs (")
                    .append(gb(bytes)).append("), ").append(bios.get(v.root.getAbsolutePath()).size()).append(" BIOS/system files\n");
        }
        out.append("  Files looked at: ").append(walked)
                .append(walked >= MAX_FILES ? " (limit reached, list may be incomplete)" : "").append('\n');
    }

    private void walk(Vol v, File dir, int depth, String system, boolean biosDir,
                      TreeMap<String, List<Item>> roms, List<Item> bios) {
        if (depth > 12 || walked >= MAX_FILES) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        java.util.Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : kids) {
            if (walked >= MAX_FILES) return;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                String key = norm(name);
                if (depth == 0 && name.equals("Android")) continue;
                boolean inRa = f.getParentFile() != null && f.getParentFile().getName().equals("RetroArch");
                boolean isBios = biosDir || key.equals("bios") || (inRa && key.equals("system"));
                if (!isBios && SKIP_DIRS.contains(key)) continue;
                String sys = ALIAS.containsKey(key) ? ALIAS.get(key) : system;
                walk(v, f, depth + 1, sys, isBios, roms, bios);
                continue;
            }
            walked++;
            String lower = name.toLowerCase(Locale.US);
            String what = BIOS.get(lower);
            if (biosDir || what != null) {
                bios.add(new Item(what == null ? "" : what, f.getAbsolutePath(), f.length(),
                        what != null && f.length() <= MAX_MD5 ? md5(f) : ""));
                continue;
            }
            String sys = romSystem(lower, system);
            if (sys == null && system == null && (lower.endsWith(".zip") || lower.endsWith(".7z"))) {
                sys = lower.endsWith(".zip") ? zipSystem(f) : null;
                if (sys == null && romRoot(f)) sys = "Unsorted (system unknown)";
            }
            if (sys != null) {
                roms.computeIfAbsent(sys, k -> new ArrayList<>())
                        .add(new Item(sys, f.getAbsolutePath(), f.length(), ""));
            }
        }
    }

    /** Folder names people use for ROM collections (no system in the name). */
    private static final Set<String> ROM_ROOTS = new HashSet<>(java.util.Arrays.asList(
            "roms", "rom", "romsaves", "games", "emulation", "retrogames", "romset", "romsets"));

    private static boolean romRoot(File f) {
        for (File p = f.getParentFile(); p != null; p = p.getParentFile()) {
            if (ROM_ROOTS.contains(norm(p.getName()))) return true;
        }
        return false;
    }

    /** A loose zip's system from the first ROM file inside it (e.g. game.gba), or null. */
    static String zipSystem(File f) {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = z.entries();
            for (int i = 0; en.hasMoreElements() && i < 20; i++) {
                String n = en.nextElement().getName().toLowerCase(Locale.US);
                String s = romSystem(n, null);
                if (s != null) return s;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** The system a file belongs to, or null if it isn't a ROM. */
    static String romSystem(String lowerName, String folderSystem) {
        if (lowerName.endsWith(".p8.png")) return "PICO-8";
        int dot = lowerName.lastIndexOf('.');
        if (dot < 0) return null;
        String e = lowerName.substring(dot + 1);
        // A .bin inside a .cue game is listed too; that's fine, it shows the whole game.
        if (EXT_SYSTEM.containsKey(e)) {
            return folderSystem != null ? folderSystem : EXT_SYSTEM.get(e);
        }
        if (NEED_FOLDER.contains(e) && folderSystem != null) return folderSystem;
        return null;
    }

    static String norm(String s) {
        return s.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
    }

    // ------------------------------------------------------------------ helpers

    private static String md5(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "unreadable";
        }
    }

    static String size(long b) {
        if (b >= 1L << 30) return String.format(Locale.US, "%.2f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, "%.1f MB", b / (double) (1L << 20));
        if (b >= 1L << 10) return String.format(Locale.US, "%.0f KB", b / (double) (1L << 10));
        return b + " B";
    }

    private static String gb(long b) {
        return size(b);
    }
}
