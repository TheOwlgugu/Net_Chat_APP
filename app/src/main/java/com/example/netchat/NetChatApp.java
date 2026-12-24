package com.example.netchat;

import android.app.Application;

import com.example.netchat.net.ChatManager;

/**
 * ===== 应用入口（Application 子类） =====
 *
 * <p>在 AndroidManifest.xml 里通过 {@code android:name=".NetChatApp"} 注册。
 * 它的 {@code onCreate()} 在<b>整个进程</b>启动时执行一次，早于任何 Activity，
 * 并且存活时间与进程相同。
 *
 * <p>这里只做一件事：把 WebSocket 聊天服务端拉起来。
 * 这样设计的好处是：
 * <ul>
 *   <li>App 一启动就在 8081/TCP 监听，对方随时能发起聊天申请；</li>
 *   <li>用户停留在首屏、甚至按 Home 退到后台（Activity 走 onStop）时，
 *       服务端依然在跑，申请不会丢；</li>
 *   <li>回到前台时由 {@code MainActivity.onStart()} 检查
 *       {@code getIncomingPending()} 补弹窗，形成"后台也能被叫"的完整体验。</li>
 * </ul>
 *
 * <p>注意 {@code ChatManager.start()} 内部是幂等的（用 {@code started} 标志判断），
 * 所以这里和 {@code MainActivity.onCreate()} 都调用一次也不会重复监听端口。
 */
public final class NetChatApp extends Application {

    /**
     * 进程创建时回调。只做"提前拉起聊天服务端"这一件事，不初始化任何 UI。
     */
    @Override
    public void onCreate() {
        super.onCreate();
        // 注意：真正的 server.start() 是在 ChatManager 内部的单线程池里执行的，
        // 不在这里阻塞主线程（避免 Application 启动卡顿）。
        ChatManager.get(this).start();
    }
}
