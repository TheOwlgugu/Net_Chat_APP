package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.WebSocket;

/**
 * 已经建立的一对一聊天会话。
 */
public final class ChatSession {
    public final PeerDevice peer;
    public final WebSocket socket;

    public ChatSession(PeerDevice peer, WebSocket socket) {
        this.peer = peer;
        this.socket = socket;
    }
}
