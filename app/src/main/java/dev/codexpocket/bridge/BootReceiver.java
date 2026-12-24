package dev.codexpocket.bridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        try {
            Intent service = new Intent(context, BridgeService.class);
            context.startForegroundService(service);
        } catch (Throwable ignored) {
            try { context.startService(new Intent(context, BridgeService.class)); } catch (Throwable ignored2) {}
        }
    }
}
