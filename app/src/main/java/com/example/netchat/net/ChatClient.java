package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;

/**
 * ===== 主动发起聊天时用的 WebSocket 客户端 =====
 *
 * <p>和 {@link ChatServer} 对称，它是 {@code org.java_websocket.client.WebSocketClient}
 * 的薄封装，<b>只做转发</b>。
 *
 * <p><b>生命周期</b>：一次只活一条。
 * <ul>
 *   <li>创建：用户点击设备卡片，{@code ChatManager.requestChat()} 里 new 出来；</li>
 *   <li>使用：握手成功后发 {@code chat_request}；对方同意后，
 *       这条连接<b>会被继续复用</b>为整个会话的通道（不会另建连接）；</li>
 *   <li>销毁：拒绝 / 超时 / 挂断 / 出错时由 {@code ChatManager} 统一 close。</li>
 * </ul>
 *
 * <p><b>这是"主叫方"独有的角色</b>：谁在这一侧 new 了 ChatClient，谁就是申请方，
 * 谁的 {@code local} 身份就是 TCP 客户端；对方则由 {@link ChatServer} 侧接听。
 */
public final class ChatClient extends WebSocketClient {

    /** 事件出口：所有回调都转给它处理。 */
    private final ChatManager manager;

    /** 目标设备（提供 host / wsPort）。 */
    private final PeerDevice peer;

    /**
     * 本次申请的 ID，随对象一起保存。
     * <p>为什么这里也要存一份？因为 {@code onOpen} 回调时要把 reqId 交给 manager，
     * 而 manager 需要用它去校验 {@code outgoingPending} 是否还是这一个申请
     * （防止期间已被取消/超时）。
     */
    private final String reqId;

    /**
     * 构造即确定目标地址，但<b>不会自动连接</b>（要显式调用 {@code connect()}）。
     *
     * @param peer    目标设备（含 IP 和端口）
     * @param reqId   本次申请 UUID
     * @param manager 事件接收方
     */
    public ChatClient(PeerDevice peer, String reqId, ChatManager manager) {
        // 地址格式固定为 ws://host:port —— 明文 WebSocket，没有 wss。
        // 明文需要 AndroidManifest 里 usesCleartextTraffic="true" 才允许。
        super(URI.create("ws://" + peer.host + ":" + peer.wsPort));
        this.manager = manager;
        this.peer = peer;
        this.reqId = reqId;
        // 连接丢失检测：30 秒内没收到任何帧（含底层 ping/pong）就判定断开，
        // 会触发 onClose → manager.onSocketClosed()。这是"对端进程被杀、
        // 网络静默断开"这类无 FIN 场景的唯一兜底手段。
        setConnectionLostTimeout(30);
    }

    /**
     * 握手成功（TCP 连上 + WebSocket 升级完成）时回调。
     *
     * <p>注意此时<b>还不能算会话建立</b>：只是连接通了，还没得到对方同意。
     * 交给 manager 做二次校验（这个连接是否仍属于当前的 outgoingPending），
     * 校验通过才真正发出 {@code chat_request}。
     */
    @Override
    public void onOpen(ServerHandshake handshake) {
        manager.onClientOpened(this, peer, reqId);
    }

    /** 收到对端报文（accept / reject / busy / text / image / bye），统一进协议分发。 */
    @Override
    public void onMessage(String message) {
        manager.handleIncoming(this, message);
    }

    /**
     * 连接关闭。可能是：对方拒绝后主动关、申请超时我方关、会话中任一方挂断、
     * 或网络断开。不同情形由 manager 根据"这条连接当前扮演什么角色"来区分。
     */
    @Override
    public void onClose(int code, String reason, boolean remote) {
        manager.onSocketClosed(this);
    }

    /** 连接级错误（如目标端口没人监听 → ConnectException）。处理后通常会紧跟 onClose。 */
    @Override
    public void onError(Exception ex) {
        manager.onSocketError(this, ex);
    }
}
