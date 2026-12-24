package com.example.netchat.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Locale;
import java.util.UUID;

/**
 * ===== 本机在聊天网络中的"身份证" =====
 *
 * <p>要解决的核心问题：在局域网里，"我"是谁？
 * <ul>
 *   <li>用 IP 不行：DHCP 续租、换 Wi-Fi 就会变，对方会以为是新设备；</li>
 *   <li>用 MAC 不行：Android 6.0 起读不到真实 MAC，读到的都是随机化地址；</li>
 *   <li>用 ANDROID_ID 可以，但语义偏"设备"且不同应用拿到的值可能不同。</li>
 * </ul>
 * 所以这里采用<b>应用自己生成的 UUID</b>：首次启动随机生成一次，写入
 * SharedPreferences 后长期复用，只有"清除数据 / 卸载重装"才会变。
 *
 * <p>这个对象在 {@code ChatManager} 构造时加载一次，之后一直复用（字段全部 final）。
 */
public final class PeerIdentity {

    /** SharedPreferences 文件名，与聊天记录、其他业务数据分开存放。 */
    private static final String PREFS = "netchat_identity";

    /** 存放 deviceId 的键名（注意是下划线风格，与协议里的 deviceId 不同，属于本地存储约定）。 */
    private static final String KEY_DEVICE_ID = "device_id";

    /** 本机唯一标识（UUID 字符串），随 hello 广播发给所有人。 */
    public final String deviceId;

    /**
     * 本机展示名，由厂商名 + 机型拼成，例如 "Xiaomi 14"。
     * <p>注意：这个字段<b>不持久化</b>，每次 {@link #load(Context)} 都按当前机型重新计算，
     * 所以它不随用户偏好改变，也不支持"自定义昵称"（要支持的话得再加一个 prefs 键）。
     */
    public final String name;

    /** 私有构造：只能通过 {@link #load(Context)} 获得实例，保证 UUID 一定已持久化。 */
    private PeerIdentity(String deviceId, String name) {
        this.deviceId = deviceId;
        this.name = name;
    }

    /**
     * 加载（或首次生成）本机身份。
     *
     * <p>流程：
     * <ol>
     *   <li>取 ApplicationContext（避免持有 Activity 造成内存泄漏）；</li>
     *   <li>从 SharedPreferences 读 {@code device_id}；</li>
     *   <li>没有或为空 → 生成 UUID 并 {@code apply()} 异步落盘；</li>
     *   <li>拼出设备名一起返回。</li>
     * </ol>
     *
     * <p>方法加 {@code synchronized} 是为了防止极端情况下（例如后台线程与 UI 同时首次调用）
     * 生成两个不同的 UUID——那样会出现"自己认不出自己"的诡异问题。
     *
     * @param context 任意 Context，内部会转成 ApplicationContext
     * @return 本机身份，永不为 null
     */
    public static synchronized PeerIdentity load(Context context) {
        Context appContext = context.getApplicationContext();
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String deviceId = prefs.getString(KEY_DEVICE_ID, null);
        if (deviceId == null || deviceId.isEmpty()) {
            deviceId = UUID.randomUUID().toString();
            // 用 apply() 而不是 commit()：异步写盘，不阻塞调用线程（这里可能在主线程）。
            prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply();
        }
        return new PeerIdentity(deviceId, buildDeviceName());
    }

    /**
     * 拼装人类可读的设备名。
     *
     * <p>多数机型的 {@code Build.MODEL} 已经包含厂商名（如 MODEL="Xiaomi 14"、
     * MANUFACTURER="Xiaomi"），此时直接返回 MODEL，否则会变成 "Xiaomi Xiaomi 14"。
     * 判断方式：把两者都转小写后比较前缀。
     *
     * @return 非空设备名；机型为空时兜底为 "Android 设备"
     */
    private static String buildDeviceName() {
        String manufacturer = clean(Build.MANUFACTURER);
        String model = clean(Build.MODEL);
        if (model.isEmpty()) {
            model = "Android 设备";
        }
        // 厂商名为空，或机型名已经以厂商名开头 → 只返回机型名
        if (manufacturer.isEmpty()
                || model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return model;
        }
        return manufacturer + " " + model;
    }

    /**
     * 空值安全处理：null 转空串，并去掉首尾空格。
     * <p>{@code Build.MANUFACTURER} / {@code Build.MODEL} 理论上非空，
     * 但在个别定制 ROM 上出现过 null，所以这里做统一兜底。
     */
    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
