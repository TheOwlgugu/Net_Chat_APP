package com.example.netchat.net;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.netchat.data.ChatDbHelper;
import com.example.netchat.model.ChatMessage;
import com.example.netchat.model.PeerDevice;
import com.example.netchat.util.PeerIdentity;

import org.java_websocket.WebSocket;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ===== 聊天核心管理类（整个 App 的"大脑"） =====
 *
 * <p>它把四件事收拢在同一个地方，避免状态散落在各个 Activity 里：
 * <ol>
 *   <li><b>连接</b>：持有常驻的 {@link ChatServer}（8081/TCP），并在需要时创建 {@link ChatClient}；</li>
 *   <li><b>状态机</b>：用三个字段表达"空闲 / 我在申请 / 别人在申请我 / 会话中"；</li>
 *   <li><b>协议</b>：解析收到的 JSON，构造要发出去的 JSON；</li>
 *   <li><b>持久化</b>：每条消息收发时都往 SQLite 写一份。</li>
 * </ol>
 *
 * <p><b>为什么要做成进程级单例？</b>
 * 因为"当前会话"这种状态必须活得比 Activity 久——用户从首屏跳到聊天页、
 * 旋转屏幕、甚至短暂切到后台，连接都不能断。Activity 只是它的"观察者"。
 *
 * <h3>状态机（本类的核心，务必先理解这段）</h3>
 * <pre>
 *             requestChat()                 chat_accept / acceptIncoming()
 *   空闲 ───────────────────► 我正在申请 ──────────────────────────► 会话中
 *    ▲  ◄───────────────────   （20s 超时/被拒/正忙/连不上）          │
 *    │                                                                │
 *    │  收到 chat_request                                             │ bye / 断开 / endChat()
 *    │        ▼                                                       ▼
 *    └──── 别人在申请我  ◄──── 60s 未处理自动 reject                 空闲
 * </pre>
 *
 * <p>"空闲"= 三个字段全为 null；{@link #isBusy()} 就是"不空闲"。
 * 这也是本项目<b>只支持一对一</b>的实现位置：三个字段都是单值，天然只能放一个。
 *
 * <h3>线程模型</h3>
 * <table border="1">
 *   <tr><th>线程</th><th>入口</th><th>说明</th></tr>
 *   <tr><td>WS IO 线程</td><td>{@link #handleIncoming}、{@link #onSocketClosed} 等</td>
 *       <td>网络回调都在这里，所以状态字段声明为 volatile</td></tr>
 *   <tr><td>{@code ioExecutor}（单线程池）</td><td>{@link #start}、{@link #loadMessages}、{@link #runOnIo}</td>
 *       <td>端口绑定、SQLite 读写、图片压缩，全部避免占用主线程</td></tr>
 *   <tr><td>主线程</td><td>9 个 {@code notifyXxx} 方法</td>
 *       <td>所有 UI 回调都 post 到主线程，界面代码不用自己切线程</td></tr>
 * </table>
 */
public final class ChatManager {

    /** 日志标签。 */
    private static final String TAG = "ChatManager";

    /**
     * 主叫方等待对方应答的时限：20 秒。
     * <p>取 20 秒的理由：握手 + 网络往返通常 1 秒内完成，
     * 给 20 秒足够覆盖"对方手机卡顿 / 刚切到前台"的情况，
     * 又不至于让用户盯着"正在发起请求"太久。
     */
    private static final long OUTGOING_TIMEOUT_MS = 20000L;

    /**
     * 被叫方处理申请的时限：60 秒。
     * <p>这个等待的是<b>人的操作</b>（看到弹窗、犹豫、点按钮），所以要给足。
     * 超时后自动回 reject，防止一条挂起的申请把状态机永久占住。
     */
    private static final long INCOMING_TIMEOUT_MS = 60000L;

    /**
     * 网络事件回调接口（观察者模式）。
     *
     * <p><b>约定：所有方法都在主线程被调用</b>，实现方可以直接操作 UI，不需要 runOnUiThread。
     * 实现方必须在 onStart/onStop 里成对 {@link #addListener} / {@link #removeListener}，
     * 否则会因为单例长期持有 Activity 而造成内存泄漏。
     */
    public interface Listener {

        /** WebSocket 服务端启动成功（8081/TCP 已开始监听）。 */
        void onServerStarted();

        /** 服务端启动失败，通常是端口被占用。 */
        void onServerError(String message);

        /** 收到别人的聊天申请，需要弹窗询问用户。 */
        void onIncomingRequest(PendingRequest request);

        /** 会话建立成功（我同意了你，或你同意了我），可以跳转聊天页了。 */
        void onChatEstablished(PeerDevice peer);

        /** 对方拒绝，或对方正忙。 */
        void onRequestRejected(String message);

        /** 申请失败：超时、连不上、连接断开、对方取消。 */
        void onRequestFailed(String message);

        /** 收到对方发来的一条消息（文本或图片），已落库。 */
        void onMessageReceived(ChatMessage message);

        /** 会话中连接断开（网络问题 / 对端退出 / 收到 bye）。 */
        void onPeerDisconnected(String peerId);

        /** 我自己主动结束了会话。 */
        void onChatEnded(String peerId);
    }

    /**
     * 异步读取历史消息的回调。
     * <p>单独定义一个接口而不是用 {@code Consumer}，是为了语义明确（onLoaded 比 accept 更可读）。
     */
    public interface LoadCallback {
        void onLoaded(List<ChatMessage> messages);
    }

    /** 单例引用（volatile 保证双重检查锁下的可见性）。 */
    private static volatile ChatManager instance;

    /**
     * Application Context。
     * <p>持有它而不是 Activity，是因为这个单例活得和进程一样久。
     * 目前只在构造时用了一次，保留字段是为了将来需要 Context 的功能（如通知）时不必改结构。
     */
    private final Context appContext;

    /** 本机身份（deviceId / 设备名），构造报文时用。 */
    private final PeerIdentity identity;

    /** 主线程 Handler，所有 UI 回调的中转站。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /**
     * 单线程 IO 池。
     * <p>为什么是<b>单线程</b>：SQLite 写、端口绑定这些操作彼此之间有顺序要求
     * （先建表再写、先 start 再 connect），单线程天然串行，省掉了所有同步代码。
     */
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    /**
     * 监听器列表。
     * <p>用 {@link CopyOnWriteArrayList} 的原因：遍历通知（扇出）非常频繁，
     * 而增删只在 Activity 生命周期切换时发生。这种"读多写少"的场景下，
     * 写时复制能让遍历完全无锁，也不会因为遍历中途被 remove 而抛 ConcurrentModificationException。
     */
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    /** 聊天记录数据库。 */
    private final ChatDbHelper db;

    /** 常驻的 WebSocket 服务端（可能为 null：还没启动完成或启动失败）。 */
    private volatile ChatServer server;

    /**
     * 服务端是否已（尝试）启动。
     * <p>作用有二：① 让 {@link #start()} 幂等；② 启动失败时被重置为 false，
     * 允许后续再次尝试（例如用户重进页面）。
     */
    private volatile boolean started;

    /** 当前会话。非 null 即"会话中"。 */
    private volatile ChatSession activeSession;

    /** 别人正在申请我（等我点同意/拒绝）。 */
    private volatile PendingRequest incomingPending;

    /** 我正在申请别人（等对方应答）。 */
    private volatile PendingRequest outgoingPending;

    /** 被叫方超时任务的句柄，用于在用户及时操作后取消它。 */
    private volatile Runnable incomingTimeout;

    /** 主叫方超时任务的句柄，同上。 */
    private volatile Runnable outgoingTimeout;

    /**
     * 私有构造：单例模式，外部只能通过 {@link #get(Context)} 获取。
     * <p>构造时把需要的三样东西准备好：Context、身份、数据库。
     */
    private ChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.identity = PeerIdentity.load(context);
        this.db = ChatDbHelper.get(context);
    }

    /**
     * 获取单例（懒加载 + 双重检查锁）。
     * <p>第一次调用发生在 {@code NetChatApp.onCreate()}，此时就完成了 identity 与 db 的初始化。
     *
     * @param context 任意 Context，内部会转成 ApplicationContext
     */
    public static ChatManager get(Context context) {
        if (instance == null) {                       // 快路径：已创建则无锁返回
            synchronized (ChatManager.class) {
                if (instance == null) {
                    instance = new ChatManager(context);
                }
            }
        }
        return instance;
    }

    /**
     * 启动 WebSocket 服务端（幂等）。
     *
     * <p>几个关键设计：
     * <ul>
     *   <li>方法本身 {@code synchronized}，配合 {@code started} 标志，多线程重复调用只会生效一次；</li>
     *   <li><b>真正的 start() 丢进 ioExecutor</b>：端口绑定是阻塞操作，
     *       在 Application.onCreate / Activity.onCreate 的主线程里做会拖慢启动；</li>
     *   <li>失败时把 {@code started} 复位成 false，并把错误 post 给 UI，
     *       这样以后还有机会重试。</li>
     * </ul>
     */
    public synchronized void start() {
        if (started) {
            return;
        }
        // 先置 true 再提交任务：防止并发调用时提交出两个 server
        started = true;
        ioExecutor.execute(() -> {
            try {
                ChatServer newServer = new ChatServer(this);
                newServer.setReuseAddr(true);   // 端口复用，避免快速重启时 Address already in use
                newServer.start();              // 非阻塞：内部会起自己的 IO 线程，成功与否走 onStart/onError
                server = newServer;
            } catch (Exception e) {
                started = false;                // 复位，允许重试
                final String message = "聊天服务启动失败：" + e.getMessage();
                post(() -> notifyServerError(message));
            }
        });
    }

    /**
     * 注册监听器。
     * <p>用 {@code addIfAbsent} 而不是 {@code add}：同一个 Activity 重复调用 onStart
     * （比如从聊天页返回）时不会重复注册，避免同一条消息被处理两次。
     */
    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    /** 注销监听器。必须与 addListener 成对调用，否则会泄漏 Activity。 */
    public void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    /**
     * 把一个任务丢到 IO 线程池执行。
     * <p>目前唯一的调用方是 {@code ChatActivity.onImagePicked()}（图片压缩），
     * 开放成 public 是让 UI 层有地方做"必须离开主线程"的活。
     */
    public void runOnIo(Runnable runnable) {
        ioExecutor.execute(runnable);
    }

    /**
     * 是否"忙"——即不处于空闲态。
     *
     * <p><b>这是本项目"一对一"约束的唯一实现点</b>：
     * 会话中 / 我在申请 / 别人在申请我，任意一种都算忙。
     * 首屏点设备前会先查它；收到别人的申请时也会查它（忙则回 chat_busy）。
     *
     * <p>要支持多会话，就得把这三个单值字段改成集合，并重新定义这里。
     */
    public boolean isBusy() {
        return activeSession != null || incomingPending != null || outgoingPending != null;
    }

    /** 取当前会话（可能为 null）。目前没有调用方，留作扩展接口。 */
    public ChatSession getActiveSession() {
        return activeSession;
    }

    /**
     * 取"别人正在申请我"的请求。
     * <p>首屏在 onStart 里用它实现"补弹窗"：用户按 Home 期间来的申请，
     * 回到前台时还能看到弹窗，而不是凭空消失。
     */
    public PendingRequest getIncomingPending() {
        return incomingPending;
    }

    /**
     * 发起聊天申请（主叫方入口）。
     *
     * <p>完整流程：
     * <ol>
     *   <li>前置检查：已和同一个人聊着 → 直接跳转聊天页；和别人聊着 → 拒绝；
     *       已有待处理申请 → 拒绝；</li>
     *   <li>生成 reqId，登记 {@code outgoingPending}（此刻 socket 还是 null）；</li>
     *   <li>挂 20 秒超时；</li>
     *   <li>创建并 connect 客户端；<b>真正的 chat_request 是在 onOpen 里发的</b>
     *       （见 {@link #onClientOpened}），因为要等连接真的通了才有意义；</li>
     *   <li>如果 connect 同步抛异常（地址非法等），回滚状态并提示。</li>
     * </ol>
     *
     * <p>注意所有失败提示都通过 {@code post(...)} 走主线程，保持回调线程一致。
     *
     * @param peer 目标设备
     */
    public void requestChat(PeerDevice peer) {
        if (peer == null) {
            return;
        }
        // ---- 情况一：已经在会话中 ----
        if (activeSession != null) {
            if (activeSession.peer.deviceId.equals(peer.deviceId)) {
                // 点的就是当前正在聊的那个人 → 直接把界面带过去（幂等，体验更好）
                post(() -> notifyChatEstablished(activeSession.peer));
            } else {
                post(() -> notifyRequestFailed("请先结束当前聊天"));
            }
            return;
        }
        // ---- 情况二：还有未完成的申请 ----
        if (incomingPending != null || outgoingPending != null) {
            post(() -> notifyRequestFailed("已有待处理的聊天请求"));
            return;
        }

        // ---- 情况三：真正开始申请 ----
        String reqId = UUID.randomUUID().toString();
        // 先把请求登记下来（socket 传 null），再建连接：
        // 这样 ChatClient.onOpen 回调发生时，一定能从 outgoingPending 找到上下文。
        PendingRequest request = new PendingRequest(reqId, peer, null, false);
        ChatClient client = new ChatClient(peer, reqId, this);
        request.socket = client;
        outgoingPending = request;
        scheduleOutgoingTimeout(request);
        try {
            // Java-WebSocket 的 connect() 是异步握手（内部起线程），不会阻塞调用线程；
            // 若改成 connectBlocking() 则必须挪到 ioExecutor，否则会 ANR。
            client.connect();
        } catch (Exception e) {
            // 只有"同步抛出"的异常（如 URL 非法）才会走到这里。
            // 判断当前 pending 是否还是自己，避免误清掉别人的请求。
            if (outgoingPending == request) {
                outgoingPending = null;
                cancelOutgoingTimeout();
            }
            post(() -> notifyRequestFailed("无法连接到对方：" + e.getMessage()));
        }
    }

    /**
     * 同意别人的申请（被叫方入口）。
     *
     * <p>注意：<b>不新建连接</b>，直接复用对方发起请求时建立的那条连接，
     * 把它升格成 {@code activeSession}。这就是"一条会话 = 一条 TCP 连接"的由来。
     *
     * <p>顺序很重要：先清 pending 并取消超时，再发 accept——
     * 否则万一 accept 发送后立刻超时任务触发，状态会被重复清理。
     */
    public void acceptIncoming() {
        PendingRequest request = incomingPending;
        if (request == null) {
            return;   // 可能已经超时自动拒绝了
        }
        incomingPending = null;
        cancelIncomingTimeout();
        PeerDevice peer = request.peer;
        sendJson(request.socket, buildAccept(request.reqId));
        activeSession = new ChatSession(peer, request.socket);
        post(() -> notifyChatEstablished(peer));
    }

    /**
     * 拒绝别人的申请。
     * <p>发 reject 之后<b>主动关闭连接</b>：这条连接已经没用了，
     * 留着不关会让对方一直以为是"连接可用但会话没建立"的暧昧状态。
     */
    public void rejectIncoming() {
        PendingRequest request = incomingPending;
        if (request == null) {
            return;
        }
        incomingPending = null;
        cancelIncomingTimeout();
        sendJson(request.socket, buildReject(request.reqId));
        closeSocket(request.socket);
    }

    /**
     * 发送文本消息。
     *
     * <p>注意与 UI 的分工：{@code ChatActivity} 已经<b>先把气泡加到列表</b>了（乐观更新），
     * 所以这里只负责"落库 + 发网络"，并且<b>不会</b>回调 onMessageReceived
     * （那是收消息才走的路径），因此不会出现重复气泡。
     *
     * @param text 已经 trim 过的非空文本
     */
    public void sendText(String text) {
        ChatSession session = activeSession;
        // 双保险：会话不存在、内容为空都不发
        if (session == null || text == null || text.trim().isEmpty()) {
            return;
        }
        long timestamp = System.currentTimeMillis();
        ChatMessage message = new ChatMessage(0, session.peer.deviceId, true,
                Protocol.TYPE_TEXT, text, timestamp);
        persist(message);                                       // 先落库，保证历史记录不丢
        sendJson(session.socket, buildTextMessage(text, timestamp));
    }

    /**
     * 发送图片消息。
     *
     * <p>这里的 {@code base64} 是 {@code ImageUtils.compressToBase64()} 的产物
     * （已压到最长边 1280、约 380KB 以内），整段字符串会塞进 JSON 的 data 字段，
     * 所以单帧可能有 500KB 左右。
     *
     * @param base64 JPEG 的 Base64 文本（无换行）
     */
    public void sendImage(String base64) {
        ChatSession session = activeSession;
        if (session == null || base64 == null || base64.isEmpty()) {
            return;
        }
        long timestamp = System.currentTimeMillis();
        ChatMessage message = new ChatMessage(0, session.peer.deviceId, true,
                Protocol.TYPE_IMAGE, base64, timestamp);
        persist(message);
        sendJson(session.socket, buildImageMessage(base64, timestamp));
    }

    /**
     * 主动结束会话。
     *
     * <p>三件事按序做：发 bye 通知对端 → 清空会话状态 → 关闭连接 → 回调 UI。
     * 先发 bye 再关连接，是给对方一个"礼貌结束"的信号；
     * 即便 bye 丢了，对方也会因为随后 TCP 断开而走 onSocketClosed，结果一致。
     *
     * <p>注意它<b>不清理</b> incomingPending/outgoingPending——因为按状态机，
     * 会话中这两者本来就是 null。
     */
    public void endChat() {
        ChatSession session = activeSession;
        if (session == null) {
            return;   // 已经被对端断开或已经结束，无需重复处理
        }
        final String peerId = session.peer.deviceId;
        sendJson(session.socket, buildBye());
        activeSession = null;
        closeSocket(session.socket);
        post(() -> notifyChatEnded(peerId));
    }

    /**
     * 异步读取某个会话的历史消息。
     *
     * <p>两段式线程切换：查库在 ioExecutor 上（不能占主线程），
     * 回调在主线程上（调用方要直接刷 Adapter）。
     *
     * @param peerId   对方 deviceId
     * @param callback 结果回调（主线程）
     */
    public void loadMessages(String peerId, LoadCallback callback) {
        ioExecutor.execute(() -> {
            List<ChatMessage> messages = db.load(peerId);
            mainHandler.post(() -> callback.onLoaded(messages));
        });
    }

    // ==================== 网络事件入口（由 ChatServer / ChatClient 调用，运行在 WS 线程） ====================

    /** 服务端启动成功 → 切主线程通知。 */
    public void onServerStarted() {
        post(this::notifyServerStarted);
    }

    /**
     * 主叫方的连接握手成功 → 发出 chat_request。
     *
     * <p>这里做了三重校验，任一不满足就<b>直接关掉这条连接</b>：
     * <ol>
     *   <li>{@code outgoingPending != null}：请求还在等（可能已被超时清理）；</li>
     *   <li>{@code reqId} 一致：是这一次申请的连接，不是残留的旧连接；</li>
     *   <li>{@code socket} 是同一个对象：防止"旧 ChatClient 的回调晚到"。
     *       这是引用比较，比任何字段比较都可靠。</li>
     * </ol>
     * 校验通过才真正发出申请报文。
     */
    public void onClientOpened(WebSocket client, PeerDevice peer, String reqId) {
        PendingRequest request = outgoingPending;
        if (request == null || !request.reqId.equals(reqId) || request.socket != client) {
            closeSocket(client);
            return;
        }
        sendJson(client, buildRequest(peer, reqId));
    }

    /**
     * 收到任意一条报文的总入口（服务端连接与客户端连接<b>共用</b>这一条路径）。
     *
     * <p>先解析 JSON，再按 {@code type} 分发给 5 个处理方法。
     * 解析失败、类型未知都<b>静默丢弃</b>——局域网里可能有别的程序往 8081 发数据，
     * 不能因为一条脏报文就让整个连接崩掉。
     *
     * <p>注意：这里不校验 version，也不校验 from 是否是"已知设备"，
     * 真正的业务校验在各个 handleXxx 里按需做。
     */
    public void handleIncoming(WebSocket conn, String payload) {
        JSONObject json;
        try {
            json = new JSONObject(payload);
        } catch (JSONException e) {
            return;
        }
        String type = json.optString(Protocol.KEY_TYPE, "");
        switch (type) {
            case Protocol.TYPE_CHAT_REQUEST:
                handleRequest(conn, json);
                break;
            case Protocol.TYPE_CHAT_ACCEPT:
                handleAccept(conn, json);
                break;
            case Protocol.TYPE_CHAT_REJECT:
            case Protocol.TYPE_CHAT_BUSY:
                // reject 与 busy 处理逻辑相同，只有提示文案不同，用第三个参数区分
                handleReject(conn, json, Protocol.TYPE_CHAT_BUSY.equals(type));
                break;
            case Protocol.TYPE_TEXT:
            case Protocol.TYPE_IMAGE:
                // 文本与图片共用一条处理链，区别只在取哪个字段
                handleMessage(conn, type, json);
                break;
            case Protocol.TYPE_BYE:
                handleBye(conn);
                break;
            default:
                break;   // 未知类型：忽略，为将来扩展留出兼容空间
        }
    }

    /**
     * 任意连接关闭时的统一善后。
     *
     * <p>关键在于"按连接身份判断它当时扮演什么角色"，同一个回调要分三种情况处理：
     * <ol>
     *   <li>是当前会话的连接 → 会话断开，通知 UI 退出聊天页；</li>
     *   <li>是我正在申请的连接 → 申请失败（对方掉线/拒绝后关连接）；</li>
     *   <li>是别人申请我的连接 → 对方撤销了申请。</li>
     * </ol>
     * 用 {@code socket == conn} 的引用比较来确认归属，而不是靠 peerId 猜。
     *
     * <p>注意每个分支处理完都 {@code return}，避免一条连接被"重复善后"两次
     * （比如既当成会话断开、又当成申请失败）。
     */
    public void onSocketClosed(WebSocket conn) {
        ChatSession session = activeSession;
        if (session != null && session.socket == conn) {
            activeSession = null;
            final String peerId = session.peer.deviceId;
            post(() -> notifyPeerDisconnected(peerId));
            return;
        }
        PendingRequest out = outgoingPending;
        if (out != null && out.socket == conn) {
            outgoingPending = null;
            cancelOutgoingTimeout();
            post(() -> notifyRequestFailed("连接已断开"));
            return;
        }
        PendingRequest in = incomingPending;
        if (in != null && in.socket == conn) {
            incomingPending = null;
            cancelIncomingTimeout();
            post(() -> notifyRequestFailed("对方已取消请求"));
        }
    }

    /**
     * 连接级错误。
     *
     * <p>WebSocket 协议里"出错"之后通常还会紧跟一个 onClose，
     * 所以这里只记日志并<b>复用</b> onSocketClosed 的清理逻辑。
     * 清理逻辑本身是"按引用匹配 + 置空"，因此重复调用是安全的（第二次什么都不匹配）。
     */
    public void onSocketError(WebSocket conn, Exception ex) {
        Log.w(TAG, "socket error: " + ex.getMessage());
        onSocketClosed(conn);
    }

    // ==================== 内部处理（协议语义层） ====================

    /**
     * 处理别人发来的聊天申请（被叫方视角）。
     *
     * <p>校验顺序与对应处理：
     * <ol>
     *   <li>reqId 为空 → 无法应答，丢弃；</li>
     *   <li>我已有会话/正在申请/已有待处理申请 → 回 {@code chat_busy} 并关闭连接（不排队）；</li>
     *   <li>from 为空或等于自己 → 关闭连接（自己连自己没意义，也可能是伪造）；</li>
     *   <li>通过 → 生成 {@link PendingRequest} 登记为 incomingPending，
     *       挂 60 秒超时，然后弹窗让用户决定。</li>
     * </ol>
     *
     * <p>注意构造 {@code PeerDevice} 时端口用的是常量 {@code Protocol.WS_PORT}
     * 而不是报文里的 wsPort——因为报文里也没有这个字段（chat_request 不带 wsPort）。
     * 对方 IP 取自 TCP 连接的源地址（{@link #remoteHost}），比任何自报字段都可信。
     */
    private void handleRequest(WebSocket conn, JSONObject json) {
        String reqId = json.optString(Protocol.KEY_REQ_ID, "");
        if (reqId.isEmpty()) {
            return;
        }
        // 忙则直接拒绝：本项目不做"申请排队"，先到先得，其它一律 busy
        if (activeSession != null || outgoingPending != null || incomingPending != null) {
            sendJson(conn, buildBusy(reqId));
            closeSocket(conn);
            return;
        }

        String deviceId = json.optString(Protocol.KEY_FROM, "");
        String name = json.optString(Protocol.KEY_NAME, "Android 设备");
        if (deviceId.isEmpty() || identity.deviceId.equals(deviceId)) {
            closeSocket(conn);
            return;
        }
        PeerDevice peer = new PeerDevice(deviceId, name, remoteHost(conn),
                Protocol.WS_PORT, System.currentTimeMillis());
        PendingRequest request = new PendingRequest(reqId, peer, conn, true);
        incomingPending = request;
        scheduleIncomingTimeout(request);
        post(() -> notifyIncomingRequest(request));
    }

    /**
     * 处理对方同意（主叫方视角）：把那条连接升格成正式会话。
     *
     * <p>必须校验 {@code reqId} 与当前 outgoingPending 一致，
     * 否则说明这是一条"迟到的、属于上一次申请的"应答，直接忽略，
     * 避免它把新的申请状态搞乱。
     *
     * <p>这里用的是 {@code handleAccept 收到的 conn} 作为会话连接——
     * 就是我自己创建的那条 ChatClient，前后一致。
     */
    private void handleAccept(WebSocket conn, JSONObject json) {
        PendingRequest request = outgoingPending;
        if (request == null || !request.reqId.equals(json.optString(Protocol.KEY_REQ_ID, ""))) {
            return;
        }
        outgoingPending = null;
        cancelOutgoingTimeout();
        PeerDevice peer = request.peer;
        activeSession = new ChatSession(peer, conn);
        post(() -> notifyChatEstablished(peer));
    }

    /**
     * 处理拒绝/正忙（主叫方视角）。
     *
     * <p>同样先校验 reqId；随后清状态、关连接、按类型给出不同文案。
     * 这里<b>主动关闭连接</b>：申请失败后这条连接已经没有用途。
     *
     * @param busy true 表示这是 chat_busy（对方忙），false 表示真的被拒绝
     */
    private void handleReject(WebSocket conn, JSONObject json, boolean busy) {
        PendingRequest request = outgoingPending;
        if (request == null || !request.reqId.equals(json.optString(Protocol.KEY_REQ_ID, ""))) {
            return;
        }
        outgoingPending = null;
        cancelOutgoingTimeout();
        final String message = busy ? "对方正忙，请稍后再试" : "对方拒绝了你的聊天请求";
        closeSocket(conn);
        post(() -> notifyRequestRejected(message));
    }

    /**
     * 处理文本/图片消息（收消息路径）。
     *
     * <p>校验链：
     * <ol>
     *   <li>必须有活动会话，且这条连接<b>就是</b>该会话的连接 —— 防止别的连接往会话里灌数据；</li>
     *   <li>{@code from} 不能是自己 —— 理论上不会发生，做防御；</li>
     *   <li>内容非空。</li>
     * </ol>
     *
     * <p>取内容的字段不同：图片取 {@code data}，文本取 {@code content}。
     * 时间戳优先用对方给的 ts，缺失时才用本地时间——这样两端显示的时间一致。
     *
     * <p>落库后再 post 给 UI：<b>保证"界面上看到的"一定已经进了数据库</b>，
     * 不会出现"刷新后消息消失"的现象。
     */
    private void handleMessage(WebSocket conn, String type, JSONObject json) {
        ChatSession session = activeSession;
        if (session == null || session.socket != conn) {
            return;
        }
        if (identity.deviceId.equals(json.optString(Protocol.KEY_FROM, ""))) {
            return;
        }
        String content = Protocol.TYPE_IMAGE.equals(type)
                ? json.optString(Protocol.KEY_DATA, "")
                : json.optString(Protocol.KEY_CONTENT, "");
        if (content.isEmpty()) {
            return;
        }
        long timestamp = json.optLong(Protocol.KEY_TS, System.currentTimeMillis());
        ChatMessage message = new ChatMessage(0, session.peer.deviceId, false,
                type, content, timestamp);
        persist(message);
        post(() -> notifyMessageReceived(message));
    }

    /**
     * 处理对方的 bye（礼貌挂断）。
     *
     * <p>与 onSocketClosed 的区别：bye 是<b>协议层的主动告别</b>，
     * onSocketClosed 是<b>传输层的连接消失</b>。两者最终效果一样（清会话 + 通知 UI），
     * 但 bye 能让我们在关闭连接前先知道原因。
     */
    private void handleBye(WebSocket conn) {
        ChatSession session = activeSession;
        if (session == null || session.socket != conn) {
            return;
        }
        activeSession = null;
        final String peerId = session.peer.deviceId;
        closeSocket(conn);
        post(() -> notifyPeerDisconnected(peerId));
    }

    /**
     * 落库。
     * <p>注意它<b>不在</b> ioExecutor 上执行，而是直接在调用线程（WS IO 线程）里同步写——
     * 因为 WS 线程本来就不是主线程，同步写不会卡界面，还能保证"发出去之前一定已入库"。
     */
    private void persist(ChatMessage message) {
        db.insert(message.peerId, message.fromMe, message.type, message.content, message.timestamp);
    }

    /**
     * 给主叫方挂 20 秒超时。
     *
     * <p>写法要点：把 Runnable 存进字段，这样用户及时得到应答时可以
     * {@link #cancelOutgoingTimeout()} 把它移除。
     * 任务执行时会<b>再检查一次</b> {@code outgoingPending == request}：
     * 如果期间请求已经完成/被替换，就什么都不做（防止误伤新请求）。
     */
    private void scheduleOutgoingTimeout(PendingRequest request) {
        cancelOutgoingTimeout();   // 先清旧任务，保证同一时刻只有一个
        Runnable runnable = () -> {
            PendingRequest current = outgoingPending;
            if (current == request) {
                outgoingPending = null;
                closeSocket(current.socket);
                post(() -> notifyRequestFailed("对方未响应"));
            }
        };
        outgoingTimeout = runnable;
        mainHandler.postDelayed(runnable, OUTGOING_TIMEOUT_MS);
    }

    /** 取消主叫方超时任务（用户得到应答、连接断开时调用）。 */
    private void cancelOutgoingTimeout() {
        if (outgoingTimeout != null) {
            mainHandler.removeCallbacks(outgoingTimeout);
            outgoingTimeout = null;
        }
    }

    /**
     * 给被叫方挂 60 秒超时。
     *
     * <p>超时后的动作是"<b>替我拒绝</b>"：主动发一个 chat_reject 再关连接。
     * 这样对方能立刻知道结果，而不是一直等到它自己的 20 秒超时。
     * 这个"服务端超时兜底"配合弹窗的 setCancelable(false)，
     * 保证了一个申请不会永久卡在状态机里。
     */
    private void scheduleIncomingTimeout(PendingRequest request) {
        cancelIncomingTimeout();
        Runnable runnable = () -> {
            PendingRequest current = incomingPending;
            if (current == request) {
                incomingPending = null;
                sendJson(current.socket, buildReject(current.reqId));
                closeSocket(current.socket);
                post(() -> notifyRequestFailed("请求已超时"));
            }
        };
        incomingTimeout = runnable;
        mainHandler.postDelayed(runnable, INCOMING_TIMEOUT_MS);
    }

    /** 取消被叫方超时任务（用户点了同意/拒绝时调用）。 */
    private void cancelIncomingTimeout() {
        if (incomingTimeout != null) {
            mainHandler.removeCallbacks(incomingTimeout);
            incomingTimeout = null;
        }
    }

    /**
     * 从 WebSocket 连接中取对端 IP。
     * <p>这是<b>服务端视角</b>看到的 TCP 源地址，比报文里自称的地址可信得多。
     * 取不到（连接已关、地址解析失败）时返回 "unknown"，不抛异常。
     */
    private String remoteHost(WebSocket conn) {
        try {
            InetSocketAddress address = conn.getRemoteSocketAddress();
            if (address != null && address.getAddress() != null) {
                return address.getAddress().getHostAddress();
            }
        } catch (Exception ignored) {
            // 保持默认值。
        }
        return "unknown";
    }

    /**
     * 安全地发送一条 JSON 报文。
     *
     * <p>两层保护：连接为空或已关闭 → 直接返回；发送过程中抛异常 → 忽略。
     * 这是网络编程里的典型 TOCTOU 场景（刚检查完 isOpen，下一秒连接就断了）。
     *
     * <p><b>代价（已知问题）</b>：发送失败没有任何反馈，
     * UI 上的消息仍然显示为"已发送"，而对方可能根本没收到。
     * 要解决必须引入 ack 机制（详见项目说明文档第 12 章）。
     */
    private void sendJson(WebSocket socket, JSONObject json) {
        if (socket == null || !socket.isOpen()) {
            return;
        }
        try {
            socket.send(json.toString());
        } catch (Exception ignored) {
            // 连接可能刚好关闭。
        }
    }

    /** 安全关闭连接（对 null 和"已关闭"都幂等，异常吞掉）。 */
    private void closeSocket(WebSocket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (Exception ignored) {
            // 已经关闭。
        }
    }

    // ==================== 报文构造 ====================
    // 统一的套路：base() 先放 version，再逐字段 put。
    // 每个 build 方法对应协议里一种 type，字段清单见 Protocol 类。

    /**
     * 构造 chat_request。
     * <p>{@code peer} 参数目前没用到（协议里不带目标信息——因为连接本身就是指向目标的），
     * 保留它是为了将来扩展（比如带上我的 wsPort）。
     */
    private JSONObject buildRequest(PeerDevice peer, String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_REQUEST);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_NAME, identity.name);
        put(json, Protocol.KEY_REQ_ID, reqId);
        return json;
    }

    /** 构造 chat_accept：只需回带 reqId，对方就能对上号。 */
    private JSONObject buildAccept(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_ACCEPT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        return json;
    }

    /** 构造 chat_reject。reason 只是给人看的说明，对方代码不解析。 */
    private JSONObject buildReject(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_REJECT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        put(json, Protocol.KEY_REASON, "拒绝");
        return json;
    }

    /** 构造 chat_busy：语义上和 reject 平行，只是原因不同。 */
    private JSONObject buildBusy(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_BUSY);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        put(json, Protocol.KEY_REASON, "对方正忙");
        return json;
    }

    /** 构造 bye：挂断通知，不需要 reqId。 */
    private JSONObject buildBye() {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_BYE);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        return json;
    }

    /**
     * 构造 text 消息。
     * <p>每条消息都生成一个随机 msgId——虽然目前<b>没有用上</b>（不做去重、不回执），
     * 但协议里先留着，将来做"消息确认/去重/重发"时不用改协议。
     */
    private JSONObject buildTextMessage(String text, long timestamp) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_TEXT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_MSG_ID, UUID.randomUUID().toString());
        put(json, Protocol.KEY_TS, timestamp);
        put(json, Protocol.KEY_CONTENT, text);
        return json;
    }

    /**
     * 构造 image 消息。
     * <p>mime 固定写 image/jpeg，因为 {@code ImageUtils} 只用 JPEG 压缩；
     * 图片数据放在 data 字段（文本消息放 content），这个区分要在接收端保持同步。
     */
    private JSONObject buildImageMessage(String base64, long timestamp) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_IMAGE);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_MSG_ID, UUID.randomUUID().toString());
        put(json, Protocol.KEY_TS, timestamp);
        put(json, Protocol.KEY_MIME, "image/jpeg");
        put(json, Protocol.KEY_DATA, base64);
        return json;
    }

    /** 所有报文共用的"基底"：目前只有版本号。 */
    private JSONObject base() {
        JSONObject json = new JSONObject();
        put(json, Protocol.KEY_VERSION, Protocol.VERSION);
        return json;
    }

    /**
     * 包一层 put，把 JSONException 吞掉。
     * <p>{@code JSONObject.put(String, Object)} 会抛受检异常，但这里键和值都是固定类型
     * （String / int / long），不可能失败，所以集中处理一次，避免每个 build 方法都写 try。
     */
    private void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (JSONException ignored) {
            // 键和值都是固定类型，不会发生。
        }
    }

    /** 切到主线程执行。所有 notifyXxx 都必须经由它。 */
    private void post(Runnable runnable) {
        mainHandler.post(runnable);
    }

    // ==================== 通知扇出（运行在主线程） ====================
    // 这一段是"把内部状态变化翻译成 UI 事件"的地方。
    // 用 CopyOnWriteArrayList 遍历，即使某个 listener 在回调里把自己 remove 掉也不会出问题。

    /** 扇出：服务端启动成功。 */
    private void notifyServerStarted() {
        for (Listener listener : listeners) {
            listener.onServerStarted();
        }
    }

    /** 扇出：服务端启动失败。 */
    private void notifyServerError(String message) {
        for (Listener listener : listeners) {
            listener.onServerError(message);
        }
    }

    /** 扇出：收到聊天申请。 */
    private void notifyIncomingRequest(PendingRequest request) {
        for (Listener listener : listeners) {
            listener.onIncomingRequest(request);
        }
    }

    /** 扇出：会话建立。 */
    private void notifyChatEstablished(PeerDevice peer) {
        for (Listener listener : listeners) {
            listener.onChatEstablished(peer);
        }
    }

    /** 扇出：被拒绝/正忙。 */
    private void notifyRequestRejected(String message) {
        for (Listener listener : listeners) {
            listener.onRequestRejected(message);
        }
    }

    /** 扇出：申请失败。 */
    private void notifyRequestFailed(String message) {
        for (Listener listener : listeners) {
            listener.onRequestFailed(message);
        }
    }

    /** 扇出：收到消息。 */
    private void notifyMessageReceived(ChatMessage message) {
        for (Listener listener : listeners) {
            listener.onMessageReceived(message);
        }
    }

    /** 扇出：对方断开。 */
    private void notifyPeerDisconnected(String peerId) {
        for (Listener listener : listeners) {
            listener.onPeerDisconnected(peerId);
        }
    }

    /** 扇出：会话被本端结束。 */
    private void notifyChatEnded(String peerId) {
        for (Listener listener : listeners) {
            listener.onChatEnded(peerId);
        }
    }
}
