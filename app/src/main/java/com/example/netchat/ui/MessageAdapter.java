package com.example.netchat.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.netchat.R;
import com.example.netchat.model.ChatMessage;
import com.example.netchat.net.Protocol;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * ===== 聊天消息列表适配器（左右双 ViewType） =====
 *
 * <p>两种条目形态，靠 {@link ChatMessage#fromMe} 区分：
 * <ul>
 *   <li>{@link #VIEW_TYPE_RIGHT}：我发的，气泡靠右，用 {@code item_message_right.xml}
 *       + {@code bg_bubble_right} 背景；</li>
 *   <li>{@link #VIEW_TYPE_LEFT}：对方发的，气泡靠左，用 {@code item_message_left.xml}
 *       + {@code bg_bubble_left} 背景。</li>
 * </ul>
 * 两个布局结构几乎一致，只有对齐方向和气泡背景不同——用两个 ViewType 而不是
 * 在一个布局里改 gravity，是为了让 RecyclerView 的 ViewHolder 复用池分开管理，
 * 避免复用同一个 View 时反复切换对齐方式带来的测量开销。
 *
 * <p><b>数据来源有两条路径</b>：
 * <ol>
 *   <li>{@link #submit(List)}：进入页面时从数据库一次性加载历史消息；</li>
 *   <li>{@link #add(ChatMessage)}：会话中新来/新发一条，做增量插入。</li>
 * </ol>
 */
public final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.ViewHolder> {

    /** 对方发的消息（靠左）。 */
    private static final int VIEW_TYPE_LEFT = 0;

    /** 我发的消息（靠右）。 */
    private static final int VIEW_TYPE_RIGHT = 1;

    /** 当前展示的消息副本，只允许主线程修改。 */
    private final List<ChatMessage> messages = new ArrayList<>();

    /**
     * 时间格式化器，只显示"时:分"。
     * <p>放在字段里复用（而不是每次 new），因为 {@code SimpleDateFormat} 的构造开销不小。
     * <b>注意它非线程安全</b>——这里只在主线程的 onBindViewHolder 里用，所以没问题。
     * 如果哪天要在后台线程格式化时间，必须换线程或换 DateTimeFormatter。
     */
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    /**
     * 全量替换（用于"打开会话时加载历史记录"）。
     *
     * <p>先 clear 再 addAll 是必要的：如果只是重新赋值引用，
     * RecyclerView 持有的还是旧列表对象，会读到过期数据。
     *
     * @param items 数据库里读出来的历史消息，已按时间升序
     */
    public void submit(List<ChatMessage> items) {
        messages.clear();
        messages.addAll(items);
        notifyDataSetChanged();
    }

    /**
     * 追加一条新消息（增量刷新，有插入动画）。
     *
     * <p>用 {@code notifyItemInserted} 而不是 {@code notifyDataSetChanged}：
     * 只重绘新增这一条，滚动位置不会被重置，聊天体验才正常。
     *
     * <p>调用时机有两处：自己点发送时（乐观更新，先显示再发）、
     * 收到对方消息时（{@code ChatActivity.onMessageReceived}）。
     *
     * @param message 要追加的消息
     */
    public void add(ChatMessage message) {
        messages.add(message);
        notifyItemInserted(messages.size() - 1);
    }

    /**
     * 告诉 RecyclerView 这个位置该用哪种 item 布局。
     * <p>这是"一个列表两种外观"的标准做法，RecyclerView 会按返回值分别调用
     * {@link #onCreateViewHolder}，从而创建对应布局的 ViewHolder。
     */
    @Override
    public int getItemViewType(int position) {
        return messages.get(position).fromMe ? VIEW_TYPE_RIGHT : VIEW_TYPE_LEFT;
    }

    /**
     * 根据 viewType 选择布局并创建 ViewHolder。
     * @param viewType 由 {@link #getItemViewType(int)} 返回，只会是 LEFT 或 RIGHT
     */
    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout = viewType == VIEW_TYPE_RIGHT
                ? R.layout.item_message_right
                : R.layout.item_message_left;
        View view = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
        return new ViewHolder(view);
    }

    /**
     * 绑定一条消息到 ViewHolder。
     *
     * <p>两步：
     * <ol>
     *   <li>先把时间戳格式化成 HH:mm 显示在气泡下方；</li>
     *   <li>按 type 二选一显示：图片 → 隐藏文字、解码 Base64 显示位图；
     *       文本 → 隐藏图片、设置文字。</li>
     * </ol>
     *
     * <p><b>性能隐患（已知）</b>：{@code Base64.decode} + {@code BitmapFactory.decodeByteArray}
     * 都在<b>主线程</b>执行，一条 500KB 的 Base64 解码成位图要几十毫秒。
     * 历史消息里图片较多时，快速滚动会明显掉帧。
     * 正确做法是图片落文件 + 用 Glide/Coil 异步加载（详见项目说明文档第 12 章）。
     */
    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        ChatMessage message = messages.get(position);
        holder.time.setText(timeFormat.format(new Date(message.timestamp)));

        if (Protocol.TYPE_IMAGE.equals(message.type)) {
            // ---- 图片分支 ----
            holder.text.setVisibility(View.GONE);       // 必须显式 GONE，因为 ViewHolder 会被复用
            holder.image.setVisibility(View.VISIBLE);
            byte[] data = Base64.decode(message.content, Base64.NO_WRAP);
            Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bitmap != null) {
                holder.image.setImageBitmap(bitmap);
            } else {
                // 解码失败（数据损坏/OOM）时给个占位图标，避免出现空白气泡。
                holder.image.setImageResource(R.drawable.ic_image);
            }
        } else {
            // ---- 文本分支 ----
            holder.image.setVisibility(View.GONE);
            holder.text.setVisibility(View.VISIBLE);
            holder.text.setText(message.content);
        }
    }

    /** 消息总数。 */
    @Override
    public int getItemCount() {
        return messages.size();
    }

    /**
     * 单个消息条目的视图缓存。
     * <p>三种消息类型共用同一个 ViewHolder 结构（文字/图片/时间都在布局里），
     * 只是在绑定时切换可见性——这样两种 item 布局可以共用一套绑定代码。
     */
    static final class ViewHolder extends RecyclerView.ViewHolder {
        /** 文本气泡。 */
        final TextView text;

        /** 图片气泡。 */
        final ImageView image;

        /** 气泡下方的时间。 */
        final TextView time;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.messageText);
            image = itemView.findViewById(R.id.messageImage);
            time = itemView.findViewById(R.id.messageTime);
        }
    }
}
