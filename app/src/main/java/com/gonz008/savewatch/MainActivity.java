package com.gonz008.savewatch;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity implements WatchService.Listener {

    private EditText game, saveDir, stateDir, minutes;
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
        help.setText("Watches a game's RetroArch save file as root and logs every change. "
                + "Start it, play in RetroArch, then come back to read the log. "
                + "Also written to RetroArch/vrwatch.log.");
        root.addView(help);

        game = field(root, "Game (save file name without .srm)",
                prefs.getString("game", "V-Rally 3 (USA) (En_Fr_Es)"), false);
        saveDir = field(root, "Save folder (RetroArch/saves/...)",
                prefs.getString("savedir", "mgba"), false);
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

        scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        log.setTextIsSelectable(true);
        scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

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
