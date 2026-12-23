package com.example.netchat.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Locale;
import java.util.UUID;

/**
 * 本机在聊天网络中的身份。deviceId 首次启动时随机生成并持久化，
 * 以后即使 IP 变化，其他设备也仍然能把同一台设备识别出来。
 */
public final class PeerIdentity {
    private static final String PREFS = "netchat_identity";
    private static final String KEY_DEVICE_ID = "device_id";

    public final String deviceId;
    public final String name;

    private PeerIdentity(String deviceId, String name) {
        this.deviceId = deviceId;
        this.name = name;
    }

    public static synchronized PeerIdentity load(Context context) {
        Context appContext = context.getApplicationContext();
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String deviceId = prefs.getString(KEY_DEVICE_ID, null);
        if (deviceId == null || deviceId.isEmpty()) {
            deviceId = UUID.randomUUID().toString();
            prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply();
        }
        return new PeerIdentity(deviceId, buildDeviceName());
    }

    private static String buildDeviceName() {
        String manufacturer = clean(Build.MANUFACTURER);
        String model = clean(Build.MODEL);
        if (model.isEmpty()) {
            model = "Android 设备";
        }
        if (manufacturer.isEmpty()
                || model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return model;
        }
        return manufacturer + " " + model;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
