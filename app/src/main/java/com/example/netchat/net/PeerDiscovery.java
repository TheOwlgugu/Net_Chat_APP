package com.example.netchat.net;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.netchat.model.PeerDevice;
import com.example.netchat.util.NetUtils;
import com.example.netchat.util.PeerIdentity;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 局域网设备发现：
 * 1. 监听 UDP 8081；
 * 2. 每 2.5 秒向广播地址发送 hello；
 * 3. 收到新的 hello 后单播回 hello_ack；
 * 4. 超过 8 秒没有心跳的设备从列表移除。
 *
 * 所有回调都通过主线程 Handler 发出，可以直接更新界面。
 */
public final class PeerDiscovery {
    private static final String TAG = "PeerDiscovery";
    private static final long HELLO_INTERVAL_MS = 2500L;
    private static final long PEER_TIMEOUT_MS = 8000L;
    private static final int BUFFER_SIZE = 2048;

    public interface Listener {
        void onStarted(String localAddresses);

        void onDeviceSeen(PeerDevice device);

        void onDeviceRemoved(String deviceId);

        void onError(String message);
    }

    private final PeerIdentity identity;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<String, PeerDevice> peers = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Object lifecycleLock = new Object();
    private final byte[] helloBytes;
    private final byte[] helloAckBytes;

    private volatile DatagramSocket socket;
    private volatile ScheduledExecutorService scheduler;
    private Thread receiverThread;

    public PeerDiscovery(PeerIdentity identity, Listener listener) {
        this.identity = identity;
        this.listener = listener;
        this.helloBytes = buildMessage(Protocol.TYPE_HELLO).getBytes(StandardCharsets.UTF_8);
        this.helloAckBytes = buildMessage(Protocol.TYPE_HELLO_ACK).getBytes(StandardCharsets.UTF_8);
    }

    public boolean isRunning() {
        return running.get();
    }

    public void start() {
        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            running.set(true);
            peers.clear();
            receiverThread = new Thread(this::receiveLoop, "netchat-discovery");
            receiverThread.start();
        }
    }

    public void stop() {
        Thread thread;
        synchronized (lifecycleLock) {
            if (!running.getAndSet(false)) {
                thread = null;
            } else {
                DatagramSocket currentSocket = socket;
                if (currentSocket != null) {
                    currentSocket.close();
                }
                ScheduledExecutorService currentScheduler = scheduler;
                if (currentScheduler != null) {
                    currentScheduler.shutdownNow();
                }
                thread = receiverThread;
            }
        }
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 让心跳线程立刻再广播一次 hello。
     */
    public void broadcastNow() {
        ScheduledExecutorService currentScheduler = scheduler;
        if (currentScheduler == null || !running.get()) {
            return;
        }
        try {
            currentScheduler.execute(() -> {
                DatagramSocket currentSocket = socket;
                if (currentSocket != null) {
                    sendHello(currentSocket);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // 正在停止，忽略即可。
        }
    }

    private void receiveLoop() {
        DatagramSocket localSocket = null;
        ScheduledExecutorService localScheduler = null;
        try {
            localSocket = new DatagramSocket(null);
            localSocket.setReuseAddress(true);
            localSocket.setBroadcast(true);
            localSocket.bind(new InetSocketAddress(Protocol.DISCOVERY_PORT));
            localSocket.setSoTimeout(1000);
            socket = localSocket;

            if (!running.get()) {
                return;
            }

            final String addresses = joinAddresses(NetUtils.localIpv4Addresses());
            mainHandler.post(() -> {
                if (running.get()) {
                    listener.onStarted(addresses);
                }
            });

            localScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "netchat-discovery-timer");
                thread.setDaemon(true);
                return thread;
            });
            scheduler = localScheduler;
            localScheduler.scheduleWithFixedDelay(() -> {
                if (!running.get()) {
                    return;
                }
                DatagramSocket currentSocket = socket;
                if (currentSocket != null) {
                    sendHello(currentSocket);
                }
                cleanupExpiredPeers();
            }, 0, HELLO_INTERVAL_MS, TimeUnit.MILLISECONDS);

            byte[] buffer = new byte[BUFFER_SIZE];
            while (running.get()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    localSocket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                } catch (IOException e) {
                    if (!running.get()) {
                        break;
                    }
                    throw e;
                }
                if (!running.get()) {
                    break;
                }
                handlePacket(localSocket, packet);
            }
        } catch (BindException e) {
            if (running.get()) {
                fail("UDP 端口 " + Protocol.DISCOVERY_PORT + " 已被占用");
            }
        } catch (SocketException e) {
            if (running.get()) {
                fail("UDP 发现启动失败：" + e.getMessage());
            }
        } catch (IOException e) {
            if (running.get()) {
                fail("UDP 发现中断：" + e.getMessage());
            }
        } catch (RuntimeException e) {
            if (running.get()) {
                fail("UDP 发现异常：" + e.getMessage());
            } else {
                Log.w(TAG, "discovery loop stopped", e);
            }
        } finally {
            if (socket == localSocket) {
                socket = null;
            }
            if (scheduler == localScheduler) {
                scheduler = null;
            }
            if (localSocket != null) {
                localSocket.close();
            }
            if (localScheduler != null) {
                localScheduler.shutdownNow();
            }
        }
    }

    private void fail(String message) {
        running.set(false);
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onError(message);
            }
        });
    }

    private void sendHello(DatagramSocket currentSocket) {
        if (currentSocket == null || currentSocket.isClosed()) {
            return;
        }
        for (InetAddress target : broadcastTargets()) {
            try {
                currentSocket.send(new DatagramPacket(
                        helloBytes, helloBytes.length, target, Protocol.DISCOVERY_PORT));
            } catch (IOException | RuntimeException ignored) {
                // 某一个网卡发送失败不影响其他网卡。
            }
        }
    }

    private List<InetAddress> broadcastTargets() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
        } catch (IOException ignored) {
            // 继续尝试按网卡计算广播地址。
        }
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nif == null || !nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : nif.getInterfaceAddresses()) {
                    if (interfaceAddress != null && interfaceAddress.getBroadcast() != null) {
                        targets.add(interfaceAddress.getBroadcast());
                    }
                }
            }
        } catch (SocketException | RuntimeException ignored) {
            // 至少还有 255.255.255.255。
        }
        return new ArrayList<>(targets);
    }

    private void handlePacket(DatagramSocket currentSocket, DatagramPacket packet) {
        String text = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                StandardCharsets.UTF_8);
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (JSONException e) {
            return;
        }

        String type = json.optString("type", "");
        boolean isHello = Protocol.TYPE_HELLO.equals(type);
        boolean isAck = Protocol.TYPE_HELLO_ACK.equals(type);
        if (!isHello && !isAck) {
            return;
        }

        String deviceId = json.optString("deviceId", "");
        if (deviceId.isEmpty() || identity.deviceId.equals(deviceId)) {
            return;
        }

        String name = json.optString("name", "").trim();
        if (name.isEmpty()) {
            name = "Android 设备";
        }
        if (name.length() > 40) {
            name = name.substring(0, 40);
        }
        int wsPort = json.optInt("wsPort", Protocol.WS_PORT);
        if (wsPort <= 0 || wsPort > 65535) {
            wsPort = Protocol.WS_PORT;
        }

        InetAddress source = packet.getAddress();
        if (source == null) {
            return;
        }
        String host = source.getHostAddress();
        if (host == null || host.isEmpty()) {
            return;
        }

        PeerDevice device = new PeerDevice(deviceId, name, host, wsPort,
                System.currentTimeMillis());
        PeerDevice previous = peers.put(deviceId, device);
        if (previous == null || !previous.sameEndpoint(device)) {
            mainHandler.post(() -> {
                if (running.get()) {
                    listener.onDeviceSeen(device);
                }
            });
        }
        // 只在第一次见到某台设备时回复 hello_ack，避免每轮心跳都来回重复。
        if (isHello && previous == null) {
            try {
                currentSocket.send(new DatagramPacket(
                        helloAckBytes, helloAckBytes.length, packet.getAddress(), packet.getPort()));
            } catch (IOException | RuntimeException ignored) {
                // 对方可能已经离线。
            }
        }
    }

    private void cleanupExpiredPeers() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, PeerDevice> entry : peers.entrySet()) {
            PeerDevice device = entry.getValue();
            if (now - device.lastSeen > PEER_TIMEOUT_MS
                    && peers.remove(entry.getKey(), device)) {
                final String deviceId = device.deviceId;
                mainHandler.post(() -> {
                    if (running.get()) {
                        listener.onDeviceRemoved(deviceId);
                    }
                });
            }
        }
    }

    private String buildMessage(String type) {
        JSONObject json = new JSONObject();
        try {
            json.put("type", type);
            json.put("version", Protocol.VERSION);
            json.put("deviceId", identity.deviceId);
            json.put("name", identity.name);
            json.put("wsPort", Protocol.WS_PORT);
        } catch (JSONException ignored) {
            // 这些键和值都是固定类型，不会发生。
        }
        return json.toString();
    }

    private static String joinAddresses(List<String> addresses) {
        if (addresses == null || addresses.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < addresses.size(); i++) {
            if (i > 0) {
                builder.append(" / ");
            }
            builder.append(addresses.get(i));
        }
        return builder.toString();
    }
}
