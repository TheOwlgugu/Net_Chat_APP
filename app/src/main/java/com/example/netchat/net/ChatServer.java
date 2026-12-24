package com.example.netchat.net;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;

/**
 * ===== 常驻的 WebSocket 服务端（监听 8081/TCP） =====
 *
 * <p>每台设备都同时是"服务端"：别人来找我时，连接就落在它身上。
 * 它是 {@code org.java_websocket.server.WebSocketServer} 的薄封装，
 * <b>不包含任何业务逻辑</b>，五个回调全部原样转发给 {@link ChatManager}。
 *
 * <p>这样分层的好处：换掉网络库（Netty / OkHttp / Ktor）时，
 * 只需要重写这个类里的转发，{@code ChatManager} 一行都不用动。
 *
 * <p><b>线程提醒</b>：下面的回调全部运行在 Java-WebSocket 自己的 IO 线程池里，
 * <b>不是主线程</b>。所以 {@code ChatManager} 内部改状态时用了 volatile，
 * 而所有 UI 回调都通过 Handler post 回主线程。
 *
 * <p><b>启动方式</b>：由 {@code ChatManager.start()} 在单线程池里
 * {@code new ChatServer(manager).start()}，避免在主线程做端口绑定。
 */
public final class ChatServer extends WebSocketServer {

    /** 事件出口：所有网络事件都交给它统一处理（状态机、落库、通知 UI）。 */
    private final ChatManager manager;

    /**
     * 绑定端口 8081/TCP 并指定事件出口。
     *
     * <p>{@code InetSocketAddress(port)} 等价于绑定 {@code 0.0.0.0:8081}，
     * 即监听本机所有网卡（Wi-Fi、热点、USB 网络共享都算），
     * 这样才能被同一局域网内的其他设备连上。
     *
     * @param manager 事件接收方
     */
    public ChatServer(ChatManager manager) {
        super(new InetSocketAddress(Protocol.WS_PORT));
        this.manager = manager;
        // 允许端口重用：App 刚被杀掉又立刻重启时，上一轮的 TIME_WAIT 状态
        // 会让 bind 抛 "Address already in use"，setReuseAddr 可以避开这个坑。
        setReuseAddr(true);
    }

    /**
     * 有客户端完成 WebSocket 握手时回调。
     *
     * <p><b>这里是刻意留空的。</b>因为"连上来"本身不代表任何业务含义：
     * 任何扫描端口的程序都能建立连接。所以服务端不在 onOpen 里记录任何状态，
     * 而是等对方发来第一条 {@code chat_request} 才开始处理
     * （见 {@link ChatManager#handleIncoming}）。
     * 这样即使被乱连，也只会消耗一条空闲连接，不会影响状态机。
     */
    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        // 具体业务由第一个 chat_request 消息驱动。
    }

    /**
     * 连接关闭时回调（对端主动关、我方 close()、网络异常都会走这里）。
     * <p>交给 manager 判断这条连接属于"会话中 / 我在申请 / 别人在申请我"哪一种，
     * 分别做不同的收尾与提示。
     */
    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        manager.onSocketClosed(conn);
    }

    /**
     * 收到一条完整的文本帧时回调。
     * <p>本项目所有报文都是 JSON 字符串，在这里直接进协议分发。
     */
    @Override
    public void onMessage(WebSocket conn, String message) {
        manager.handleIncoming(conn, message);
    }

    /**
     * 连接级错误。注意 WebSocket 协议里错误之后通常会紧跟一个 onClose，
     * 所以这里只记录日志并"当作关闭"处理，避免同一个连接被清理两次。
     */
    @Override
    public void onError(WebSocket conn, Exception ex) {
        manager.onSocketError(conn, ex);
    }

    /**
     * 服务端成功启动、开始监听时回调。
     * <p>目前主要用于把"端口绑定成功"这件事通知出去（失败则走 onError → onServerError）。
     */
    @Override
    public void onStart() {
        manager.onServerStarted();
    }
}
