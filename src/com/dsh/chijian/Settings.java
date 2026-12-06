package com.dsh.chijian;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 用户可改的设置：服务器地址、访问令牌、自动播报、默认输出。
 *
 * 全部存 SharedPreferences —— 别人下载 APK 之后能填自己的服务器，
 * 不用改代码重新打包。Config 里的 BASE / TOKEN 只在"一次都没保存过"时兜底。
 */
public final class Settings {

    private static final String PREFS = "meet_settings";
    private static final String K_BASE = "base";
    private static final String K_TOKEN = "token";
    private static final String K_AUTOPLAY = "autoplay";
    private static final String K_SPEAKER = "speaker";
    /** 当前会话 id（join 返回的 meet_<时间戳>_<随机>）。落盘是为了冷启动/重连还能认。 */
    private static final String K_SESSION = "session";
    private static final String K_DEVICE = "device_id";
    /** 聊天面板上次停在哪一档（0 收起 / 1 小 / 2 大）。退出再进要恢复，见 MainActivity。 */
    private static final String K_PANEL_TIER = "panel_tier";

    private static SharedPreferences sp;
    /**
     * 内存里的那一份。每个请求都要带 sessionId，每次都读 SharedPreferences 会走一次
     * 跨进程/加锁的读（虽然也有内存缓存，但没必要）；这里再加一层，读写都只碰内存。
     */
    private static volatile String sessionMem;

    private Settings() {
    }

    /** 在 Activity.onCreate 里调一次，之后所有 get 都走这里。 */
    public static void init(Context c) {
        if (sp == null) {
            sp = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
    }

    /** 服务器地址。没保存过就用 Config.BASE。 */
    public static String base() {
        String v = sp == null ? null : sp.getString(K_BASE, null);
        if (v == null || v.trim().length() == 0) {
            v = Config.BASE;
        }
        return normalizeBase(v);
    }

    /**
     * 访问令牌。没保存过就用 Config.TOKEN。
     * 保存过就只认保存的值（哪怕是空）—— 否则用户清掉令牌，请求却还带着内置那个，
     * 界面显示"没配"、实际在用旧令牌，两边对不上，排障会被带偏。
     */
    public static String token() {
        if (sp != null && sp.contains(K_TOKEN)) {
            String v = sp.getString(K_TOKEN, "");
            return v == null ? "" : v.trim();
        }
        return Config.TOKEN.trim();
    }

    /** 是否保存过（首次启动要直接进设置页）。 */
    public static boolean configured() {
        if (sp == null) {
            return false;
        }
        String v = sp.getString(K_BASE, null);
        return v != null && v.trim().length() > 0;
    }

    /**
     * 能不能点「开始见面」：地址和令牌都得有。
     *
     * 和 configured() 的区别：configured() 只看地址（判断"要不要先带人去设置页"），
     * 这里两个字段都要非空 —— 只有地址没令牌，join 一定被拒，按钮就该置灰。
     * 保存过就只认保存的值，不再回落到 Config：用户把令牌清了就是要让它失效，
     * 不能偷偷用回内置那个。
     */
    public static boolean ready() {
        String b;
        String t;
        if (sp == null || !sp.contains(K_BASE)) {
            b = Config.BASE;
            t = sp == null || !sp.contains(K_TOKEN) ? Config.TOKEN : sp.getString(K_TOKEN, "");
        } else {
            b = sp.getString(K_BASE, "");
            t = sp.contains(K_TOKEN) ? sp.getString(K_TOKEN, "") : Config.TOKEN;
        }
        return normalizeBase(b).length() > 0 && t != null && t.trim().length() > 0;
    }

    public static void save(String base, String token) {
        if (sp == null) {
            return;
        }
        sp.edit()
                .putString(K_BASE, normalizeBase(base))
                .putString(K_TOKEN, token == null ? "" : token.trim())
                .apply();
    }

    public static boolean autoPlay() {
        return sp == null || sp.getBoolean(K_AUTOPLAY, true);
    }

    public static void setAutoPlay(boolean on) {
        if (sp != null) {
            sp.edit().putBoolean(K_AUTOPLAY, on).apply();
        }
    }

    /** true = 扬声器，false = 听筒。默认扬声器。 */
    public static boolean speaker() {
        return sp == null || sp.getBoolean(K_SPEAKER, true);
    }

    public static void setSpeaker(boolean on) {
        if (sp != null) {
            sp.edit().putBoolean(K_SPEAKER, on).apply();
        }
    }

    /**
     * 当前会话 id。没有（还没 join / 已经 leave）返回空串，不返回 null ——
     * 调用方到处拼请求头，null 会变成 "null" 这种更难查的东西。
     */
    public static String session() {
        String v = sessionMem;
        if (v == null) {
            v = sp == null ? "" : sp.getString(K_SESSION, "");
            sessionMem = v == null ? "" : v;
        }
        return v;
    }

    /** join 成功 / 409 后重新 join 成功：立刻换掉内存和磁盘上那一份。 */
    public static void setSession(String id) {
        String v = id == null ? "" : id.trim();
        sessionMem = v;
        if (sp != null) {
            sp.edit().putString(K_SESSION, v).apply();
        }
    }

    /** 结束见面（leave 之后）：旧会话已经作废，不要再用它去带请求头。 */
    public static void clearSession() {
        setSession("");
    }

    /**
     * 本机设备标识（装一次生成一次，重装会变）。
     *
     * <p>用途：桥接用它把 token 绑到第一台连上来的设备。这样 APK 里带 token 也没关系——
     * 别人（或扫描器）拿到同一个 token 装起来，设备标识不一样，join 会被拒，
     * 既连不上也不会把正在用的那台踢掉。
     */
    public static String deviceId() {
        if (sp == null) {
            return "";
        }
        String v = sp.getString(K_DEVICE, "");
        if (v != null && v.length() >= 16) {
            return v;
        }
        String id = java.util.UUID.randomUUID().toString().replace("-", "");
        sp.edit().putString(K_DEVICE, id).apply();
        return id;
    }

    /**
     * 面板档位（0 收起 / 1 小 / 2 大）。没存过就是 1（小档）—— 第一次见面看到的是常规布局，
     * 不会一上来就收成一条。
     *
     * 越界值一律回落 1：这个值将来可能被别的版本写坏，宁可退回默认也不要让界面跑到
     * "没有这一档"的分支里去。
     */
    public static int panelTier() {
        if (sp == null) {
            return 1;
        }
        int v = sp.getInt(K_PANEL_TIER, 1);
        return (v < 0 || v > 2) ? 1 : v;
    }

    /** 记下面板档位（每次吸附落定就写一次，退出再进能恢复）。 */
    public static void setPanelTier(int tier) {
        if (tier < 0 || tier > 2) {
            return;
        }
        if (sp != null) {
            sp.edit().putInt(K_PANEL_TIER, tier).apply();
        }
    }

    /** 去掉尾部斜杠；没写协议就按 https 补。 */
    public static String normalizeBase(String v) {
        if (v == null) {
            return "";
        }
        String s = v.trim();
        if (s.length() == 0) {
            return "";
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
