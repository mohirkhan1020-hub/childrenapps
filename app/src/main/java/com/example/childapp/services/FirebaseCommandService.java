package com.example.childapp.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.example.childapp.R;
import com.example.childapp.activities.DashboardActivity;
import com.example.childapp.models.Command;
import com.example.childapp.receivers.MyDeviceAdminReceiver;
import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.ContactObserver;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.LocationTelemetryHelper;
import com.example.childapp.utils.PrefsHelper;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.ValueEventListener;

public class FirebaseCommandService extends Service {

    private static final String TAG = "FirebaseCommandService";
    private static final String CHANNEL_ID = "child_protection_silent_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final long HEARTBEAT_INTERVAL_MS = 2 * 60 * 1000L;

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;
    private DevicePolicyManager devicePolicyManager;
    private ComponentName adminComponent;
    private ContactObserver contactObserver;

    private ValueEventListener lockListener, sirenListener, safeZoneListener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listenersAttached = false;

    private MediaPlayer sirenPlayer;
    private boolean lowBatteryAlerted = false;
    private double lastSavedLat = 0, lastSavedLng = 0;

    private boolean safeZoneEnabled = false;
    private double safeLat = 0, safeLng = 0;
    private float safeRadius = 200f;
    private String safeZoneName = "Safe Zone";
    private Boolean wasInsideZone = null;

    public static void startService(@NonNull Context context) {
        try {
            Intent intent = new Intent(context.getApplicationContext(), FirebaseCommandService.class);
            ContextCompat.startForegroundService(context.getApplicationContext(), intent);
        } catch (Exception e) {
            Log.w(TAG, "Cannot start ForegroundService from background: " + e.getMessage());
        }
    }

    public static boolean canStartFromBackground(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            syncTelemetryAndLocation();
            handler.postDelayed(this, HEARTBEAT_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
        devicePolicyManager = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        adminComponent = MyDeviceAdminReceiver.getComponentName(this);

        createNotificationChannel();
        startAsForeground();

        try {
            contactObserver = new ContactObserver(this, handler);
            getContentResolver().registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI, true, contactObserver);
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        firebaseHelper.ensureSignedIn(success -> {
            if (success && prefsHelper.isDeviceLinked()) {
                attachCommandListeners();
                syncTelemetryAndLocation();
            }
        });

        handler.removeCallbacks(heartbeatRunnable);
        handler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS);
        return START_STICKY;
    }

    private void syncTelemetryAndLocation() {
        if (prefsHelper == null || !prefsHelper.isDeviceLinked()) return;
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        firebaseHelper.ensureSignedIn(ok -> {
            if (!ok) return;

            firebaseHelper.updateLastSeen(deviceId);
            prefsHelper.setLastSyncTime(System.currentTimeMillis());

            int battery = LocationTelemetryHelper.getBatteryPercent(this);
            boolean charging = LocationTelemetryHelper.isCharging(this);
            String network = LocationTelemetryHelper.getNetworkType(this);
            firebaseHelper.uploadTelemetry(deviceId, battery, charging, network);

            if (battery > 0 && battery <= 15 && !charging && !lowBatteryAlerted) {
                lowBatteryAlerted = true;
                firebaseHelper.sendAlert(deviceId, "LOW_BATTERY",
                        "🔋 সতর্কতা! শিশুর ফোনের চার্জ মাত্র " + battery + "% বাকি আছে।");
            } else if (battery > 25 || charging) {
                lowBatteryAlerted = false;
            }

            if (LocationTelemetryHelper.hasLocationPermission(this)) {
                LocationTelemetryHelper.fetchCurrentLocation(this, (lat, lng, accuracy) -> {
                    boolean moved = lastSavedLat == 0
                            || LocationTelemetryHelper.distanceMeters(lat, lng, lastSavedLat, lastSavedLng) >= 40f;
                    if (moved) {
                        lastSavedLat = lat;
                        lastSavedLng = lng;
                    }
                    firebaseHelper.uploadLocation(deviceId, lat, lng, accuracy,
                            AppInfoHelper.getTodayDateKey(), moved);
                    checkSafeZone(deviceId, lat, lng);
                });
            }
        });
    }

    private void checkSafeZone(String deviceId, double lat, double lng) {
        if (!safeZoneEnabled || (safeLat == 0 && safeLng == 0)) return;
        float dist = LocationTelemetryHelper.distanceMeters(lat, lng, safeLat, safeLng);
        boolean isInside = dist <= safeRadius;

        if (wasInsideZone != null && wasInsideZone != isInside) {
            if (isInside) {
                firebaseHelper.sendAlert(deviceId, "GEOFENCE_ENTER",
                        "📍 শিশু '" + safeZoneName + "' এরিয়ায় প্রবেশ করেছে।");
            } else {
                firebaseHelper.sendAlert(deviceId, "GEOFENCE_EXIT",
                        "🚨 সতর্কতা! শিশু '" + safeZoneName + "' সেফ জোনের বাইরে গেছে!");
            }
        }
        wasInsideZone = isInside;
    }

    private void attachCommandListeners() {
        String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId) || listenersAttached) return;

        lockListener = new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                boolean shouldLock = false;
                Object val = snapshot.getValue();
                if (val instanceof Boolean) shouldLock = (Boolean) val;
                else {
                    Command cmd = snapshot.getValue(Command.class);
                    if (cmd != null && cmd.isActive()) shouldLock = true;
                }
                if (shouldLock) executeRemoteLock(deviceId);
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        firebaseHelper.listenToLockCommand(deviceId, lockListener);

        sirenListener = new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (Boolean.TRUE.equals(snapshot.getValue(Boolean.class))) {
                    playLoudSiren(deviceId);
                } else if (Boolean.FALSE.equals(snapshot.getValue(Boolean.class))) {
                    stopSiren();
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        firebaseHelper.listenToSirenCommand(deviceId, sirenListener);

        safeZoneListener = new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot s) {
                safeZoneEnabled = Boolean.TRUE.equals(s.child("enabled").getValue(Boolean.class));
                Object latObj = s.child("lat").getValue();
                Object lngObj = s.child("lng").getValue();
                Object radObj = s.child("radiusMeters").getValue();
                String name = s.child("name").getValue(String.class);
                if (latObj instanceof Number) safeLat = ((Number) latObj).doubleValue();
                if (lngObj instanceof Number) safeLng = ((Number) lngObj).doubleValue();
                if (radObj instanceof Number) safeRadius = ((Number) radObj).floatValue();
                if (!TextUtils.isEmpty(name)) safeZoneName = name;
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        };
        firebaseHelper.listenToSafeZone(deviceId, safeZoneListener);

        listenersAttached = true;
    }

    private void executeRemoteLock(String deviceId) {
        if (devicePolicyManager != null && devicePolicyManager.isAdminActive(adminComponent)) {
            try { devicePolicyManager.lockNow(); } catch (SecurityException ignored) {}
        } else {
            firebaseHelper.sendAlert(deviceId, "LOCK_FAILED",
                    "Device Admin চালু না থাকায় রিমোট লক করা যায়নি।");
        }
        firebaseHelper.resetLockCommand(deviceId);
    }

    private void playLoudSiren(String deviceId) {
        stopSiren();
        try {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                    am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0);
                }
            } catch (SecurityException ignored) {}

            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (alarmUri == null) {
                firebaseHelper.resetSirenCommand(deviceId);
                return;
            }

            sirenPlayer = new MediaPlayer();
            sirenPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            sirenPlayer.setDataSource(this, alarmUri);
            sirenPlayer.setLooping(true);
            sirenPlayer.setOnErrorListener((mp, what, extra) -> {
                stopSiren();
                firebaseHelper.resetSirenCommand(deviceId);
                return true;
            });
            sirenPlayer.prepare();
            sirenPlayer.start();

            handler.postDelayed(() -> {
                stopSiren();
                firebaseHelper.resetSirenCommand(deviceId);
            }, 20_000L);
        } catch (Exception e) {
            Log.e(TAG, "Siren failed: " + e.getMessage());
            stopSiren();
            firebaseHelper.resetSirenCommand(deviceId);
        }
    }

    private void stopSiren() {
        if (sirenPlayer != null) {
            try {
                if (sirenPlayer.isPlaying()) sirenPlayer.stop();
                sirenPlayer.release();
            } catch (Exception ignored) {}
            sirenPlayer = null;
        }
    }

    private void startAsForeground() {
        try {
            Intent openIntent = new Intent(this, DashboardActivity.class);
            PendingIntent pendingIntent = PendingIntent.getActivity(
                    this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle(getString(R.string.app_name))
                    .setContentText(getString(R.string.foreground_service_text))
                    .setSmallIcon(R.drawable.ic_shield_lock)
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_MIN)
                    .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                    .setContentIntent(pendingIntent)
                    .build();

            int serviceType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType);
        } catch (Exception e) {
            Log.e(TAG, "startAsForeground failed: " + e.getMessage());
            stopSelf();
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "System Sync", NotificationManager.IMPORTANCE_MIN);
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (prefsHelper != null && prefsHelper.isDeviceLinked() && canStartFromBackground(this)) {
            startService(getApplicationContext());
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        stopSiren();
        handler.removeCallbacks(heartbeatRunnable);

        if (contactObserver != null) {
            try { getContentResolver().unregisterContentObserver(contactObserver); } catch (Exception ignored) {}
        }

        if (prefsHelper != null && prefsHelper.isDeviceLinked()) {
            String deviceId = prefsHelper.getDeviceId();
            if (lockListener != null) firebaseHelper.removeLockListener(deviceId, lockListener);
            if (sirenListener != null) firebaseHelper.removeSirenListener(deviceId, sirenListener);
            if (safeZoneListener != null) firebaseHelper.removeSafeZoneListener(deviceId, safeZoneListener);
            listenersAttached = false;
        }
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}
