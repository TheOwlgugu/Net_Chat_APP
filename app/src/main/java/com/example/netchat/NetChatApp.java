package com.example.netchat;

import android.app.Application;

import com.example.netchat.net.ChatManager;

/**
 * 应用入口：提前启动 WebSocket 聊天服务。
 */
public final class NetChatApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        ChatManager.get(this).start();
    }
}
