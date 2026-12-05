# 迟见 App —— 服务端接口协议

App 只访问一个前缀：`<BASE>/api/phone/`。所有请求带请求头：

```
x-phone-token:   <访问令牌>
x-phone-session: <join 返回的 sessionId>   （join 之后的所有请求都带）
Content-Type:    application/json
```

服务端应当用**定长比较**校验令牌，并只暴露这一个前缀（其余路径返回 404）。

---

## 1. `POST /api/phone/join`

开始一次见面。

```json
// 请求
{ "device": "android" }
// 响应
{ "ok": true, "sessionId": "p1a2b3", "greeting": "连上了" }
```

- `greeting` 会作为系统提示行显示在 App 上（不是对话气泡）
- `sessionId` 会随后出现在每个请求的 `x-phone-session` 里，服务端可用它拒绝"旧会话的延迟请求"
- 服务端可以在这里重置「上次同步位置」等会话状态

---

## 2. `GET /api/phone/events?since=<seq>&wait=10000`

**长轮询**。有事件立即返回；没有则最多挂 `wait` 毫秒后返回空数组。

```json
{
  "ok": true,
  "events": [
    { "seq": 3, "type": "her_say", "text": "看到了，这是你的键盘？", "at": 1796459922348 },
    { "seq": 4, "type": "her_tts", "url": "https://…/v1.mp3", "text": "看到了，这是你的键盘？", "fromVoice": true }
  ],
  "now": 4
}
```

| type | 含义 | App 行为 |
|---|---|---|
| `her_say` | 她说的话 | 显示气泡 |
| `her_tts` | 她的语音（mp3 地址） | 下载后播放；带 `text` 时与语音合成为**一条**气泡 |
| `capture` | 她想看一眼 | 按 `mode` 拍照并 `POST /frame` |
| `paused_ack` | 收到暂停通知 | 忽略 |
| `end` | 服务端结束会话 | 回结束页 |

`capture` 事件可带 `mode`：

| mode | App 行为 |
|---|---|
| `detail`（默认） | 拍一张高清（长边 1280 / q80） |
| `motion` | 连拍 1.5–8 秒抽帧拼图（≤3 秒 3×3 宫格，>3 秒 3 张纵排） |

App 收到响应后会**立刻**用 `now` 作为新的 `since` 再发一次。网络失败时 2 秒后重试，
连续失败 3 次显示「连接断开，正在重试…」。

> ⚠️ **`since` 的坑**：服务重启后 `seq` 会从头数。如果 App 还带着重启前的旧 `since`
> （比当前 `seq` 大），新事件会全部落在下界之下被跳过——表现为"她明明回了，App 里没有"。
> 服务端应把 `since > seq` 当作 `0` 处理；把事件队列落盘能进一步做到"重启不丢"。

### 主动递图（gift）

如果用户在 App 里点「推给她」，App 会带着 `push: true` 上传一张图（见 `/frame`）。
服务端可以把这张图"挂起"，等 AI 调用她的看图工具时直接返回这一张，而不是重新拍：

```json
// 她的工具返回
{ "ok": true, "image": "<base64>", "note": "这是他主动推过来的", "ageSec": 3 }
```

---

## 3. `POST /api/phone/frame`

```json
{
  "jpeg": "<base64 JPEG>",
  "mode": "detail",     // detail | motion
  "push": true          // 可选：用户主动推给她（而不是她要的）
}
```

服务端拿到后把它作为"他给你看的东西"交给 AI 伙伴（图片消息或工具结果）。

- 不要求保存历史；只覆盖写入最新一张即可（省磁盘、少隐私）
- `push: true` 表示这是**用户主动递过来的**，应优先于"现场重拍"

---

## 4. `POST /api/phone/say`

```json
{ "text": "在吗" }
```

作为一条**用户消息**注入她的会话并唤醒她。

> 建议注入时加来源标记（例如前缀「（见面 App）」），
> 并设置"设备回合"——让她的回复回到 App，而不是发到别的渠道。

如果接入方是别人的助手（不是用户本人），**必须用独立身份注入**，不要冒充用户。
本项目的桥接层为此支持 `{ "as": "assistant" }`，注入标记会变成「（助手·不是老板）」。

---

## 5. `POST /api/phone/voice`

```json
{ "wav": "<base64 WAV>" }
```

- 格式：**16000 Hz / 单声道 / 16-bit PCM**，44 字节 WAV 头
- 服务端自行接 ASR（任意供应商），把结果当作用户消息注入
- 响应：`{ "ok": true, "text": "转写结果" }`；没听清返回 `{ "ok": false, "error": "…" }`

服务端**已经注入**，App 不会再用 `/say` 发一遍。

---

## 6. `POST /api/phone/heartbeat`

App 每 20 秒一次，用来判活和同步会话。

```json
// 请求
{ "sessionId": "p1a2b3", "state": "active" }   // state: active | paused
// 响应
{ "ok": true, "sessionId": "p1a2b3" }
```

**会话对不上时不要回 409。** 回 `{ "ok": true, "sync": true, "sessionId": "<当前 id>" }`，
让 App 自己对上即可——否则会变成：

```
心跳带旧 id → 409 → App 重新 join（新 id）→ 心跳还是旧 id → 409 → …
```

这个循环排查过一次，非常隐蔽（表现为状态行一直闪「正在连接」）。

---

## 7. `POST /api/phone/paused`

```json
{ "paused": true }     // 切到后台；false 表示回到前台
```

服务端可据此告诉 AI「画面暂时停了」，避免她误以为摄像头坏了。

---

## 8. `POST /api/phone/leave`

```json
{ "note": "" }
```

结束见面。服务端最好做三件事：

1. **撤掉"设备回合"**，让她的回复回到原来的渠道
2. 注入一句结束语，让她有机会道别
3. 清掉挂起的 gift、记录本次时长

---

## 关于"设备回合"

App 的对话能成立，靠的是服务端给她的回复**临时改道**：

```
用户从 App 说了一句  →  开启设备回合
                       她这一轮说的话 → 推给 App（而不是发到别的渠道）
                       额度用完 / 超时 / 用户在别的渠道说话 → 立即撤销
```

两个踩过的坑：

- **别用"时间窗口"判断**：用户前后脚在两个渠道发消息时会串。改成"看他**最后一条消息**是从哪来的"。
- **别让定时提醒也开启回合**：她回应"例行提醒"的那句话会莫名其妙出现在 App 里。

---

## 实现参考（Node，无第三方依赖）

见 [`server-example/server.js`](../server-example/server.js)：八个接口 + 长轮询 + 帧落盘，
约 300 行，`PHONE_TOKEN=xxx node server.js` 直接能跑。

---

## 时间戳

事件里的 `at` 是**毫秒级 Unix 时间戳**（`Date.now()`）。
