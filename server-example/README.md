# 最小服务端示例

一个零依赖的 Node 服务端，实现 App 需要的 **8 个接口**（外加一个 `/capture` 调试路由）。
**约 330 行，读一遍就懂。**

## 跑起来

```bash
cd server-example
PHONE_TOKEN=随便一串随机字符 node server.js     # 默认监听 8787
```

然后在手机 App 的设置页填：

| 项 | 值 |
|---|---|
| 服务器地址 | `http://你的内网IP:8787`（生产必须换成 HTTPS） |
| 访问令牌 | 上面那串 `PHONE_TOKEN` |

点「测试连接」→ 显示「连接成功」→ 回主页面开始见面。

## 八个接口

| 接口 | 作用 |
|---|---|
| `POST /join` | 开始一次见面，返回 `sessionId` |
| `GET  /events?since=&wait=` | 长轮询取事件（`her_say` / `her_tts` / `capture` …） |
| `POST /frame` | App 上传画面（`jpeg` + `mode` + 可选的 `push`） |
| `POST /say` | App 发来文字 |
| `POST /voice` | App 发来语音（WAV） |
| `POST /heartbeat` | 每 20 秒一次，带着 `sessionId` 和 `active/paused` |
| `POST /paused` | 切后台 / 回前台 |
| `POST /leave` | 结束见面 |

细节见 [`../docs/protocol.md`](../docs/protocol.md)。

## 它会做什么

- **你发文字** → 控制台打印 `[user] …`，1 秒后 App 里回一句回声
- **你发语音** → 示例没接 ASR，会提示「没听清」（接上 ASR 就能用）
- **她要看一眼** → 示例不会自动触发，但可以手动测：

```bash
# 让 App 拍一张：App 收到事件会立刻上传，照片落在 frames/latest.jpg
curl -H "x-phone-token: 你的令牌" -X POST http://127.0.0.1:8787/api/phone/capture
```

- **你主动推一张**（App 里点「推给她」）→ 服务端把它挂成 `state.gift`，
  你在接入自己的 AI 时，让她「看一眼」先检查 `state.gift`，有就返回它、没有再触发 `capture`。
  这就是 `push: true` 的意义：**别让她去看一个新的画面，看她被递过来的那一张**。

## 两个容易踩的点（示例里已经处理）

1. **心跳永远不回 409**。会话对不上时返回 `{ ok: true, sync: true, sessionId: "<当前>" }`，
   让 App 自己对上——回 409 会让它重新 join，然后心跳还带旧 id，变成无限重连。
2. **`since` 比当前 `seq` 大时按 0 处理**。服务重启后 `seq` 从头数，
   App 带着旧 `since` 会把新事件全部跳过——表现为"她明明回了，App 里没有"。

## 自检（六步，30 秒）

```bash
T=你的令牌
curl -s -H "x-phone-token: $T" -X POST localhost:8787/api/phone/join -d '{"device":"android"}'
curl -s -H "x-phone-token: $T" -X POST localhost:8787/api/phone/join -d '{}' >/dev/null
curl -s -H "x-phone-token: $T" -X POST localhost:8787/api/phone/heartbeat -d '{"sessionId":"old","state":"active"}'
curl -s -H "x-phone-token: $T" -X POST localhost:8787/api/phone/say -d '{"text":"测试"}'
curl -s -H "x-phone-token: $T" "localhost:8787/api/phone/events?since=999999&wait=500"
curl -s -H "x-phone-token: $T" -X POST localhost:8787/api/phone/leave -d '{"note":"done"}'
```

期望：第 1 条给出 `sessionId`；第 3 条是 `ok:true, sync:true`（**不是 409**）；
第 5 条即使 `since` 很大也能拿到事件；其余都是 `ok:true`。

## 接到你自己的 AI

示例里"她"是个回声机器人（`onUserText` 三行）。换成真正的调用即可：

```js
// 她说了话 → 推给 App
pushSay('看到了，这是你的键盘？');
pushTts('https://your-host/tts/v1.mp3');

// 她想看一眼 → 推 capture，App 拍完 POST 回来
pushEvent('capture', { mode: 'detail' });
```

用 DSH 的话：把 `pushSay` / `pushTts` 换成注入消息 + 唤醒，再给她加一个「看图」工具。
