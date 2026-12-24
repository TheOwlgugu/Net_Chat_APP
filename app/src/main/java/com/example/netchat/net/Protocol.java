package com.example.netchat.net;

/**
 * ===== 应用层协议常量表 =====
 *
 * <p>本项目所有"约定"都集中在这一个类里：改协议时先看这里。
 * <ul>
 *   <li>端口号：UDP 设备发现 与 TCP/WebSocket 聊天都用 8081；</li>
 *   <li>消息类型：{@code type} 字段的合法取值；</li>
 *   <li>字段名：JSON 报文里各个 key 的拼写。</li>
 * </ul>
 *
 * <p><b>为什么 UDP 和 TCP 用同一个数字却不冲突？</b>
 * 因为网络栈是按 (传输层协议, 端口) 二元组区分监听者的，UDP 和 TCP 各自维护
 * 一张独立的端口表：8081/UDP 是 {@link PeerDiscovery} 里的 DatagramSocket，
 * 8081/TCP 是 {@link ChatServer} 里的 WebSocketServer，两者互不干扰。
 *
 * <p>全部报文都是 <b>UTF-8 编码的单行 JSON 字符串</b>，靠 {@code type} 区分语义，
 * 没有长度前缀、没有二进制帧、也没有自定义包头。
 */
public final class Protocol {

    /** 设备发现（UDP 广播）使用的端口号。 */
    public static final int DISCOVERY_PORT = 8081;

    /** 聊天（WebSocket over TCP）使用的端口号，与 UDP 端口同号但互不影响。 */
    public static final int WS_PORT = 8081;

    /**
     * 协议版本号，随每个报文一起发送，当前恒为 1。
     * <p>注意：接收端目前<b>并不校验</b>这个字段，收到任何版本都按 v1 解析；
     * 将来做不兼容升级时，必须在 {@code ChatManager.handleIncoming} 里补上版本判断。
     */
    public static final int VERSION = 1;

    // ==================== 消息类型：type 字段的合法取值 ====================

    /** 【UDP】心跳广播："我在这里"。携带 deviceId / name / wsPort。 */
    public static final String TYPE_HELLO = "hello";

    /** 【UDP】收到一台<b>陌生</b>设备的 hello 后，单播回去的回执，用于加速并兜底双向发现。 */
    public static final String TYPE_HELLO_ACK = "hello_ack";

    /** 【WS】申请方发出：我想和你聊天。必须携带 reqId。 */
    public static final String TYPE_CHAT_REQUEST = "chat_request";

    /** 【WS】被申请方发出：同意，会话从此建立。 */
    public static final String TYPE_CHAT_ACCEPT = "chat_accept";

    /** 【WS】被申请方发出：拒绝（用户点了"拒绝"，或 60 秒未处理被自动拒绝）。 */
    public static final String TYPE_CHAT_REJECT = "chat_reject";

    /** 【WS】被申请方发出：我正忙（已有会话，或已有待处理的申请）。 */
    public static final String TYPE_CHAT_BUSY = "chat_busy";

    /** 【WS】文本消息，正文放在 {@link #KEY_CONTENT} 字段。 */
    public static final String TYPE_TEXT = "text";

    /** 【WS】图片消息，正文放在 {@link #KEY_DATA} 字段（JPEG 的 Base64 文本）。 */
    public static final String TYPE_IMAGE = "image";

    /** 【WS】挂断：会话结束。收到它或连接断开，都会让界面退出聊天页。 */
    public static final String TYPE_BYE = "bye";

    // ==================== JSON 字段名 ====================

    /** 消息类型，每个报文必备。 */
    public static final String KEY_TYPE = "type";

    /** 协议版本。 */
    public static final String KEY_VERSION = "version";

    /** 设备唯一标识（UUID，首次启动生成后写入 SharedPreferences）。 */
    public static final String KEY_DEVICE_ID = "deviceId";

    /** 人类可读的设备名，例如 "Xiaomi 14"，由厂商名 + 机型拼接而来。 */
    public static final String KEY_NAME = "name";

    /** 对端 WebSocket 服务端监听的端口，让对方知道该连哪个 TCP 端口。 */
    public static final String KEY_WS_PORT = "wsPort";

    /**
     * 发送方 deviceId。
     * <p>注意与 {@link #KEY_DEVICE_ID} 的区别：UDP 发现报文里叫 {@code deviceId}，
     * WebSocket 聊天报文里叫 {@code from}，语义相同但拼写不一致（历史遗留）。
     */
    public static final String KEY_FROM = "from";

    /**
     * 申请编号（UUID）。
     * <p>这是"聊天申请"的身份证：accept / reject / busy 必须把它原样带回，
     * 申请方靠它匹配"这条应答是对我哪个申请的回答"，避免多设备并发时串话。
     */
    public static final String KEY_REQ_ID = "reqId";

    /** 消息编号（UUID）。当前每条消息都会生成，但<b>尚未</b>用于去重或回执对账。 */
    public static final String KEY_MSG_ID = "msgId";

    /**
     * 发送方本地时间戳（毫秒）。
     * <p>接收方直接采用发送方的时间戳，而不是本地收包时间，
     * 这样两端显示的消息时间才一致。
     */
    public static final String KEY_TS = "ts";

    /** 文本消息的正文。 */
    public static final String KEY_CONTENT = "content";

    /** 图片的 MIME 类型，当前固定为 {@code image/jpeg}。 */
    public static final String KEY_MIME = "mime";

    /** 图片数据：JPEG 压缩后的 Base64 字符串（无换行）。 */
    public static final String KEY_DATA = "data";

    /** 拒绝 / 正忙的原因说明，例如 "拒绝"、"对方正忙"。仅给人看，代码不解析。 */
    public static final String KEY_REASON = "reason";

    /**
     * 私有构造函数：这是纯常量类，禁止实例化。
     * 加 private 也顺便明确告诉编译器"不需要默认构造"。
     */
    private Protocol() {
    }
}
