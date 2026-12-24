package com.example.netchat.net;

import com.example.netchat.model.PeerDevice;

import org.java_websocket.WebSocket;

/**
 * ===== 一个"还没定论"的聊天申请 =====
 *
 * <p>聊天不是一点就连上的，中间有一个等待期（我等你同意 / 我决定同不同意）。
 * 这个类就是用来描述这段等待期的上下文。<b>方向不同，两个方向的 pending 含义也不同</b>：
 *
 * <table border="1">
 *   <tr><th>incoming</th><th>存在哪个字段</th><th>等待什么</th></tr>
 *   <tr><td>true</td><td>{@code ChatManager.incomingPending}</td>
 *       <td>等我（用户）点同意/拒绝，最长 60 秒</td></tr>
 *   <tr><td>false</td><td>{@code ChatManager.outgoingPending}</td>
 *       <td>等对方回 accept/reject/busy，最长 20 秒</td></tr>
 * </table>
 *
 * <p>{@link #incomingPending} 与 {@link #outgoingPending} 同时最多各一个，
 * 这是"同时只支持一个会话"的直接体现。
 */
public final class PendingRequest {

    /**
     * 本次申请的编号（UUID）。
     * <p>它会被写进 {@code chat_request} 报文，对方在 accept/reject/busy 里原样带回。
     * 申请方收到应答时用 {@code request.reqId.equals(应答里的 reqId)} 判断这条应答是否属于本次申请，
     * 不匹配就丢弃——这是防止"迟到的旧应答"串到新会话上的关键。
     */
    public final String reqId;

    /** 申请涉及的对端设备。 */
    public final PeerDevice peer;

    /**
     * 方向标志。
     * <p>true = 对方在申请我（我是被叫方）；false = 我在申请对方（我是主叫方）。
     * 主要影响超时时长（60s vs 20s）与超时后向谁发 reject。
     */
    public final boolean incoming;

    /**
     * 这次申请所依赖的 WebSocket 连接。
     *
     * <p><b>为什么不是 final？</b>因为主叫方的流程是"先建请求对象，再建连接"：
     * {@code requestChat()} 会先 {@code new PendingRequest(..., null, false)} 把它登记成
     * outgoingPending，然后才创建 {@link ChatClient} 并回填到这个字段。
     * 这样做是为了让 {@code ChatClient.onOpen()} 回调发生时，
     * 一定能通过 {@code outgoingPending} 找到对应的请求上下文。
     */
    public WebSocket socket;

    /**
     * @param reqId    本次申请 UUID
     * @param peer     对端设备
     * @param socket   承载申请的连接（主叫方可能先传 null，稍后回填）
     * @param incoming true 表示对方申请我
     */
    public PendingRequest(String reqId, PeerDevice peer, WebSocket socket, boolean incoming) {
        this.reqId = reqId;
        this.peer = peer;
        this.socket = socket;
        this.incoming = incoming;
    }
}
