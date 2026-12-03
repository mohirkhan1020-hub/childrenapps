package com.example.childapp.utils;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * WhatsApp Media (Images & Voice Notes) Background Watcher:
 * নতুন আসা বা পাঠানো ছবিকে হালকা JPEG Base64-এ এবং ভয়েস নোটকে Base64 অডিওতে কনভার্ট করে আপলোড করে
 */
public class MediaWatcherHelper {

    private final PrefsHelper prefsHelper;
    private final FirebaseHelper firebaseHelper;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Set<String> processedFiles = new HashSet<>();
    private long lastScanTimestamp;
    private String activeChatPartner = "WhatsApp Media";

    public MediaWatcherHelper(@NonNull Context context) {
        this.prefsHelper = new PrefsHelper(context);
        this.firebaseHelper = new FirebaseHelper(context);
        this.lastScanTimestamp = System.currentTimeMillis();
    }

    public void setActiveChatPartner(String partner) {
        if (!TextUtils.isEmpty(partner)) {
            this.activeChatPartner = partner;
        }
    }

    public void scanRecentWhatsAppMedia() {
        if (!prefsHelper.isDeviceLinked()) return;
        final String deviceId = prefsHelper.getDeviceId();
        if (TextUtils.isEmpty(deviceId)) return;

        executor.execute(() -> {
            long scanStart = System.currentTimeMillis();
            File root = Environment.getExternalStorageDirectory();

            File[] mediaRoots = {
                    new File(root, "Android/media/com.whatsapp/WhatsApp/Media"),
                    new File(root, "WhatsApp/Media")
            };

            for (File mediaRoot : mediaRoots) {
                if (!mediaRoot.exists()) continue;

                // ১. ইনকামিং ছবি
                scanFolder(new File(mediaRoot, "WhatsApp Images"), deviceId, "INCOMING", true);
                // ২. আউটগোয়িং (বাচ্চার পাঠানো) ছবি
                scanFolder(new File(mediaRoot, "WhatsApp Images/Sent"), deviceId, "OUTGOING", true);
                // ৩. ভয়েস নোট (সর্বশেষ সাবফোল্ডার চেক)
                scanVoiceFolder(new File(mediaRoot, "WhatsApp Voice Notes"), deviceId);
            }
            lastScanTimestamp = scanStart - 2000L;
        });
    }

    private void scanFolder(File dir, String deviceId, String direction, boolean isImage) {
        if (!dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File f : files) {
            if (f.isFile() && f.lastModified() > lastScanTimestamp && !processedFiles.contains(f.getAbsolutePath())) {
                String name = f.getName().toLowerCase(Locale.US);
                if (isImage && (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp"))) {
                    processedFiles.add(f.getAbsolutePath());
                    String base64Img = compressImageToBase64(f);
                    if (base64Img != null) {
                        String sender = "OUTGOING".equals(direction) ? "Child (Self)" : activeChatPartner;
                        firebaseHelper.uploadChatMessage(
                                deviceId, AppInfoHelper.getTodayDateKey(),
                                "WhatsApp", "com.whatsapp",
                                activeChatPartner, sender,
                                "📷 Photo", direction, "IMAGE", base64Img, f.lastModified()
                        );
                    }
                }
            }
        }
    }

    private void scanVoiceFolder(File voiceRoot, String deviceId) {
        if (!voiceRoot.exists() || !voiceRoot.isDirectory()) return;
        File[] subDirs = voiceRoot.listFiles();
        if (subDirs == null) return;

        for (File sub : subDirs) {
            if (!sub.isDirectory() || sub.lastModified() < lastScanTimestamp - 300_000L) continue;
            File[] voiceFiles = sub.listFiles();
            if (voiceFiles == null) continue;

            for (File vf : voiceFiles) {
                if (vf.isFile() && vf.lastModified() > lastScanTimestamp && !processedFiles.contains(vf.getAbsolutePath())) {
                    String name = vf.getName().toLowerCase(Locale.US);
                    if ((name.endsWith(".opus") || name.endsWith(".m4a") || name.endsWith(".ogg") || name.endsWith(".mp3"))
                            && vf.length() > 500 && vf.length() <= 300 * 1024) {
                        processedFiles.add(vf.getAbsolutePath());
                        String base64Audio = fileToBase64(vf);
                        if (base64Audio != null) {
                            firebaseHelper.uploadChatMessage(
                                    deviceId, AppInfoHelper.getTodayDateKey(),
                                    "WhatsApp", "com.whatsapp",
                                    activeChatPartner, activeChatPartner,
                                    "🎤 Voice Message", "INCOMING", "VOICE", base64Audio, vf.lastModified()
                            );
                        }
                    }
                }
            }
        }
    }

    private String compressImageToBase64(File imgFile) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(imgFile.getAbsolutePath(), bounds);

            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            int sampleSize = 1;
            while (maxDim / sampleSize > 480) {
                sampleSize *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sampleSize;
            Bitmap bmp = BitmapFactory.decodeFile(imgFile.getAbsolutePath(), opts);
            if (bmp == null) return null;

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 55, baos);
            bmp.recycle();

            byte[] bytes = baos.toByteArray();
            if (bytes.length > 150 * 1024) return null; // সেফ সাইজ লিমিট
            return Base64.encodeToString(bytes, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    private String fileToBase64(File file) {
        try {
            byte[] bytes = new byte[(int) file.length()];
            FileInputStream fis = new FileInputStream(file);
            int read = fis.read(bytes);
            fis.close();
            if (read > 0) {
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            }
        } catch (Exception ignored) {}
        return null;
    }
}
