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

public final class DeviceAdapter extends RecyclerView.Adapter<DeviceAdapter.ViewHolder> {
    public interface OnDeviceClickListener {
        void onDeviceClick(PeerDevice device);
    }

    private final List<PeerDevice> devices = new ArrayList<>();
    private final OnDeviceClickListener listener;

    public DeviceAdapter(OnDeviceClickListener listener) {
        this.listener = listener;
    }

    public void submit(List<PeerDevice> items) {
        devices.clear();
        devices.addAll(items);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_device, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        PeerDevice device = devices.get(position);
        holder.name.setText(device.name);
        holder.endpoint.setText(device.endpoint());
        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDeviceClick(device);
            }
        });
    }

    @Override
    public int getItemCount() {
        return devices.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView endpoint;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            name = itemView.findViewById(R.id.deviceName);
            endpoint = itemView.findViewById(R.id.deviceEndpoint);
        }
    }
}
