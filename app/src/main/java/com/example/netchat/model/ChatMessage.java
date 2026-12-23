package com.example.netchat.model;

/**
 * 一条聊天消息。图片消息的 content 存 Base64 文本，
 * type 为 Protocol.TYPE_IMAGE；文字消息 type 为 Protocol.TYPE_TEXT。
 */
public final class ChatMessage {
    public final long id;
    public final String peerId;
    public final boolean fromMe;
    public final String type;
    public final String content;
    public final long timestamp;

    public ChatMessage(long id, String peerId, boolean fromMe, String type,
                       String content, long timestamp) {
        this.id = id;
        this.peerId = peerId;
        this.fromMe = fromMe;
        this.type = type;
        this.content = content;
        this.timestamp = timestamp;
    }
}
