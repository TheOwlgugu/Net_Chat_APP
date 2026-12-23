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

public final class ChatActivity extends AppCompatActivity implements ChatManager.Listener {
    public static final String EXTRA_DEVICE_ID = "device_id";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";

    private ChatManager manager;
    private String peerId;
    private String peerName;
    private String peerHost;
    private int peerPort;

    private MessageAdapter adapter;
    private RecyclerView messageList;
    private LinearLayoutManager layoutManager;
    private EditText input;
    private View emojiPanel;
    private TextView titleText;
    private TextView subtitleText;

    private final ActivityResultLauncher<PickVisualMediaRequest> imagePicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null) {
                    onImagePicked(uri);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_chat);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.chatRoot), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int bottom = Math.max(systemBars.bottom, ime.bottom);
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, bottom);
            return insets;
        });

        manager = ChatManager.get(this);
        peerId = getIntent().getStringExtra(EXTRA_DEVICE_ID);
        peerName = getIntent().getStringExtra(EXTRA_NAME);
        peerHost = getIntent().getStringExtra(EXTRA_HOST);
        peerPort = getIntent().getIntExtra(EXTRA_PORT, Protocol.WS_PORT);
        if (peerName == null || peerName.isEmpty()) {
            peerName = peerId;
        }

        titleText = findViewById(R.id.chatTitle);
        subtitleText = findViewById(R.id.chatSubtitle);
        messageList = findViewById(R.id.messageList);
        input = findViewById(R.id.messageInput);
        emojiPanel = findViewById(R.id.emojiPanel);

        titleText.setText(peerName);
        subtitleText.setText(peerHost + ":" + peerPort);

        layoutManager = new LinearLayoutManager(this);
        layoutManager.setStackFromEnd(true);
        messageList.setLayoutManager(layoutManager);
        adapter = new MessageAdapter();
        messageList.setAdapter(adapter);

        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        findViewById(R.id.sendButton).setOnClickListener(v -> sendText());

        ImageButton emojiButton = findViewById(R.id.emojiButton);
        emojiButton.setOnClickListener(v -> emojiPanel.setVisibility(
                emojiPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));

        findViewById(R.id.imageButton).setOnClickListener(v ->
                imagePicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));

        buildEmojiPanel();
    }

    @Override
    protected void onStart() {
        super.onStart();
        manager.addListener(this);
        manager.loadMessages(peerId, messages -> {
            adapter.submit(messages);
            scrollToBottom();
        });
    }

    @Override
    protected void onStop() {
        manager.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing() && !isChangingConfigurations()) {
            manager.endChat();
        }
        super.onDestroy();
    }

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
                runOnUiThread(() ->
                        Toast.makeText(this, R.string.image_process_failed, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void scrollToBottom() {
        int count = adapter.getItemCount();
        if (count > 0) {
            layoutManager.scrollToPosition(count - 1);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onServerStarted() {
    }

    @Override
    public void onServerError(String message) {
    }

    @Override
    public void onIncomingRequest(PendingRequest request) {
    }

    @Override
    public void onChatEstablished(PeerDevice peer) {
    }

    @Override
    public void onRequestRejected(String message) {
    }

    @Override
    public void onRequestFailed(String message) {
    }

    @Override
    public void onMessageReceived(ChatMessage message) {
        if (peerId.equals(message.peerId)) {
            adapter.add(message);
            scrollToBottom();
        }
    }

    @Override
    public void onPeerDisconnected(String peerId) {
        if (this.peerId.equals(peerId)) {
            Toast.makeText(this, R.string.peer_disconnected, Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    public void onChatEnded(String peerId) {
        if (this.peerId.equals(peerId)) {
            finish();
        }
    }
}
