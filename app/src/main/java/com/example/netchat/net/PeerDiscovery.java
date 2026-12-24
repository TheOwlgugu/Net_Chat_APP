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
 * ===== 局域网设备发现（UDP 广播） =====
 *
 * <p>解决的问题："我怎么知道同一个 Wi-Fi 下还有谁在用这个 App？"
 * 答案是<b>互相喊话</b>：
 * <ol>
 *   <li>起来后监听 UDP 8081，并<b>每 2.5 秒</b>向广播地址喊一次 "hello"（带上我是谁）；</li>
 *   <li>谁听到 hello，就把对方记到自己的在线表里；如果是<b>第一次</b>听到，
 *       还额外单播回一个 "hello_ack" 告诉对方"我也在"；</li>
 *   <li>某台设备<b>超过 8 秒</b>没有更新心跳，就从在线表里删掉（认为它下线了）。</li>
 * </ol>
 *
 * <p><b>为什么"回 ack"能加速发现？</b>
 * 因为广播会丢包，A 发出的 hello 可能正好没到 B；但 B 的 hello 到了 A，
 * A 收到后会回 ack，B 因此也知道 A 存在。双方只要有一方的包送达，就能互相发现。
 * 只对"第一次见到的设备"回 ack，避免 N 台设备之间形成 O(N²) 的报文风暴。
 *
 * <p><b>线程模型（三处）</b>：
 * <ul>
 *   <li>{@code netchat-discovery}：接收线程，阻塞在 {@code receive()} 上；</li>
 *   <li>{@code netchat-discovery-timer}：定时线程，负责发心跳和清理过期设备（daemon）；</li>
 *   <li>主线程：所有 {@link Listener} 回调都 post 到这里，调用方可以直接改 UI。</li>
 * </ul>
 *
 * <p><b>生命周期</b>：由 {@code MainActivity} 在 onStart/onStop 里成对调用
 * {@link #start()} / {@link #stop()}，即"只在首屏可见时扫描"，进聊天页就停，省电。
 */
public final class PeerDiscovery {

    /** 日志标签。 */
    private static final String TAG = "PeerDiscovery";

    /** 心跳间隔：2.5 秒。既不会太吵，也能让新设备在几秒内被看到。 */
    private static final long HELLO_INTERVAL_MS = 2500L;

    /**
     * 设备过期时间：8 秒。
     * <p>取 "3 个心跳周期 + 一点余量"：偶发丢一两个包不会误判离线，
     * 但对方真走了 8 秒内一定能感知到。
     */
    private static final long PEER_TIMEOUT_MS = 8000L;

    /**
     * UDP 接收缓冲区大小。
     * <p>发现报文只有一两百字节，2048 已经非常充裕。
     * 如果报文比这个还大，会被<b>截断</b>（DatagramPacket 不会报错），
     * 所以取大一点比取小一点安全。
     */
    private static final int BUFFER_SIZE = 2048;

    /**
     * 发现事件的回调接口。
     * <p>所有方法都保证在<b>主线程</b>调用，实现方可以直接操作 UI。
     */
    public interface Listener {

        /**
         * UDP socket 已经开始监听。
         *
         * @param localAddresses 本机 IPv4 地址串（多个用 " / " 连接），可能为空串
         */
        void onStarted(String localAddresses);

        /** 看到一台设备（首次出现，或它的名字/IP/端口变化了）。 */
        void onDeviceSeen(PeerDevice device);

        /** 一台设备因心跳超时被移除。 */
        void onDeviceRemoved(String deviceId);

        /** 发现服务出错（端口占用、socket 异常等），此后 running 会变成 false。 */
        void onError(String message);
    }

    /** 本机身份，提供 deviceId 与设备名，用来拼 hello 报文、过滤自己的广播。 */
    private final PeerIdentity identity;

    /** 外部传进来的回调实现（通常是 MainActivity）。 */
    private final Listener listener;

    /** 主线程 Handler：用于把"接收线程/定时线程"里的事件切回主线程。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /**
     * 在线设备表：deviceId → 最近一次看到的快照。
     *
     * <p>用 ConcurrentHashMap 而不是 HashMap，是因为：
     * <ul>
     *   <li>接收线程 put、定时线程遍历删除，天然并发；</li>
     *   <li>它是无锁分段实现，在这种"读多写少"的场景比 synchronized 更轻。</li>
     * </ul>
     */
    private final ConcurrentHashMap<String, PeerDevice> peers = new ConcurrentHashMap<>();

    /**
     * 运行开关。
     * <p>用一个 AtomicBoolean 统一控制"接收循环 / 定时任务 / 回调是否还该发出去"，
     * 比维护多个 boolean 更可靠（{@code getAndSet} 保证 stop 只生效一次）。
     */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 保护 start/stop 的并发，避免两个线程同时启动出两个接收线程。 */
    private final Object lifecycleLock = new Object();

    /**
     * 预编码好的 hello 报文字节。
     * <p>内容在整个生命周期内不变，所以只序列化一次，之后每 2.5 秒直接复用同一份 byte[]，
     * 避免反复做 JSON 序列化 + 字符串转字节。
     */
    private final byte[] helloBytes;

    /** 预编码好的 hello_ack 报文字节（同上）。 */
    private final byte[] helloAckBytes;

    /**
     * 当前 UDP socket。
     * <p>volatile：接收线程写、其它线程读（比如 stop 时关闭它）。
     */
    private volatile DatagramSocket socket;

    /** 心跳/清理用的定时线程池。volatile 原因同上。 */
    private volatile ScheduledExecutorService scheduler;

    /** 接收线程句柄，stop 时要 join 它。 */
    private Thread receiverThread;

    /**
     * 构造即准备好报文，但<b>不会</b>立刻开始监听（要显式调用 {@link #start()}）。
     *
     * @param identity 本机身份
     * @param listener 事件回调（主线程）
     */
    public PeerDiscovery(PeerIdentity identity, Listener listener) {
        this.identity = identity;
        this.listener = listener;
        // UTF-8 是协议约定，接收端也按 UTF-8 解码，避免中文设备名乱码。
        this.helloBytes = buildMessage(Protocol.TYPE_HELLO).getBytes(StandardCharsets.UTF_8);
        this.helloAckBytes = buildMessage(Protocol.TYPE_HELLO_ACK).getBytes(StandardCharsets.UTF_8);
    }

    /** 是否正在运行。"重新扫描"按钮靠它决定"补发一次"还是"整个重启"。 */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 启动发现（幂等：已在运行则直接返回）。
     *
     * <p>只做三件事：置标志、清空在线表、起接收线程。
     * 真正的 socket 绑定在接收线程里做（见 {@link #receiveLoop()}），
     * 这样即使 bind 失败也不会卡住调用方（通常是主线程的 onStart）。
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            running.set(true);
            peers.clear();   // 新一轮扫描从空白开始
            receiverThread = new Thread(this::receiveLoop, "netchat-discovery");
            receiverThread.start();
        }
    }

    /**
     * 停止发现（幂等）。
     *
     * <p>停止的关键技巧是<b>关闭 socket</b>：接收线程正阻塞在
     * {@code receive()} 上，close 会让它立刻抛 SocketException 从而跳出循环。
     * 这比"设置标志位 + 等超时"要快得多。
     *
     * <p>最后 join 接收线程最多 2 秒，确保它退出后再返回，
     * 避免调用方（onStop）返回后还有残留线程继续回调。
     * 注意：调用方可能就在主线程，这 2 秒是<b>同步等待</b>，极端情况下会有轻微卡顿。
     */
    public void stop() {
        Thread thread;
        synchronized (lifecycleLock) {
            // getAndSet(false)：只有"从运行变停止"的那一次才拿到 true，
            // 重复调用 stop 直接走 else 分支，什么也不做。
            if (!running.getAndSet(false)) {
                thread = null;
            } else {
                DatagramSocket currentSocket = socket;
                if (currentSocket != null) {
                    currentSocket.close();   // 唤醒阻塞中的 receive()
                }
                ScheduledExecutorService currentScheduler = scheduler;
                if (currentScheduler != null) {
                    currentScheduler.shutdownNow();
                }
                thread = receiverThread;
            }
        }
        // 不能在"自己 join 自己"的情况下等待（否则必然等满超时），所以先判线程身份
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                // 保持中断标记，让上层知道这次等待被打断了
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 让心跳线程立刻再广播一次 hello（"重新扫描"按钮用）。
     *
     * <p>为什么不直接在调用线程发？因为发送要和定时任务共用同一个 socket，
     * 交给单线程定时池串行执行可以避免并发写同一个 DatagramSocket 的隐患。
     * 池已关闭时会抛 {@link RejectedExecutionException}，说明正在停止，忽略即可。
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

    /**
     * 接收线程主循环：绑定端口 → 启动心跳定时器 → 一直收包。
     *
     * <p>方法内部用了 {@code localSocket} / {@code localScheduler} 两个局部变量，
     * 最后在 finally 里"只有自己仍是当前值时才清空成员变量"——
     * 防止一种竞态：stop 之后又 start 了新实例，旧线程的清理逻辑
     * 把新实例的 socket 给置空了。这种"比对后清理"的写法在生命周期管理里很常见。
     */
    private void receiveLoop() {
        DatagramSocket localSocket = null;
        ScheduledExecutorService localScheduler = null;
        try {
            // 先 new 一个未绑定端口的 socket，再设置选项，最后 bind。
            // 顺序很重要：setReuseAddress 必须在 bind 之前调用才生效。
            localSocket = new DatagramSocket(null);
            localSocket.setReuseAddress(true);    // 允许端口快速重用（App 重启时不报 Address already in use）
            localSocket.setBroadcast(true);       // 允许发送广播包，否则 send 会抛 "Permission denied"
            localSocket.bind(new InetSocketAddress(Protocol.DISCOVERY_PORT));
            // 1 秒超时：receive() 不会永久阻塞，每秒能醒来检查一次 running，
            // 这样 stop 后即使 close 没及时生效也能自己退出。
            localSocket.setSoTimeout(1000);
            socket = localSocket;

            // bind 完成前可能就被 stop 了，这时什么都不该做
            if (!running.get()) {
                return;
            }

            // 把本机 IP 报给界面（"本机 192.168.1.7 · UDP 8081"）
            final String addresses = joinAddresses(NetUtils.localIpv4Addresses());
            mainHandler.post(() -> {
                if (running.get()) {   // 回调前再确认一次，避免"停止后才回调"
                    listener.onStarted(addresses);
                }
            });

            // 定时线程：单线程池 + daemon 线程（进程退出时不会被它拖住）
            localScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "netchat-discovery-timer");
                thread.setDaemon(true);
                return thread;
            });
            scheduler = localScheduler;
            // scheduleWithFixedDelay（而不是 AtFixedRate）：本次任务执行完再等 2.5 秒，
            // 避免某次 GC 卡顿后任务堆积补偿式连发。
            // initialDelay = 0：启动后立刻发一次，让发现尽可能快。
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

            // ---------- 收包主循环 ----------
            byte[] buffer = new byte[BUFFER_SIZE];
            while (running.get()) {
                // 每轮都新建 DatagramPacket：它的 length 会被 receive() 改写成实际长度，
                // 复用同一个对象容易读到上一轮的残留长度，这里选简单安全的写法。
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    localSocket.receive(packet);
                } catch (SocketTimeoutException e) {
                    // 1 秒到了还没收到包 —— 正常现象，回去检查 running 继续等
                    continue;
                } catch (IOException e) {
                    // socket 被 stop() 关闭时会走到这里；如果是主动停止，安静退出
                    if (!running.get()) {
                        break;
                    }
                    throw e;   // 否则是真异常，交给外层统一处理
                }
                if (!running.get()) {
                    break;
                }
                handlePacket(localSocket, packet);
            }
        } catch (BindException e) {
            // 端口被别的 App 占用（最典型：另一个同类 App 或调试中的旧进程）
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
            // 兜底：不让任何意外异常把线程"静默搞死"而界面毫不知情
            if (running.get()) {
                fail("UDP 发现异常：" + e.getMessage());
            } else {
                Log.w(TAG, "discovery loop stopped", e);
            }
        } finally {
            // 只有"成员变量仍指向我自己"时才清空，避免误清后来者的资源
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

    /**
     * 统一失败处理：关掉运行标志，并把错误 post 到主线程。
     * <p>先置 {@code running = false} 是为了让其它循环/定时任务立刻停手，
     * 避免"已经报错了还在继续发心跳"。
     */
    private void fail(String message) {
        running.set(false);
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onError(message);
            }
        });
    }

    /**
     * 向所有广播目标各发一份 hello。
     *
     * <p>逐个目标 try/catch：多网卡环境下某一个网卡不可用（比如 VPN 网卡）
     * 不应该影响其它网卡的发送。
     */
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

    /**
     * 计算要往哪些地址发广播。
     *
     * <p>两类地址一起用：
     * <ol>
     *   <li><b>受限广播</b> {@code 255.255.255.255}：不需要知道子网掩码，
     *       但部分 Android 机型/系统（尤其多网卡、有 VPN 时）会丢弃发往它的包；</li>
     *   <li><b>定向广播</b>（如 {@code 192.168.1.255}）：按每块网卡的
     *       {@code InterfaceAddress.getBroadcast()} 得到，更可靠。</li>
     * </ol>
     * 用 {@link LinkedHashSet} 去重并保持顺序（先受限广播，再各网卡），
     * 最后转成 List 方便遍历。
     */
    private List<InetAddress> broadcastTargets() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
        } catch (IOException ignored) {
            // 继续尝试按网卡计算广播地址。
        }
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                // 跳过不可用、回环、以及没有广播地址的网卡（如移动数据）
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

    /**
     * 处理一个收到的 UDP 包（可能是 hello，也可能是 hello_ack）。
     *
     * <p>处理顺序是一串"守卫条件"，任何一条不满足就直接 return，逐条含义见行内注释。
     * 这种"尽早返回"的写法比层层嵌套 if 更容易读，也避免了一堆缩进。
     *
     * @param currentSocket 用来回 ack 的 socket（复用同一个端口发出去）
     * @param packet        收到的原始数据包
     */
    private void handlePacket(DatagramSocket currentSocket, DatagramPacket packet) {
        // 只取实际收到的长度（getOffset/getLength），不要用整个 buffer，
        // 否则会把上一轮残留的字节也当成报文的一部分。
        String text = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                StandardCharsets.UTF_8);
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (JSONException e) {
            return;   // 不是合法 JSON（可能是别的 App 的广播），直接忽略
        }

        String type = json.optString("type", "");
        boolean isHello = Protocol.TYPE_HELLO.equals(type);
        boolean isAck = Protocol.TYPE_HELLO_ACK.equals(type);
        if (!isHello && !isAck) {
            return;   // 只认这两种类型
        }

        String deviceId = json.optString("deviceId", "");
        // 空 ID 无法归档；等于自己 ID 说明收到了自己发的广播（广播会回环到本机）
        if (deviceId.isEmpty() || identity.deviceId.equals(deviceId)) {
            return;
        }

        // ---------- 字段清洗：对外来数据一律不信任 ----------
        String name = json.optString("name", "").trim();
        if (name.isEmpty()) {
            name = "Android 设备";
        }
        if (name.length() > 40) {
            name = name.substring(0, 40);   // 防止超长名字把界面撑坏
        }
        int wsPort = json.optInt("wsPort", Protocol.WS_PORT);
        if (wsPort <= 0 || wsPort > 65535) {
            wsPort = Protocol.WS_PORT;      // 非法端口回退默认值
        }

        // ---------- 源地址：只信网络层，不信报文里自称的 IP ----------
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
        // put 会返回被覆盖的旧值；只有"没见过"或"端点变了"才通知界面，
        // 单纯心跳（endpoint 没变）不刷新 UI，避免列表每 2.5 秒闪一次。
        PeerDevice previous = peers.put(deviceId, device);
        if (previous == null || !previous.sameEndpoint(device)) {
            mainHandler.post(() -> {
                if (running.get()) {
                    listener.onDeviceSeen(device);
                }
            });
        }
        // 只在第一次见到某台设备时回复 hello_ack，避免每轮心跳都来回重复。
        // 单播回去（用 packet 的源地址 + 源端口），而不是再广播一次。
        if (isHello && previous == null) {
            try {
                currentSocket.send(new DatagramPacket(
                        helloAckBytes, helloAckBytes.length, packet.getAddress(), packet.getPort()));
            } catch (IOException | RuntimeException ignored) {
                // 对方可能已经离线。
            }
        }
    }

    /**
     * 清理超时设备（由定时线程每 2.5 秒调用一次）。
     *
     * <p>这里的 {@code peers.remove(entry.getKey(), device)} 用了 ConcurrentHashMap
     * 的<b>两参数 remove</b>，是一个 CAS 式删除：
     * <ul>
     *   <li>只有当 key 当前映射的值<b>仍然等于</b> {@code device} 时才删除并返回 true；</li>
     *   <li>如果这期间设备又发来心跳（值被替换成新对象），删除会失败 → 不误删活跃设备。</li>
     * </ul>
     * 这一行是整份代码里最精巧的地方，用无锁的方式解决了"判断过期 + 删除"的原子性问题。
     */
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

    /**
     * 构造 hello / hello_ack 报文并序列化成字符串。
     *
     * <p>字段说明（接收方按同样的名字解析）：
     * <pre>
     * { "type":"hello", "version":1, "deviceId":"...", "name":"Xiaomi 14", "wsPort":8081 }
     * </pre>
     * 注意 {@code wsPort} 这里写死成 {@link Protocol#WS_PORT}，
     * 所以"通知对方来哪个端口连我"这件事目前是常量而非动态能力。
     */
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

    /**
     * 把多个 IP 拼成一个可展示的字符串，例如 {@code "192.168.1.7 / 192.168.43.1"}。
     * <p>手机同时连 Wi-Fi 又开热点时会有多个地址，一起显示方便排查问题。
     *
     * @return 空列表时返回空串（界面据此显示"未找到局域网地址"）
     */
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
