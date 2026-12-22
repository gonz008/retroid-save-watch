package com.gonz008.savewatch;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity implements WatchService.Listener {

    private EditText game, saveDir, stateDir, minutes, unitName, searchWord;
    private Button start, stop;
    private TextView status, saveLine, log;
    private ScrollView scroll;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("watch", MODE_PRIVATE);

        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Retroid Save Watch");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView help = new TextView(this);
        help.setText("Device report: collects firmware, emulator apps, ROM and save checksums, "
                + "RetroArch settings files and logs into one text file in Download. No root needed. "
                + "Save watcher: logs every change to a game's save file while you play (root only).");
        root.addView(help);

        TextView reportTitle = new TextView(this);
        reportTitle.setText("Device report (no root needed)");
        reportTitle.setTextSize(18);
        reportTitle.setTypeface(Typeface.DEFAULT_BOLD);
        reportTitle.setPadding(0, dp(12), 0, 0);
        root.addView(reportTitle);
        unitName = field(root, "This unit's name (e.g. Purple, Yllw, SNES)",
                prefs.getString("unit", Build.MODEL), false);
        searchWord = field(root, "Find ROM and save files containing",
                prefs.getString("search", "rally"), false);
        LinearLayout reportRow = new LinearLayout(this);
        reportRow.setOrientation(LinearLayout.HORIZONTAL);
        button(reportRow, "Make device report", v -> makeReport());
        root.addView(reportRow);
        LinearLayout listRow = new LinearLayout(this);
        listRow.setOrientation(LinearLayout.HORIZONTAL);
        button(listRow, "Make inventory", v -> makeInventory(false));
        button(listRow, "Make full file list", v -> makeInventory(true));
        root.addView(listRow);

        TextView fixTitle = new TextView(this);
        fixTitle.setText("Save checks and fixes");
        fixTitle.setTextSize(18);
        fixTitle.setTypeface(Typeface.DEFAULT_BOLD);
        fixTitle.setPadding(0, dp(12), 0, 0);
        root.addView(fixTitle);
        LinearLayout fixRow = new LinearLayout(this);
        fixRow.setOrientation(LinearLayout.HORIZONTAL);
        button(fixRow, "Run save checks", v -> runChecks());
        root.addView(fixRow);
        LinearLayout testRow = new LinearLayout(this);
        testRow.setOrientation(LinearLayout.HORIZONTAL);
        button(testRow, "Save test: start", v -> pickTestSave());
        button(testRow, "Save test: check", v -> show(SaveTools.checkTest(prefs)));
        root.addView(testRow);
        LinearLayout logRow = new LinearLayout(this);
        logRow.setOrientation(LinearLayout.HORIZONTAL);
        button(logRow, "RetroArch log ON", v -> background(() -> SaveTools.setLogging(true)));
        button(logRow, "RetroArch log OFF", v -> background(() -> SaveTools.setLogging(false)));
        root.addView(logRow);

        TextView backupTitle = new TextView(this);
        backupTitle.setText("Backup (one copy, kept in RetroidBackup, outside RetroArch)");
        backupTitle.setTextSize(18);
        backupTitle.setTypeface(Typeface.DEFAULT_BOLD);
        backupTitle.setPadding(0, dp(12), 0, 0);
        root.addView(backupTitle);
        LinearLayout backupRow = new LinearLayout(this);
        backupRow.setOrientation(LinearLayout.HORIZONTAL);
        button(backupRow, "Back up", v -> confirm("Back up now?",
                "Closes RetroArch, then copies saves, states, configs, BIOS and retroarch.cfg to "
                        + "RetroidBackup/backup. The previous backup is replaced.",
                () -> background(Backup::backUp)));
        button(backupRow, "Compare with backup", v -> background(Backup::compare));
        root.addView(backupRow);
        LinearLayout restoreRow = new LinearLayout(this);
        restoreRow.setOrientation(LinearLayout.HORIZONTAL);
        button(restoreRow, "Restore", v -> confirmRestore());
        button(restoreRow, "Undo last restore", v -> confirm("Undo the last restore?",
                "Puts back the files the last restore replaced.", () -> background(Backup::undoRestore)));
        root.addView(restoreRow);

        TextView watchTitle = new TextView(this);
        watchTitle.setText("Save watcher (needs root)");
        watchTitle.setTextSize(18);
        watchTitle.setTypeface(Typeface.DEFAULT_BOLD);
        watchTitle.setPadding(0, dp(12), 0, 0);
        root.addView(watchTitle);


        game = field(root, "Game (save file name without .srm)",
                prefs.getString("game", "V-Rally 3 (USA) (En_Fr_Es)"), false);
        saveDir = field(root, "Save folder (RetroArch/saves/...)",
                prefs.getString("savedir", "mGBA"), false);
        stateDir = field(root, "State folder (RetroArch/states/...)",
                prefs.getString("statedir", "mGBA"), false);
        minutes = field(root, "Stop automatically after (minutes)",
                prefs.getString("minutes", "60"), true);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        start = button(buttons, "Start", v -> startWatch());
        stop = button(buttons, "Stop", v -> {
            WatchService.requestStop();
            status.setText("Stopping…");
        });
        button(buttons, "Clear log", v -> {
            synchronized (WatchService.LOG) {
                WatchService.LOG.setLength(0);
            }
            log.setText("");
        });
        root.addView(buttons);

        status = new TextView(this);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(status);

        saveLine = new TextView(this);
        saveLine.setTypeface(Typeface.MONOSPACE);
        root.addView(saveLine);

        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        root.addView(log);

        scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        WatchService.listener = this;
        synchronized (WatchService.LOG) {
            log.setText(WatchService.LOG.toString());
        }
        saveLine.setText(WatchService.lastSave);
        onStateChanged(WatchService.running);
        scrollToEnd();
    }

    @Override
    protected void onPause() {
        WatchService.listener = null;
        super.onPause();
    }

    private void makeReport() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            status.setText("Allow \"All files access\" for Save Watch, then press Make device report again.");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
            return;
        }
        String unit = unitName.getText().toString().trim();
        String word = searchWord.getText().toString().trim();
        prefs.edit().putString("unit", unit).putString("search", word).apply();
        status.setText("Building report… (scanning storage can take a minute)");
        new Thread(() -> {
            String report = ReportBuilder.build(this, unit, word);
            String safe = unit.replaceAll("[^A-Za-z0-9_-]", "_");
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
            File outFile = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "RetroidReport-" + safe + "-" + stamp + ".txt");
            String where;
            try (FileOutputStream os = new FileOutputStream(outFile)) {
                os.write(report.getBytes(StandardCharsets.UTF_8));
                where = "Saved to Download/" + outFile.getName();
            } catch (Exception e) {
                where = "Could not save file: " + e.getMessage();
            }
            final String msg = where;
            runOnUiThread(() -> {
                log.setText(report);
                status.setText(msg);
                scroll.post(() -> scroll.fullScroll(View.FOCUS_UP));
                Intent share = new Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Retroid report: " + unit)
                        .putExtra(Intent.EXTRA_TEXT, report.length() > 180_000
                                ? report.substring(0, 180_000) + "\n... (truncated; full file in Download)"
                                : report);
                try {
                    startActivity(Intent.createChooser(share, "Share report"));
                } catch (Exception ignored) {
                }
            });
        }, "report").start();
    }

    private boolean needFiles() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            status.setText("Allow \"All files access\" for Save Watch, then press the button again.");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
            return true;
        }
        return false;
    }

    private void makeInventory(boolean full) {
        if (needFiles()) return;
        String unit = unitName.getText().toString().trim();
        prefs.edit().putString("unit", unit).apply();
        status.setText(full ? "Building full file list… (artwork, saves, hidden and Android folders; can take a few minutes)"
                : "Building inventory… (scanning every app, ROM and BIOS file can take a minute)");
        new Thread(() -> {
            String text = full ? FullList.build(this, unit) : Inventory.build(this, unit);
            String safe = unit.replaceAll("[^A-Za-z0-9_-]", "_");
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
            File outFile = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), (full ? "RetroidFullList-" : "RetroidInventory-") + safe + "-" + stamp + ".txt");
            String msg;
            try (FileOutputStream os = new FileOutputStream(outFile)) {
                os.write(text.getBytes(StandardCharsets.UTF_8));
                msg = "Saved to Download/" + outFile.getName();
            } catch (Exception e) {
                msg = "Could not save file: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> {
                log.setText(text.length() > 60_000 ? text.substring(0, 60_000)
                        + "\n… (shortened here; the full list is in the file)" : text);
                status.setText(m);
                scroll.post(() -> scroll.fullScroll(View.FOCUS_UP));
            });
        }, "inventory").start();
    }

    private void runChecks() {
        if (needFiles()) return;
        status.setText("Running save checks… (approve the Magisk prompt if it appears)");
        new Thread(() -> {
            String r = "===== SAVE CHECKS: " + unitName.getText().toString().trim() + "  "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date())
                    + " =====\n" + SaveChecks.run(this);
            runOnUiThread(() -> {
                log.setText(r);
                status.setText("Save checks done. Long-press the text to copy it, or share it.");
                scroll.post(() -> scroll.fullScroll(View.FOCUS_UP));
                shareText("Save checks", r);
            });
        }, "checks").start();
    }

    private void confirmRestore() {
        if (needFiles()) return;
        status.setText("Comparing the backup with now…");
        new Thread(() -> {
            String diff = Backup.compare();
            runOnUiThread(() -> {
                show(diff);
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Restore the backup?")
                        .setMessage("The differences are listed on the screen behind this box. Restore closes "
                                + "RetroArch and puts back every changed or missing file from the backup. "
                                + "Files you added since are left alone. The files it replaces are kept, so "
                                + "Undo last restore can put them back.")
                        .setPositiveButton("Restore", (d, w) -> background(Backup::restore))
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }, "compare").start();
    }

    private void pickTestSave() {
        if (needFiles()) return;
        java.util.List<File> saves = SaveTools.recentSaves(20);
        if (saves.isEmpty()) {
            show("No saves found in RetroArch/saves.");
            return;
        }
        String[] names = new String[saves.size()];
        for (int i = 0; i < names.length; i++) {
            File f = saves.get(i);
            names[i] = f.getName() + "  (" + f.getParentFile().getName() + ")";
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Which game's save? (newest first)")
                .setItems(names, (d, which) -> show(SaveTools.startTest(prefs, saves.get(which))))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirm(String title, String msg, Runnable yes) {
        if (needFiles()) return;
        new android.app.AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setPositiveButton("OK", (d, w) -> yes.run())
                .setNegativeButton("Cancel", null).show();
    }

    private void background(java.util.concurrent.Callable<String> job) {
        if (needFiles()) return;
        status.setText("Working… (approve the Magisk prompt if it appears)");
        new Thread(() -> {
            String r;
            try {
                r = job.call();
            } catch (Exception e) {
                r = "Failed: " + e;
            }
            final String out = r;
            runOnUiThread(() -> show(out));
        }, "job").start();
    }

    private void show(String text) {
        log.setText(text);
        status.setText("Done. Long-press the text to copy it.");
        scroll.post(() -> scroll.fullScroll(View.FOCUS_UP));
    }

    private void shareText(String subject, String text) {
        Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(share, "Share"));
        } catch (Exception ignored) {
        }
    }

    private void startWatch() {
        String m = minutes.getText().toString().trim();
        int mins;
        try {
            mins = Math.max(1, Integer.parseInt(m));
        } catch (NumberFormatException e) {
            mins = 60;
        }
        prefs.edit()
                .putString("game", game.getText().toString().trim())
                .putString("savedir", saveDir.getText().toString().trim())
                .putString("statedir", stateDir.getText().toString().trim())
                .putString("minutes", String.valueOf(mins))
                .apply();

        Intent i = new Intent(this, WatchService.class)
                .putExtra(WatchService.EXTRA_GAME, game.getText().toString().trim())
                .putExtra(WatchService.EXTRA_SAVEDIR, saveDir.getText().toString().trim())
                .putExtra(WatchService.EXTRA_STATEDIR, stateDir.getText().toString().trim())
                .putExtra(WatchService.EXTRA_MINUTES, mins);
        startForegroundService(i);
        status.setText("Starting…");
    }

    @Override
    public void onLine(String line) {
        log.append(line + "\n");
        if (line.contains("save: ") || line.contains("SAVE CHANGED: ")) {
            saveLine.setText(line);
        }
        scrollToEnd();
    }

    @Override
    public void onStateChanged(boolean running) {
        runOnUiThread(() -> {
            status.setText(running ? "● Watching" : "○ Stopped");
            start.setEnabled(!running);
            stop.setEnabled(running);
        });
    }

    private void scrollToEnd() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private EditText field(LinearLayout parent, String label, String value, boolean number) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, dp(8), 0, 0);
        parent.addView(t);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(value);
        if (number) {
            e.setInputType(InputType.TYPE_CLASS_NUMBER);
        }
        parent.addView(e);
        return e;
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        parent.addView(b);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
