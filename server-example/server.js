#!/usr/bin/env node
/**
 * 见面 App —— 最小服务端示例
 *
 * 目标：让你 5 分钟内看到 App 连上、说话、收回复。整套只有 7 个接口，没有一个第三方依赖。
 *
 * 跑起来：
 *   PHONE_TOKEN=换成你的随机串 node server.js
 *
 * 然后手机 App 设置页填：
 *   服务器地址  https://你的域名或IP:端口     ← 生产环境必须有 HTTPS
 *   访问令牌    $PHONE_TOKEN
 *
 * ⚠️ 这个示例用 HTTP 监听，只适合本机/内网调试。
 *    安卓 App 默认禁止明文流量，正式用请在前面加一层 HTTPS（nginx / Caddy / 云厂商证书），
 *    并把 HTTPS 反代到本服务的端口。
 *
 * 关于接入你自己的 AI：
 *   本示例里「她」是一个回声机器人（onUserText 里那三行）。你要做的是把那里换成
 *   真正的调用——你的 DSH / 你的模型 / 你的 QQ 桥都行。
 *   当你的 AI 说了什么，调用 pushSay(text) 或 pushTts(url) 推给 App 即可。
 */

const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

// ─────────────────────────── 配置 ───────────────────────────

const PORT = Number(process.env.PORT || 8787);
const TOKEN = process.env.PHONE_TOKEN || 'change-me';
const FRAME_DIR = path.join(__dirname, 'frames');
const MAX_BODY = 25 * 1024 * 1024; // 25MB：base64 后的照片可能不小

fs.mkdirSync(FRAME_DIR, { recursive: true });

// ─────────────────────────── 状态（内存即可）───────────────────────────

const state = {
  seq: 0,                 // 事件序号：App 用 since 拉增量
  queue: [],              // 待推送事件
  sessionStartedAt: 0,    // 本次见面开始时间
  lastFrameAt: 0,
  lastFramePath: '',
  paused: false,
  activeSessionId: '',    // 当前会话 id（App 会在 x-phone-session 里带上）
  lastHeartbeatAt: 0,     // 最近一次心跳（判"掉线"用）
};

function pushEvent(type, extra) {
  state.seq += 1;
  const ev = Object.assign({ seq: state.seq, type, at: Date.now() }, extra || {});
  state.queue.push(ev);
  if (state.queue.length > 500) state.queue = state.queue.slice(-500);
  if (process.env.DEBUG) console.log('[event]', ev.seq, ev.type, (ev.text || '').slice(0, 40));
  return ev;
}

/** 你的 AI 说了话 → 推给 App */
function pushSay(text) {
  return pushEvent('her_say', { text: String(text || '') });
}

/** 你的 AI 有语音文件（mp3）→ 推给 App（需要 App 能下载到的 http(s) 地址） */
function pushTts(url, fromVoice) {
  return pushEvent('her_tts', { url: String(url || ''), fromVoice: !!fromVoice });
}

/** 让 App 拍一张照 */
function pushCapture() {
  return pushEvent('capture', {});
}

// ─────────────────────────── 工具 ───────────────────────────

function sendJson(res, code, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(code, {
    'content-type': 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'content-length': Buffer.byteLength(body),
  });
  res.end(body);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        reject(new Error('body too large'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      if (!raw) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch (e) {
        reject(new Error('invalid json'));
      }
    });
    req.on('error', reject);
  });
}

/** 定长比较，避免时序侧信道（示例也认真点） */
function tokenOk(given) {
  const a = Buffer.from(String(given || ''));
  const b = Buffer.from(TOKEN);
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

// ─────────────────────────── 接入你的 AI ───────────────────────────

/**
 * 收到他说话（文字或语音转写）时调用。
 * 这里是一个回声机器人：1 秒后回一句，证明整条链路是通的。
 *
 * 换成你自己的 AI：
 *   - 调你的模型 API，拿到回复
 *   - 或者转发给你的 Agent 网关 / QQ 桥
 *   - 有语音文件就 pushTts(url)，没语音就 pushSay(text)
 */
function onUserText(text) {
  console.log('[user]', text);
  setTimeout(() => {
    pushSay(`收到你说的：「${text}」。这条回复来自 server-example 的回声机器人。`);
  }, 1000);
}

/**
 * 收到照片时调用。
 * 真实场景：把这张图交给你的 AI（作为图片消息或工具结果）。
 */
function onFrame(jpegBuffer) {
  console.log('[frame]', Math.round(jpegBuffer.length / 1024), 'KB');
  // 演示：告诉 App 他刚上传了一张（你也可以在这里让 AI 评论一句）
  // pushSay('我看到了。');
}

/**
 * 语音转文字。示例里留空（返回空字符串）——这样 App 会提示「没听清」。
 *
 * 换成你自己的 ASR（任意供应商）：把 WAV 发给它，返回文字。
 * 注意 App 上传的是 16000Hz / 单声道 / 16bit PCM 的 WAV。
 */
async function transcribeWav(wavBuffer, seconds) {
  // TODO: 接入 ASR。示例返回空。
  console.log('[voice]', Math.round(wavBuffer.length / 1024), 'KB', seconds.toFixed(1) + 's');
  return '';
}

// ─────────────────────────── HTTP ───────────────────────────

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const p = url.pathname;

  try {
    // 静态：让 App 或浏览器能取到最近一张照片（调试用）
    if (req.method === 'GET' && p === '/frames/latest.jpg') {
      if (!state.lastFramePath || !fs.existsSync(state.lastFramePath)) {
        return sendJson(res, 404, { ok: false, error: '还没有照片' });
      }
      res.writeHead(200, { 'content-type': 'image/jpeg', 'cache-control': 'no-store' });
      return fs.createReadStream(state.lastFramePath).pipe(res);
    }

    // ── 以下都要令牌 ──
    if (!tokenOk(req.headers['x-phone-token'])) {
      return sendJson(res, 401, { ok: false, error: 'phone token 不对' });
    }

    // 1) 开始一次见面
    if (req.method === 'POST' && p === '/api/phone/join') {
      const body = await readBody(req);
      state.sessionStartedAt = Date.now();
      state.paused = false;
      console.log('[join]', body.device || '未知设备');
state.activeSessionId = 'p' + Date.now().toString(36);
      state.lastHeartbeatAt = Date.now();
      state.queue = [];   // 新会话：清掉上一轮残留事件
      return sendJson(res, 200, {
        ok: true,
        sessionId: state.activeSessionId,
        greeting: '连上了',
      });
    }

    // 2) 长轮询拉事件
    if (req.method === 'GET' && p === '/api/phone/events') {
const rawSince = Number(url.searchParams.get('since') || 0);
      // 服务重启后 seq 会从头数；App 若还带旧 since（比当前大），新事件全被跳过。
      const since = rawSince > state.seq ? 0 : rawSince;
      const wait = Math.min(Number(url.searchParams.get('wait') || 10000), 15000);
      const deadline = Date.now() + wait;

      const drain = () => {
        const out = [];
        state.queue = state.queue.filter((e) => {
          if (e.seq > since) {
            out.push(e);
            return false;
          }
          return true;
        });
        return out;
      };

      let events = drain();
      while (events.length === 0 && Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 200));
        events = drain();
      }
      return sendJson(res, 200, { ok: true, events, now: state.seq });
    }

    // 3) 上传照片
    if (req.method === 'POST' && p === '/api/phone/frame') {
      const body = await readBody(req);
      const b64 = String(body.jpeg || '').replace(/^data:image\/\w+;base64,/, '');
      if (!b64) return sendJson(res, 400, { ok: false, error: 'jpeg 为空' });
      const buf = Buffer.from(b64, 'base64');
      const mode = String(body.mode || 'detail');
      const isPush = body.push === true;
      state.lastFrameMode = mode;
      if (isPush) {
        // 他主动递过来的图：挂起，等你的 AI「看一眼」时优先返回这一张
        state.gift = { buf, at: Date.now(), mode };
        console.log('[gift] 他主动推了一张', Math.round(buf.length / 1024), 'KB', 'mode=' + mode);
      }
      const file = path.join(FRAME_DIR, 'latest.jpg');
      fs.writeFileSync(file, buf);
      state.lastFramePath = file;
      state.lastFrameAt = Date.now();
      onFrame(buf);
      return sendJson(res, 200, { ok: true, bytes: buf.length });
    }

    // 4) 他说话（文字）
    if (req.method === 'POST' && p === '/api/phone/say') {
      const body = await readBody(req);
      const text = String(body.text || '').trim();
      if (!text) return sendJson(res, 400, { ok: false, error: 'text 为空' });
      onUserText(text);
      return sendJson(res, 200, { ok: true });
    }

    // 5) 他说话（语音，WAV）
    if (req.method === 'POST' && p === '/api/phone/voice') {
      const body = await readBody(req);
      const b64 = String(body.wav || '').replace(/^data:audio\/\w+;base64,/, '');
      if (!b64) return sendJson(res, 400, { ok: false, error: 'wav 为空' });
      const buf = Buffer.from(b64, 'base64');
      // WAV 头里能读到采样率/位深，本示例只算时长
      const seconds = Math.max(0, (buf.length - 44) / (16000 * 1 * 2));
      const text = await transcribeWav(buf, seconds);
      if (!text) return sendJson(res, 200, { ok: false, error: '没听清（转写为空）' });
      onUserText(text);
      return sendJson(res, 200, { ok: true, text });
    }

    // 6) 切后台/回前台
    if (req.method === 'POST' && p === '/api/phone/paused') {
      const body = await readBody(req);
      state.paused = !!body.paused;
      console.log('[paused]', state.paused);
      return sendJson(res, 200, { ok: true, paused: state.paused });
    }

// 6.2) 心跳：App 每 20 秒一次，顺便纠正会话 id
    if (req.method === 'POST' && p === '/api/phone/heartbeat') {
      const body = await readBody(req);
      const sid = String(body.sessionId || req.headers['x-phone-session'] || '');
      state.lastHeartbeatAt = Date.now();
      state.paused = String(body.state || 'active') === 'paused' || String(body.state || '') === 'background';
      // 会话对不上：回 200 + 当前 id，让 App 自己对齐。
      // （千万别回 409 —— App 会 join 出新 id、心跳还带旧 id，变成无限重连）
      if (sid && state.activeSessionId && sid !== state.activeSessionId) {
        return sendJson(res, 200, { ok: true, sync: true, sessionId: state.activeSessionId });
      }
      return sendJson(res, 200, { ok: true, sessionId: state.activeSessionId || null });
    }

    // 6.5) 调试用：让 App 拍一张（App 平时靠 capture 事件触发，这条路由方便你手动测）
    if (req.method === 'POST' && p === '/api/phone/capture') {
      pushCapture();
      return sendJson(res, 200, { ok: true, queued: true });
    }

    // 7) 结束见面
    if (req.method === 'POST' && p === '/api/phone/leave') {
      const body = await readBody(req).catch(() => ({}));
      const note = String(body.note || '');
      const mins = state.sessionStartedAt
        ? Math.round((Date.now() - state.sessionStartedAt) / 60000)
        : 0;
      state.sessionStartedAt = 0;
      console.log('[leave]', mins, '分钟');
      // TODO: 在这里把这次见面的摘要写进你的 AI 的长期记忆
      return sendJson(res, 200, { ok: true, minutes: mins });
    }

    return sendJson(res, 404, { ok: false, error: '没有这个接口：' + p });
  } catch (e) {
    console.error('[error]', e);
    return sendJson(res, 500, { ok: false, error: String(e && e.message || e) });
  }
});

server.listen(PORT, () => {
  console.log(`见面 App 示例服务端已启动: http://127.0.0.1:${PORT}`);
  console.log(`令牌: ${TOKEN === 'change-me' ? '⚠️ 用的是默认值 change-me，正式用请设置 PHONE_TOKEN' : '(已设置)'}`);
  console.log('');
  console.log('调试用的两个接口（不经过 App）：');
  console.log(`  让 App 拍一张:  curl -H "x-phone-token: ${TOKEN}" -X POST http://127.0.0.1:${PORT}/api/phone/capture`);
  console.log(`  让 App 收到一句话: curl -H "x-phone-token: ${TOKEN}" -X POST http://127.0.0.1:${PORT}/api/phone/say -d '{"text":"测试"}'`);
});
