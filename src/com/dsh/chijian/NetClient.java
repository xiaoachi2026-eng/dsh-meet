package com.dsh.chijian;

import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * 服务端协议的全部出口。只依赖 HttpURLConnection + org.json（都在 android.jar 里）。
 *
 * 每个方法对应 app-spec 第 2 节的一张表，所有请求带 x-phone-token 头。
 * 本类无状态、可在任意后台线程调用。
 */
public class NetClient {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /**
     * 服务端说"你带的 sessionId 不是当前会话"（HTTP 409 + code=stale_session）。
     *
     * 单独一个类型而不是靠 message 里找字符串：上层要据此**重新 join**，
     * 拿 message 做判断太脆（服务端加一句说明就断了）。这是 IOException 的子类，
     * 老调用点 catch IOException 的地方行为不变。
     */
    public static class StaleSessionException extends IOException {
        /** 这次请求实际发出去的 sessionId（没带就是空串）。 */
        public final String sentSession;

        public StaleSessionException(String msg, String sentSession) {
            super(msg);
            this.sentSession = sentSession == null ? "" : sentSession;
        }

        /**
         * 这个 409 说的是不是"当前这个会话"。
         *
         * 不是的话说明它是**旧会话的迟到回包**（重新 join 之前发出去的那几个请求，
         * 现在才回来），这种情况不能再去重新 join —— 否则会把刚拿到的新会话又顶掉，
         * 来回震荡。真值来源永远是 Settings 里那一份。
         */
        public boolean isCurrent(String cur) {
            String c = cur == null ? "" : cur;
            return sentSession.length() == 0 || sentSession.equals(c);
        }
    }

    /** 为 null 时每次请求都现取 Settings（用户改完设置立刻生效）。 */
    private final String baseOverride;
    private final String tokenOverride;

    public NetClient() {
        this(null, null);
    }

    /** 设置页「测试连接」用：拿输入框里的地址和令牌试，不落盘。 */
    public NetClient(String base, String token) {
        this.baseOverride = base;
        this.tokenOverride = token;
    }

    private String base() {
        return baseOverride != null ? Settings.normalizeBase(baseOverride) : Settings.base();
    }

    private String token() {
        return tokenOverride != null ? tokenOverride.trim() : Settings.token();
    }

    /** join：{"device":"android"} -> {ok, sessionId, greeting} */
    public JSONObject join() throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("device", Config.DEVICE);
        } catch (Exception e) {
            // JSONObject.put 只抛 JSONException，键值固定不会发生
        }
        // join 是"新建一个会话"，**不能**带旧 sessionId：
        // 带上去服务端可能理解成"续用旧会话"，那就永远拿不到新的 id。
        return post(Config.API_JOIN, body.toString(), Config.CONNECT_TIMEOUT_MS + 4000, false);
    }

    /**
     * 长轮询拉事件。
     *
     * @param since   已有事件的最后序号
     * @param waitMs  服务端最长挂起毫秒数
     */
    public JSONObject poll(long since, int waitMs) throws IOException {
        String path = Config.API_EVENTS + "?since=" + since + "&wait=" + waitMs;
        // 读超时要比服务端挂起时间长，否则每轮都被自己掐断
        return get(path, waitMs + Config.CONNECT_TIMEOUT_MS, true);
    }

    /**
     * 上传一张照片：{"jpeg":...,"mode":...} -> {ok}
     *
     * mode=null 时不写这个键（老服务端只认单帧也能收）。
     * 宫格那张比单帧大（1140×855），读超时给到 60 秒，慢网下别被自己掐断。
     *
     * 唯一的入口就是这一个（三种参数）：现在所有上传点都能明确说出
     * "这是不是用户按了推"、"是单帧还是拼图"，不再有靠默认值猜的地方。
     *
     * push=true 只在用户**明确按了「推给她」**时才带：桥会把它存成"礼物"、
     * 往她那边发「他主动给你看了一个画面」并唤醒她；她 120 秒内要图优先拿这张。
     * 她主动要的 capture 一律 push=false（那是"她要的"，不是"他推的"）。
     */
    public JSONObject postFrame(byte[] jpeg, String mode, boolean push) throws IOException {
        String b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP);
        JSONObject body = new JSONObject();
        try {
            body.put("jpeg", b64);
            if (mode != null && mode.length() > 0) {
                body.put("mode", mode);
            }
            if (push) {
                body.put("push", true);
            }
        } catch (Exception e) {
            // 同上，键值固定
        }
        int timeout = ("motion".equals(mode)) ? 60000 : 30000;
        return post(Config.API_FRAME, body.toString(), timeout, true);
    }

    /** 老板说的话：{"text":"..."} -> {ok} */
    public JSONObject say(String text) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("text", text);
        } catch (Exception e) {
            // 同上
        }
        return post(Config.API_SAY, body.toString(), 20000, true);
    }

    /**
     * 一句话的录音：{"wav":"<base64 的 WAV>"} -> {ok, text} / {ok:false, error}
     *
     * 30 秒的 WAV 约 960 KB，Base64 之后 1.3 MB，读超时给足 60 秒，
     * 否则慢网下会被自己的超时掐断，用户看到的是"没听清"。
     */
    public JSONObject voice(byte[] wav) throws IOException {
        String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
        JSONObject body = new JSONObject();
        try {
            body.put("wav", b64);
        } catch (Exception e) {
            // 同上
        }
        return post(Config.API_VOICE, body.toString(), 60000, true);
    }

    /** 切后台 / 回前台的通知：{"paused":true|false} -> {ok} */
    public JSONObject paused(boolean paused) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("paused", paused);
        } catch (Exception e) {
            // 同上
        }
        return post(Config.API_PAUSED, body.toString(), Config.CONNECT_TIMEOUT_MS + 2000, true);
    }

    /** 结束见面，写记忆摘要：{"note":"...","sessionId":"..."} -> {ok} */
    public JSONObject leave(String note) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("note", note == null ? "" : note);
            // 请求头里也有，但 body 里再放一份：服务端拿它判"这是不是当前会话"，
            // 免得退出一个旧页面（旧 sessionId）把刚建立的新会话关掉。
            String sid = Settings.session();
            if (sid.length() > 0) {
                body.put("sessionId", sid);
            }
        } catch (Exception e) {
            // 同上
        }
        return post(Config.API_LEAVE, body.toString(), Config.CONNECT_TIMEOUT_MS + 4000, true);
    }

    /**
     * 心跳：{"sessionId":"...","state":"active"|"paused"} -> {ok}
     *
     * state 跟"此刻在不在前台"走：桥那边靠它判"现在拍不了"，
     * 所以息屏/切后台时**照发**，只是 state 变成 paused —— 不发的话，
     * 桥只能等长轮询超时才反应过来，中间那段时间还在往这边派 capture。
     */
    public JSONObject heartbeat(String sessionId, boolean paused) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("sessionId", sessionId == null ? "" : sessionId);
            body.put("state", paused ? "paused" : "active");
        } catch (Exception e) {
            // 同上
        }
        return post(Config.API_HEARTBEAT, body.toString(), Config.CONNECT_TIMEOUT_MS + 2000, true);
    }

    /**
     * 把她的语音（mp3）下载到本地缓存，返回文件；失败抛 IOException，由上层静默降级。
     *
     * 为什么不用 MediaPlayer 直接流播：MediaPlayer 走的是它自己那套网络栈，
     * 不认上面那个"核对证书 SAN"的校验。我们连的是 IP、证书签的是域名，
     * 流播在这种配置下很容易直接失败（而且失败得很难查）。
     * 先用这条已经验证可用的下载路径落地，再让 MediaPlayer 播本地文件，稳。
     */
    public java.io.File downloadAudio(String url, java.io.File dir) throws IOException {
        final int maxBytes = 4 * 1024 * 1024;   // 一句话的 mp3 远小于这个数
        URL u = new URL(url);
        java.io.File f = new java.io.File(dir, "tts-" + System.currentTimeMillis() + ".mp3");
        boolean ok = false;
        try {
            HttpURLConnection c = null;
            // 静态资源经常 301/302 到别处（cdn、另一个端口）。openUrl 关掉了自动跟随，
            // 这里自己跟：每一跳都重新过一遍 openUrl，证书校验才不会漏。
            for (int hop = 0; hop < 4; hop++) {
                c = openUrl(u, "GET", 30000);
                c.setRequestProperty("Accept", "audio/mpeg, audio/*;q=0.9, */*;q=0.8");
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    c = null;
                    if (loc == null || loc.trim().length() == 0) {
                        throw new IOException("redirect without location");
                    }
                    u = new URL(u, loc.trim());
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                String ctype = c.getContentType();
                InputStream in = c.getInputStream();
                java.io.FileOutputStream fos = null;
                try {
                    fos = new java.io.FileOutputStream(f);
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) != -1) {
                        total += n;
                        if (total > maxBytes) {
                            throw new IOException("audio too large");
                        }
                        fos.write(buf, 0, n);
                    }
                    fos.flush();
                } finally {
                    closeQuietly(fos);
                    closeQuietly(in);
                }
                // 200 也可能是 nginx 的错误页 / JSON 报错：那种东西交给 MediaPlayer 只会
                // 静默失败（正是"只有文字没声音"的一个来源）。这里先按内容判掉。
                if (obviouslyNotAudio(f, ctype)) {
                    throw new IOException("not audio: " + (ctype == null ? "?" : ctype));
                }
                ok = true;
                return f;
            }
            throw new IOException("too many redirects");
        } finally {
            if (!ok) {
                // 失败时别在缓存里留半个文件
                try {
                    f.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 一眼就能确定不是音频的响应（HTML 错误页、JSON 报错）。正常 mp3/wav/ogg 一律放行。 */
    private static boolean obviouslyNotAudio(java.io.File f, String contentType) {
        if (f.length() < 256) {
            return true;
        }
        if (contentType != null) {
            String ct = contentType.toLowerCase(java.util.Locale.US);
            if (ct.startsWith("text/") || ct.contains("json") || ct.contains("html")) {
                return true;
            }
        }
        InputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            int b = in.read();
            // '<' 开头是 HTML/XML，'{' '[' 开头是 JSON
            return b == '<' || b == '{' || b == '[';
        } catch (Throwable t) {
            return false;
        } finally {
            closeQuietly(in);
        }
    }

    // ---------------------------------------------------------------- 底层

    private JSONObject post(String path, String body, int readTimeout, boolean withSession)
            throws IOException {
        // 先在发请求这一刻记下"这次带的是哪个 session"，异常里带回去：
        // 重新 join 之后旧请求的 409 会陆续回来，上层靠它分辨"真过期"还是"迟到"。
        final String sid = withSession ? Settings.session() : "";
        HttpURLConnection c = open(path, "POST", readTimeout, withSession);
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] data = body.getBytes(UTF8);
            c.setFixedLengthStreamingMode(data.length);
            OutputStream os = c.getOutputStream();
            try {
                os.write(data);
                os.flush();
            } finally {
                closeQuietly(os);
            }
            return readResponse(c, sid);
        } finally {
            c.disconnect();
        }
    }

    private JSONObject get(String path, int readTimeout, boolean withSession) throws IOException {
        final String sid = withSession ? Settings.session() : "";
        HttpURLConnection c = open(path, "GET", readTimeout, withSession);
        try {
            return readResponse(c, sid);
        } finally {
            c.disconnect();
        }
    }

    private HttpURLConnection open(String path, String method, int readTimeout,
                                   boolean withSession) throws IOException {
        String base = base();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return openUrl(new URL(base + path), method, readTimeout, withSession);
    }

    /**
     * 打开一个连接。证书校验只在"目标主机就是 BASE 里那台"时才换成按 SAN 核对 ——
     * 如果 her_tts 给的是别的域名/CDN，就按系统默认的主机名校验走，
     * 不然会把一张根本不含我们域名的合法证书判死。
     */
    private HttpURLConnection openUrl(URL url, String method, int readTimeout) throws IOException {
        return openUrl(url, method, readTimeout, false);
    }

    /**
     * @param withSession 带不带 x-phone-session 头。除了 join（要新建会话）之外，一律带上。
     */
    private HttpURLConnection openUrl(URL url, String method, int readTimeout, boolean withSession)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        // 我们连的是 IP，证书却是签给域名的：默认主机名校验会失败。
        // 改成核对证书 SAN 里是否有 Config.TLS_SERVER_NAME —— 证书链仍由系统 CA 校验。
        if (c instanceof javax.net.ssl.HttpsURLConnection && isOurHost(url.getHost())) {
            ((javax.net.ssl.HttpsURLConnection) c).setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override
                public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                    try {
                        java.security.cert.Certificate[] certs = session.getPeerCertificates();
                        if (certs == null || certs.length == 0
                                || !(certs[0] instanceof java.security.cert.X509Certificate)) {
                            return false;
                        }
                        java.security.cert.X509Certificate x =
                                (java.security.cert.X509Certificate) certs[0];
                        java.util.Collection<java.util.List<?>> sans = x.getSubjectAlternativeNames();
                        if (sans != null) {
                            for (java.util.List<?> san : sans) {
                                if (san != null && san.size() >= 2
                                        && Integer.valueOf(2).equals(san.get(0))
                                        && Config.TLS_SERVER_NAME.equalsIgnoreCase(String.valueOf(san.get(1)))) {
                                    return true;
                                }
                            }
                        }
                        // 没命中固定域名：说明用户填的是自己的服务器（自建/别人的域名），
                        // 那就退回标准的"证书主机名是否匹配"校验，不能因为不是我们那张证书就判死。
                        return javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
                                .verify(hostname, session);
                    } catch (Exception e) {
                        return false;
                    }
                }
            });
        }
        c.setRequestMethod(method);
        c.setConnectTimeout(Config.CONNECT_TIMEOUT_MS);
        c.setReadTimeout(readTimeout);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("x-phone-token", token());
        // 设备标识：桥接靠它把 token 绑到第一台设备上（包里带 token 也不会被扫描器顶掉）
        String dev = Settings.deviceId();
        if (dev != null && dev.length() > 0) {
            c.setRequestProperty("x-phone-device", dev);
        }
        if (withSession) {
            String sid = Settings.session();
            if (sid != null && sid.length() > 0) {
                c.setRequestProperty("x-phone-session", sid);
            }
        }
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Meet/0.2 (Android)");
        return c;
    }

    /** 目标主机是不是 BASE 里那台（IP 直连的那台才需要按 SAN 特判证书）。 */
    private boolean isOurHost(String host) {
        if (host == null) {
            return false;
        }
        try {
            return host.equalsIgnoreCase(new URL(base()).getHost());
        } catch (Throwable t) {
            return false;
        }
    }

    private JSONObject readResponse(HttpURLConnection c, String sentSession) throws IOException {
        int code = c.getResponseCode();
        InputStream in = null;
        try {
            in = (code >= 200 && code < 300) ? c.getInputStream() : c.getErrorStream();
            String text = readAll(in);
            if (code < 200 || code >= 300) {
                // 409 + code=stale_session：会话被别人顶掉了（另一台设备/另一个页面重新 join 过）。
                // 这**不是**网络故障，上层要据此重新 join，所以单独一个异常类型。
                if (code == 409 && text.contains("stale_session")) {
                    throw new StaleSessionException("stale session: " + trim(text), sentSession);
                }
                throw new IOException("HTTP " + code + (text.length() > 0 ? ": " + trim(text) : ""));
            }
            if (text.length() == 0) {
                return new JSONObject();
            }
            return new JSONObject(text);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // JSONException 之类，统一按网络/协议错误抛给上层
            throw new IOException("bad response: " + e);
        } finally {
            closeQuietly(in);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), UTF8);
    }

    private static String trim(String s) {
        String t = s.replace('\n', ' ').trim();
        return t.length() > 180 ? t.substring(0, 180) + "…" : t;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }
}
