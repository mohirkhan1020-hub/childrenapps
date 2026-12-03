package com.example.childapp.services;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import com.example.childapp.utils.AppInfoHelper;
import com.example.childapp.utils.FirebaseHelper;
import com.example.childapp.utils.PrefsHelper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public class ThreatMonitorService extends NotificationListenerService {

    private static final String[] THREAT_KEYWORDS = {
            "kill", "suicide", "die", "drugs", "weed", "porn", "sex", "মরে যাব", "আত্মহত্যা"
    };

    private PrefsHelper prefsHelper;
    private FirebaseHelper firebaseHelper;

    private final Map<String, Long> recentMessagesCache = new LinkedHashMap<String, Long>(45, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > 40;
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        prefsHelper = new PrefsHelper(this);
        firebaseHelper = new FirebaseHelper(this);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;
        if (prefsHelper == null) prefsHelper = new PrefsHelper(this);
        if (firebaseHelper == null) firebaseHelper = new FirebaseHelper(this);
        if (!prefsHelper.isDeviceLinked()) return;

        Notification notification = sbn.getNotification();
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return;
        }

        String packageName = sbn.getPackageName();
        if (packageName == null || !isTargetMessagingApp(packageName)) {
            return;
        }

        Bundle extras = notification.extras;
        if (extras == null) return;

        CharSequence titleChars = extras.getCharSequence(Notification.EXTRA_TITLE);
        String rawTitle = (titleChars != null) ? titleChars.toString().trim() : "";

        CharSequence textChars = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (TextUtils.isEmpty(textChars)) {
            textChars = extras.getCharSequence(Notification.EXTRA_TEXT);
        }
        if (TextUtils.isEmpty(rawTitle) || TextUtils.isEmpty(textChars)) {
            return;
        }

        String fullMessage = textChars.toString().trim();
        String lowerMsg = fullMessage.toLowerCase(Locale.ROOT);

        if (lowerMsg.contains("checking for new messages")
                || lowerMsg.contains("new messages")
                || lowerMsg.contains("whatsapp web")
                || lowerMsg.contains("backup in progress")
                || lowerMsg.contains("messages from ")
                || lowerMsg.contains("missed voice call")
                || lowerMsg.contains("incoming voice call")
                || rawTitle.equalsIgnoreCase("WhatsApp")
                || rawTitle.equalsIgnoreCase("Messenger")) {
            return;
        }

        String chatPartner = rawTitle;
        String sender = rawTitle;
        CharSequence convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        if (!TextUtils.isEmpty(convTitle)) {
            chatPartner = convTitle.toString().trim();
        } else if (rawTitle.contains(": ")) {
            String[] parts = rawTitle.split(": ", 2);
            chatPartner = parts[0].trim();
            sender = parts[1].trim();
        }

        String appName = getCleanAppName(packageName);
        String deviceId = prefsHelper.getDeviceId();
        String today = AppInfoHelper.getTodayDateKey();
        long timestamp = sbn.getPostTime();

        String cacheKey = appName + "|" + chatPartner + "|" + sender + "|" + fullMessage;
        Long prevTime = recentMessagesCache.get(cacheKey);
        if (prevTime != null && (timestamp - prevTime) < 60_000L) {
            return;
        }
        recentMessagesCache.put(cacheKey, timestamp);

        final String finalChatPartner = chatPartner;
        final String finalSender = sender;

        firebaseHelper.ensureSignedIn(ok -> {
            if (!ok) return;

            if (lowerMsg.contains("this message was deleted")
                    || lowerMsg.contains("you deleted this message")
                    || lowerMsg.contains("মেসেজটি মুছে ফেলা হয়েছে")) {
                firebaseHelper.markMessageAsDeleted(deviceId, today, finalSender);
                return;
            }

            if (lowerMsg.equals("📷 photo") || lowerMsg.equals("photo")) {
                return;
            }

            firebaseHelper.uploadChatMessage(deviceId, today, appName, packageName,
                    finalChatPartner, finalSender, fullMessage, "INCOMING", "TEXT", null, timestamp);

            for (String keyword : THREAT_KEYWORDS) {
                if (lowerMsg.contains(keyword)) {
                    firebaseHelper.sendAlert(
                            deviceId,
                            "THREAT_CHAT_KEYWORD",
                            "🚨 [" + appName + "] " + finalSender + ": " + fullMessage
                    );
                    break;
                }
            }
        });
    }

    private boolean isTargetMessagingApp(String pkg) {
        return pkg.equals("com.whatsapp")
                || pkg.equals("com.whatsapp.w4b")
                || pkg.equals("com.facebook.orca")
                || pkg.equals("org.telegram.messenger")
                || pkg.equals("com.instagram.android")
                || pkg.equals("com.google.android.apps.messaging")
                || pkg.equals("com.samsung.android.messaging")
                || pkg.equals("com.snapchat.android");
    }

    private String getCleanAppName(String pkg) {
        if (pkg.contains("whatsapp")) return "WhatsApp";
        if (pkg.contains("orca")) return "Messenger";
        if (pkg.contains("telegram")) return "Telegram";
        if (pkg.contains("instagram")) return "Instagram";
        if (pkg.contains("messaging")) return "SMS";
        if (pkg.contains("snapchat")) return "Snapchat";
        return pkg;
    }
}
