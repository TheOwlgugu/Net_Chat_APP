package com.example.netchat.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class NetUtils {
    private NetUtils() {
    }

    /**
     * 列出本机当前可用的非回环 IPv4 地址，用于界面上提示“本机 IP”。
     */
    public static List<String> localIpv4Addresses() {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nif == null || !nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address
                            && !address.isLoopbackAddress()
                            && !address.isLinkLocalAddress()) {
                        String ip = address.getHostAddress();
                        if (ip != null && !result.contains(ip)) {
                            result.add(ip);
                        }
                    }
                }
            }
        } catch (SocketException | RuntimeException ignored) {
            // 拿不到网卡信息时，界面仍可使用，只是不显示本机 IP。
        }
        return result;
    }
}
