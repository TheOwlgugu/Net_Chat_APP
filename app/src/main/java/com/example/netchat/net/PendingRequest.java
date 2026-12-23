package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.WebSocket;

/**
 * 一个待处理的聊天申请。incoming 为 true 表示对方请求我们，
 * 为 false 表示我们正在请求对方。
 */
public final class PendingRequest {
    public final String reqId;
    public final PeerDevice peer;
    public final boolean incoming;
    public WebSocket socket;

    public PendingRequest(String reqId, PeerDevice peer, WebSocket socket, boolean incoming) {
        this.reqId = reqId;
        this.peer = peer;
        this.socket = socket;
        this.incoming = incoming;
    }
}
