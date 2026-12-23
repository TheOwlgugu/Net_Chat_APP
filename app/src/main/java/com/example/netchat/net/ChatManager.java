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
 * 聊天核心管理类：维护 WebSocket 服务端、待处理的聊天申请、当前会话，
 * 并把网络回调统一转发到主线程的 UI 监听器。
 */
public final class ChatManager {
    private static final String TAG = "ChatManager";
    private static final long OUTGOING_TIMEOUT_MS = 20000L;
    private static final long INCOMING_TIMEOUT_MS = 60000L;

    public interface Listener {
        void onServerStarted();

        void onServerError(String message);

        void onIncomingRequest(PendingRequest request);

        void onChatEstablished(PeerDevice peer);

        void onRequestRejected(String message);

        void onRequestFailed(String message);

        void onMessageReceived(ChatMessage message);

        void onPeerDisconnected(String peerId);

        void onChatEnded(String peerId);
    }

    public interface LoadCallback {
        void onLoaded(List<ChatMessage> messages);
    }

    private static volatile ChatManager instance;

    private final Context appContext;
    private final PeerIdentity identity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ChatDbHelper db;

    private volatile ChatServer server;
    private volatile boolean started;
    private volatile ChatSession activeSession;
    private volatile PendingRequest incomingPending;
    private volatile PendingRequest outgoingPending;
    private volatile Runnable incomingTimeout;
    private volatile Runnable outgoingTimeout;

    private ChatManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.identity = PeerIdentity.load(context);
        this.db = ChatDbHelper.get(context);
    }

    public static ChatManager get(Context context) {
        if (instance == null) {
            synchronized (ChatManager.class) {
                if (instance == null) {
                    instance = new ChatManager(context);
                }
            }
        }
        return instance;
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        ioExecutor.execute(() -> {
            try {
                ChatServer newServer = new ChatServer(this);
                newServer.setReuseAddr(true);
                newServer.start();
                server = newServer;
            } catch (Exception e) {
                started = false;
                final String message = "聊天服务启动失败：" + e.getMessage();
                post(() -> notifyServerError(message));
            }
        });
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void runOnIo(Runnable runnable) {
        ioExecutor.execute(runnable);
    }

    public boolean isBusy() {
        return activeSession != null || incomingPending != null || outgoingPending != null;
    }

    public ChatSession getActiveSession() {
        return activeSession;
    }

    public PendingRequest getIncomingPending() {
        return incomingPending;
    }

    public void requestChat(PeerDevice peer) {
        if (peer == null) {
            return;
        }
        if (activeSession != null) {
            if (activeSession.peer.deviceId.equals(peer.deviceId)) {
                post(() -> notifyChatEstablished(activeSession.peer));
            } else {
                post(() -> notifyRequestFailed("请先结束当前聊天"));
            }
            return;
        }
        if (incomingPending != null || outgoingPending != null) {
            post(() -> notifyRequestFailed("已有待处理的聊天请求"));
            return;
        }

        String reqId = UUID.randomUUID().toString();
        PendingRequest request = new PendingRequest(reqId, peer, null, false);
        ChatClient client = new ChatClient(peer, reqId, this);
        request.socket = client;
        outgoingPending = request;
        scheduleOutgoingTimeout(request);
        try {
            client.connect();
        } catch (Exception e) {
            if (outgoingPending == request) {
                outgoingPending = null;
                cancelOutgoingTimeout();
            }
            post(() -> notifyRequestFailed("无法连接到对方：" + e.getMessage()));
        }
    }

    public void acceptIncoming() {
        PendingRequest request = incomingPending;
        if (request == null) {
            return;
        }
        incomingPending = null;
        cancelIncomingTimeout();
        PeerDevice peer = request.peer;
        sendJson(request.socket, buildAccept(request.reqId));
        activeSession = new ChatSession(peer, request.socket);
        post(() -> notifyChatEstablished(peer));
    }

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

    public void sendText(String text) {
        ChatSession session = activeSession;
        if (session == null || text == null || text.trim().isEmpty()) {
            return;
        }
        long timestamp = System.currentTimeMillis();
        ChatMessage message = new ChatMessage(0, session.peer.deviceId, true,
                Protocol.TYPE_TEXT, text, timestamp);
        persist(message);
        sendJson(session.socket, buildTextMessage(text, timestamp));
    }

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

    public void endChat() {
        ChatSession session = activeSession;
        if (session == null) {
            return;
        }
        final String peerId = session.peer.deviceId;
        sendJson(session.socket, buildBye());
        activeSession = null;
        closeSocket(session.socket);
        post(() -> notifyChatEnded(peerId));
    }

    public void loadMessages(String peerId, LoadCallback callback) {
        ioExecutor.execute(() -> {
            List<ChatMessage> messages = db.load(peerId);
            mainHandler.post(() -> callback.onLoaded(messages));
        });
    }

    // ---------- 网络事件入口 ----------

    public void onServerStarted() {
        post(this::notifyServerStarted);
    }

    public void onClientOpened(WebSocket client, PeerDevice peer, String reqId) {
        PendingRequest request = outgoingPending;
        if (request == null || !request.reqId.equals(reqId) || request.socket != client) {
            closeSocket(client);
            return;
        }
        sendJson(client, buildRequest(peer, reqId));
    }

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
                handleReject(conn, json, Protocol.TYPE_CHAT_BUSY.equals(type));
                break;
            case Protocol.TYPE_TEXT:
            case Protocol.TYPE_IMAGE:
                handleMessage(conn, type, json);
                break;
            case Protocol.TYPE_BYE:
                handleBye(conn);
                break;
            default:
                break;
        }
    }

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

    public void onSocketError(WebSocket conn, Exception ex) {
        Log.w(TAG, "socket error: " + ex.getMessage());
        onSocketClosed(conn);
    }

    // ---------- 内部处理 ----------

    private void handleRequest(WebSocket conn, JSONObject json) {
        String reqId = json.optString(Protocol.KEY_REQ_ID, "");
        if (reqId.isEmpty()) {
            return;
        }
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

    private void persist(ChatMessage message) {
        db.insert(message.peerId, message.fromMe, message.type, message.content, message.timestamp);
    }

    private void scheduleOutgoingTimeout(PendingRequest request) {
        cancelOutgoingTimeout();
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

    private void cancelOutgoingTimeout() {
        if (outgoingTimeout != null) {
            mainHandler.removeCallbacks(outgoingTimeout);
            outgoingTimeout = null;
        }
    }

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

    private void cancelIncomingTimeout() {
        if (incomingTimeout != null) {
            mainHandler.removeCallbacks(incomingTimeout);
            incomingTimeout = null;
        }
    }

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

    private JSONObject buildRequest(PeerDevice peer, String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_REQUEST);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_NAME, identity.name);
        put(json, Protocol.KEY_REQ_ID, reqId);
        return json;
    }

    private JSONObject buildAccept(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_ACCEPT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        return json;
    }

    private JSONObject buildReject(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_REJECT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        put(json, Protocol.KEY_REASON, "拒绝");
        return json;
    }

    private JSONObject buildBusy(String reqId) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_CHAT_BUSY);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_REQ_ID, reqId);
        put(json, Protocol.KEY_REASON, "对方正忙");
        return json;
    }

    private JSONObject buildBye() {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_BYE);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        return json;
    }

    private JSONObject buildTextMessage(String text, long timestamp) {
        JSONObject json = base();
        put(json, Protocol.KEY_TYPE, Protocol.TYPE_TEXT);
        put(json, Protocol.KEY_FROM, identity.deviceId);
        put(json, Protocol.KEY_MSG_ID, UUID.randomUUID().toString());
        put(json, Protocol.KEY_TS, timestamp);
        put(json, Protocol.KEY_CONTENT, text);
        return json;
    }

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

    private JSONObject base() {
        JSONObject json = new JSONObject();
        put(json, Protocol.KEY_VERSION, Protocol.VERSION);
        return json;
    }

    private void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value);
        } catch (JSONException ignored) {
            // 键和值都是固定类型，不会发生。
        }
    }

    private void post(Runnable runnable) {
        mainHandler.post(runnable);
    }

    private void notifyServerStarted() {
        for (Listener listener : listeners) {
            listener.onServerStarted();
        }
    }

    private void notifyServerError(String message) {
        for (Listener listener : listeners) {
            listener.onServerError(message);
        }
    }

    private void notifyIncomingRequest(PendingRequest request) {
        for (Listener listener : listeners) {
            listener.onIncomingRequest(request);
        }
    }

    private void notifyChatEstablished(PeerDevice peer) {
        for (Listener listener : listeners) {
            listener.onChatEstablished(peer);
        }
    }

    private void notifyRequestRejected(String message) {
        for (Listener listener : listeners) {
            listener.onRequestRejected(message);
        }
    }

    private void notifyRequestFailed(String message) {
        for (Listener listener : listeners) {
            listener.onRequestFailed(message);
        }
    }

    private void notifyMessageReceived(ChatMessage message) {
        for (Listener listener : listeners) {
            listener.onMessageReceived(message);
        }
    }

    private void notifyPeerDisconnected(String peerId) {
        for (Listener listener : listeners) {
            listener.onPeerDisconnected(peerId);
        }
    }

    private void notifyChatEnded(String peerId) {
        for (Listener listener : listeners) {
            listener.onChatEnded(peerId);
        }
    }
}
