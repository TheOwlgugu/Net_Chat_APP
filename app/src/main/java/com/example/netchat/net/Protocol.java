package com.example.netchat.net;

/**
 * 应用层协议常量。UDP 发现与 WebSocket 聊天都使用 8081，
 * UDP 和 TCP 是相互独立的端口空间，可以同时监听。
 */
public final class Protocol {
    public static final int DISCOVERY_PORT = 8081;
    public static final int WS_PORT = 8081;
    public static final int VERSION = 1;

    public static final String TYPE_HELLO = "hello";
    public static final String TYPE_HELLO_ACK = "hello_ack";
    public static final String TYPE_CHAT_REQUEST = "chat_request";
    public static final String TYPE_CHAT_ACCEPT = "chat_accept";
    public static final String TYPE_CHAT_REJECT = "chat_reject";
    public static final String TYPE_CHAT_BUSY = "chat_busy";
    public static final String TYPE_TEXT = "text";
    public static final String TYPE_IMAGE = "image";
    public static final String TYPE_BYE = "bye";

    public static final String KEY_TYPE = "type";
    public static final String KEY_VERSION = "version";
    public static final String KEY_DEVICE_ID = "deviceId";
    public static final String KEY_NAME = "name";
    public static final String KEY_WS_PORT = "wsPort";
    public static final String KEY_FROM = "from";
    public static final String KEY_REQ_ID = "reqId";
    public static final String KEY_MSG_ID = "msgId";
    public static final String KEY_TS = "ts";
    public static final String KEY_CONTENT = "content";
    public static final String KEY_MIME = "mime";
    public static final String KEY_DATA = "data";
    public static final String KEY_REASON = "reason";

    private Protocol() {
    }
}
