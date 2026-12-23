package com.example.netchat.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.example.netchat.model.ChatMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * 聊天记录数据库。所有消息都按 peerId 归档，重启后仍可查询。
 */
public final class ChatDbHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "netchat.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE_MESSAGES = "messages";

    private static volatile ChatDbHelper instance;

    public static ChatDbHelper get(Context context) {
        if (instance == null) {
            synchronized (ChatDbHelper.class) {
                if (instance == null) {
                    instance = new ChatDbHelper(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private ChatDbHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_MESSAGES + " ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "peer_id TEXT NOT NULL, "
                + "from_me INTEGER NOT NULL, "
                + "type TEXT NOT NULL, "
                + "content TEXT NOT NULL, "
                + "timestamp INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX idx_messages_peer ON " + TABLE_MESSAGES + "(peer_id, timestamp)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_MESSAGES);
        onCreate(db);
    }

    public void insert(String peerId, boolean fromMe, String type, String content, long timestamp) {
        ContentValues values = new ContentValues();
        values.put("peer_id", peerId);
        values.put("from_me", fromMe ? 1 : 0);
        values.put("type", type);
        values.put("content", content);
        values.put("timestamp", timestamp);
        getWritableDatabase().insert(TABLE_MESSAGES, null, values);
    }

    public List<ChatMessage> load(String peerId) {
        List<ChatMessage> result = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor cursor = db.query(TABLE_MESSAGES, null, "peer_id=?",
                new String[]{peerId}, null, null, "timestamp ASC, _id ASC");
        try {
            while (cursor.moveToNext()) {
                long id = cursor.getLong(cursor.getColumnIndexOrThrow("_id"));
                boolean fromMe = cursor.getInt(cursor.getColumnIndexOrThrow("from_me")) == 1;
                String type = cursor.getString(cursor.getColumnIndexOrThrow("type"));
                String content = cursor.getString(cursor.getColumnIndexOrThrow("content"));
                long timestamp = cursor.getLong(cursor.getColumnIndexOrThrow("timestamp"));
                result.add(new ChatMessage(id, peerId, fromMe, type, content, timestamp));
            }
        } finally {
            cursor.close();
        }
        return result;
    }
}
