# NetChat 项目说明文档

> 局域网（同一 Wi-Fi / 热点）点对点聊天应用 · Android 原生 Java 实现
> 适用对象：需要快速读懂并接手本项目的人
> 代码规模：20 个 Java 文件（约 2,900 行）、6 个布局文件、13 个 drawable

---

## 0. 怎么读这份文档

| 你的目的 | 建议读哪几章 |
| --- | --- |
| 只想跑起来看看 | 第 1 章 + 第 13 章 |
| 要理解整体设计 | 第 3、4、5、6 章（架构 / 协议 / 时序 / 状态机） |
| 要改代码 | 第 7 章（逐模块精读）+ 第 14 章（二次开发指南） |
| 要找问题 | 第 12 章（已知问题）+ 第 13 章（排错手册） |
| 要背/要讲这个项目 | 第 11 章（设计亮点）+ 附录 A（常量速查） |

读代码的推荐顺序（自底向上，符合数据流方向）：

```
Protocol.java          ← 先有"有哪些消息类型"的概念
   ↓
PeerIdentity / NetUtils ← 我是谁、我的 IP
   ↓
PeerDiscovery          ← 怎么看到别人
   ↓
ChatServer / ChatClient ← 怎么连上别人
   ↓
ChatManager            ← 所有网络事件的收口（最核心，20KB）
   ↓
ChatDbHelper / ImageUtils
   ↓
MainActivity / ChatActivity / Adapter ← 界面怎么摆
```

---

## 1. 项目概览

### 1.1 这是什么

**NetChat 是一个没有服务器的局域网聊天 App。**

- 两台手机连同一个 Wi-Fi（或一台开热点、另一台连上），打开 App 就能在列表里看到对方设备；
- 点击设备名 → 弹出"是否同意聊天"的确认框 → 对方点同意后进入聊天界面；
- 支持**纯文本**和**图片**消息，消息落 SQLite，重进聊天界面能看到历史记录；
- 没有中心服务器、没有账号体系、没有公网穿透：所有通信都发生在这两台手机之间。

技术本质可以一句话概括：

> **UDP 广播做"找人"（设备发现），TCP/WebSocket 做"说话"（聊天），JSON 做应用层协议。**

### 1.2 功能清单

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| 局域网设备自动发现 | ✅ 已实现 | UDP 广播心跳，2.5 秒一次，8 秒没心跳即从列表移除 |
| 手动"重新扫描" | ✅ 已实现 | 立即补发一次 hello 广播 |
| 发起聊天申请 | ✅ 已实现 | WebSocket 建连 + `chat_request` |
| 对方同意 / 拒绝 / 正忙 三种应答 | ✅ 已实现 | `chat_accept` / `chat_reject` / `chat_busy` |
| 一对一文本聊天 | ✅ 已实现 | |
| 图片消息 | ✅ 已实现 | 相册选图 → 压缩 → JPEG Base64 塞进 JSON |
| 表情面板 | ✅ 已实现 | 24 个 emoji，点一下追加到输入框（不是自定义表情包） |
| 聊天记录持久化 | ✅ 已实现 | SQLite，按 `peer_id` 归档 |
| 消息气泡左右分栏 | ✅ 已实现 | 自己靠右、对方靠左，带 HH:mm 时间 |
| 主动结束会话 | ✅ 已实现 | 退出聊天界面即断开连接并发 `bye` |
| 群聊 / 多会话 | ❌ 未实现 | `ChatManager` 里 `activeSession` 是单例，同时只允许一个会话 |
| 消息已读回执、正在输入 | ❌ 未实现 | 协议里没有对应消息类型 |
| 断线重连 | ❌ 未实现 | 连接断了就是断了 |
| 传输文件 / 语音 | ❌ 未实现 | 只有 `text` 与 `image` 两种内容类型 |
| 加密 / 身份认证 | ❌ 未实现 | 明文 `ws://`，同一局域网内任何设备都能连你 |

### 1.3 运行前提与使用步骤

**前提（很重要，90% 的"搜不到对方"都出在这里）：**

1. 两台设备在**同一个二层局域网**：同一个 Wi-Fi，或 A 开热点 B 连 A；
2. 该局域网**没有开启 AP 隔离 / 客户端隔离**（很多校园网、酒店 Wi-Fi、部分路由器的"访客网络"默认开启，会导致设备互相看不见）；
3. 允许 App 使用网络（本项目没申请 `NEARBY_WIFI_DEVICES` 等运行时权限，`INTERNET` 属普通权限自动授予）；
4. 端口 8081 没有被其他 App 占用。

**使用步骤：**

1. 两台手机都安装并打开 NetChat；
2. 首屏顶部会显示 `本机 192.168.x.x · UDP 8081`，表示发现服务已启动；
3. 几秒内对方设备会出现在"附近设备"列表里（卡片显示设备名 + `IP:端口`）；
4. 点对方卡片 → 对方屏幕弹出"XX 想和你聊天" → 点"同意"；
5. 双方都进入聊天界面，开始发文字 / 图片；
6. 点左上角返回 → 连接断开，对方会收到"对方已断开连接"并退回列表。

### 1.4 技术栈与版本

| 项 | 值 | 出处 |
| --- | --- | --- |
| 语言 | Java 11（source/target 均为 11） | `app/build.gradle.kts` |
| minSdk | 24（Android 7.0） | 同上 |
| targetSdk / compileSdk | 36 | 同上 |
| 构建工具 | AGP 9.0.0 + Gradle 9.6.0 | `libs.versions.toml`、`gradle-wrapper.properties` |
| UI | 传统 View 体系（XML + AppCompatActivity），**不是 Compose** | 布局文件 |
| 设计规范 | Material 3（`Theme.Material3.*`、`MaterialAlertDialogBuilder`、`MaterialCardView`） | `themes.xml` |
| 列表 | RecyclerView + 手写 Adapter（未用 ListAdapter/DiffUtil） | `ui/` |
| WebSocket | `org.java-websocket:Java-WebSocket:1.6.0` | `libs.versions.toml` |
| 日志 | `slf4j-nop`（把 Java-WebSocket 的 slf4j 日志静默掉） | 同上 |
| 存储 | SQLite（`SQLiteOpenHelper` 手写 SQL，未用 Room） | `data/ChatDbHelper.java` |
| 图片 | `BitmapFactory` + `Base64`（未用 Glide/Coil） | `util/ImageUtils.java` |
| 第三方依赖 | 只有 2 个非 AndroidX：Java-WebSocket、slf4j-nop | `app/build.gradle.kts` |

> 说明：没有用 Retrofit/OkHttp，因为**不需要 HTTP API**；没有用 Room，因为只有一张表。

---

## 2. 目录结构与文件职责

```
Net_Chat_APP/
├── app/
│   ├── build.gradle.kts              # 模块配置：applicationId、SDK 版本、依赖
│   └── src/main/
│       ├── AndroidManifest.xml       # 权限（INTERNET、ACCESS_NETWORK_STATE）、两个 Activity
│       ├── java/com/example/netchat/
│       │   ├── NetChatApp.java               # Application：进程启动就拉起 WS 服务端
│       │   ├── MainActivity.java             # 首屏：设备列表 + 聊天申请弹窗
│       │   ├── ChatActivity.java             # 聊天界面：消息列表 + 输入区
│       │   ├── model/
│       │   │   ├── PeerDevice.java           # 一台被发现设备的不可变快照
│       │   │   └── ChatMessage.java          # 一条消息的不可变快照
│       │   ├── net/                          # ★ 网络层，项目核心
│       │   │   ├── Protocol.java             # 协议常量：端口、消息类型、字段名
│       │   │   ├── PeerDiscovery.java        # UDP 设备发现（心跳 + 超时清理）
│       │   │   ├── ChatServer.java           # WebSocket 服务端（常驻，收别人的申请）
│       │   │   ├── ChatClient.java           # WebSocket 客户端（主动发申请时临时建）
│       │   │   ├── ChatManager.java          # ★ 总调度：状态机 + 消息分发 + DB 落库
│       │   │   ├── ChatSession.java          # 已建立的会话（peer + socket）
│       │   │   └── PendingRequest.java       # 待处理的申请（含 reqId、方向）
│       │   ├── data/
│       │   │   └── ChatDbHelper.java         # SQLite：单表 messages + 索引
│       │   ├── ui/
│       │   │   ├── DeviceAdapter.java        # 设备列表适配器
│       │   │   └── MessageAdapter.java       # 消息列表适配器（左右两种 item）
│       │   └── util/
│       │       ├── PeerIdentity.java         # 本机身份：UUID deviceId + 机型名
│       │       ├── NetUtils.java             # 枚举本机非回环 IPv4
│       │       └── ImageUtils.java           # 图片三级压缩 → Base64
│       └── res/
│           ├── layout/  activity_main.xml、activity_chat.xml、item_device.xml、
│           │            item_message_left.xml、item_message_right.xml
│           ├── drawable/ 气泡背景 bg_bubble_left/right、输入框 bg_input、
│           │            在线圆点 bg_online_dot、头像底 bg_device_avatar、若干 ic_*
│           ├── values/   colors.xml、strings.xml（含 emoji_list 数组）、themes.xml
│           └── values-night/themes.xml      # 深色模式
├── gradle/libs.versions.toml         # 版本目录（Version Catalog）
├── settings.gradle.kts               # 仓库配置、include(":app")
└── gradle.properties                 # AndroidX、nonTransitiveRClass
```

**一句话记住每个包的职责：**

- `net`：所有"电波里的事"——找人、连人、说话、挂断；
- `model`：纯数据，无逻辑、无 Android 依赖（可单测）；
- `data`：落盘；
- `ui`：RecyclerView 的胶水层；
- `util`：三个小工具（我是谁 / 我的 IP / 图片压缩）。

---

## 3. 总体架构

### 3.1 分层视图

```
┌──────────────────────────────────────────────────────────┐
│ 表现层  MainActivity（设备列表）  ChatActivity（会话）      │
│         实现 PeerDiscovery.Listener / ChatManager.Listener │
└───────────────▲───────────────────────────▲───────────────┘
                │ 主线程回调（Handler.post）  │
┌───────────────┴───────────────────────────┴───────────────┐
│ 核心层  ChatManager（单例，唯一真相源）                     │
│   · 状态：activeSession / incomingPending / outgoingPending│
│   · 职责：超时管理、消息分发、落库、回调扇出                │
└───────┬───────────────────────┬───────────────────────────┘
        │                       │
┌───────▼─────────┐   ┌─────────▼──────────────────────────┐
│ 发现层           │   │ 传输层                              │
│ PeerDiscovery    │   │ ChatServer（常驻 WS 服务端 8081/TCP）│
│ UDP 8081 广播/单播│   │ ChatClient（临时 WS 客户端）         │
└─────────────────┘   └────────────────────────────────────┘
        │                       │
┌───────▼───────────────────────▼───────────────────────────┐
│ 数据层  ChatDbHelper（SQLite netchat.db · messages 表）     │
└───────────────────────────────────────────────────────────┘
```

### 3.2 三个"常驻/单例"对象

这是理解本项目的第一把钥匙：**整个 App 只有三样东西活得比 Activity 久**。

| 对象 | 创建时机 | 生命周期 | 说明 |
| --- | --- | --- | --- |
| `NetChatApp` | 进程启动 | 进程 | `Application`，在 `onCreate()` 里调用 `ChatManager.get(this).start()` 把 WS 服务端拉起来 |
| `ChatManager`（单例） | 首次 `get()` | 进程 | `volatile` + 双重检查锁。持有 `ioExecutor`（单线程池）、`mainHandler`、`db`、`identity` |
| `ChatDbHelper`（单例） | 首次 `get()` | 进程 | 同样双重检查锁 |

因此 **App 一启动就在 8081/TCP 监听**，即使用户停在首屏、甚至退到后台（`onStop` 之后），WS 服务端依然在跑——这样别人发起申请才能弹窗。只有**设备发现（UDP）**是跟着 `MainActivity` 的前后台走的（见 7.3）。

### 3.3 线程模型（容易踩坑，重点看）

| 线程 | 谁在用 | 干什么 |
| --- | --- | --- |
| **主线程（UI）** | Activity、Adapter、`mainHandler` | 所有界面更新；`ChatManager` 的所有 `notifyXxx` 都 `post` 到主线程执行 |
| **`netchat-discovery`** 线程 | `PeerDiscovery.receiveLoop()` | 阻塞在 `DatagramSocket.receive()`，`SoTimeout=1000ms` 轮询 `running` 标志 |
| **`netchat-discovery-timer`** | `PeerDiscovery` 的 `ScheduledExecutorService` | 每 2.5 秒发 hello + 清理过期设备；daemon 线程 |
| **`ioExecutor`**（单线程池） | `ChatManager` | 启动 `ChatServer`、所有 SQLite 读写、图片压缩（`runOnIo`） |
| **Java-WebSocket 内部线程** | `ChatServer` / `ChatClient` | 处理握手、收发帧；`onMessage` 回调在这些线程上触发 |

**关键约定：**

1. **网络回调 ≠ 主线程。** `ChatServer.onMessage()` 运行在 WS 的 IO 线程，所以 `ChatManager` 内部改状态（`activeSession` 等字段都声明为 `volatile`）是线程安全的，但**任何 UI 操作都必须 `post` 回主线程**——这正是 `ChatManager` 里那 9 个 `notifyXxx` 方法存在的理由。
2. **数据库只在 `ioExecutor` 上访问**（`loadMessages`、`persist` 都走这个池），避免主线程 IO。
3. 唯一的例外：`ChatActivity.onImagePicked()` 也是在 `ioExecutor` 上压缩，再 `runOnUiThread` 更新 UI。

### 3.4 为什么 UDP 和 WebSocket 都用 8081？

因为 **UDP 和 TCP 是两个独立的端口空间**，同一个数字不会冲突：

- `DatagramSocket` 绑的是 **8081/UDP**；
- `WebSocketServer` 绑的是 **8081/TCP**。

`Protocol.java` 的注释写得很清楚，且两边都设置了 `setReuseAddress(true)`，避免快速重启时 `BindException: Address already in use`。

> 潜在风险：端口是**硬编码常量**，一旦被别的 App 占用就会启动失败（UDP 侧会提示"UDP 端口 8081 已被占用"，WS 侧会走 `onServerError` 弹 Toast）。想做成更健壮的产品，应该改成"优先 8081，失败则随机端口并在 hello 报文里通告"——协议里其实**已经预留了 `wsPort` 字段**，只是发送端写死了 `Protocol.WS_PORT`。

---

## 4. 应用层协议

### 4.1 报文格式

**所有报文（UDP 发现报文 + WebSocket 聊天报文）都是 UTF-8 编码的单行 JSON 字符串**，靠 `type` 字段区分语义。没有长度前缀、没有二进制帧、没有自定义头。

共同字段：

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `type` | string | 消息类型，见 4.2 |
| `version` | int | 协议版本，当前恒为 `1` |

`ChatManager.base()` 在构造每个 WS 报文时都会带上 `version`；UDP 报文由 `PeerDiscovery.buildMessage()` 单独拼（也带 `version`）。

> 注意：**当前代码并不校验 `version`**，收到任何版本都按 v1 处理。改协议时要自己加版本判断。

### 4.2 消息类型总表

| type | 通道 | 方向 | 触发时机 | 发送方 | 接收方处理函数 |
| --- | --- | --- | --- | --- | --- |
| `hello` | UDP 广播 | 任意 → 广播地址 | 启动 & 每 2.5s | `PeerDiscovery.sendHello()` | `handlePacket()` → 记入 `peers` |
| `hello_ack` | UDP 单播 | 首次见到 hello 时回声 | 收到**新**设备的 hello | `handlePacket()` | 同上（也会刷新 lastSeen） |
| `chat_request` | WS | 申请方 → 被申请方 | 用户点了设备卡片且 WebSocket 打开成功 | `ChatManager.onClientOpened()` | `handleRequest()` |
| `chat_accept` | WS | 被申请方 → 申请方 | 用户点"同意" | `ChatManager.acceptIncoming()` | `handleAccept()` |
| `chat_reject` | WS | 被申请方 → 申请方 | 用户点"拒绝"、或申请超时 | `rejectIncoming()` / `scheduleIncomingTimeout()` | `handleReject()` |
| `chat_busy` | WS | 被申请方 → 申请方 | 对方已有会话/待处理申请 | `handleRequest()` 内 | `handleReject(busy=true)` |
| `text` | WS | 双向 | 点发送 / 收到 | `sendText()` | `handleMessage()` |
| `image` | WS | 双向 | 选图后 / 收到 | `sendImage()` | `handleMessage()` |
| `bye` | WS | 双向 | 主动结束会话 | `endChat()` | `handleBye()` |

### 4.3 各报文完整字段

#### ① `hello` / `hello_ack`（UDP）

```json
{
  "type": "hello",
  "version": 1,
  "deviceId": "0f3c1e6a-8f0e-4a3b-9a51-2c7d8b1f0a11",
  "name": "Xiaomi 14",
  "wsPort": 8081
}
```

| 字段 | 说明 |
| --- | --- |
| `deviceId` | 本机 UUID，首次启动生成并写入 SharedPreferences，**卸载重装才会变**；用它而不是 IP 作为设备唯一标识，所以 IP 变了也能认得出是同一台机器 |
| `name` | 展示名，由 `Build.MANUFACTURER + Build.MODEL` 拼成；若机型名已包含厂商名则不重复（如 `Xiaomi` + `Xiaomi 14` → 只显示 `Xiaomi 14`） |
| `wsPort` | 告诉对方"来这个 TCP 端口找我聊天" |

> ⚠️ 一个**实际存在的 bug**：`ChatManager.handleRequest()` 构造 `PeerDevice` 时用的是常量 `Protocol.WS_PORT`，而不是报文里的 `wsPort`（`PeerDiscovery` 侧倒是正确解析了 `wsPort`）。因为现在双方都写死 8081，所以看不出问题；一旦支持动态端口，这里必须改成读报文。

#### ② `chat_request`（WS）

```json
{
  "version": 1,
  "type": "chat_request",
  "from": "0f3c1e6a-...",
  "name": "Xiaomi 14",
  "reqId": "9b2f4c7d-5a1e-4f83-b0d6-77aa10c3ee52"
}
```

- **`reqId` 是本次申请的身份证**：`chat_accept` / `chat_reject` / `chat_busy` 必须原样带回，接收方靠它匹配"这是对我哪个申请的回答"（`handleAccept` 里 `request.reqId.equals(...)`）。不匹配就静默丢弃——防止迟到/伪造的应答串话。

#### ③ `chat_accept` / `chat_reject` / `chat_busy`（WS）

```json
{ "version":1, "type":"chat_accept", "from":"<deviceId>", "reqId":"<原样带回>" }

{ "version":1, "type":"chat_reject", "from":"<deviceId>", "reqId":"...", "reason":"拒绝" }

{ "version":1, "type":"chat_busy",   "from":"<deviceId>", "reqId":"...", "reason":"对方正忙" }
```

`reason` 目前只是给人看的字符串，**代码不解析它**（`busy` 与否由 `type` 决定）。

#### ④ `text`（WS）

```json
{
  "version": 1,
  "type": "text",
  "from": "0f3c1e6a-...",
  "msgId": "c1a7...",
  "ts": 1766500000123,
  "content": "你好"
}
```

- `ts` 是发送方本地时间戳（毫秒），接收方**直接采用**发送方的 `ts` 而不是本地收包时间，这样两边显示的时间一致；
- `msgId` 已生成但**当前没有用于去重**（见第 12 章）。

#### ⑤ `image`（WS）

```json
{
  "version": 1,
  "type": "image",
  "from": "0f3c1e6a-...",
  "msgId": "...",
  "ts": 1766500000123,
  "mime": "image/jpeg",
  "data": "/9j/4AAQSkZJRgABAQAAAQABAAD..."
}
```

- 图片不走文件传输，而是**压缩后转 JPEG Base64 字符串塞进 JSON**；
- `mime` 固定 `image/jpeg`；
- 体积约束：最长边 ≤1280px、Base64 前的字节数目标 ≤380KB（详见 7.11）。所以单条 WS 文本帧大小大致在 500KB 量级。

#### ⑥ `bye`（WS）

```json
{ "version":1, "type":"bye", "from":"<deviceId>" }
```

---

## 5. 完整运行流程

### 5.1 冷启动

```
用户点图标
  → NetChatApp.onCreate()
      → ChatManager.get(this).start()
          → ioExecutor: new ChatServer(this) → setReuseAddr(true) → start()
              → 8081/TCP 开始监听；成功后回调 ChatManager.onServerStarted() → post 到主线程
  → MainActivity.onCreate()
      → PeerIdentity.load()  读/生成 deviceId
      → ChatManager.get(this).start()  （幂等，started 标志直接返回）
      → 绑定视图、设置 Adapter、设置"重新扫描"监听
  → MainActivity.onStart()
      → chatManager.addListener(this)          ← 成为网络事件的订阅者
      → devices.clear() → startDiscovery()
          → new PeerDiscovery(identity, this).start() → 起 netchat-discovery 线程
      → 若此时已存在 incomingPending（后台曾有人申请）→ 立刻重新弹窗
```

### 5.2 设备发现（心跳循环）

```
netchat-discovery 线程：
  DatagramSocket(null) → setReuseAddress(true) → setBroadcast(true) → bind(:8081/UDP)
  setSoTimeout(1000)
  → 回调 onStarted("192.168.1.7")
  → 起 timer 线程，立即执行、之后每 2500ms：
        sendHello()           发给 255.255.255.255 + 所有网卡的广播地址
        cleanupExpiredPeers() 清掉 lastSeen 超过 8000ms 的设备
  → while(running): receive() 阻塞收包 → handlePacket()
```

`handlePacket()` 的判定顺序（每一步都是"不满足就丢包"，很典型的防御式写法）：

1. JSON 解析失败 → 丢；
2. `type` 不是 `hello` / `hello_ack` → 丢；
3. `deviceId` 为空 **或等于自己** → 丢（自己收自己的广播是正常现象，因为广播会回环到本机）；
4. `name` 空 → 用 `"Android 设备"`；超过 40 字符截断；
5. `wsPort` 非法（≤0 或 >65535）→ 回退 8081；
6. 用 `packet.getAddress()` 得到发送方 IP（**不信任报文里的任何 IP 字段，只信网络层源地址**）；
7. 写入 `peers` 映射（key = deviceId）；
8. 如果这是**第一次**见到该 deviceId（`previous == null`），单播回一个 `hello_ack`；
9. 如果 `name` / `host` / `wsPort` 有变化（`sameEndpoint()` 为 false）→ 通知 UI 刷新；只有 `lastSeen` 变化时**不刷新**，避免每 2.5 秒重建一次列表。

> 为什么"只在第一次回 ack"？因为双方都在广播，如果每次都回 ack，N 台设备会变成 O(N²) 的报文风暴。有了 ack，对方即使没收到我的 hello，也能因为收到我的 ack 而把我加进列表——这就是 ack 的真正作用：**双向发现兜底 + 加快首轮发现速度**。

### 5.3 发起聊天（A 侧，主动方）

```
A 的 MainActivity.onDeviceClicked(peer)
  → chatManager.isBusy()?  是 → Toast"当前有聊天进行中" 并 return
  → chatManager.requestChat(peer)                （主线程）
      重入检查：已有 activeSession/同一个人 → 直接跳转；不同人 → "请先结束当前聊天"
               已有 incoming/outgoingPending → "已有待处理的聊天请求"
      reqId = UUID
      outgoingPending = PendingRequest(reqId, peer, socket=null, incoming=false)
      scheduleOutgoingTimeout(20s)
      new ChatClient(peer, reqId, this).connect()
          → ws://<peer.host>:8081，setConnectionLostTimeout(30s)

WebSocket 打开
  → ChatClient.onOpen() → ChatManager.onClientOpened()
      （校验 outgoingPending 还在、reqId 一致、socket 是同一个 —— 否则直接关掉这条连接）
  → 发送 chat_request
```

对方应答后：

| 收到 | 处理 | 结果 |
| --- | --- | --- |
| `chat_accept` | `handleAccept()` | `outgoingPending=null`、取消超时、`activeSession = new ChatSession(peer, conn)`、回调 `onChatEstablished` → 打开 `ChatActivity` |
| `chat_reject` | `handleReject(busy=false)` | 清 pending、关 socket、Toast"对方拒绝了你的聊天请求" |
| `chat_busy` | `handleReject(busy=true)` | 同上，Toast"对方正忙，请稍后再试" |
| 20 秒无应答 | 超时任务 | 清 pending、关 socket、Toast"对方未响应" |

### 5.4 接收聊天（B 侧，被动方）

```
B 的 ChatServer.onMessage()（WS IO 线程）
  → ChatManager.handleIncoming()  解析 JSON，switch(type)

case chat_request → handleRequest(conn, json):
     reqId 为空 → 丢掉
     B 已有 activeSession / outgoingPending / incomingPending
         → 回 chat_busy，然后 close(conn)              ← 不做"排队"，直接拒绝
     from 为空 或 from == 自己的 deviceId → close（自己连自己）
     构造 PeerDevice(deviceId, name, remoteHost(conn), 8081, now)
     incomingPending = 该请求
     scheduleIncomingTimeout(60s)     ← 对方申请后 60 秒不处理就自动回 reject
     回调 onIncomingRequest → MainActivity 弹 AlertDialog（setCancelable(false)）
```

用户点"同意"（`acceptIncoming()`）：

```
incomingPending = null → 取消超时 → 发 chat_accept → activeSession = new ChatSession(peer, 同一个 conn)
→ 回调 onChatEstablished → 打开 ChatActivity
```

注意 B 侧**复用的是对方发起请求时建立的那条 WS 连接**，没有反向新建连接。所以：

- 一条会话 = **一条 TCP 连接**；
- 谁是 TCP 客户端（A 侧 `ChatClient`），谁就是"申请方"；
- B 侧的 `ChatServer` 相当于"被叫方接听"。

用户点"拒绝"：发 `chat_reject` 然后关闭连接。

### 5.5 文本消息

```
发送方 ChatActivity.sendText()
  → 本地先 add 一条 ChatMessage(fromMe=true) 到 Adapter（乐观更新，界面立刻出现）
  → ChatManager.sendText(text)
      → persist() 写 DB
      → 发 {"type":"text",...}

接收方 handleMessage()
  → 校验 session 非空且 socket 匹配（防止别的连接往这条会话里灌消息）
  → 校验 from != 自己（防止自回环）
  → 按 type 取 content 或 data（image 用 data 字段）
  → persist() 写 DB
  → 回调 onMessageReceived → ChatActivity 判断 peerId 一致才 add 到列表
```

> 这里有个易混点：**发送方在 `ChatActivity` 里 add 了一次，`ChatManager.sendText()` 里没有再回调 `onMessageReceived`**（只有收到对端消息才回调），所以自己发的消息不会重复显示。

### 5.6 图片消息

```
点图片按钮 → ActivityResultContracts.PickVisualMedia 拉起系统相册（不需要 READ_MEDIA_IMAGES 权限，这是 Photo Picker 的好处）
  → onImagePicked(uri)
      → manager.runOnIo(...)            在 ioExecutor 上压缩，避免卡 UI
          ImageUtils.compressToBase64()  见 7.11
          → runOnUiThread: 本地 add 气泡 → ChatManager.sendImage(base64)
              → persist 写 DB  → 发 {"type":"image","data":"<base64>"}

接收方 handleMessage(): content = json.optString("data")，其余同文本
MessageAdapter.onBindViewHolder(): Base64.decode → BitmapFactory.decodeByteArray → setImageBitmap
```

### 5.7 结束 / 异常断开

| 场景 | 触发链 |
| --- | --- |
| 用户点返回 | `ChatActivity.finish()` → `onDestroy()`（`isFinishing() && !isChangingConfigurations()`）→ `ChatManager.endChat()` → 发 `bye` → `activeSession=null` → 关 socket → 回调 `onChatEnded` |
| 对端收到 `bye` | `handleBye()` → 清 session、关 socket、回调 `onPeerDisconnected(peerId)` → `ChatActivity` Toast"对方已断开连接" + `finish()` |
| 网络断开 / 对端杀进程 | WS 的 `onClose`/`onError` → `ChatManager.onSocketClosed()` → 若该 socket 是 activeSession 的 → 清 session、回调 `onPeerDisconnected` |
| 申请阶段对端掉线 | `onSocketClosed()` 命中 `outgoingPending` → "连接已断开"；命中 `incomingPending` → "对方已取消请求" |
| 旋转屏幕 | `onDestroy` 里 `isChangingConfigurations()` 为 true，**不会** `endChat`，连接保持 |

---

## 6. 状态机（ChatManager 的四个状态）

`ChatManager` 本质上就是一个四态机，三个字段组合出全部状态：

| 状态 | `activeSession` | `incomingPending` | `outgoingPending` | 说明 |
| --- | --- | --- | --- | --- |
| **空闲** | null | null | null | 可发起、可接受 |
| **我正在申请** | null | null | 有 | 等 accept/reject/busy/20s 超时 |
| **别人在申请我** | null | 有 | null | 弹窗待用户操作，60s 后自动拒绝 |
| **会话中** | 有 | null | null | 收发消息，`isBusy()` 为 true |

```
                    requestChat()                chat_accept / 自己 acceptIncoming()
      ┌────────┐ ───────────────► ┌──────────┐ ─────────────────────► ┌────────┐
      │  空闲   │                │ 我正在申请 │                        │ 会话中  │
      └────────┘ ◄─────────────── └──────────┘                        └────────┘
          ▲      reject/busy/20s超时/断开                                  │
          │                                                              │ bye / 断开 / endChat()
          │  reject / 60s超时                                            │
          │                                                              ▼
          │        ┌──────────────┐                               ┌────────┐
          └─────── │ 别人在申请我   │ ◄── handleRequest()           │  空闲   │
                   └──────────────┘                               └────────┘
```

**`isBusy()` = `activeSession != null || incomingPending != null || outgoingPending != null`**，这是"同时只允许一个会话"这一产品约束的唯一实现点：

- 首屏点设备前先查 `isBusy()`；
- 收到别人的 `chat_request` 时也要查，忙就回 `chat_busy`。

想升级成多会话，就得把这三个单值字段换成 Map/List，并把 `ChatActivity` 绑定到具体 session（第 14 章会讲）。

---

## 7. 模块逐一精读

### 7.1 `NetChatApp`

```java
public final class NetChatApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        ChatManager.get(this).start();   // 进程一起来就监听 8081/TCP
    }
}
```

3 行代码，但决定了产品体验：**App 打开过之后，即使停在首屏也能被别人的申请"叫醒"**（严格说是被 Application 里常驻的 WS 服务端接住，Activity 在 `onStart` 时补弹窗）。

### 7.2 `PeerIdentity` / `NetUtils`

**`PeerIdentity.load(context)`**：

- `SharedPreferences("netchat_identity")` 里取 `device_id`，没有就 `UUID.randomUUID()` 生成并 `apply()`；
- 设备名 = `MANUFACTURER + " " + MODEL`，做了两个修正：机型为空兜底 `"Android 设备"`；机型已含厂商名（`model` 以小写 `manufacturer` 开头）则不重复拼接；
- 方法加了 `synchronized`，防止并发首次调用生成两个 UUID。

**为什么不用 MAC/AndroidID？** 因为 Android 10+ 已禁止读取真实 MAC，`ANDROID_ID` 虽然可用但语义上偏"设备"而非"应用实例"。用自己生成的 UUID 最简单，且**由 App 完全掌控**。

**`NetUtils.localIpv4Addresses()`**：遍历所有 `NetworkInterface`，过滤 `!isUp()`、`isLoopback()`、非 `Inet4Address`、链路本地地址（169.254.x.x），去重后返回。只用于界面显示"本机 IP"，**不参与通信**——这是一个常见误解点：即使这里显示空（比如没连 Wi-Fi），UDP 发现也可能已经起来了。

### 7.3 `PeerDiscovery`（设备发现）

**职责**：UDP 广播找设备、维护在线表、把变化通知 UI。

**公开 API**

| 方法 | 作用 |
| --- | --- |
| `start()` | 幂等启动：清空 peers、起接收线程 |
| `stop()` | 幂等停止：关 socket、关 timer、`join(2000)` 等接收线程退出 |
| `isRunning()` | 给"重新扫描"按钮用 |
| `broadcastNow()` | 往 timer 线程丢一个"立刻发 hello"的任务 |

**内部结构**

- `ConcurrentHashMap<String, PeerDevice> peers`：deviceId → 设备快照；
- `AtomicBoolean running`：所有循环的开关（`receive()` 用 `SoTimeout` 每 1 秒检查一次）；
- `lifecycleLock`：保护 start/stop 并发；
- `socket` / `scheduler` 都是 `volatile`，因为会被多线程读写。

**广播地址怎么算（`broadcastTargets()`）**

1. 先无条件加 `255.255.255.255`（受限广播，链路层广播到本网段所有主机）；
2. 再遍历所有 `NetworkInterface`，把每个 `InterfaceAddress.getBroadcast()`（定向广播，如 `192.168.1.255`）都加进来。

**为什么要两种都发？** Android 上部分机型/系统会丢弃发往 `255.255.255.255` 的包（尤其是多网卡、或有 VPN 时），此时定向广播能救回来。`LinkedHashSet` 去重后一起发，单个网卡发送失败只 `ignored`，不影响其他网卡。

**超时清理（`cleanupExpiredPeers()`）**

```java
if (now - device.lastSeen > 8000 && peers.remove(entry.getKey(), device)) { 通知 onDeviceRemoved }
```

用 `remove(key, value)` 的两参数版本做 **CAS 式删除**：如果这期间设备刚好又发来心跳（value 被替换成新对象），删除会失败，避免误删活跃设备。这是个小而漂亮的无锁技巧。

**几个设计细节**

- 收到自己的广播：靠 `identity.deviceId.equals(deviceId)` 过滤；
- `BUFFER_SIZE = 2048`：发现报文很短（约 150 字节），2048 足够；
- `fail()` 会把 `running` 置 false 并回调 `onError`，之后 `stop()` 也不会再重复关闭；
- `stop()` 在当前线程 `join` 接收线程 2 秒——在 `onStop()` 里调用，极端情况下可能造成轻微卡顿（见第 12 章）。

**与 Activity 生命周期的绑定**

```
MainActivity.onStart  → startDiscovery()（每次都 new 一个 PeerDiscovery 实例）
MainActivity.onStop   → discovery.stop()
```

所以进入聊天界面后**设备发现会暂停**（因为 MainActivity 进了 onStop），但 WS 服务端不受影响。这是符合直觉的省电设计：聊天时不需要继续广播。

### 7.4 `ChatServer` / `ChatClient`

两者都是 `org.java-websocket` 的薄封装，**只做转发，不含业务逻辑**（业务全在 `ChatManager`）。这是本项目的分层关键：网络库和业务解耦，将来换 Netty/OkHttp 只需重写这两个类。

**`ChatServer extends WebSocketServer`**

| 回调 | 转发到 |
| --- | --- |
| `onStart()` | `manager.onServerStarted()` |
| `onMessage(conn, msg)` | `manager.handleIncoming(conn, msg)` |
| `onClose(...)` | `manager.onSocketClosed(conn)` |
| `onError(conn, ex)` | `manager.onSocketError(conn, ex)` → 记录日志后按 `onSocketClosed` 处理 |
| `onOpen(...)` | 空实现（"具体业务由第一个 chat_request 消息驱动"） |

> `onOpen` 空着是有意为之：**服务端不记录"谁连上来了"**，只有收到合法 `chat_request` 才认为有意义。这样任何随手扫端口的程序连上来都不会产生状态。

**`ChatClient extends WebSocketClient`**

- 构造时就把 URI 定好：`ws://<host>:<wsPort>`；
- `setConnectionLostTimeout(30)`：30 秒收不到任何帧就判定连接丢失（WebSocket 自带 ping/pong）；
- `onOpen` → `manager.onClientOpened(this, peer, reqId)`，由 manager 决定是否真的发 `chat_request`。

### 7.5 `ChatManager`（核心，20KB）

**类结构**

```
ChatManager
├── Listener 接口（9 个回调）        ← UI 订阅网络事件
├── LoadCallback 接口                ← 异步读 DB 回调
├── 单例：volatile instance + DCL
├── 字段
│     appContext / identity / db
│     mainHandler（主线程 Handler）
│     ioExecutor（单线程池）
│     listeners（CopyOnWriteArrayList，可安全遍历时增删）
│     server / started
│     activeSession / incomingPending / outgoingPending
│     incomingTimeout / outgoingTimeout（Runnable 句柄，用于取消）
├── 生命周期：start()
├── 监听器管理：addListener / removeListener / runOnIo
├── 业务 API：requestChat / acceptIncoming / rejectIncoming / sendText / sendImage
│             endChat / loadMessages / isBusy / getActiveSession / getIncomingPending
├── 网络入口：onServerStarted / onClientOpened / handleIncoming / onSocketClosed / onSocketError
├── 内部处理：handleRequest / handleAccept / handleReject / handleMessage / handleBye / persist
├── 超时：scheduleOutgoingTimeout / cancelOutgoingTimeout / scheduleIncomingTimeout / cancelIncomingTimeout
├── 工具：remoteHost / sendJson / closeSocket
├── 报文构造：buildRequest / buildAccept / buildReject / buildBusy / buildBye
│             buildTextMessage / buildImageMessage / base / put
└── 通知扇出：notifyServerStarted / ... / notifyChatEnded（共 9 个）
```

**9 个 Listener 回调的语义**

| 回调 | 什么时候触发 | 谁关心 |
| --- | --- | --- |
| `onServerStarted()` | WS 服务端启动成功 | 目前无人使用（空实现） |
| `onServerError(msg)` | 启动失败（端口占用等） | `MainActivity` → Toast |
| `onIncomingRequest(req)` | 收到别人的 `chat_request` | `MainActivity` → 弹窗 |
| `onChatEstablished(peer)` | 会话建立（自己 accept 成功 或 别人 accept 我） | 双方 `MainActivity` → 跳 `ChatActivity` |
| `onRequestRejected(msg)` | 对方拒绝/正忙 | `MainActivity` → Toast + 恢复状态栏文案 |
| `onRequestFailed(msg)` | 超时、连不上、断线、别人取消 | 同上 |
| `onMessageReceived(msg)` | 收到对端消息 | `ChatActivity` → 追加气泡 |
| `onPeerDisconnected(peerId)` | 会话中连接断开 | `ChatActivity` → 提示并退出 |
| `onChatEnded(peerId)` | 自己主动结束 | `ChatActivity` → 退出 |

**`sendJson()` 的防御**

```java
if (socket == null || !socket.isOpen()) return;
try { socket.send(json.toString()); } catch (Exception ignored) {}
```

"连接可能刚好关闭"——网络代码里这种 TOCTOU 是常态，与其抛异常不如静默丢弃（消息本身已落库，界面不会丢内容）。**代价是：没有发送失败的反馈机制**，弱网下消息可能显示为"已发送"但对方没收到（见第 12 章）。

**`remoteHost(conn)`**：从 `getRemoteSocketAddress()` 取对端 IP，取不到返回 `"unknown"`。注意这是**服务端视角看到的那条 TCP 连接的源地址**，比 UDP 报文里的地址更可信。

### 7.6 `ChatSession` / `PendingRequest`

两个极简值对象，作用是把"状态"从散落的字段收拢成可读对象：

```java
ChatSession   { PeerDevice peer; WebSocket socket; }        // 会话 = 谁 + 走哪条连接
PendingRequest{ String reqId; PeerDevice peer; WebSocket socket; boolean incoming; }
```

`PendingRequest.socket` 是**非 final 的**：主动申请时先 new 出对象，`connect()` 之后再回填 `ChatClient` 实例（因为 connect 需要知道这个对象）。`incoming` 标志区分方向，方便统一处理。

### 7.7 `MainActivity`（首屏）

**它同时实现了两个 Listener**：`PeerDiscovery.Listener` + `ChatManager.Listener`，因为首屏既关心"附近有谁"，也关心"有没有人找我 / 我的申请有没有回音"。

**关键生命周期**

```java
onCreate(): 绑视图 → chatManager.start() → 建 Adapter → 设置"重新扫描"
onStart():  discoveryActive = true → devices.clear() → 注册 ChatManager 监听
            → startDiscovery()
            → 若 chatManager.getIncomingPending() != null → 立刻补弹窗 ★
onStop():   discoveryActive = false → discovery.stop() → 移除 ChatManager 监听
onDestroy(): 再 stop 一次 discovery（兜底）
```

★ 这一行很关键：用户在聊天界面时，别人发来申请 → `ChatManager` 已回 `chat_busy`（因为忙）；但在**申请弹窗弹出时用户按了 Home 键**的场景下，`incomingPending` 还在，回到 App 时能补弹窗，不会"请求凭空消失"。

**`discoveryActive` 这个布尔标志的作用**：`discovery.stop()` 之后，可能还有已 `post` 到主线程队列的回调在路上，标志位让这些迟到回调直接 return，避免把已销毁的状态写回 UI。

**列表维护**：`devices` 是普通 `ArrayList`，所有增删改都在主线程进行（因为 `PeerDiscovery` 保证回调在主线程）。排序规则：**先按设备名不区分大小写，再按 IP**。

**弹窗**

```java
new MaterialAlertDialogBuilder(this)
    .setTitle("聊天请求")
    .setMessage(name + "（" + host + "）想和你聊天")
    .setPositiveButton("同意", → chatManager.acceptIncoming())
    .setNegativeButton("拒绝", → chatManager.rejectIncoming())
    .setCancelable(false)      // 必须明确选择，防误触/防漏处理
    .show();
```

`setCancelable(false)` 配合 60 秒服务端超时，构成"既不会漏处理，也不会永久挂住"的组合。

### 7.8 `ChatActivity`（会话界面）

**入参**（都由 `MainActivity.startChatActivity()` 通过 Intent 传）：`device_id`、`name`、`host`、`port`。注意 `ChatActivity` **不自己发起连接**，它假设连接已由 `ChatManager` 建好——所以它是"会话的视图"，不是"会话的拥有者"。

**三件套生命周期**

```java
onStart():  addListener(this) → loadMessages(peerId, → submit + 滚到底)
onStop():   removeListener(this)
onDestroy(): if (isFinishing() && !isChangingConfigurations()) manager.endChat();   // 退出即挂断
```

**输入区**

- `sendText()`：`trim()` 后为空直接 return；先本地 add（乐观更新），再交给 manager；
- `emojiButton`：切换一个 `HorizontalScrollView` 的可见性，emoji 由 `strings.xml` 的 `emoji_list` 数组在 `buildEmojiPanel()` 里**动态生成 TextView**（24 个，`textSize=22sp`，点一下 `input.append(emoji)`）；
- `imageButton`：`ActivityResultContracts.PickVisualMedia` + `ImageOnly`，走系统 Photo Picker（**Android 13+ 无需读媒体权限**，低版本由 AndroidX 自动兼容）。

**Insets 处理**（写得挺细）

```java
Insets systemBars = ...; Insets ime = ...;
int bottom = Math.max(systemBars.bottom, ime.bottom);
v.setPadding(left, top, right, bottom);
```

取系统栏和输入法的**较大值**作为底部内边距，配合 Manifest 里的 `adjustResize`，保证键盘弹出时输入框不被挡住。

**滚动策略**：`LinearLayoutManager.setStackFromEnd(true)` + `scrollToPosition(count-1)`，简单可靠（没有用 `smoothScrollToPosition`，避免历史消息多时的长距离滚动抖动）。

### 7.9 `DeviceAdapter` / `MessageAdapter`

**`DeviceAdapter`**：单 ViewType，绑定 `name` + `endpoint()`（`host:port`），点击回调通过构造传入的 `OnDeviceClickListener` 上抛。内部维护自己的 `List` 副本 + `submit()` 全量替换 + `notifyDataSetChanged()`。

**`MessageAdapter`**：双 ViewType

```java
getItemViewType(pos) = messages.get(pos).fromMe ? VIEW_TYPE_RIGHT(1) : VIEW_TYPE_LEFT(0)
```

→ 分别 inflate `item_message_right.xml` / `item_message_left.xml`（两个布局几乎一样，只有气泡背景和对齐方向不同：`bg_bubble_right` / `bg_bubble_left`）。

绑定逻辑：

```java
holder.time.setText(HH:mm);
if (type == "image") { 隐藏文字、显示 ImageView、Base64 解码后 setImageBitmap（失败则显示 ic_image 占位） }
else                 { 隐藏图片、显示文字 }
```

> 这里的 Base64 解码 + 位图解码发生在 `onBindViewHolder`，也就是**主线程**。图片多时列表滚动会掉帧（见第 12 章）。

### 7.10 `ChatDbHelper`（SQLite）

**表结构**

```sql
CREATE TABLE messages (
    _id       INTEGER PRIMARY KEY AUTOINCREMENT,
    peer_id   TEXT    NOT NULL,       -- 对方的 deviceId
    from_me   INTEGER NOT NULL,       -- 1=我发的 0=对方发的
    type      TEXT    NOT NULL,       -- "text" | "image"
    content   TEXT    NOT NULL,       -- 文本内容，或图片的 Base64
    timestamp INTEGER NOT NULL        -- 毫秒时间戳
);
CREATE INDEX idx_messages_peer ON messages(peer_id, timestamp);
```

- 数据库名 `netchat.db`，版本 `1`；
- **只有一张表，没有会话表**——会话列表信息（设备名/IP）没有持久化，只存在内存的 `PeerDiscovery.peers` 里。所以**重启 App 后看不到历史会话入口**（历史消息还在库里，但没有 UI 去读它，除非再次和同一台设备建立会话）；
- `onUpgrade()` 直接 `DROP TABLE` 重建 —— 开发期省事，**上线前必须改成迁移脚本**；
- `insert()` / `load()` 都是同步方法，调用方负责放到 `ioExecutor` 上（`ChatManager.persist()` 在 WS 回调线程调用，`loadMessages()` 在 ioExecutor 调用）；
- `load()` 排序：`timestamp ASC, _id ASC`（同一毫秒内的顺序也稳定）。

**图片怎么存**：直接把 Base64 字符串塞进 `content TEXT` 字段。一条 380KB 的图 → Base64 后约 507KB 文本 → SQLite 里就是一坨 500KB 的字符串。这是**当前最大的技术债**（第 12 章给了改法）。

### 7.11 `ImageUtils`（三级压缩）

目标：**在保证能看清的前提下，把图片压到适合塞进一条 JSON 文本帧的大小。**

```java
MAX_DIMENSION = 1280;          // 最长边上限（px）
MAX_BYTES     = 380 * 1024;    // 压缩后的字节上限
初始 quality  = 72;            // JPEG 质量
```

三步：

1. **`inJustDecodeBounds` 预读尺寸**（只读文件头，不分配 Bitmap 内存）→ `calculateSampleSize()` 算出 `inSampleSize`（2 的幂，保证 `最长边/(sample*2) >= 1280` 为止），再真正解码。**先降采样再缩放**，避免一张 4000×3000 的原图直接把内存撑爆（4000×3000×4 ≈ 48MB，足够 OOM）。
2. **`scaleDown()` 等比缩放到最长边 ≤1280**。
3. **质量二分下降**：以 72 压一次，若仍超过 380KB 且质量 >40，则每次减 10 重压（72→62→52→42，必要时到 32）。

最后 `Base64.encodeToString(data, Base64.NO_WRAP)`——**必须 `NO_WRAP`**，否则 Base64 会插入换行符，虽然 JSON 能转义，但白白多出字符且解码端容易出错。

内存管理细节：`scaled != bitmap` 时 `bitmap.recycle()`，最后 `scaled.recycle()` —— 手动回收是必要的，因为这里可能连续处理多张图。

**数量级估算**：1280×720 的 JPEG 在 quality 72 下大约 120–250KB，多数照片一次就能过关；只有噪点极多的照片才会进到降质量循环。

---

## 8. 数据存储总览

| 数据 | 存放位置 | 生命周期 | 说明 |
| --- | --- | --- | --- |
| `deviceId` | SharedPreferences `netchat_identity` | 卸载前永久 | UUID |
| 设备名 | 运行时从 `Build` 派生 | 每次启动重算 | 没有"改昵称"入口 |
| 聊天消息 | SQLite `netchat.db` / `messages` | 永久（除非清数据） | 含图片 Base64 |
| 在线设备表 | 内存 `PeerDiscovery.peers` | 进程内 | 8 秒滑出 |
| 当前会话 | 内存 `ChatManager.activeSession` | 进程内 | 进程死即断 |
| 待处理申请 | 内存 `ChatManager.*Pending` | 20s / 60s | 不落盘 |

---

## 9. UI 与资源

**首屏（`activity_main.xml`）**：`ConstraintLayout` 垂直三段

1. Header：`NetChat` 大标题 + 副标题 `局域网聊天 · 同一热点下自动发现` + `statusText`（显示本机 IP / UDP 状态）
2. 分区行：`附近设备（N）` + `MaterialButton` 文字按钮"重新扫描"（带 `ic_refresh` 图标）
3. 内容区：`FrameLayout` 叠放 `RecyclerView` 与空状态 `LinearLayout`（`ProgressBar` + 标题 + 副标题三行引导文案），用 `visibility` 切换

**会话屏（`activity_chat.xml`）**：`LinearLayout` 垂直

- 顶栏：返回按钮 + 两行标题（设备名 / `IP:端口`）
- `RecyclerView`（`layout_weight=1` 撑满）
- 可折叠 emoji 面板（`HorizontalScrollView`，默认 `gone`）
- 输入栏：`EditText`（`textMultiLine`，`maxLines=5`，背景 `bg_input`）+ emoji / 图片 / 发送三个 `ImageButton`（48dp，符合触摸目标规范）

**样式与主题**

- `Theme.NetChat` 继承 Material 3，`values-night/themes.xml` 提供深色变体；
- 颜色全部用 `?attr/colorPrimary` / `?attr/colorSurface` / `?attr/colorOnSurfaceVariant` 等**语义色**，不写死色值 → 深色模式自动适配；
- 气泡、输入框、在线圆点、设备头像底都是 `drawable/*.xml` 的 `<shape>`（圆角 + 纯色），没有用 9-patch，改圆角半径直接改 XML；
- Edge-to-Edge 开启，Activity 里用 `ViewCompat.setOnApplyWindowInsetsListener` 手动加 padding（这是 Android 15+ 强制 edge-to-edge 之后的推荐写法）。

**字符串**：全部集中在 `strings.xml`，带格式化占位符（`%1$s`、`%2$d`），**除了一处**：`device_click_next` 这句"聊天申请功能将在下一步接入"是早期版本的遗留文案，代码已不再引用，可以删。

---

## 10. 构建配置

**`app/build.gradle.kts` 要点**

```kotlin
namespace = "com.example.netchat"     // 与 package 一致，R 类包名
compileSdk { version = release(36) { minorApiLevel = 1 } }   // Android 16 (Baklava)
minSdk = 24                           // Android 7.0，覆盖约 98% 设备
targetSdk = 36
sourceCompatibility = VERSION_11
isMinifyEnabled = false               // release 未开混淆；proguard-rules.pro 为空壳
```

> 注意 `compileSdk` 用的是 AGP 9 的新 DSL（`compileSdk { version = release(36) }`），不是老写法 `compileSdk = 36`。升级 AGP 时这块容易踩坑。

**依赖（共 7 个运行时）**

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| `androidx.appcompat` | 1.6.1 | `AppCompatActivity` |
| `com.google.android.material` | 1.10.0 | Material 3 组件、`MaterialAlertDialogBuilder` |
| `androidx.activity` | 1.8.0 | `EdgeToEdge`、`registerForActivityResult` |
| `androidx.constraintlayout` | 2.1.4 | 首屏布局 |
| `androidx.recyclerview` | 1.4.0 | 两个列表 |
| `org.java-websocket:Java-WebSocket` | 1.6.0 | ★ WS 服务端 + 客户端 |
| `org.slf4j:slf4j-nop` | 2.0.13 | 静默 Java-WebSocket 的日志绑定警告 |

**权限（`AndroidManifest.xml`）**：只有两个，都是普通权限

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
```

另外 `<application android:usesCleartextTraffic="true">` —— 允许明文 `ws://`（Android 9+ 默认禁止明文流量，必须显式打开）。**没有申请** `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE`，因为本项目用**广播**而非**组播**，不需要 multicast lock。

---

## 11. 设计亮点（值得在答辩/复盘时讲的点）

1. **UDP 发现 + WS 通信的解耦**：发现层只管"知道谁在"，传输层只管"建立连接说话"。设备列表里的 `PeerDevice` 只是一个 `(deviceId, name, host, port)` 快照，随时可以被新的 hello 覆盖，互不影响。
2. **同端口复用 8081**：利用 UDP/TCP 端口空间独立，配置面只暴露一个数字，用户/文档都好记；两侧都 `setReuseAddress(true)` 支持快速重启。
3. **用 UUID 而非 IP 做身份**：DHCP 续租、切网导致 IP 变化时，设备身份不变（`peers` 以 deviceId 为 key，旧条目会被新 IP 覆盖而不是重复出现）。
4. **`hello_ack` 只回一次**：把 O(N²) 的报文风暴降回 O(N)；同时 ack 又提供了"我没收到你、但你收到了我"的反向兜底。
5. **报文级的 reqId 匹配**：所有应答都必须带回 `reqId` 且与 `outgoingPending.reqId` 相等，杜绝迟到应答串话（多设备并发申请时尤其重要）。
6. **三层超时**：UDP 心跳 2.5s / 设备过期 8s、申请方 20s、被申请方 60s —— 分别对应"发现要快"、"申请要及时反馈"、"给人留足思考时间"。
7. **回调统一 post 到主线程**：网络层完全不用操心线程，UI 层拿到回调时一定在主线程，代码里看不到一处 `runOnUiThread`（除了图片压缩那一处必须的）。
8. **`discoveryActive` 标志位**：解决 `stop()` 之后迟到回调污染 UI 的经典问题。
9. **`CopyOnWriteArrayList` 存 listener**：遍历时增删安全（`onStop` 里 `removeListener` 可能和正在扇出的通知并发）。
10. **两参数 `remove(key, value)` 做 CAS 删除**：无锁地避免误删刚被刷新的设备。
11. **图片三级压缩**：`inSampleSize` 预降采样 → 等比缩放 → 质量循环，兼顾内存安全与传输体积。
12. **Photo Picker**：`PickVisualMedia` 让图片选择**零权限**（Android 13+ 甚至不需要 `READ_MEDIA_IMAGES`），这是相比老式 `ACTION_GET_CONTENT` 的正确做法。

---

## 12. 已知问题与改进建议

按优先级排列。"影响"列说明不改会怎样。

### P0（影响功能正确性 / 会成为坑）

| # | 问题 | 位置 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| 1 | **图片直接以 Base64 存 SQLite** | `ChatDbHelper` + `ChatManager.persist` | 发 100 张图，库就 50MB+；`load()` 一次把整段 Base64 读进内存，打开会话可能卡顿/OOM | 图片存文件（`getFilesDir()/images/<msgId>.jpg`），DB 只存路径；`load()` 只查文本和小字段 |
| 2 | **Base64 + 位图解码在主线程** | `MessageAdapter.onBindViewHolder` | 列表滚动掉帧、快速滑动时明显卡顿 | 用 Glide/Coil 加载文件路径；或至少把解码放到后台 + `LruCache` |
| 3 | **`wsPort` 未被使用** | `ChatManager.handleRequest` 第 332 行 | 目前无感知，但协议字段形同虚设，动态端口改造会直接失败 | 改成 `json.optInt(KEY_WS_PORT, Protocol.WS_PORT)` 并做合法性校验 |
| 4 | **无发送失败反馈** | `ChatManager.sendJson` 静默 catch | 弱网/对端已死时，消息显示"已发送"但对方收不到，且 `msgId` 生成后未用于任何确认 | 增加 `ack` 消息类型 + 超时重发；或至少 UI 上标记"发送中/失败" |
| 5 | **`onUpgrade` 直接 DROP 表** | `ChatDbHelper.onUpgrade` | 一旦改表结构，用户聊天记录全丢 | 写 `ALTER TABLE` 迁移；开发期可用 `fallbackToDestructiveMigration` 的等价实现但要在注释里标明 |
| 6 | **无任何身份校验** | 全局 | 同一局域网任何人都能连 8081 并发消息；`from` 字段可伪造 | 至少做一次握手 token 交换；正式产品需要 TLS(`wss://`) + 证书指纹校验 |

### P1（体验 / 健壮性）

| # | 问题 | 说明 | 建议 |
| --- | --- | --- | --- |
| 7 | `ChatManager.start()` 失败后 `started=false`，但**没有重试入口** | 首屏只有一个 Toast，用户无法主动重启 WS 服务 | 提供"重试"按钮或在下一次 `onStart` 自动重试 |
| 8 | `PeerDiscovery.stop()` 在主线程 `join(2000)` | 极端情况阻塞 2 秒 | 异步 stop，或直接不 join（线程自己会因 socket 关闭退出） |
| 9 | 设备列表每 2.5s 心跳都会 `put` 新对象 | `onDeviceSeen` 只在端点变化时回调，但 `devices` 里的 `lastSeen` 是旧的 | 无害；若要做"最后在线时间"展示需同步刷新 |
| 10 | `notifyDataSetChanged()` 全量刷新 | 两个 Adapter 都是全量替换 | 用 `DiffUtil` / `ListAdapter`，配合 `StableId`（`ChatMessage.id` 可用） |
| 11 | 没有会话列表页 | 退出聊天后只能靠重新发现进入，历史记录"藏"在库里 | 新增"最近会话"表（peerId、最后一条消息、时间）+ 首页 Tab |
| 12 | 图片无缩略图、点击不放大 | 聊天里图片固定尺寸显示 | 加 `PhotoView` 类全屏预览；列表用小图 |
| 13 | `ChatActivity` 依赖"连接已建立"的隐含契约 | 若 `ChatManager` 因异常清了 session，界面还在但发不出消息（静默失败） | `onStart` 时校验 `getActiveSession()`，为空则提示并退出 |
| 14 | 弹窗文案用了 `request.peer.host` | 有些网络下是 IPv6 或 `unknown` | 展示设备名即可，IP 放次要位置 |

### P2（代码质量）

| # | 问题 | 建议 |
| --- | --- | --- |
| 15 | `strings.xml` 中 `device_click_next` 已废弃 | 删除 |
| 16 | `MainActivity` 里 `onMessageReceived`/`onPeerDisconnected`/`onChatEnded` 是空实现 | 正常（首屏不关心），但可加注释说明，避免读者困惑 |
| 17 | `Protocol` 的字段名在 `PeerDiscovery` 里又手写了一遍字符串（`"deviceId"`、`"wsPort"`） | 统一用 `Protocol.KEY_*` 常量 |
| 18 | 没有单元测试覆盖协议编解码 | 把 `buildRequest/handleIncoming` 的 JSON 处理抽成纯函数，写 JUnit（现有 `ExampleUnitTest` 是模板） |
| 19 | `requestChat()` 在主线程调用 `client.connect()` | Java-WebSocket 的 `connect()` 是异步握手，当前可用；若改成 `connectBlocking()` 必须移到 `ioExecutor` |
| 20 | 日志用 `android.util.Log` + TAG 字符串 | 可接受；若要做线上排查应换成可开关的日志封装 |

---

## 13. 调试与排错手册

| 现象 | 最可能原因 | 怎么查 |
| --- | --- | --- |
| 双方都显示"正在寻找附近设备…" | ①不在同一网段 ②路由器开了 AP 隔离 ③防火墙拦截 UDP 8081 | 先看状态栏有没有显示本机 IP；用 `ping` 对方 IP 验证二层可达；换成"一台开热点、另一台连"通常能绕过 AP 隔离 |
| 状态栏显示"UDP 端口 8081 已被占用" | 端口被占（上一次没退干净 / 其他 App） | 杀掉 App 重进；或 `adb shell netstat -anp \| grep 8081` |
| 能看到设备但点进去没反应 | `isBusy()` 为 true（残留 pending） | 看是否有未关闭的弹窗；退出重进 App |
| 一直"正在向 XX 发起聊天请求…" 20 秒后"对方未响应" | 对方 App 没在跑 / 对方 WS 服务端没起来 / TCP 8081 被防火墙拦 | 对方需先打开过 App（Application 才会拉起服务端）；`nc -vz <ip> 8081` 测端口 |
| 对方点同意后我这没进聊天页 | `chat_accept` 的 reqId 不匹配（被丢弃） | 抓日志看 `handleAccept` 是否被跳过；重点查是否有第二个 pending 抢占 |
| 聊天中突然"对方已断开连接" | TCP 断了：切网、锁屏省电杀进程、对端退出 | WS 的 `setConnectionLostTimeout(30)` 会兜底；无自动重连属已知限制 |
| 收不到图片但收到文字 | 单帧过大被丢弃 / 内存不足解码失败 | `MessageAdapter` 解码失败会显示 `ic_image` 占位；检查 `ImageUtils` 的 380KB 上限是否生效 |
| 消息发出去对方没收到 | 见 12 章 #4：发送无 ack | 双方都看 DB 里有没有这条（`adb shell` 拉库或加临时日志） |
| 深色模式下颜色异常 | 用了硬编码色值（当前代码都用语义色，理论上不会） | 检查新增布局是否用了 `#RRGGBB` |

**抓包速查**

```
# 看 UDP 广播心跳
adb shell tcpdump -i any -n udp port 8081
# 看 WS 握手
adb shell tcpdump -i any -n tcp port 8081
```

---

## 14. 二次开发指南

### 14.1 加一种新消息（例：语音）

1. `Protocol` 加 `TYPE_VOICE = "voice"`、`KEY_DURATION = "duration"`；
2. `ChatManager` 加 `sendVoice(...)` + `buildVoiceMessage(...)`，`handleIncoming` 的 switch 里加上 case；
3. `ChatMessage` 的 `type` 复用现有字段（content 放 base64 或文件路径）；
4. `MessageAdapter` 加第三个分支 + 新 item 布局；
5. `ChatDbHelper` **不需要改表**（`type` + `content` 是通用的），但若存文件路径要写迁移文档。

### 14.2 改成支持多会话

改动面（按顺序）：

1. `ChatManager`：三个单值字段 → `Map<String, ChatSession>`、`Map<String, PendingRequest>`；`isBusy()` 语义改成"是否有会话正在建立中"；所有 `handleMessage` 用 `conn → session` 反查（建议维护 `Map<WebSocket, ChatSession>`）；
2. `Listener` 回调全部加 `peerId` 参数（`onMessageReceived` 已经带 `message.peerId`，其余需要补）；
3. `MainActivity` 的 `isBusy()` 判断放宽；
4. 新增"最近会话列表"页；
5. `ChatActivity` 通过 `peerId` 从 manager 拿 session，而不是假设"当前就是唯一的会话"。

### 14.3 加"已读 / 正在输入"

纯协议扩展，改 3 处：`Protocol` 加类型 → `handleIncoming` 加 case → `Listener` 加一个回调 → `ChatActivity` 显示状态。**注意不要落库**（瞬时状态落库会污染历史）。

### 14.4 改成组播（多播）发现

现在的模型是"广播 + 回 ack"。改组播（`224.0.0.167:8081`）能在部分 AC 隔离的网络上更好地工作，但需要：

1. Manifest 加 `CHANGE_WIFI_MULTICAST_STATE`；
2. 运行时申请 `WifiManager.MulticastLock`；
3. `DatagramSocket` 加入 `MulticastSocket.joinGroup()`；
4. 广播地址和组播地址两条路径都要留（兼容性更好）。

### 14.5 想支持公网 / 跨网段

当前架构完全基于局域网，跨网段需要穿透（STUN/TURN）或中继服务器。**这不是小改动**：本项目的价值就是"零服务器"，如果要做公网版，建议另起架构（信令服务器 + WebRTC DataChannel），不要在这个 UDP 广播模型上硬改。

---

## 附录 A：关键常量速查表

| 常量 | 值 | 所在文件 | 含义 |
| --- | --- | --- | --- |
| `Protocol.VERSION` | `1` | Protocol | 协议版本 |
| `Protocol.DISCOVERY_PORT` | `8081` | Protocol | UDP 发现端口 |
| `Protocol.WS_PORT` | `8081` | Protocol | TCP/WS 聊天端口 |
| `HELLO_INTERVAL_MS` | `2500` | PeerDiscovery | 心跳间隔 |
| `PEER_TIMEOUT_MS` | `8000` | PeerDiscovery | 设备离线判定 |
| `BUFFER_SIZE` | `2048` | PeerDiscovery | UDP 接收缓冲 |
| UDP `SoTimeout` | `1000` | PeerDiscovery | 收包超时（用于轮询 running） |
| `OUTGOING_TIMEOUT_MS` | `20000` | ChatManager | 申请方等待应答 |
| `INCOMING_TIMEOUT_MS` | `60000` | ChatManager | 被申请方处理时限 |
| `setConnectionLostTimeout` | `30`（秒） | ChatClient | WS 心跳丢失判定 |
| `MAX_DIMENSION` | `1280` | ImageUtils | 图片最长边 |
| `MAX_BYTES` | `380 * 1024` | ImageUtils | 压缩后字节上限 |
| JPEG 初始 quality | `72`（步长 `-10`，下限 40） | ImageUtils | 质量压缩 |
| `DB_NAME` / `DB_VERSION` | `netchat.db` / `1` | ChatDbHelper | 数据库 |
| `minSdk` / `targetSdk` | `24` / `36` | build.gradle.kts | SDK |
| emoji 数量 | `24` | strings.xml | 表情面板 |

## 附录 B：类依赖关系（谁 new 谁 / 谁持有谁）

```
NetChatApp ──get()──► ChatManager ──new──► ChatServer ──回调──► ChatManager
                          │  └──new（申请时）──► ChatClient ──回调──► ChatManager
                          ├──get()──► ChatDbHelper
                          ├──load()──► PeerIdentity
                          └──post──► Listener（MainActivity / ChatActivity）
MainActivity ──new──► PeerDiscovery ──回调──► MainActivity
MainActivity ──new──► DeviceAdapter ──OnDeviceClickListener──► MainActivity
MainActivity ──intent──► ChatActivity ──new──► MessageAdapter
ChatActivity ──► ImageUtils（ioExecutor 上调用）
```

**依赖方向始终是"UI → 核心 → 网络/数据"，没有反向依赖**：`net` 包不 import 任何 Activity，`model` 包不 import 任何 Android 类。这是这个项目最该保持的结构。

---

*文档基于 2026-12 的代码快照生成。若代码有改动（尤其是 `Protocol` 常量、表结构、超时值），请同步更新附录 A。*
