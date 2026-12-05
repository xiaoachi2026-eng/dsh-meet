# 最小服务端示例

一个零依赖的 Node 服务端，实现 App 需要的 7 个接口。**150 行左右，读一遍就懂。**

## 跑起来

```bash
cd server-example
PHONE_TOKEN=随便一串随机字符 node server.js
```

然后在手机 App 的设置页填：

| 项 | 值 |
|---|---|
| 服务器地址 | `https://你的地址:端口`（生产必须有 HTTPS） |
| 访问令牌 | 上面那串 `PHONE_TOKEN` |

点「测试连接」→ 显示「连接成功」→ 回主页面开始见面。

## 它会做什么

- 你发文字 → 控制台打印 `[user] 在吗`，1 秒后 App 里回一句回声
- 你发语音 → 因为示例没接 ASR，会提示「没听清」（接上 ASR 就能用）
- 她要看一眼 → 示例不会自动触发，但你可以手动测：

```bash
# 让 App 拍一张：App 收到事件会立刻上传，照片落在 frames/latest.jpg
curl -H "x-phone-token: 你的令牌" -X POST http://127.0.0.1:8787/api/phone/capture
```

## 接到你自己的 AI

改 `server.js` 里这三个函数就行：

| 函数 | 什么时候被调用 | 你要做什么 |
|---|---|---|
| `onUserText(text)` | 他说话了（文字或语音转写后） | 调你的模型/网关，拿到回复后 `pushSay(回复)` |
| `onFrame(jpegBuffer)` | App 上传了照片 | 把图交给你的 AI（图片消息或工具结果） |
| `transcribeWav(wav, seconds)` | 收到语音 | 调你的 ASR，返回文字 |

推事件给 App 的三个函数：

```js
pushSay('她说了什么')                      // 文字
pushTts('https://…/voice.mp3', true)       // 语音（true 表示是她本人的录音）
pushCapture()                              // 让她看当前画面
```

## 生产部署要点

1. **必须 HTTPS**。App 的清单里关闭了明文流量。
   最省事的组合：Caddy 一行反代，或 nginx + Let's Encrypt。
2. **只暴露 `/api/phone/*`**。这套接口的令牌就是全部权限，别把调试接口一起暴露。
3. **令牌用长的随机串**，别用 `change-me`。
4. 如果服务器在国内云上，**客户端不要用未备案域名做 TLS SNI**：
   部分云厂商会在握手阶段直接 reset。App 支持"连 IP + 校验证书 SAN"，
   设置页填 IP 即可（证书仍需签给一个域名）。

## 文件

```
server.js      全部逻辑（一个文件）
frames/        最近一张照片会落在这里
```
