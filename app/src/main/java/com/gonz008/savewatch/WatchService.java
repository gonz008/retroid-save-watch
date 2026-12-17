package com.gonz008.savewatch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Runs the bundled vrwatch.sh as root and streams its output to the screen.
 * The script does the watching; this service keeps it alive while a game runs.
 */
public class WatchService extends Service {

    public interface Listener {
        void onLine(String line);
        void onStateChanged(boolean running);
    }

    public static final String EXTRA_GAME = "game";
    public static final String EXTRA_SAVEDIR = "savedir";
    public static final String EXTRA_STATEDIR = "statedir";
    public static final String EXTRA_MINUTES = "minutes";

    static final String STOP_FILE = "/data/media/0/RetroArch/vrwatch.stop";
    private static final String CHANNEL = "watch";
    private static final int MAX_LOG = 200_000;

    static final StringBuilder LOG = new StringBuilder();
    static volatile Listener listener;
    static volatile boolean running;
    static volatile String lastSave = "";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private Process process;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running || intent == null) {
            return START_NOT_STICKY;
        }
        String game = intent.getStringExtra(EXTRA_GAME);
        String saveDir = intent.getStringExtra(EXTRA_SAVEDIR);
        String stateDir = intent.getStringExtra(EXTRA_STATEDIR);
        int minutes = intent.getIntExtra(EXTRA_MINUTES, 60);

        startInForeground(game);
        setRunning(true);
        new Thread(() -> runWatcher(game, saveDir, stateDir, minutes), "watcher").start();
        return START_NOT_STICKY;
    }

    private void startInForeground(String game) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(
                new NotificationChannel(CHANNEL, "Save watcher", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Save Watch running")
                .setContentText(game)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private void runWatcher(String game, String saveDir, String stateDir, int minutes) {
        try {
            File script = copyScript();
            emit("Asking for root. Approve the Magisk prompt if it appears.");
            process = new ProcessBuilder("su").redirectErrorStream(true).start();
            OutputStream in = process.getOutputStream();
            String cmd = "export GAME=" + q(game)
                    + " SAVEDIR=" + q(saveDir)
                    + " STATEDIR=" + q(stateDir)
                    + " MAXMIN=" + minutes
                    + "; exec sh " + q(script.getAbsolutePath()) + "\n";
            in.write(cmd.getBytes(StandardCharsets.UTF_8));
            in.flush();
            in.close();

            BufferedReader out = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = out.readLine()) != null) {
                emit(line);
            }
            int code = process.waitFor();
            if (code != 0) {
                emit("Watcher exited with code " + code + ". If root was denied, allow Save Watch in Magisk and start again.");
            }
        } catch (Exception e) {
            emit("Error: " + e);
        } finally {
            emit("----- watcher ended -----");
            MAIN.post(() -> {
                setRunning(false);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private File copyScript() throws Exception {
        File f = new File(getFilesDir(), "vrwatch.sh");
        try (InputStream is = getAssets().open("vrwatch.sh");
             FileOutputStream os = new FileOutputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
        }
        f.setReadable(true, false);
        return f;
    }

    /** Ask the running script to stop (it checks for this file every second). */
    static void requestStop() {
        new Thread(() -> {
            try {
                Runtime.getRuntime().exec(new String[]{"su", "-c", "touch " + STOP_FILE}).waitFor();
            } catch (Exception ignored) {
            }
        }, "stop").start();
    }

    @Override
    public void onDestroy() {
        if (process != null && running) {
            requestStop();
        }
        super.onDestroy();
    }

    private static String q(String s) {
        return "'" + (s == null ? "" : s).replace("'", "'\\''") + "'";
    }

    private static void setRunning(boolean r) {
        running = r;
        Listener l = listener;
        if (l != null) {
            l.onStateChanged(r);
        }
    }

    static void emit(String line) {
        synchronized (LOG) {
            LOG.append(line).append('\n');
            if (LOG.length() > MAX_LOG) {
                LOG.delete(0, LOG.length() - MAX_LOG);
            }
        }
        if (line.contains("save: ") || line.contains("SAVE CHANGED: ")) {
            lastSave = line;
        }
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) {
                l.onLine(line);
            }
        });
    }
}
