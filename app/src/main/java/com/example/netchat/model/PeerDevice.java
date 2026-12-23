package com.example.netchat.model;

import java.util.Objects;

/**
 * 通过 UDP 发现到的一台可聊天设备。
 */
public final class PeerDevice {
    public final String deviceId;
    public final String name;
    public final String host;
    public final int wsPort;
    public final long lastSeen;

    public PeerDevice(String deviceId, String name, String host, int wsPort, long lastSeen) {
        this.deviceId = deviceId;
        this.name = name;
        this.host = host;
        this.wsPort = wsPort;
        this.lastSeen = lastSeen;
    }

    public String endpoint() {
        return host + ":" + wsPort;
    }

    /**
     * 设备名、IP 或端口发生变化时需要刷新界面；
     * 仅 lastSeen 变化不算。
     */
    public boolean sameEndpoint(PeerDevice other) {
        return other != null
                && Objects.equals(name, other.name)
                && Objects.equals(host, other.host)
                && wsPort == other.wsPort;
    }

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

    @Override
    public int hashCode() {
        return Objects.hashCode(deviceId);
    }
}
