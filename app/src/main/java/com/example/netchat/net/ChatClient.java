package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.net.URI;

/**
 * 主动发起聊天时使用的 WebSocket 客户端。
 */
public final class ChatClient extends WebSocketClient {
    private final ChatManager manager;
    private final PeerDevice peer;
    private final String reqId;

    public ChatClient(PeerDevice peer, String reqId, ChatManager manager) {
        super(URI.create("ws://" + peer.host + ":" + peer.wsPort));
        this.manager = manager;
        this.peer = peer;
        this.reqId = reqId;
        setConnectionLostTimeout(30);
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
        manager.onClientOpened(this, peer, reqId);
    }

    @Override
    public void onMessage(String message) {
        manager.handleIncoming(this, message);
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        manager.onSocketClosed(this);
    }

    @Override
    public void onError(Exception ex) {
        manager.onSocketError(this, ex);
    }
}
