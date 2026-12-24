package com.example.netchat.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.netchat.R;
import com.example.netchat.model.PeerDevice;

import java.util.ArrayList;
import java.util.List;

/**
 * ===== 首屏"附近设备"列表的适配器 =====
 *
 * <p>职责很单一：把 {@link PeerDevice} 列表渲染成一张张卡片（{@code item_device.xml}），
 * 并在点击时把"点了哪台设备"回传给 Activity。
 *
 * <p><b>为什么回调要从构造函数注入</b>：Adapter 不应该直接依赖 Activity
 * （否则就不能复用到别的界面，也容易内存泄漏）。这里用一个函数式接口
 * {@link OnDeviceClickListener} 把点击事件"上抛"，由 {@code MainActivity} 决定点完之后干什么。
 *
 * <p><b>数据流（单向）</b>：
 * <pre>
 * PeerDiscovery 线程 → post 到主线程 → MainActivity.onDeviceSeen()
 *   → 更新自己的 devices 列表 → adapter.submit(devices) → 列表重绘
 * </pre>
 * Adapter 内部保存的是一份<b>副本</b>，不是 Activity 那个 List 的引用，
 * 这样两边互不干扰，避免"边遍历边修改"的问题。
 */
public final class DeviceAdapter extends RecyclerView.Adapter<DeviceAdapter.ViewHolder> {

    /**
     * 点击回调。
     * <p>定义为接口而不是直接用 {@code Consumer<PeerDevice>}，是为了语义更明确，
     * 也方便以后加第二个回调（长按、删除等）而不破坏已有调用点。
     */
    public interface OnDeviceClickListener {
        void onDeviceClick(PeerDevice device);
    }

    /** 当前展示的数据副本。只允许在主线程修改（RecyclerView 的硬性要求）。 */
    private final List<PeerDevice> devices = new ArrayList<>();

    /** 点击事件出口，构造时注入，可能为 null（调用处会判空）。 */
    private final OnDeviceClickListener listener;

    /**
     * @param listener 点击回调，由 MainActivity 传入
     */
    public DeviceAdapter(OnDeviceClickListener listener) {
        this.listener = listener;
    }

    /**
     * 全量替换数据并重绘。
     *
     * <p>{@code notifyDataSetChanged()} 会让 RecyclerView 把所有可见 item 重新绑定一次，
     * 实现最简单，代价是没有局部刷新动画、且在大列表下略费性能。
     * 当前设备数量很少（通常个位数），这样写完全够用；
     * 若将来要支持几十上百台设备，应换成 {@code DiffUtil} 做增量更新。
     *
     * @param items 新数据，方法内部会复制一份
     */
    public void submit(List<PeerDevice> items) {
        devices.clear();
        devices.addAll(items);
        notifyDataSetChanged();
    }

    /**
     * 创建 ViewHolder：把 item_device.xml 填充成 View。
     * <p>只有一种 viewType（没有重载带 viewType 的分支），所以直接把 viewType 忽略掉。
     */
    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                // attachToRoot 传 false：让 RecyclerView 自己负责 addView，
                // 传 true 会导致布局参数丢失、item 宽高异常。
                .inflate(R.layout.item_device, parent, false);
        return new ViewHolder(view);
    }

    /**
     * 把第 position 条数据绑定到 ViewHolder 上。
     *
     * <p>注意这里<b>每次都重新设置 OnClickListener</b>：因为 ViewHolder 会被复用，
     * 复用时 position 对应的设备可能已经变成另一个，所以监听器里捕获的
     * 必须是"当前这一条"的 device，而不是某个固定值。
     */
    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        PeerDevice device = devices.get(position);
        holder.name.setText(device.name);
        holder.endpoint.setText(device.endpoint());   // 形如 192.168.1.23:8081
        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDeviceClick(device);
            }
        });
    }

    /** item 数量。RecyclerView 完全靠它决定要创建/展示多少个条目。 */
    @Override
    public int getItemCount() {
        return devices.size();
    }

    /**
     * ViewHolder：只缓存 findViewById 的结果，避免每次绑定都查找一次视图。
     * <p>用 {@code static final class} 是刻意的——非静态内部类会隐式持有 Adapter 引用，
     * 在列表被销毁时更容易造成泄漏。
     */
    static final class ViewHolder extends RecyclerView.ViewHolder {
        /** 设备名，例如 "Xiaomi 14"。 */
        final TextView name;

        /** 连接串，例如 "192.168.1.23:8081"。 */
        final TextView endpoint;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.deviceName);
            endpoint = itemView.findViewById(R.id.deviceEndpoint);
        }
    }
}
