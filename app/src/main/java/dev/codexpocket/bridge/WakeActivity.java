package dev.codexpocket.bridge;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.WindowManager;

/** Transparent one-shot activity that wakes the screen and dismisses a non-secure keyguard. */
public final class WakeActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);

        PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (power != null) {
            PowerManager.WakeLock lock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "pocketbridge:wake");
            lock.setReferenceCounted(false);
            lock.acquire(5000);
        }

        Handler handler = new Handler(Looper.getMainLooper());
        KeyguardManager keyguard = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (keyguard != null && keyguard.isKeyguardLocked()) {
            try {
                keyguard.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override public void onDismissSucceeded() { finishSoon(handler); }
                    @Override public void onDismissCancelled() { finishSoon(handler); }
                    @Override public void onDismissError() { finishSoon(handler); }
                });
            } catch (Exception ignored) {
                finishSoon(handler);
            }
            handler.postDelayed(this::finish, 2500);
        } else {
            finishSoon(handler);
        }
    }

    private void finishSoon(Handler handler) {
        handler.postDelayed(this::finish, 350);
    }
}
