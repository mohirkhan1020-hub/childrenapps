package com.example.childapp.utils;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class FirebaseHelper {

    private static final String TAG = "FirebaseHelper";

    private final FirebaseAuth auth;
    private final DatabaseReference rootRef;

    public interface AuthCallback { void onComplete(boolean success); }
    public interface LinkCallback { void onSuccess(String deviceId); void onFailure(String errorMessage); }

    public FirebaseHelper(@NonNull Context context) {
        auth = FirebaseAuth.getInstance();
        rootRef = FirebaseDatabase.getInstance().getReference();
    }

    public void ensureSignedIn(@Nullable AuthCallback callback) {
        if (auth.getCurrentUser() != null) {
            if (callback != null) callback.onComplete(true);
            return;
        }
        auth.signInAnonymously()
                .addOnSuccessListener(r -> { if (callback != null) callback.onComplete(true); })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Auth failed: " + e.getMessage());
                    if (callback != null) callback.onComplete(false);
                });
    }

    public void verifyAndLinkCode(@NonNull String code, @NonNull String deviceName, @NonNull LinkCallback callback) {
        DatabaseReference codeRef = rootRef.child("linkCodes").child(code);
        codeRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) {
                    callback.onFailure("Invalid or expired link code");
                    return;
                }

                Boolean used = snapshot.child("used").getValue(Boolean.class);
                if (Boolean.TRUE.equals(used)) {
                    callback.onFailure("This link code has already been used");
                    return;
                }

                Long expiresAt = snapshot.child("expiresAt").getValue(Long.class);
                if (expiresAt != null && expiresAt > 0 && System.currentTimeMillis() > expiresAt) {
                    callback.onFailure("Link code expired. Please generate a new code");
                    return;
                }

                String deviceId = snapshot.child("deviceId").exists()
                        ? snapshot.child("deviceId").getValue(String.class)
                        : (snapshot.getValue() instanceof String ? snapshot.getValue(String.class) : null);

                if (TextUtils.isEmpty(deviceId)) {
                    String uid = auth.getCurrentUser() != null ? auth.getCurrentUser().getUid() : code;
                    deviceId = "dev_" + uid.substring(0, Math.min(10, uid.length()));
                }

                final String finalDeviceId = deviceId;
                Map<String, Object> meta = new HashMap<>();
                meta.put("deviceName", deviceName);
                meta.put("linked", true);
                meta.put("lastSeen", ServerValue.TIMESTAMP);

                rootRef.child("devices").child(finalDeviceId).updateChildren(meta)
                        .addOnSuccessListener(unused -> {
                            Map<String, Object> codeUpdate = new HashMap<>();
                            codeUpdate.put("used", true);
                            codeUpdate.put("deviceId", finalDeviceId);
                            codeRef.updateChildren(codeUpdate);
                            callback.onSuccess(finalDeviceId);
                        })
                        .addOnFailureListener(e -> callback.onFailure("Failed: " + e.getMessage()));
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onFailure("Database error: " + error.getMessage());
            }
        });
    }

    public void listenToSettings(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).addValueEventListener(listener);
    }

    public void removeSettingsListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).removeEventListener(listener);
    }

    public void listenToLockCommand(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("lock").addValueEventListener(listener);
    }

    public void removeLockListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("lock").removeEventListener(listener);
    }

    public void resetLockCommand(@NonNull String deviceId) {
        rootRef.child("commands").child(deviceId).child("lock").setValue(false);
    }

    public void listenToSirenCommand(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("siren").addValueEventListener(listener);
    }

    public void removeSirenListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("commands").child(deviceId).child("siren").removeEventListener(listener);
    }

    public void resetSirenCommand(@NonNull String deviceId) {
        rootRef.child("commands").child(deviceId).child("siren").setValue(false);
    }

    public void listenToSafeZone(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).child("safeZone").addValueEventListener(listener);
    }

    public void removeSafeZoneListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("settings").child(deviceId).child("safeZone").removeEventListener(listener);
    }

    public void uploadInstalledApps(@NonNull String deviceId, @NonNull Map<String, String> apps) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, String> entry : apps.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("apps").setValue(sanitizedMap);
    }

    public void uploadSingleApp(@NonNull String deviceId, @NonNull String packageName, @NonNull String appName) {
        rootRef.child("devices").child(deviceId).child("apps")
                .child(sanitizePackageKey(packageName)).setValue(appName);
    }

    public void uploadUsageReport(@NonNull String deviceId, @NonNull String date, @NonNull Map<String, Long> usageMap) {
        Map<String, Object> sanitizedMap = new HashMap<>();
        for (Map.Entry<String, Long> entry : usageMap.entrySet()) {
            sanitizedMap.put(sanitizePackageKey(entry.getKey()), entry.getValue());
        }
        rootRef.child("devices").child(deviceId).child("usage").child(date).setValue(sanitizedMap);
    }

    public void updateLastSeen(@NonNull String deviceId) {
        rootRef.child("devices").child(deviceId).child("lastSeen").setValue(ServerValue.TIMESTAMP);
    }

    public void uploadTelemetry(@NonNull String deviceId, int batteryPercent,
                                boolean charging, @NonNull String networkType) {
        if (TextUtils.isEmpty(deviceId)) return;
        Map<String, Object> data = new HashMap<>();
        data.put("battery", batteryPercent);
        data.put("charging", charging);
        data.put("network", networkType);
        data.put("time", ServerValue.TIMESTAMP);
        rootRef.child("devices").child(deviceId).child("telemetry").setValue(data);
    }

    public void uploadLocation(@NonNull String deviceId, double lat, double lng,
                               float accuracy, @NonNull String dateKey, boolean saveToHistory) {
        if (TextUtils.isEmpty(deviceId)) return;
        Map<String, Object> loc = new HashMap<>();
        loc.put("lat", lat);
        loc.put("lng", lng);
        loc.put("accuracy", accuracy);
        loc.put("time", ServerValue.TIMESTAMP);
        rootRef.child("devices").child(deviceId).child("location").setValue(loc);

        if (saveToHistory) {
            Map<String, Object> pt = new HashMap<>();
            pt.put("lat", lat);
            pt.put("lng", lng);
            pt.put("time", ServerValue.TIMESTAMP);
            rootRef.child("devices").child(deviceId).child("locationHistory").child(dateKey).push().setValue(pt);
        }
    }

    public void sendSosAlert(@NonNull String deviceId, double lat, double lng, boolean hasLocation) {
        if (TextUtils.isEmpty(deviceId)) return;
        String msg = hasLocation
                ? String.format(Locale.US, "🚨 জরুরি SOS! শিশু সাহায্য চেয়েছে! (%.5f, %.5f)", lat, lng)
                : "🚨 জরুরি SOS! শিশু আপনার সাহায্য চেয়েছে!";
        sendAlert(deviceId, "SOS_EMERGENCY", msg);
    }

    public void sendAlert(@NonNull String deviceId, @NonNull String type, @NonNull String message) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference alertRef = rootRef.child("devices").child(deviceId).child("alerts").push();
        Map<String, Object> alertData = new HashMap<>();
        alertData.put("type", type);
        alertData.put("message", message);
        alertData.put("time", ServerValue.TIMESTAMP);
        alertRef.setValue(alertData);
    }

    public void sendTimeRequest(@NonNull String deviceId, @NonNull String packageName,
                                @NonNull String appName, @NonNull String reason) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference reqRef = rootRef.child("requests").child(deviceId).push();
        Map<String, Object> data = new HashMap<>();
        data.put("packageName", packageName);
        data.put("appName", appName);
        data.put("reason", reason);
        data.put("minutes", 15);
        data.put("status", "PENDING");
        data.put("time", ServerValue.TIMESTAMP);
        reqRef.setValue(data);

        sendAlert(deviceId, "TIME_REQUEST",
                "শিশু " + (TextUtils.isEmpty(appName) ? "ফোন" : appName) + "-এর জন্য +১৫ মিনিট সময় চেয়েছে।");
    }

    public void listenToTimeRequests(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("requests").child(deviceId).addValueEventListener(listener);
    }

    public void removeTimeRequestsListener(@NonNull String deviceId, @NonNull ValueEventListener listener) {
        rootRef.child("requests").child(deviceId).removeEventListener(listener);
    }

    public void markRequestConsumed(@NonNull String deviceId, @NonNull String requestId) {
        rootRef.child("requests").child(deviceId).child(requestId).child("status").setValue("CONSUMED");
    }

    public void autoAddBlockedApp(@NonNull String deviceId, @NonNull String packageName) {
        DatabaseReference blockedRef = rootRef.child("settings").child(deviceId).child("blockedApps");
        blockedRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override public void onDataChange(@NonNull DataSnapshot snapshot) {
                List<String> list = new ArrayList<>();
                for (DataSnapshot c : snapshot.getChildren()) {
                    Object v = c.getValue();
                    if (v instanceof String) list.add((String) v);
                    else if (v instanceof Boolean && Boolean.TRUE.equals(v) && c.getKey() != null) {
                        list.add(unsanitizePackageKey(c.getKey()));
                    }
                }
                if (!list.contains(packageName)) {
                    list.add(packageName);
                    blockedRef.setValue(list);
                }
            }
            @Override public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    public void logTamperAudit(@NonNull String deviceId, @NonNull String eventType, @NonNull String details) {
        if (TextUtils.isEmpty(deviceId)) return;
        Map<String, Object> entry = new HashMap<>();
        entry.put("type", eventType);
        entry.put("details", details);
        entry.put("time", ServerValue.TIMESTAMP);
        rootRef.child("devices").child(deviceId).child("auditLog").push().setValue(entry);
        sendAlert(deviceId, eventType, details);
    }

    public void uploadChatMessage(@NonNull String deviceId, @NonNull String date,
                                  @NonNull String appName, @NonNull String pkg,
                                  @NonNull String chatPartner, @NonNull String sender,
                                  @NonNull String message, @NonNull String direction,
                                  @NonNull String mediaType, @Nullable String mediaData,
                                  long timestamp) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference chatRef = rootRef.child("devices").child(deviceId)
                .child("chats").child(date).push();

        Map<String, Object> map = new HashMap<>();
        map.put("app", appName);
        map.put("package", sanitizePackageKey(pkg));
        map.put("chatPartner", TextUtils.isEmpty(chatPartner) ? sender : chatPartner);
        map.put("sender", sender);
        map.put("message", message);
        map.put("direction", direction);
        map.put("mediaType", mediaType);
        if (!TextUtils.isEmpty(mediaData)) {
            map.put("mediaData", mediaData);
        }
        map.put("wasDeleted", false);
        map.put("timestamp", timestamp);

        chatRef.setValue(map);
    }

    public void markMessageAsDeleted(@NonNull String deviceId, @NonNull String date, @NonNull String senderName) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference chatRef = rootRef.child("devices").child(deviceId).child("chats").child(date);
        chatRef.orderByChild("sender").equalTo(senderName).limitToLast(1)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        for (DataSnapshot c : snapshot.getChildren()) {
                            c.getRef().child("wasDeleted").setValue(true);
                        }
                    }
                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {}
                });
    }

    public void uploadWebLog(@NonNull String deviceId, @NonNull String date,
                             @NonNull String url, boolean blocked, @NonNull String reason) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference webRef = rootRef.child("devices").child(deviceId)
                .child("webHistory").child(date).push();

        Map<String, Object> map = new HashMap<>();
        map.put("url", url);
        map.put("blocked", blocked);
        map.put("reason", reason);
        map.put("timestamp", ServerValue.TIMESTAMP);

        webRef.setValue(map);
    }

    public void uploadYoutubeLog(@NonNull String deviceId, @NonNull String date,
                                 @NonNull String title, @NonNull String channelOrQuery,
                                 @NonNull String eventType) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference ytRef = rootRef.child("devices").child(deviceId)
                .child("youtubeHistory").child(date).push();

        Map<String, Object> map = new HashMap<>();
        map.put("title", title);
        map.put("channelOrQuery", channelOrQuery);
        map.put("type", eventType);
        map.put("timestamp", ServerValue.TIMESTAMP);

        ytRef.setValue(map);
    }

    public void uploadCallLog(@NonNull String deviceId, @NonNull String date,
                              @NonNull String number, @NonNull String name,
                              @NonNull String callType, long durationSeconds, long timestamp) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference callRef = rootRef.child("devices").child(deviceId)
                .child("callLogs").child(date).push();

        Map<String, Object> map = new HashMap<>();
        map.put("number", number);
        map.put("name", name);
        map.put("type", callType);
        map.put("durationSeconds", durationSeconds);
        map.put("timestamp", timestamp);

        callRef.setValue(map);
    }

    public void requestNewAppApproval(@NonNull String deviceId, @NonNull String packageName, @NonNull String appName) {
        if (TextUtils.isEmpty(deviceId)) return;
        DatabaseReference reqRef = rootRef.child("requests").child(deviceId)
                .child("appApprovals").child(sanitizePackageKey(packageName));

        Map<String, Object> map = new HashMap<>();
        map.put("packageName", packageName);
        map.put("appName", appName);
        map.put("status", "PENDING");
        map.put("time", ServerValue.TIMESTAMP);

        reqRef.setValue(map);
        sendAlert(deviceId, "NEW_APP_INSTALL_REQUEST", "নতুন অ্যাপ অনুমোদনের অনুরোধ: " + appName);
    }

    public void sendNewContactAlert(@NonNull String deviceId, @NonNull String contactName, @NonNull String phoneNumber) {
        if (TextUtils.isEmpty(deviceId)) return;
        sendAlert(deviceId, "NEW_CONTACT_ADDED",
                "👤 নতুন কন্টাক্ট সেভ করা হয়েছে: " + contactName + " (" + phoneNumber + ")");
    }

    public static String sanitizePackageKey(@NonNull String packageName) {
        return packageName.replace(".", "_dot_")
                .replace("#", "_")
                .replace("$", "_")
                .replace("[", "_")
                .replace("]", "_");
    }

    public static String unsanitizePackageKey(@NonNull String key) {
        if (key == null) return "";
        if (key.contains("_dot_")) return key.replace("_dot_", ".");
        if (key.contains(",")) return key.replace(",", ".");
        if (!key.contains(".")) return key.replace("_", ".");
        return key;
    }
}
