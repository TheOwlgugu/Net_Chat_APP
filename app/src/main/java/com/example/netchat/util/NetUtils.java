package com.example.netchat.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ===== 网络相关的零碎工具 =====
 *
 * <p>目前只有一件事：把本机当前的 IPv4 地址列出来。
 *
 * <p><b>重要澄清：这个结果不参与任何通信。</b>
 * 它只用于界面顶部那行提示文案（"本机 192.168.1.7 · UDP 8081"），
 * 方便用户在"搜不到设备"时判断自己到底有没有连上局域网。
 * 即使这里返回空列表，UDP 广播和 WebSocket 服务端也照常工作。
 */
public final class NetUtils {

    /** 工具类不需要实例化。 */
    private NetUtils() {
    }

    /**
     * 列出本机当前所有"可用的"非回环 IPv4 地址。
     *
     * <p>过滤规则（逐条对应下面的 if 条件）：
     * <ol>
     *   <li>跳过 null 网卡；</li>
     *   <li>跳过已关闭（{@code !isUp()}）的网卡，如飞行模式下的虚拟网卡；</li>
     *   <li>跳过回环网卡（lo，127.0.0.1）；</li>
     *   <li>只要 IPv4（{@code Inet4Address}），忽略 IPv6，因为局域网场景下提示 IPv6 没有意义；</li>
     *   <li>跳过链路本地地址（169.254.x.x），它是 DHCP 失败后的自分配地址，实际不可通信；</li>
     *   <li>去重——多网卡（Wi-Fi + 热点 + VPN）可能拿到同一地址。</li>
     * </ol>
     *
     * <p>典型返回：连 Wi-Fi 时 {@code ["192.168.1.7"]}；
     * 同时开热点时可能是 {@code ["192.168.1.7", "192.168.43.1"]}（热点网关地址）。
     *
     * <p>异常处理：整个遍历包在 try 里，拿不到网卡信息就返回已收集到的部分（可能为空）。
     * 这里刻意不向上抛异常，因为"显示不出本机 IP"不该阻断任何功能。
     *
     * @return 非 null 的 IP 字符串列表，可能为空
     */
    public static List<String> localIpv4Addresses() {
        List<String> result = new ArrayList<>();
        try {
            // Collections.list() 是把 Enumeration 转成 List 的老写法，便于 for-each。
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nif == null || !nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address
                            && !address.isLoopbackAddress()
                            && !address.isLinkLocalAddress()) {
                        String ip = address.getHostAddress();
                        // result 是小列表（一般 1~3 个），contains 线性查找的成本可以忽略。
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
