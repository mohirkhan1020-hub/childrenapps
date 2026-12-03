package com.example.childapp.utils;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.provider.ContactsContract;
import android.text.TextUtils;

public class ContactObserver extends ContentObserver {

    private final Context context;
    private final PrefsHelper prefsHelper;
    private final FirebaseHelper firebaseHelper;
    private long lastCheckTime = System.currentTimeMillis();

    public ContactObserver(Context context, Handler handler) {
        super(handler);
        this.context = context.getApplicationContext();
        this.prefsHelper = new PrefsHelper(this.context);
        this.firebaseHelper = new FirebaseHelper(this.context);
    }

    @Override
    public void onChange(boolean selfChange, Uri uri) {
        super.onChange(selfChange, uri);

        if (!prefsHelper.isDeviceLinked()) return;

        // খুব দ্রুত ডাবল ট্রিগার হওয়া প্রতিরোধ
        long now = System.currentTimeMillis();
        if (now - lastCheckTime < 3000L) return;
        lastCheckTime = now;

        checkLatestAddedContact();
    }

    private void checkLatestAddedContact() {
        try {
            Cursor cursor = context.getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    null, null,
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " DESC"
            );

            if (cursor != null) {
                if (cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                    int numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);

                    String name = nameIndex != -1 ? cursor.getString(nameIndex) : "Unknown";
                    String number = numberIndex != -1 ? cursor.getString(numberIndex) : "";

                    if (!TextUtils.isEmpty(number)) {
                        firebaseHelper.sendNewContactAlert(prefsHelper.getDeviceId(), name, number);
                    }
                }
                cursor.close();
            }
        } catch (SecurityException ignored) {
            // Permission not granted yet
        }
    }
}
