package com.example.netchat.net;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;

/**
 * 每台设备上常驻的 WebSocket 服务端，负责接收对方的聊天申请和消息。
 */
public final class ChatServer extends WebSocketServer {
    private final ChatManager manager;

    public ChatServer(ChatManager manager) {
        super(new InetSocketAddress(Protocol.WS_PORT));
        this.manager = manager;
        setReuseAddr(true);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        // 具体业务由第一个 chat_request 消息驱动。
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        manager.onSocketClosed(conn);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        manager.handleIncoming(conn, message);
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        manager.onSocketError(conn, ex);
    }

    @Override
    public void onStart() {
        manager.onServerStarted();
    }
}
