package com.example.netchat;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.netchat.model.PeerDevice;
import com.example.netchat.net.ChatManager;
import com.example.netchat.net.PeerDiscovery;
import com.example.netchat.net.PendingRequest;
import com.example.netchat.net.Protocol;
import com.example.netchat.ui.DeviceAdapter;
import com.example.netchat.util.PeerIdentity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ===== 首屏：附近设备列表 + 聊天申请弹窗 =====
 *
 * <p>这个页面承担两条完全独立的数据流，所以<b>同时实现了两个 Listener</b>：
 * <ul>
 *   <li>{@link PeerDiscovery.Listener}："附近有谁"——设备进出列表；</li>
 *   <li>{@link ChatManager.Listener}："有没有人找我 / 我的申请结果如何"——弹窗与跳转。</li>
 * </ul>
 *
 * <p><b>生命周期要点</b>：
 * <pre>
 * onCreate  → 绑视图、装配列表、确保聊天服务端已启动
 * onStart   → 打开 UDP 发现、注册监听、补弹"后台期间的申请"
 * onStop    → 关闭 UDP 发现、注销监听
 * </pre>
 * 注意 UDP 发现是<b>跟着页面可见性走</b>的（进聊天页就停），
 * 而 TCP 聊天服务端是进程级的（不停），这是本项目有意做的省电/可用性折中。
 */
public class MainActivity extends AppCompatActivity
        implements PeerDiscovery.Listener, ChatManager.Listener {

    /**
     * 当前发现的设备列表。
     *
     * <p>用普通 ArrayList 而不是线程安全集合，因为<b>所有读写都在主线程</b>：
     * {@link PeerDiscovery} 保证所有回调都 post 到主线程，
     * 所以这里可以放心地用最简单的方式操作。
     */
    private final List<PeerDevice> devices = new ArrayList<>();

    /** 设备列表适配器。 */
    private DeviceAdapter adapter;

    /** 本机身份（deviceId + 设备名），交给 PeerDiscovery 用来构造 hello 报文。 */
    private PeerIdentity identity;

    /**
     * UDP 设备发现器。
     * <p>每次 {@code startDiscovery()} 都会 new 一个新的，
     * 而不是复用——因为 stop 之后 socket 已关闭，重建比"复用并重置内部状态"更简单可靠。
     */
    private PeerDiscovery discovery;

    /** 聊天核心管理器（进程级单例）。 */
    private ChatManager chatManager;

    /**
     * "当前是否处于发现活跃期"标志。
     *
     * <p><b>它解决的是一个经典竞态</b>：{@code discovery.stop()} 之后，
     * 可能还有已经 post 到主线程队列里的回调（onDeviceSeen 等）在路上。
     * 这些迟到的回调如果继续改 UI，就会把"已经停止"的状态又改回去。
     * 所有回调入口先判这个标志，就能把迟到消息全部丢弃。
     */
    private boolean discoveryActive;

    /** 最近一次拿到的本机 IP 串（用于申请失败后把状态栏文案恢复成"本机 IP · UDP 8081"）。 */
    private String currentLocalAddresses = "";

    /** 当前正在显示的"聊天请求"弹窗。保存引用是为了能在需要时主动 dismiss。 */
    private AlertDialog incomingDialog;

    /** 状态栏文案：显示本机 IP / 错误信息 / "正在向 XX 发起请求"。 */
    private TextView statusText;

    /** "附近设备（N）"计数标题。 */
    private TextView countText;

    /** 空状态：标题（"正在寻找附近设备…"）。 */
    private TextView emptyTitle;

    /** 空状态：副标题（引导文案 / 错误详情）。 */
    private TextView emptySubtitle;

    /** 空状态：转圈进度条。 */
    private ProgressBar emptyProgress;

    /** 空状态整体容器（与列表互斥显示）。 */
    private View emptyState;

    /** 设备列表。 */
    private RecyclerView deviceList;

    /** "重新扫描"按钮。 */
    private MaterialButton refreshButton;

    /**
     * 初始化：绑定视图、装配列表、准备"重新扫描"按钮。
     *
     * <p>注意这里<b>不会</b>启动设备发现——那是 {@link #onStart()} 的事，
     * 因为发现要跟着页面可见性走。
     */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        // 沉浸式布局的系统栏内边距补偿（与 ChatActivity 同款写法，只是这里不需要处理输入法）
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        identity = PeerIdentity.load(this);
        chatManager = ChatManager.get(this);
        // 幂等调用：Application 里已经 start 过一次，这里再调不会有副作用
        // （内部 started 标志直接返回），目的是防止"Application 尚未初始化"的极端情况。
        chatManager.start();

        // ---------- 绑定视图 ----------
        statusText = findViewById(R.id.statusText);
        countText = findViewById(R.id.countText);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptySubtitle = findViewById(R.id.emptySubtitle);
        emptyProgress = findViewById(R.id.emptyProgress);
        emptyState = findViewById(R.id.emptyState);
        deviceList = findViewById(R.id.deviceList);
        refreshButton = findViewById(R.id.refreshButton);

        // ---------- 设备列表 ----------
        deviceList.setLayoutManager(new LinearLayoutManager(this));
        // 方法引用等价于 new DeviceAdapter(device -> onDeviceClicked(device))，
        // 把"点击回调"从 Adapter 上抛到 Activity，Adapter 因此不需要知道 Activity 的存在。
        adapter = new DeviceAdapter(this::onDeviceClicked);
        deviceList.setAdapter(adapter);

        // ---------- 重新扫描 ----------
        // 两种情况分开处理：发现还在跑 → 只补发一次 hello（快，不重建 socket）；
        // 发现已停止 → 完整重启一套发现流程。
        refreshButton.setOnClickListener(v -> {
            if (discovery != null && discovery.isRunning()) {
                discovery.broadcastNow();
            } else {
                startDiscovery();
            }
        });

        // 首帧先把"附近设备（0）"+ 空状态渲染出来，避免白屏
        renderDevices();
    }

    /**
     * 页面可见：开启发现、订阅网络事件、补弹后台期间的申请。
     */
    @Override
    protected void onStart() {
        super.onStart();
        discoveryActive = true;
        // 清空旧列表：可能上次停留期间设备已经不在同一网段了，
        // 让新一轮发现从干净状态开始（重复设备由 onDeviceSeen 去重）。
        devices.clear();
        chatManager.addListener(this);
        startDiscovery();

        // ★ 关键一行：处理"在聊天页/后台时别人发来的申请"。
        // 申请期间用户可能按了 Home 键（ChatManager 仍持有 incomingPending，且有 60s 超时），
        // 回到前台时把弹窗补上，避免请求"凭空消失"。
        PendingRequest pending = chatManager.getIncomingPending();
        if (pending != null) {
            showIncomingRequestDialog(pending);
        }
    }

    /**
     * 页面不可见：停止 UDP 发现并注销监听。
     *
     * <p>注意<b>不</b>停 ChatManager：聊天服务端要常驻，
     * 这样进入聊天页之后对方依然能连上我所在的 8081 端口。
     */
    @Override
    protected void onStop() {
        discoveryActive = false;
        if (discovery != null) {
            discovery.stop();
        }
        chatManager.removeListener(this);
        super.onStop();
    }

    /** 兜底再停一次发现（例如直接 finish 没走 onStop 的极端路径）。 */
    @Override
    protected void onDestroy() {
        if (discovery != null) {
            discovery.stop();
        }
        super.onDestroy();
    }

    /**
     * 用户点了某台设备卡片：发起聊天。
     *
     * <p>先做本地忙碌检查：有会话/有待处理申请时直接提示，不往网络发。
     * 服务端也会再做一次同样的检查（收到 chat_request 时回 busy），
     * 属于"客户端预检 + 服务端终检"的双重保险。
     */
    private void onDeviceClicked(PeerDevice device) {
        if (chatManager.isBusy()) {
            Toast.makeText(this, R.string.busy_message, Toast.LENGTH_SHORT).show();
            return;
        }
        chatManager.requestChat(device);
        // 立刻把状态栏改成"正在向 XX 发起聊天请求…"，给用户一个即时反馈；
        // 失败时由 onRequestRejected/onRequestFailed 里的 restoreDiscoveryStatus() 恢复。
        statusText.setText(getString(R.string.requesting_chat, device.name));
    }

    /**
     * 会话建立后跳到聊天页，把必要信息通过 Intent 传过去。
     * <p>注意传的是<b>数据</b>而不是连接对象——连接留在 ChatManager 里，
     * ChatActivity 通过单例就能拿回同一个会话（这也让"旋转屏幕重建"不需要额外处理连接）。
     */
    private void startChatActivity(PeerDevice peer) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_DEVICE_ID, peer.deviceId);
        intent.putExtra(ChatActivity.EXTRA_NAME, peer.name);
        intent.putExtra(ChatActivity.EXTRA_HOST, peer.host);
        intent.putExtra(ChatActivity.EXTRA_PORT, peer.wsPort);
        startActivity(intent);
    }

    /**
     * （重新）启动 UDP 设备发现。
     * <p>顺序刻意是"先停旧的，再重置界面，最后启动新的"：
     * 避免旧实例的回调打到已经重置的界面上。
     */
    private void startDiscovery() {
        if (discovery != null) {
            discovery.stop();
        }
        showScanningState();
        discovery = new PeerDiscovery(identity, this);
        discovery.start();
    }

    /** 重置成"正在扫描"的视觉状态（转圈 + 引导文案）。 */
    private void showScanningState() {
        statusText.setText(R.string.discovery_starting);
        emptyProgress.setVisibility(View.VISIBLE);
        emptyTitle.setText(R.string.empty_title);
        emptySubtitle.setText(R.string.empty_subtitle);
        renderDevices();
    }

    /**
     * 根据 devices 列表刷新整个界面（计数、列表、空状态二选一显示）。
     * <p>这是本页唯一的"渲染入口"，任何数据变化都走它，保证界面与数据不会不同步。
     */
    private void renderDevices() {
        countText.setText(getString(R.string.nearby_devices_count, devices.size()));
        adapter.submit(devices);
        boolean empty = devices.isEmpty();
        // 列表与空状态互斥：有数据时藏空状态，没数据时藏列表
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        deviceList.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /**
     * 把状态栏文案恢复成"本机 IP · UDP 8081"。
     * <p>在申请失败/被拒后调用，用来覆盖掉之前那句"正在向 XX 发起请求…"。
     */
    private void restoreDiscoveryStatus() {
        if (!discoveryActive) {
            return;
        }
        if (currentLocalAddresses == null || currentLocalAddresses.isEmpty()) {
            statusText.setText(getString(R.string.discovery_ready_no_ip, Protocol.DISCOVERY_PORT));
        } else {
            statusText.setText(getString(
                    R.string.discovery_ready, currentLocalAddresses, Protocol.DISCOVERY_PORT));
        }
    }

    // ==================== PeerDiscovery.Listener ====================

    /**
     * UDP socket 开始监听：显示本机 IP，告诉用户"发现服务已经起来了"。
     * <p>如果拿不到 IP（没连 Wi-Fi），显示另一套文案提示"未找到局域网地址"——
     * 这是排查"搜不到设备"最重要的一条线索。
     */
    @Override
    public void onStarted(String localAddresses) {
        if (!discoveryActive) {
            return;   // 迟到的回调，丢弃
        }
        currentLocalAddresses = localAddresses;
        if (localAddresses == null || localAddresses.isEmpty()) {
            statusText.setText(getString(R.string.discovery_ready_no_ip, Protocol.DISCOVERY_PORT));
        } else {
            statusText.setText(getString(
                    R.string.discovery_ready, localAddresses, Protocol.DISCOVERY_PORT));
        }
    }

    /**
     * 看到了一台设备（首次出现或端点信息变化）。
     *
     * <p>处理逻辑：
     * <ol>
     *   <li>按 deviceId 找到已有条目 → 用新快照替换（IP 可能变了）；找不到 → 追加；</li>
     *   <li>排序：先按设备名（忽略大小写），同名再按 IP，保证列表顺序稳定不跳动；</li>
     *   <li>整体重绘。</li>
     * </ol>
     */
    @Override
    public void onDeviceSeen(PeerDevice device) {
        if (!discoveryActive) {
            return;
        }
        int index = indexOfDevice(device.deviceId);
        if (index >= 0) {
            devices.set(index, device);
        } else {
            devices.add(device);
        }
        Collections.sort(devices, (left, right) -> {
            int byName = left.name.compareToIgnoreCase(right.name);
            return byName != 0 ? byName : left.host.compareTo(right.host);
        });
        renderDevices();
    }

    /**
     * 某台设备超过 8 秒没有心跳，已被判定离线。
     * <p>找不到对应条目就忽略（可能列表已经被清空过）。
     */
    @Override
    public void onDeviceRemoved(String deviceId) {
        if (!discoveryActive) {
            return;
        }
        int index = indexOfDevice(deviceId);
        if (index >= 0) {
            devices.remove(index);
            renderDevices();
        }
    }

    /**
     * 设备发现出错（典型：8081/UDP 被占用、socket 启动失败）。
     *
     * <p>处理方式：把转圈停掉、换成错误文案，并把错误详情显示在副标题里。
     * 只有列表为空时才强制展示空状态，避免把已经发现的设备"盖"掉。
     */
    @Override
    public void onError(String message) {
        if (!discoveryActive) {
            return;
        }
        currentLocalAddresses = "";
        statusText.setText(getString(R.string.discovery_error_status, message));
        emptyProgress.setVisibility(View.GONE);
        emptyTitle.setText(R.string.empty_error_title);
        emptySubtitle.setText(getString(R.string.empty_error_subtitle, message));
        if (devices.isEmpty()) {
            emptyState.setVisibility(View.VISIBLE);
            deviceList.setVisibility(View.GONE);
        }
    }

    // ==================== ChatManager.Listener ====================

    /** 服务端启动成功：首屏无需额外动作（状态栏显示的是 UDP 状态）。 */
    @Override
    public void onServerStarted() {
    }

    /** 服务端起不来（通常是 8081/TCP 被占用）：长 Toast 提示用户。 */
    @Override
    public void onServerError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    /** 有人申请和我聊天 → 弹确认框。 */
    @Override
    public void onIncomingRequest(PendingRequest request) {
        showIncomingRequestDialog(request);
    }

    /**
     * 显示"XX 想和你聊天"的确认框。
     *
     * <p>几个细节：
     * <ul>
     *   <li>先把可能存在的旧弹窗 dismiss 掉，防止叠两层；</li>
     *   <li>{@code setCancelable(false)}：必须明确点"同意"或"拒绝"，
     *       防止用户点空白处误关导致 {@code incomingPending} 挂着；
     *       配合 ChatManager 的 60 秒超时，做到"既不漏处理也不会永久卡住"；</li>
     *   <li>按钮回调直接调 manager 的方法，由它发 accept/reject 并推进状态机。</li>
     * </ul>
     */
    private void showIncomingRequestDialog(PendingRequest request) {
        dismissIncomingDialog();
        incomingDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_request_title)
                .setMessage(getString(R.string.chat_request_message,
                        request.peer.name, request.peer.host))
                .setPositiveButton(R.string.accept, (dialog, which) ->
                        chatManager.acceptIncoming())
                .setNegativeButton(R.string.decline, (dialog, which) ->
                        chatManager.rejectIncoming())
                .setCancelable(false)
                .show();
    }

    /**
     * 会话建立成功（无论我是申请方还是被申请方）→ 关弹窗并进入聊天页。
     */
    @Override
    public void onChatEstablished(PeerDevice peer) {
        dismissIncomingDialog();
        startChatActivity(peer);
    }

    /** 对方拒绝 / 对方正忙 → 提示并把状态栏文案恢复。 */
    @Override
    public void onRequestRejected(String message) {
        dismissIncomingDialog();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        restoreDiscoveryStatus();
    }

    /** 申请失败（超时 / 连不上 / 断线 / 对方取消）→ 提示并恢复状态栏。 */
    @Override
    public void onRequestFailed(String message) {
        dismissIncomingDialog();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        restoreDiscoveryStatus();
    }

    /**
     * 收到消息：首屏不显示任何消息内容，故留空。
     * <p>（消息由 ChatActivity 展示。这里实现是因为 Listener 是纯接口。）
     */
    @Override
    public void onMessageReceived(com.example.netchat.model.ChatMessage message) {
    }

    /** 对方断开：首屏没有会话，无需处理。 */
    @Override
    public void onPeerDisconnected(String peerId) {
    }

    /** 会话结束：同上。 */
    @Override
    public void onChatEnded(String peerId) {
    }

    /**
     * 关闭并清空当前弹窗。
     * <p>先判断 {@code isShowing()} 再 dismiss：对已经 dismiss 的 Dialog 再调一次
     * 在部分 ROM 上会抛异常或打出警告。
     * 最后置 null，让 GC 能回收，也避免引用悬空。
     */
    private void dismissIncomingDialog() {
        if (incomingDialog != null && incomingDialog.isShowing()) {
            incomingDialog.dismiss();
        }
        incomingDialog = null;
    }

    /**
     * 按 deviceId 查找设备在列表中的下标。
     * <p>返回 -1 表示不存在（与 {@code List.indexOf} 的约定一致，但 indexOf 依赖 equals，
     * 这里显式按字段比较，意图更清楚）。
     */
    private int indexOfDevice(String deviceId) {
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).deviceId.equals(deviceId)) {
                return i;
            }
        }
        return -1;
    }
}
