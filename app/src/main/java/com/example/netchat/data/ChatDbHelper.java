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
 * ===== 聊天记录数据库（SQLite） =====
 *
 * <p>只有一张表 {@code messages}，所有消息按 {@code peer_id}（对方 deviceId）归档。
 * 设计上刻意保持极简：没有会话表、没有用户表、没有未读计数表。
 *
 * <p><b>线程约束（重要）</b>：{@link #insert} 和 {@link #load} 都是<b>同步</b>方法，
 * 内部直接操作磁盘。调用方必须保证它们在后台线程执行：
 * <ul>
 *   <li>{@code insert} 由 {@code ChatManager.persist()} 调用，运行在 WebSocket 的 IO 线程；</li>
 *   <li>{@code load} 由 {@code ChatManager.loadMessages()} 调用，运行在 ioExecutor 上。</li>
 * </ul>
 *
 * <p><b>单例原因</b>：SQLiteOpenHelper 内部维护着数据库连接与锁，
 * 多个实例会导致重复的建表/迁移检查和额外的连接开销。用 volatile + 双重检查锁保证全局唯一。
 */
public final class ChatDbHelper extends SQLiteOpenHelper {

    /** 数据库文件名，位于 /data/data/&lt;package&gt;/databases/ 下。 */
    private static final String DB_NAME = "netchat.db";

    /**
     * 数据库版本号。
     * <p>改表结构时必须 +1，否则 {@link #onUpgrade} 不会被触发，App 会拿着旧表结构跑新代码。
     */
    private static final int DB_VERSION = 1;

    /** 消息表名。 */
    private static final String TABLE_MESSAGES = "messages";

    /**
     * 单例引用。
     * <p>volatile 保证"构造完成"对其它线程可见（避免拿到半初始化对象），
     * 配合下面的双重检查锁使用。
     */
    private static volatile ChatDbHelper instance;

    /**
     * 获取全局唯一实例（懒加载 + 双重检查锁）。
     *
     * <p>为什么传进来的 Context 要转 {@code getApplicationContext()}：
     * SQLiteOpenHelper 会被单例长期持有，如果直接用 Activity 作 Context 会导致 Activity 泄漏。
     *
     * @param context 任意 Context
     * @return 单例，永不为 null
     */
    public static ChatDbHelper get(Context context) {
        if (instance == null) {                       // 第一次检查：无锁快路径
            synchronized (ChatDbHelper.class) {       // 只有 null 时才加锁
                if (instance == null) {               // 第二次检查：防止并发重复创建
                    instance = new ChatDbHelper(context.getApplicationContext());
                }
            }
        }
        return instance;
    }

    /** 私有构造：只允许通过 {@link #get(Context)} 获得实例。 */
    private ChatDbHelper(Context context) {
        // 第三个参数 CursorFactory 传 null 表示使用系统默认实现。
        super(context, DB_NAME, null, DB_VERSION);
    }

    /**
     * 数据库<b>首次创建</b>时回调（文件不存在时执行一次）。
     *
     * <p>表结构说明：
     * <table border="1">
     *   <tr><th>列</th><th>类型</th><th>含义</th></tr>
     *   <tr><td>_id</td><td>INTEGER PK AUTOINCREMENT</td><td>自增主键</td></tr>
     *   <tr><td>peer_id</td><td>TEXT</td><td>对方 deviceId，相当于会话 ID</td></tr>
     *   <tr><td>from_me</td><td>INTEGER</td><td>1=我发的，0=对方发的（SQLite 无 boolean）</td></tr>
     *   <tr><td>type</td><td>TEXT</td><td>"text" 或 "image"</td></tr>
     *   <tr><td>content</td><td>TEXT</td><td>文本，或图片的 Base64</td></tr>
     *   <tr><td>timestamp</td><td>INTEGER</td><td>毫秒时间戳</td></tr>
     * </table>
     */
    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_MESSAGES + " ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "peer_id TEXT NOT NULL, "
                + "from_me INTEGER NOT NULL, "
                + "type TEXT NOT NULL, "
                + "content TEXT NOT NULL, "
                + "timestamp INTEGER NOT NULL)");
        // 复合索引：查询永远是 "where peer_id=? order by timestamp"，
        // 这个索引让"取某个会话的历史消息"直接走索引扫描，不用全表排序。
        db.execSQL("CREATE INDEX idx_messages_peer ON " + TABLE_MESSAGES + "(peer_id, timestamp)");
    }

    /**
     * 数据库版本升高时回调（只在 {@link #DB_VERSION} 变大后第一次启动时执行）。
     *
     * <p><b>当前实现是"删表重建"</b>：简单粗暴，开发期够用，但用户的历史聊天记录会全部丢失。
     * 上线前应改成逐版本迁移，例如：
     * <pre>
     * if (oldVersion &lt; 2) db.execSQL("ALTER TABLE messages ADD COLUMN status INTEGER NOT NULL DEFAULT 0");
     * </pre>
     */
    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_MESSAGES);
        onCreate(db);
    }

    /**
     * 插入一条消息。
     *
     * <p>用 {@link ContentValues} + {@code insert()} 而不是拼 SQL 字符串，
     * 这样字段值会被正确转义（图片 Base64 里可能有引号、反斜杠等字符），
     * 天然避免 SQL 注入和转义错误。
     *
     * <p>注意：{@code insert} 返回新行主键，但这里有意忽略——
     * 内存中的 {@code ChatMessage.id} 保持 0，只有从库里读出来时才有真实主键。
     *
     * @param peerId    对方 deviceId
     * @param fromMe    是否我发的（内部转成 1/0）
     * @param type      "text" 或 "image"
     * @param content   文本或 Base64
     * @param timestamp 毫秒时间戳
     */
    public void insert(String peerId, boolean fromMe, String type, String content, long timestamp) {
        ContentValues values = new ContentValues();
        values.put("peer_id", peerId);
        values.put("from_me", fromMe ? 1 : 0);
        values.put("type", type);
        values.put("content", content);
        values.put("timestamp", timestamp);
        // getWritableDatabase() 首次调用会触发 onCreate/onUpgrade，之后复用同一连接。
        getWritableDatabase().insert(TABLE_MESSAGES, null, values);
    }

    /**
     * 读取与某个设备的全部历史消息，按时间正序返回（最老的在前，符合聊天界面从上到下的顺序）。
     *
     * <p>要点：
     * <ul>
     *   <li>排序用 {@code timestamp ASC, _id ASC}：同一毫秒内发的多条消息，
     *       再用自增主键保证顺序稳定（否则顺序可能随机）；</li>
     *   <li>用 {@code peer_id=?} 参数化查询，不做字符串拼接；</li>
     *   <li>Cursor 必须在 finally 里关闭，否则会泄漏并导致后续写入报 "too many open cursors"；</li>
     *   <li>图片消息会把整段 Base64 一并读进内存——消息多、图片多时这里是最容易卡住的地方。</li>
     * </ul>
     *
     * @param peerId 对方 deviceId
     * @return 消息列表，可能为空但不为 null
     */
    public List<ChatMessage> load(String peerId) {
        List<ChatMessage> result = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        // 参数说明：table, columns(null=全部), where, whereArgs, groupBy, having, orderBy
        Cursor cursor = db.query(TABLE_MESSAGES, null, "peer_id=?",
                new String[]{peerId}, null, null, "timestamp ASC, _id ASC");
        try {
            while (cursor.moveToNext()) {
                // getColumnIndexOrThrow：列名写错时立刻抛异常，而不是悄悄返回 -1。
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
