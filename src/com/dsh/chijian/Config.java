package com.dsh.chijian;

/**
 * 编译期常量。
 *
 * 服务器地址与令牌默认来自 BuildSecrets（由 build 脚本从 build.secrets.properties 生成，
 * 仓库里那份是空值）；用户也可以在设置页填自己的，Settings 优先。
 */
public final class Config {

    /**
     * 服务器地址。
     *
     * 国内云厂商会按 TLS SNI 拦截未备案域名（任何端口都会 reset），
     * 所以这里通常填 IP，证书校验改成"核对证书 SAN 里有没有 TLS_SERVER_NAME"。
     */
    public static final String BASE = BuildSecrets.BASE;

    /** 证书里必须出现的域名——Host 名不匹配时用它来认这张证书。 */
    public static final String TLS_SERVER_NAME = BuildSecrets.TLS_NAME;

    /** 请求头 x-phone-token 的默认值（设置页填了就用设置页的）。 */
    public static final String TOKEN = BuildSecrets.TOKEN;

    /** 演示模式：不动用相机，用渐变背景代替，用于截图 / 演示。 */
    public static final boolean DEMO_MODE = BuildSecrets.DEMO;

    /** 长轮询服务端最长挂起时间，与 wait 参数一致。 */
    public static final int POLL_WAIT_MS = 10000;

    /** 连接超时。 */
    public static final int CONNECT_TIMEOUT_MS = 8000;

    /** 设备标识，join 时上报。 */
    public static final String DEVICE = "android";

    public static final String API_JOIN = "/api/phone/join";
    public static final String API_EVENTS = "/api/phone/events";
    public static final String API_FRAME = "/api/phone/frame";
    public static final String API_SAY = "/api/phone/say";
    public static final String API_PAUSED = "/api/phone/paused";
    public static final String API_LEAVE = "/api/phone/leave";
    /** 见面期间的心跳：让桥那边"掉线"判得更准（不用等长轮询超时）。 */
    public static final String API_HEARTBEAT = "/api/phone/heartbeat";
    public static final String API_VOICE = "/api/phone/voice";

    /**
     * 调试开关：true 时 join 失败也进见面页，只用于在还没有服务器的情况下
     * 单独验证相机、浮层、切后台等本机功能（事件收发全部不可用）。
     *
     * 默认 false —— 正式包和行为严按规格，不要打开。
     */
    public static final boolean OFFLINE_PREVIEW = false;

    private Config() {
    }
}
