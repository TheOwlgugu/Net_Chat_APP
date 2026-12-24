package com.example.netchat.model;

import java.util.Objects;

/**
 * ===== 通过 UDP 发现到的一台"可聊天设备" =====
 *
 * <p>这是一份<b>快照</b>而不是实体：每次收到心跳都会用新数据重新 new 一个对象，
 * 覆盖掉旧的。设计成不可变对象的好处是：它可以安全地在接收线程创建、
 * 再 post 到主线程交给 UI，不用担心被其他线程改掉。
 *
 * <p>它同时充当"设备发现的结果"和"发起聊天所需的连接参数"：
 * {@code ChatManager.requestChat()} 需要的 host + wsPort 就在这里。
 */
public final class PeerDevice {

    /**
     * 设备唯一标识（对方生成的 UUID）。
     * <p>用它而不是 IP 作主键的原因：DHCP 续租、切换网络会让 IP 变化，
     * 但 deviceId 不变，这样"那台手机"在整个发现过程中始终是同一条记录。
     */
    public final String deviceId;

    /** 展示给用户看的设备名，例如 "Xiaomi 14"。 */
    public final String name;

    /**
     * 对方在局域网中的 IPv4 地址。
     * <p>注意它取自 UDP 包的<b>源地址</b>（{@code packet.getAddress()}），
     * 而不是报文里自称的地址——报文字段可以被伪造，源地址不能。
     */
    public final String host;

    /** 对方 WebSocket 服务端端口，一般是 8081。聊天时用它拼 ws:// 地址。 */
    public final int wsPort;

    /**
     * 最后一次收到它心跳的本地时间（毫秒）。
     * <p>只用于超时判定（超过 8 秒没更新就从列表移除），不参与 equals。
     */
    public final long lastSeen;

    /**
     * 构造一台设备的快照。
     *
     * @param deviceId 对方 UUID
     * @param name     设备展示名
     * @param host     对方 IP
     * @param wsPort   对方 WS 端口
     * @param lastSeen 本地记录的"最后在线时间"
     */
    public PeerDevice(String deviceId, String name, String host, int wsPort, long lastSeen) {
        this.deviceId = deviceId;
        this.name = name;
        this.host = host;
        this.wsPort = wsPort;
        this.lastSeen = lastSeen;
    }

    /**
     * 拼出可直接展示、也可直观理解的连接串，例如 {@code 192.168.1.23:8081}。
     * <p>设备列表卡片右侧显示的就是它。
     */
    public String endpoint() {
        return host + ":" + wsPort;
    }

    /**
     * 判断两次心跳带来的"端点信息"是否一致。
     *
     * <p>用途：心跳每 2.5 秒来一次，如果每次都要刷新整个列表，界面会不停地闪。
     * 所以只有当<b>设备名、IP 或端口</b>真正变化时才通知 UI 更新；
     * 单纯 {@link #lastSeen} 变化（也就是"对方还活着"这件事）不算变化。
     *
     * @param other 上一次记录的对象，可能为 null（表示这是第一次见到）
     * @return true 表示界面无需刷新
     */
    public boolean sameEndpoint(PeerDevice other) {
        return other != null
                && Objects.equals(name, other.name)
                && Objects.equals(host, other.host)
                && wsPort == other.wsPort;
    }

    /**
     * 相等性<b>只看 deviceId</b>。
     * <p>这样同一台设备即使换了 IP，也被认为是同一个对象，
     * 可以安全地放进 Set / 用 Map 的 key 做去重。
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PeerDevice)) {
            return false;
        }
        PeerDevice that = (PeerDevice) o;
        return Objects.equals(deviceId, that.deviceId);
    }

    /** 与 {@link #equals(Object)} 保持一致：哈希只由 deviceId 决定。 */
    @Override
    public int hashCode() {
        return Objects.hashCode(deviceId);
    }
}
