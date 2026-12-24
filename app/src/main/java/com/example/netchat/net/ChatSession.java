package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.WebSocket;

/**
 * ===== 一条已建立的一对一聊天会话 =====
 *
 * <p>把"和谁聊"（{@link #peer}）与"走哪条连接"（{@link #socket}）绑在一起，
 * 代替两个散落的字段。{@code ChatManager} 里只保留一个引用
 * （{@code activeSession}），非空就代表"会话中"。
 *
 * <p>关于 {@link #socket} 的两种来源，它们<b>都是同一条 TCP 连接的某一端句柄</b>：
 * <ul>
 *   <li>我是申请方：socket 是我自己 new 出来的 {@link ChatClient}（客户端句柄）；</li>
 *   <li>我是被申请方：socket 是 {@link ChatServer} 回调里给我的那个 {@code conn}（服务端句柄）。</li>
 * </ul>
 * 也就是说：<b>一条会话 = 一条 TCP 连接</b>，被叫方不会回连。
 *
 * <p>这个类没有 equals/hashCode，因为它不是值对象而是"句柄集合"，
 * 判断会话用 {@code session.socket == conn} 这种引用比较更直接。
 */
public final class ChatSession {

    /** 对端设备快照（deviceId 用来查数据库、显示设备名）。 */
    public final PeerDevice peer;

    /**
     * 承载这条会话的 WebSocket 连接。
     * <p>它有两个用途：① 发消息时往这里写；② 收到消息时用它做归属校验
     * （只有来自这条连接的消息才算这条会话的消息，防止别的连接插话）。
     */
    public final WebSocket socket;

    /**
     * @param peer   对端设备
     * @param socket 已经完成握手、可以读写的连接
     */
    public ChatSession(PeerDevice peer, WebSocket socket) {
        this.peer = peer;
        this.socket = socket;
    }
}
