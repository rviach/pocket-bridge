package dev.codexpocket.bridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

public final class InstallResultReceiver extends BroadcastReceiver {
    static final String ACTION_RESULT = "dev.codexpocket.bridge.INSTALL_RESULT";
    static volatile String lastStatus = "none";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String value;
        if (status == PackageInstaller.STATUS_SUCCESS) value = "success";
        else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) value = "pending_user_action";
        else value = "failure(" + status + ")" + (message == null || message.isEmpty() ? "" : ": " + message);
        lastStatus = value;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            try {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                }
            } catch (Throwable ignored) {}
        }
        try {
            context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
                .putString("install_status", value).apply();
        } catch (Exception ignored) {}
    }
}
