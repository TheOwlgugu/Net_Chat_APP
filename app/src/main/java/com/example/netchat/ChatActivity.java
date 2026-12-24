package com.example.netchat;

import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.netchat.model.ChatMessage;
import com.example.netchat.model.PeerDevice;
import com.example.netchat.net.ChatManager;
import com.example.netchat.net.PendingRequest;
import com.example.netchat.net.Protocol;
import com.example.netchat.ui.MessageAdapter;
import com.example.netchat.util.ImageUtils;

import java.io.IOException;
import java.util.List;

/**
 * ===== 聊天界面（会话页） =====
 *
 * <p><b>定位：它是"会话的视图"，不是"会话的拥有者"。</b>
 * 连接由 {@code ChatManager} 建立和维护，本类只负责：
 * <ul>
 *   <li>展示历史消息与新消息；</li>
 *   <li>把用户输入交给 {@code ChatManager} 发送；</li>
 *   <li>在连接断开/会话结束时退出。</li>
 * </ul>
 * 所以它<b>不持有 socket，也不负责重连</b>——这正是它只有一个
 * {@code manager} 字段而没有连接字段的原因。
 *
 * <p><b>入参</b>（由 {@code MainActivity.startChatActivity()} 通过 Intent 传入）：
 * {@link #EXTRA_DEVICE_ID}、{@link #EXTRA_NAME}、{@link #EXTRA_HOST}、{@link #EXTRA_PORT}。
 * 其中 host/port 只用于界面副标题展示，真正的连接早已在 manager 里建好。
 *
 * <p><b>生命周期与"挂断"的绑定关系（重点）</b>：
 * <pre>
 * onStart   → 注册监听 + 异步加载历史消息
 * onStop    → 注销监听（防止内存泄漏）
 * onDestroy → 如果是"真的关闭"（isFinishing 且不是配置变更）→ manager.endChat() 断开会话
 * </pre>
 * 因此"按返回键"= 挂断；而"旋转屏幕"不会挂断（{@code isChangingConfigurations()} 为 true）。
 */
public final class ChatActivity extends AppCompatActivity implements ChatManager.Listener {

    /** Intent 附加参数：对方 deviceId（必填，作为会话 ID）。 */
    public static final String EXTRA_DEVICE_ID = "device_id";

    /** Intent 附加参数：对方设备名（用于标题，可为空）。 */
    public static final String EXTRA_NAME = "name";

    /** Intent 附加参数：对方 IP（仅展示用）。 */
    public static final String EXTRA_HOST = "host";

    /** Intent 附加参数：对方 WS 端口（仅展示用，缺省 8081）。 */
    public static final String EXTRA_PORT = "port";

    /** 聊天核心管理器（进程级单例），所有发送动作都交给它。 */
    private ChatManager manager;

    /** 对方 deviceId。既用于加载历史消息，也用于过滤"这条消息是不是本会话的"。 */
    private String peerId;

    /** 对方设备名，显示在标题栏第一行。 */
    private String peerName;

    /** 对方 IP，显示在标题栏第二行（与端口拼成 host:port）。 */
    private String peerHost;

    /** 对方端口，显示用。 */
    private int peerPort;

    /** 消息列表适配器。 */
    private MessageAdapter adapter;

    /** 消息列表控件。 */
    private RecyclerView messageList;

    /**
     * 布局管理器。
     * <p>单独存成字段是因为 {@link #scrollToBottom()} 需要调用
     * {@code scrollToPosition()}——RecyclerView 本身没有这个便捷方法。
     */
    private LinearLayoutManager layoutManager;

    /** 文本输入框。 */
    private EditText input;

    /** 表情面板根视图（默认 gone，点表情按钮切换可见性）。 */
    private View emojiPanel;

    /** 标题：设备名。 */
    private TextView titleText;

    /** 副标题：host:port。 */
    private TextView subtitleText;

    /**
     * 系统相册选择器（Photo Picker）。
     *
     * <p>用 {@code ActivityResultContracts.PickVisualMedia()} 而不是老的
     * {@code ACTION_GET_CONTENT} + 权限申请，好处是 Android 13+ 下
     * <b>完全不需要 READ_MEDIA_IMAGES 权限</b>，用户只会看到系统挑选界面，隐私更友好。
     *
     * <p>注意这个字段是在<b>声明处</b>初始化的：{@code registerForActivityResult()}
     * 必须在 Activity 进入 STARTED 之前调用，写在字段初始化器里是最安全的时机。
     */
    private final ActivityResultLauncher<PickVisualMediaRequest> imagePicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                // 回调在主线程；用户取消选择时 uri 为 null，直接忽略。
                if (uri != null) {
                    onImagePicked(uri);
                }
            });

    /**
     * 界面初始化：取入参、绑定视图、装配列表、挂上各个按钮。
     */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 开启沉浸式（内容延伸到状态栏/导航栏后面），配合下面的 insets 监听做内边距补偿。
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_chat);

        // ---------- 处理系统栏与输入法的遮挡 ----------
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.chatRoot), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            // 底部取"导航栏高度"和"输入法高度"的较大值：
            // 键盘弹出时用 ime.bottom 把输入框顶上去，键盘收起时用导航栏高度，避免内容被挡住。
            int bottom = Math.max(systemBars.bottom, ime.bottom);
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, bottom);
            return insets;   // 返回原 insets，让子视图还能继续消费
        });

        manager = ChatManager.get(this);

        // ---------- 读取入参 ----------
        peerId = getIntent().getStringExtra(EXTRA_DEVICE_ID);
        peerName = getIntent().getStringExtra(EXTRA_NAME);
        peerHost = getIntent().getStringExtra(EXTRA_HOST);
        // 端口取不到时用协议默认端口兜底（这也是"仅展示用"的体现）
        peerPort = getIntent().getIntExtra(EXTRA_PORT, Protocol.WS_PORT);
        if (peerName == null || peerName.isEmpty()) {
            // 极端情况下（设备名缺失）退化成显示 deviceId，保证标题不为空
            peerName = peerId;
        }

        // ---------- 绑定视图 ----------
        titleText = findViewById(R.id.chatTitle);
        subtitleText = findViewById(R.id.chatSubtitle);
        messageList = findViewById(R.id.messageList);
        input = findViewById(R.id.messageInput);
        emojiPanel = findViewById(R.id.emojiPanel);

        titleText.setText(peerName);
        subtitleText.setText(peerHost + ":" + peerPort);

        // ---------- 消息列表 ----------
        layoutManager = new LinearLayoutManager(this);
        // stackFromEnd：让列表从底部开始排布。聊天场景的必备设置，
        // 否则消息不满一屏时会贴在顶部，视觉上很怪。
        layoutManager.setStackFromEnd(true);
        messageList.setLayoutManager(layoutManager);
        adapter = new MessageAdapter();
        messageList.setAdapter(adapter);

        // ---------- 按钮 ----------
        // 返回即结束本页 → onDestroy 里会挂断会话
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        findViewById(R.id.sendButton).setOnClickListener(v -> sendText());

        // 表情按钮：切换面板可见性（同一个按钮既是"打开"也是"关闭"）
        ImageButton emojiButton = findViewById(R.id.emojiButton);
        emojiButton.setOnClickListener(v -> emojiPanel.setVisibility(
                emojiPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

        // 图片按钮：拉起系统相册，只允许选图片
        findViewById(R.id.imageButton).setOnClickListener(v ->
                imagePicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));

        // 动态生成表情格子
        buildEmojiPanel();
    }

    /**
     * 每次界面可见时：注册监听 + 重新加载历史消息。
     *
     * <p>为什么在 onStart 而不是 onCreate 加载历史？
     * 因为这个页面可能在 onStop（比如跳到别的页面）后再回来，
     * 期间可能又收到过消息，重新拉一次能保证不漏。代价是会重复查库，但消息量不大。
     */
    @Override
    protected void onStart() {
        super.onStart();
        manager.addListener(this);
        // loadMessages 是异步的：内部在 ioExecutor 上查库，再 post 回主线程回调。
        manager.loadMessages(peerId, messages -> {
            adapter.submit(messages);
            scrollToBottom();
        });
    }

    /**
     * 界面不可见时注销监听。
     * <p>必须配对注销，否则 manager 的 listeners 里会长期持有 Activity，
     * 造成内存泄漏（ChatManager 是进程级单例，活多久它就能留多久）。
     */
    @Override
    protected void onStop() {
        manager.removeListener(this);
        super.onStop();
    }

    /**
     * 销毁时决定"要不要挂断"。
     *
     * <p>判断条件很关键：{@code isFinishing() && !isChangingConfigurations()}
     * <ul>
     *   <li>{@code isFinishing()}：用户主动关掉了这个页面（返回键 / finish()），
     *       —— 区别于"系统因内存不足回收"（此时不该挂断，因为用户还会回来）；</li>
     *   <li>{@code isChangingConfigurations()}：是否为"旋转屏幕/切深色模式"导致的重建，
     *       这种情况不该挂断，否则转个屏聊天就断了。</li>
     * </ul>
     * 两者同时成立，才认为"用户真的要结束这次会话"→ 发 bye 并关闭连接。
     */
    @Override
    protected void onDestroy() {
        if (isFinishing() && !isChangingConfigurations()) {
            manager.endChat();
        }
        super.onDestroy();
    }

    /**
     * 根据 {@code strings.xml} 里的 emoji 数组，动态生成表情格子。
     *
     * <p>为什么用代码生成而不是写死在 XML 里：数量由数组决定，
     * 以后增删表情只改字符串资源，不用动布局。
     * 每个格子是 22sp 的 TextView，点击后把表情<b>追加</b>到输入框末尾
     * （用 {@code append} 而不是 {@code setText}，这样能连续点多个）。
     */
    private void buildEmojiPanel() {
        LinearLayout container = findViewById(R.id.emojiContainer);
        String[] emojis = getResources().getStringArray(R.array.emoji_list);
        for (String emoji : emojis) {
            TextView view = new TextView(this);
            view.setText(emoji);
            view.setTextSize(22);
            int padding = dp(8);
            view.setPadding(padding, 0, padding, 0);
            view.setOnClickListener(v -> input.getText().append(emoji));
            container.addView(view);
        }
    }

    /**
     * 发送当前输入框里的文本。
     *
     * <p>顺序是刻意安排的——<b>先更新界面，再发网络</b>：
     * <ol>
     *   <li>trim 后为空直接返回（防止发空白消息）；</li>
     *   <li>清空输入框；</li>
     *   <li>本地先造一条 fromMe=true 的消息塞进列表（乐观更新：界面立刻出现气泡，
     *       不用等网络往返，体验更顺）；</li>
     *   <li>交给 manager 发送 + 落库。</li>
     * </ol>
     *
     * <p>注意这里存在一个小 gap：如果网络发送失败，界面上的气泡依然显示，
     * 而对方实际没收到（协议层没有 ack 机制，详见说明文档第 12 章）。
     */
    private void sendText() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        input.setText("");
        ChatMessage message = new ChatMessage(0, peerId, true,
                Protocol.TYPE_TEXT, text, System.currentTimeMillis());
        adapter.add(message);
        scrollToBottom();
        manager.sendText(text);
    }

    /**
     * 用户选好图片后的处理。
     *
     * <p><b>为什么要切线程</b>：图片压缩要解码两次 + 缩放 + 多次 JPEG 压缩，
     * 大图可能耗时几百毫秒，放主线程会直接卡顿甚至 ANR。
     * 所以整体丢进 {@code manager.runOnIo(...)}（单线程池），
     * 压完再 {@code runOnUiThread} 回到主线程更新列表并发消息。
     *
     * <p>注意 {@code base64} 是一个被匿名内部类捕获的局部变量，
     * 在 lambda 里使用时它必须是 effectively final（Java 8+ 的规则）。
     *
     * @param uri 相册返回的 content:// Uri
     */
    private void onImagePicked(android.net.Uri uri) {
        manager.runOnIo(() -> {
            try {
                String base64 = ImageUtils.compressToBase64(this, uri);
                runOnUiThread(() -> {
                    ChatMessage message = new ChatMessage(0, peerId, true,
                            Protocol.TYPE_IMAGE, base64, System.currentTimeMillis());
                    adapter.add(message);
                    scrollToBottom();
                    manager.sendImage(base64);
                });
            } catch (IOException e) {
                // 解码失败/流打不开：回到主线程给个轻提示，不打断会话。
                runOnUiThread(() ->
                        Toast.makeText(this, R.string.image_process_failed, Toast.LENGTH_SHORT).show());
            }
        });
    }

    /**
     * 滚动到最后一条消息。
     * <p>用 {@code scrollToPosition} 而不是 {@code smoothScrollToPosition}：
     * 历史消息多时平滑滚动要滚很久，观感反而差；直接跳到底更快也更符合聊天预期。
     */
    private void scrollToBottom() {
        int count = adapter.getItemCount();
        if (count > 0) {
            layoutManager.scrollToPosition(count - 1);
        }
    }

    /** dp → px 换算（表情格子内边距用）。 */
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ==================== ChatManager.Listener 实现 ====================
    // 本页面只关心"收到消息"和"会话结束"两类事件，其余保持空实现。
    // 之所以还要全部实现，是因为 Listener 是接口而不是抽象类——
    // 换成抽象类（default 方法）就能省掉这些空方法，但 Java 8 之前的老项目习惯全实现。

    /** 首屏才关心"服务端是否启动成功"，这里不需要。 */
    @Override
    public void onServerStarted() {
    }

    /** 服务端启动失败只在首屏提示，这里不需要。 */
    @Override
    public void onServerError(String message) {
    }

    /** 会话中不会再收到"别人申请我"（因为 manager 会回 busy），所以不需要处理。 */
    @Override
    public void onIncomingRequest(PendingRequest request) {
    }

    /** 已经在本页面了，不需要再跳转。 */
    @Override
    public void onChatEstablished(PeerDevice peer) {
    }

    /** 申请阶段的失败提示由首屏负责，这里不会出现。 */
    @Override
    public void onRequestRejected(String message) {
    }

    /** 同上。 */
    @Override
    public void onRequestFailed(String message) {
    }

    /**
     * 收到对方发来的消息。
     *
     * <p><b>必须按 peerId 过滤</b>：manager 会把所有人的消息广播给所有 listener，
     * 只有属于当前会话的才显示（虽然当前只支持单会话，但这样写才不会在
     * 将来支持多会话时出 bug）。
     */
    @Override
    public void onMessageReceived(ChatMessage message) {
        if (peerId.equals(message.peerId)) {
            adapter.add(message);
            scrollToBottom();
        }
    }

    /**
     * 对方断开（收到 bye，或 TCP 连接断了）。
     * <p>提示后直接退出页面——因为连接已经没了，继续待在这个界面也发不出消息。
     */
    @Override
    public void onPeerDisconnected(String peerId) {
        if (this.peerId.equals(peerId)) {
            Toast.makeText(this, R.string.peer_disconnected, Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    /**
     * 会话被本端结束（例如 manager 主动清理）。
     * <p>不再提示，直接退出；此时用户已经知道自己在做什么（点了返回等）。
     */
    @Override
    public void onChatEnded(String peerId) {
        if (this.peerId.equals(peerId)) {
            finish();
        }
    }
}
