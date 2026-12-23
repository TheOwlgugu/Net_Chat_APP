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
 * 聊天消息列表适配器。左边是对方，右边是自己。
 */
public final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.ViewHolder> {
    private static final int VIEW_TYPE_LEFT = 0;
    private static final int VIEW_TYPE_RIGHT = 1;

    private final List<ChatMessage> messages = new ArrayList<>();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    public void submit(List<ChatMessage> items) {
        messages.clear();
        messages.addAll(items);
        notifyDataSetChanged();
    }

    public void add(ChatMessage message) {
        messages.add(message);
        notifyItemInserted(messages.size() - 1);
    }

    @Override
    public int getItemViewType(int position) {
        return messages.get(position).fromMe ? VIEW_TYPE_RIGHT : VIEW_TYPE_LEFT;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layout = viewType == VIEW_TYPE_RIGHT
                ? R.layout.item_message_right
                : R.layout.item_message_left;
        View view = LayoutInflater.from(parent.getContext()).inflate(layout, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        ChatMessage message = messages.get(position);
        holder.time.setText(timeFormat.format(new Date(message.timestamp)));
        if (Protocol.TYPE_IMAGE.equals(message.type)) {
            holder.text.setVisibility(View.GONE);
            holder.image.setVisibility(View.VISIBLE);
            byte[] data = Base64.decode(message.content, Base64.NO_WRAP);
            Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bitmap != null) {
                holder.image.setImageBitmap(bitmap);
            } else {
                holder.image.setImageResource(R.drawable.ic_image);
            }
        } else {
            holder.image.setVisibility(View.GONE);
            holder.text.setVisibility(View.VISIBLE);
            holder.text.setText(message.content);
        }
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final TextView text;
        final ImageView image;
        final TextView time;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.messageText);
            image = itemView.findViewById(R.id.messageImage);
            time = itemView.findViewById(R.id.messageTime);
        }
    }
}
