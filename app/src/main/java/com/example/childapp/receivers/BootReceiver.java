package com.example.childapp.receivers;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.core.os.UserManagerCompat;

import com.example.childapp.services.FirebaseCommandService;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;
import com.example.childapp.workers.ReportUploadWorker;
import com.example.childapp.workers.TimeLimitWorker;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        if (!UserManagerCompat.isUserUnlocked(context)) return;

        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {

            PrefsHelper prefsHelper = new PrefsHelper(context);
            if (prefsHelper.isDeviceLinked()) {
                TimeLimitWorker.schedule(context);
                ReportUploadWorker.schedule(context);
                FirebaseCommandService.startService(context);

                if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
                    final PendingResult pendingResult = goAsync();
                    FirebaseHelper fh = new FirebaseHelper(context);
                    fh.ensureSignedIn(ok -> {
                        try {
                            if (ok) {
                                fh.logTamperAudit(prefsHelper.getDeviceId(),
                                        "DEVICE_REBOOTED", "শিশুর ফোন রিস্টার্ট হয়েছে।");
                            }
                        } finally {
                            pendingResult.finish();
                        }
                    });
                }
            }
        }
    }
}
