package dev.codexpocket.bridge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private TextView statusView;
    private TextView tokenView;
    private Button bridgeButton;

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#0D0D0D"));
        getWindow().setNavigationBarColor(Color.parseColor("#0D0D0D"));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D0D0D"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(32));

        TextView title = new TextView(this);
        title.setText("Pocket Bridge");
        title.setTextColor(Color.parseColor("#EDEDED"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Локальний місток між AI-агентом і цим телефоном. Працює тільки на 127.0.0.1.");
        subtitle.setTextColor(Color.parseColor("#AEAEAE"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setPadding(0, dp(6), 0, dp(16));
        root.addView(subtitle);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#EDEDED"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusView.setLineSpacing(0, 1.25f);
        statusView.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusView.setBackgroundColor(Color.parseColor("#1C1C1C"));
        root.addView(statusView);

        root.addView(sectionLabel("Дозволи"));

        Button accessibilityButton = button("1. Accessibility Service (екран, тапи, жести, скріншоти)");
        accessibilityButton.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(accessibilityButton);

        Button storageButton = button("2. Доступ до всіх файлів (/sdcard)");
        storageButton.setOnClickListener(v -> openAllFilesSettings());
        root.addView(storageButton);

        Button installButton = button("3. Встановлення невідомих APK");
        installButton.setOnClickListener(v -> openInstallSettings());
        root.addView(installButton);

        root.addView(sectionLabel("Місток"));

        bridgeButton = button("Запустити / зупинити місток");
        bridgeButton.setOnClickListener(v -> toggleBridge());
        root.addView(bridgeButton);

        TextView url = new TextView(this);
        url.setText("Адреса: http://127.0.0.1:" + BridgeService.PORT);
        url.setTextColor(Color.parseColor("#A2BCFF"));
        url.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        url.setPadding(0, dp(10), 0, dp(6));
        root.addView(url);

        tokenView = new TextView(this);
        tokenView.setTextColor(Color.parseColor("#EDEDED"));
        tokenView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tokenView.setTypeface(android.graphics.Typeface.MONOSPACE);
        tokenView.setTextIsSelectable(true);
        tokenView.setPadding(dp(12), dp(10), dp(12), dp(10));
        tokenView.setBackgroundColor(Color.parseColor("#1C1C1C"));
        root.addView(tokenView);

        Button copyButton = button("Скопіювати токен");
        copyButton.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            String token = BridgeService.getToken(this);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("Pocket Bridge token", token));
                Toast.makeText(this, "Токен скопійовано", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(copyButton);

        TextView note = new TextView(this);
        note.setText("Увімкни Accessibility, доступ до файлів і невідомі джерела, потім надішли агенту токен. Після перезавантаження телефону відкрий цей застосунок, щоб знову запустити місток.");
        note.setTextColor(Color.parseColor("#AEAEAE"));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        note.setPadding(0, dp(18), 0, 0);
        root.addView(note);

        scroll.addView(root);
        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33) {
            try { requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 7); } catch (Exception ignored) {}
        }
        startBridgeService();
        refresh();
    }

    private TextView sectionLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(Color.parseColor("#AEAEAE"));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setPadding(0, dp(20), 0, dp(8));
        return label;
    }

    private Button button(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(Color.parseColor("#EDEDED"));
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setBackgroundColor(Color.parseColor("#2E2E2E"));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.topMargin = dp(6);
        button.setLayoutParams(params);
        return button;
    }

    private void openAllFilesSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception error) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (Exception ignored) {}
        }
    }

    private void openInstallSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception error) {
            try { startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); }
            catch (Exception ignored) {}
        }
    }

    private void toggleBridge() {
        if (BridgeService.isRunning()) {
            stopService(new Intent(this, BridgeService.class));
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::refresh, 500);
        } else {
            startBridgeService();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::refresh, 500);
        }
    }

    private void startBridgeService() {
        try { startForegroundService(new Intent(this, BridgeService.class)); }
        catch (Exception error) {
            try { startService(new Intent(this, BridgeService.class)); } catch (Exception ignored) {}
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean accessibility = PocketAccessibilityService.isEnabled(this);
        boolean storage;
        try { storage = Environment.isExternalStorageManager(); } catch (Exception e) { storage = false; }
        boolean install;
        try { install = getPackageManager().canRequestPackageInstalls(); } catch (Exception e) { install = false; }
        boolean running = BridgeService.isRunning();
        statusView.setText(
            (accessibility ? "✅" : "❌") + " Accessibility\n" +
            (storage ? "✅" : "❌") + " Доступ до файлів\n" +
            (install ? "✅" : "❌") + " Встановлення APK\n" +
            (running ? "✅" : "❌") + " Місток запущено"
        );
        bridgeButton.setText(running ? "Зупинити місток" : "Запустити місток");
        String token = BridgeService.getToken(this);
        tokenView.setText("Токен:\n" + token);
    }
}
