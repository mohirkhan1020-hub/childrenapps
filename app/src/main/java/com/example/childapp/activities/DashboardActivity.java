package com.example.childapp.activities;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.example.childapp.R;
import com.example.childapp.services.FirebaseCommandService;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.LocationTelemetryHelper;
import com.example.childapp.utils.PermissionHelper;
import com.example.childapp.utils.PrefsHelper;
import com.example.childapp.workers.ReportUploadWorker;
import com.example.childapp.workers.TimeLimitWorker;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class DashboardActivity extends AppCompatActivity {

    private TextView tvDeviceName, tvProtectionBadge, tvProtectionStatus;
    private TextView tvScreenTime, tvBlockedCount, tvNextLockTime, tvLastSync;
    private MaterialButton btnSosEmergency;
    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable uiRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !isDestroyed()) {
                refreshDashboardData();
                uiHandler.postDelayed(this, 30_000L);
            }
        }
    };

    private final ActivityResultLauncher<String[]> runtimePermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result ->
                    FirebaseCommandService.startService(this));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_dashboard);

        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);

        if (!prefsHelper.isDeviceLinked()) {
            startActivity(new Intent(this, LinkDeviceActivity.class));
            finish();
            return;
        }

        if (PermissionHelper.hasAllPermissions(this)) {
            prefsHelper.setSetupComplete(true);
        }

        MaterialToolbar toolbar = findViewById(R.id.toolbarDashboard);
        setSupportActionBar(toolbar);

        tvDeviceName = findViewById(R.id.tvDeviceName);
        tvProtectionBadge = findViewById(R.id.tvProtectionBadge);
        tvProtectionStatus = findViewById(R.id.tvProtectionStatus);
        tvScreenTime = findViewById(R.id.tvScreenTime);
        tvBlockedCount = findViewById(R.id.tvBlockedCount);
        tvNextLockTime = findViewById(R.id.tvNextLockTime);
        tvLastSync = findViewById(R.id.tvLastSync);
        btnSosEmergency = findViewById(R.id.btnSosEmergency);

        btnSosEmergency.setOnClickListener(v -> triggerSosEmergency());

        FirebaseCommandService.startService(this);
        TimeLimitWorker.schedule(this);
        ReportUploadWorker.schedule(this);

        firebaseHelper.ensureSignedIn(ok -> {
            if (ok && !isFinishing() && !isDestroyed()) {
                firebaseHelper.updateLastSeen(prefsHelper.getDeviceId());
            }
        });

        requestMissingLocationOrNotifPermissions();
    }

    private void requestMissingLocationOrNotifPermissions() {
        List<String> needed = new ArrayList<>();
        if (!LocationTelemetryHelper.hasLocationPermission(this)) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            runtimePermLauncher.launch(needed.toArray(new String[0]));
        }
    }

    private void triggerSosEmergency() {
        btnSosEmergency.setEnabled(false);
        String deviceId = prefsHelper.getDeviceId();
        final boolean[] sent = {false};

        if (LocationTelemetryHelper.hasLocationPermission(this)) {
            LocationTelemetryHelper.fetchCurrentLocation(this, (lat, lng, acc) -> {
                if (!sent[0]) {
                    sent[0] = true;
                    firebaseHelper.uploadLocation(deviceId, lat, lng, acc, AppInfoHelper.getTodayDateKey(), true);
                    firebaseHelper.sendSosAlert(deviceId, lat, lng, true);
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, R.string.msg_sos_sent, Toast.LENGTH_LONG).show();
                    }
                }
            });
            uiHandler.postDelayed(() -> {
                if (!sent[0]) {
                    sent[0] = true;
                    firebaseHelper.sendSosAlert(deviceId, 0, 0, false);
                    if (!isFinishing() && !isDestroyed()) {
                        Toast.makeText(this, R.string.msg_sos_sent, Toast.LENGTH_LONG).show();
                    }
                }
            }, 2500L);
        } else {
            firebaseHelper.sendSosAlert(deviceId, 0, 0, false);
            Toast.makeText(this, R.string.msg_sos_sent, Toast.LENGTH_LONG).show();
        }

        uiHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) {
                btnSosEmergency.setEnabled(true);
            }
        }, 5000L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDashboardData();
        uiHandler.removeCallbacks(uiRunnable);
        uiHandler.postDelayed(uiRunnable, 30_000L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(uiRunnable);
    }

    private void refreshDashboardData() {
        tvDeviceName.setText(AppInfoHelper.getDeviceName());

        boolean allPermissions = PermissionHelper.hasAllPermissions(this);
        boolean accEnabled = PermissionHelper.isAccessibilityServiceEnabled(this);
        boolean isProtected = allPermissions && (accEnabled || prefsHelper.isServiceRunning());

        if (allPermissions) {
            tvProtectionBadge.setText(R.string.status_protected_badge);
            tvProtectionBadge.setBackgroundResource(R.drawable.bg_badge_protected);
            tvProtectionBadge.setTextColor(ContextCompat.getColor(this, R.color.statusGreen));
        } else {
            tvProtectionBadge.setText(R.string.status_unprotected_badge);
            tvProtectionBadge.setBackgroundResource(R.drawable.bg_badge_warning);
            tvProtectionBadge.setTextColor(ContextCompat.getColor(this, R.color.statusOrange));
        }

        tvProtectionStatus.setText(isProtected ? R.string.status_on : R.string.status_off);
        tvProtectionStatus.setTextColor(ContextCompat.getColor(
                this, isProtected ? R.color.statusGreen : R.color.statusRed));

        long minutes = AppInfoHelper.getTodayTotalUsageMinutes(this);
        prefsHelper.setTodayScreenTimeMin(minutes);
        tvScreenTime.setText(String.format(Locale.getDefault(), "%dh %02dm", minutes / 60, minutes % 60));
        tvBlockedCount.setText(String.valueOf(prefsHelper.getBlockedApps().size()));

        String sleepStart = prefsHelper.getSleepStart();
        tvNextLockTime.setText(TextUtils.isEmpty(sleepStart) ? getString(R.string.status_not_set) : sleepStart);

        long lastSync = prefsHelper.getLastSyncTime();
        if (lastSync > 0) {
            CharSequence rel = DateUtils.getRelativeTimeSpanString(
                    lastSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            tvLastSync.setText(getString(R.string.label_last_sync, rel));
        } else {
            tvLastSync.setText(getString(R.string.label_last_sync, getString(R.string.just_now)));
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_dashboard, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            startActivity(new Intent(this, PermissionsActivity.class));
            return true;
        } else if (id == R.id.action_about) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.menu_about)
                    .setMessage(getString(R.string.about_message, prefsHelper.getDeviceId()))
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
