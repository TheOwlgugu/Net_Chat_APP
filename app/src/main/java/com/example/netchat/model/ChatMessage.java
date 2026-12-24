package com.example.netchat.model;

/**
 * ===== 一条聊天消息的数据快照（不可变） =====
 *
 * <p>这个类只装数据，不做任何逻辑，也不依赖任何 Android API，
 * 因此可以在纯 JVM 单元测试里自由构造。它被三个地方使用：
 * <ul>
 *   <li>{@code ChatDbHelper}：从 SQLite 读出来后包装成它，或拆开它的字段写库；</li>
 *   <li>{@code ChatManager}：收到网络消息时 new 一个，交给 UI 之前先落库；</li>
 *   <li>{@code MessageAdapter}：决定气泡靠左还是靠右、显示文字还是图片。</li>
 * </ul>
 *
 * <p>所有字段都是 {@code final}，一旦创建就不能改——消息是只读记录，
 * 需要"改"的场景（比如标记发送失败）应该新增一个状态字段而不是修改内容。
 */
public final class ChatMessage {

    /**
     * 数据库主键。
     * <p>只有从 SQLite 读出来的消息才有真实值（&gt; 0）；
     * 内存中刚构造、还没入库的消息固定填 0，因为这个类不负责分配主键。
     */
    public final long id;

    /**
     * 对方设备的 deviceId，相当于"会话 ID"。
     * <p>数据库按它归档，界面也按它过滤：只有 peerId 与当前会话一致的消息才显示。
     */
    public final String peerId;

    /**
     * 方向标志：true = 我发出的（气泡靠右），false = 对方发来的（气泡靠左）。
     * <p>注意它和 {@link #peerId} 无关——peerId 永远是"对方"，
     * 所以自己发的消息里 peerId 存的也是对方的 ID。
     */
    public final boolean fromMe;

    /**
     * 消息类型，取值来自 {@code Protocol}：
     * {@code "text"}（文本）或 {@code "image"}（图片）。
     * <p>Adapter 用它决定走哪个显示分支，而不是去猜 content 长什么样。
     */
    public final String type;

    /**
     * 消息内容。
     * <ul>
     *   <li>type = text：普通文本；</li>
     *   <li>type = image：JPEG 图片的 Base64 字符串（无换行）。</li>
     * </ul>
     * 两种类型复用同一个字段，好处是表结构不用改，坏处是图片会让这一列变得很大。
     */
    public final String content;

    /**
     * 毫秒级时间戳。
     * <p>自己发的消息用 {@code System.currentTimeMillis()}；
     * 收到的消息<b>直接采用对方报文里的 ts</b>（而不是本地收包时间），
     * 这样可以避免两端时钟略有偏差导致同一条消息显示成不同时间。
     */
    public final long timestamp;

    /**
     * 构造一条消息。
     *
     * @param id        数据库主键，内存新建时传 0
     * @param peerId    对方 deviceId
     * @param fromMe    true 表示这条是我发的
     * @param type      {@code Protocol.TYPE_TEXT} 或 {@code Protocol.TYPE_IMAGE}
     * @param content   文本，或图片的 Base64
     * @param timestamp 毫秒时间戳
     */
    public ChatMessage(long id, String peerId, boolean fromMe, String type,
                       String content, long timestamp) {
        this.id = id;
        this.peerId = peerId;
        this.fromMe = fromMe;
        this.type = type;
        this.content = content;
        this.timestamp = timestamp;
    }
}
