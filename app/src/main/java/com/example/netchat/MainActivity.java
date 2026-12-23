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

public class MainActivity extends AppCompatActivity
        implements PeerDiscovery.Listener, ChatManager.Listener {
    private final List<PeerDevice> devices = new ArrayList<>();

    private DeviceAdapter adapter;
    private PeerIdentity identity;
    private PeerDiscovery discovery;
    private ChatManager chatManager;
    private boolean discoveryActive;
    private String currentLocalAddresses = "";
    private AlertDialog incomingDialog;

    private TextView statusText;
    private TextView countText;
    private TextView emptyTitle;
    private TextView emptySubtitle;
    private ProgressBar emptyProgress;
    private View emptyState;
    private RecyclerView deviceList;
    private MaterialButton refreshButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        identity = PeerIdentity.load(this);
        chatManager = ChatManager.get(this);
        chatManager.start();

        statusText = findViewById(R.id.statusText);
        countText = findViewById(R.id.countText);
        emptyTitle = findViewById(R.id.emptyTitle);
        emptySubtitle = findViewById(R.id.emptySubtitle);
        emptyProgress = findViewById(R.id.emptyProgress);
        emptyState = findViewById(R.id.emptyState);
        deviceList = findViewById(R.id.deviceList);
        refreshButton = findViewById(R.id.refreshButton);

        deviceList.setLayoutManager(new LinearLayoutManager(this));
        adapter = new DeviceAdapter(this::onDeviceClicked);
        deviceList.setAdapter(adapter);

        refreshButton.setOnClickListener(v -> {
            if (discovery != null && discovery.isRunning()) {
                discovery.broadcastNow();
            } else {
                startDiscovery();
            }
        });

        renderDevices();
    }

    @Override
    protected void onStart() {
        super.onStart();
        discoveryActive = true;
        devices.clear();
        chatManager.addListener(this);
        startDiscovery();
        PendingRequest pending = chatManager.getIncomingPending();
        if (pending != null) {
            showIncomingRequestDialog(pending);
        }
    }

    @Override
    protected void onStop() {
        discoveryActive = false;
        if (discovery != null) {
            discovery.stop();
        }
        chatManager.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (discovery != null) {
            discovery.stop();
        }
        super.onDestroy();
    }

    private void onDeviceClicked(PeerDevice device) {
        if (chatManager.isBusy()) {
            Toast.makeText(this, R.string.busy_message, Toast.LENGTH_SHORT).show();
            return;
        }
        chatManager.requestChat(device);
        statusText.setText(getString(R.string.requesting_chat, device.name));
    }

    private void startChatActivity(PeerDevice peer) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_DEVICE_ID, peer.deviceId);
        intent.putExtra(ChatActivity.EXTRA_NAME, peer.name);
        intent.putExtra(ChatActivity.EXTRA_HOST, peer.host);
        intent.putExtra(ChatActivity.EXTRA_PORT, peer.wsPort);
        startActivity(intent);
    }

    private void startDiscovery() {
        if (discovery != null) {
            discovery.stop();
        }
        showScanningState();
        discovery = new PeerDiscovery(identity, this);
        discovery.start();
    }

    private void showScanningState() {
        statusText.setText(R.string.discovery_starting);
        emptyProgress.setVisibility(View.VISIBLE);
        emptyTitle.setText(R.string.empty_title);
        emptySubtitle.setText(R.string.empty_subtitle);
        renderDevices();
    }

    private void renderDevices() {
        countText.setText(getString(R.string.nearby_devices_count, devices.size()));
        adapter.submit(devices);
        boolean empty = devices.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        deviceList.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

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

    @Override
    public void onStarted(String localAddresses) {
        if (!discoveryActive) {
            return;
        }
        currentLocalAddresses = localAddresses;
        if (localAddresses == null || localAddresses.isEmpty()) {
            statusText.setText(getString(R.string.discovery_ready_no_ip, Protocol.DISCOVERY_PORT));
        } else {
            statusText.setText(getString(
                    R.string.discovery_ready, localAddresses, Protocol.DISCOVERY_PORT));
        }
    }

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

    @Override
    public void onServerStarted() {
    }

    @Override
    public void onServerError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onIncomingRequest(PendingRequest request) {
        showIncomingRequestDialog(request);
    }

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

    @Override
    public void onChatEstablished(PeerDevice peer) {
        dismissIncomingDialog();
        startChatActivity(peer);
    }

    @Override
    public void onRequestRejected(String message) {
        dismissIncomingDialog();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        restoreDiscoveryStatus();
    }

    @Override
    public void onRequestFailed(String message) {
        dismissIncomingDialog();
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        restoreDiscoveryStatus();
    }

    @Override
    public void onMessageReceived(com.example.netchat.model.ChatMessage message) {
    }

    @Override
    public void onPeerDisconnected(String peerId) {
    }

    @Override
    public void onChatEnded(String peerId) {
    }

    private void dismissIncomingDialog() {
        if (incomingDialog != null && incomingDialog.isShowing()) {
            incomingDialog.dismiss();
        }
        incomingDialog = null;
    }

    private int indexOfDevice(String deviceId) {
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).deviceId.equals(deviceId)) {
                return i;
            }
        }
        return -1;
    }
}
