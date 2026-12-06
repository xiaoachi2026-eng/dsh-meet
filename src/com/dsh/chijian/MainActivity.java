package com.dsh.chijian;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 见面 App 唯一的 Activity：连接页 / 见面页 / 结束页三态切换。
 *
 * 没有多 Activity、没有 Fragment、不引用任何 R.*（javac 先于 aapt2 link 跑，
 * R.java 那时还不存在），所有界面元素都在这里用代码搭。
 */
public class MainActivity extends Activity {

    // ------------------------------------------------------------ 状态

    private static final int STATE_CONNECT = 0;
    private static final int STATE_MEET = 1;
    private static final int STATE_END = 2;

    private static final int REQ_CAMERA = 41;
    private static final int REQ_AUDIO = 42;
    /** 按住说话时，手指上滑超过这个距离就改为"松开取消"。 */
    private static final float CANCEL_SLIDE_DP = 60f;

    // 颜色（深色底，单一强调色，避免多色打架）。
    // 每一对的实测对比度见 handoff《UI 复查报告》，数值不是"看着还行"调出来的。
    private static final int C_BG = 0xFF0B0F14;
    private static final int C_BG_2 = 0xFF0D1420;
    private static final int C_TITLE = 0xFFF3F8FF;
    private static final int C_TEXT = 0xFFE8EFF8;
    private static final int C_DIM = 0xFF8CA0B5;
    /** 辅助文字下限：原来的 #63758A 在页面底/卡片/输入框上只有 3.3~4.1:1，过不了 AA。 */
    private static final int C_FAINT = 0xFF7E92A8;
    private static final int C_ACCENT = 0xFF5B9CFF;
    /** 按钮实底用深一档的蓝：白字对比度 4.70:1（#5B9CFF 上白字只有 2.75:1，过不了 WCAG AA）。 */
    private static final int C_ACCENT_DEEP = 0xFF2F6FE0;
    private static final int C_INPUT = 0xFF1A2432;
    private static final int C_INPUT_LINE = 0xFF27333F;

    /**
     * 玻璃浮层的三层不透明度，按「最坏底色 = 纯白画面」反推，不是随手定的：
     *   顶部条 0.86 → 状态点/图标/计时 ≥4.67:1
     *   胶囊（状态行 / 变焦）0.94 → 白墙上 C_ERR 5.36:1、C_DIM 6.04:1
     */
    private static final int C_GLASS_CHROME = 0xDC0D131A;
    private static final int C_GLASS_CHIP = 0xF00D131A;

    // ---- 聊天层：没有任何"容器"（v0.7 起彻底删掉模糊背景）
    //
    // 上一版聊天区底下是一张"相机画面的模糊快照 + 0.30 遮罩"。它在 UI 线程上
    // 每 250ms 合成一次位图，滑动消息时明显掉帧 —— 这一版整条链路删掉了。
    // 现在聊天内容直接浮在相机画面上，没有面板底、没有圆角、没有描边。
    //
    // 代价是"浮在画面上的东西"失去了统一载体，所以每一样都自带足够的浓度：
    //   · 气泡 → 两边同一个白玻璃 0.55 + 深字 + 内叠黑（靠左右分人，不靠颜色）
    //   · 输入栏 → 黑 0.55 + 内叠 0.30（0.55 单独一层时提示文字只有 3.2:1）
    //   · 状态行 → 自带 0.94 深色胶囊（定值底，白墙/暗处都稳）
    //   · 系统行/空状态 → 自带白 0.70 浅色胶囊（深字 8.8:1 起）
    //
    // 见面页上只允许这五样东西盖住相机画面：气泡、状态行、输入栏、顶部条、变焦胶囊。

    // ---- 气泡：白 0.55（两边同色），深字，1dp 白 0.22 描边，18dp 圆角，内叠黑 0.06
    private static final int R_GLASS_BUBBLE = 18;
    /**
     * 气泡底：**两边同一个颜色** —— 白玻璃 alpha 0.55（#F1F5FA @ 0.55 = 0x8CF1F5FA），深字。
     *
     * 身份靠"左/右"区分，不靠颜色（题面第 4 条）：她的靠左、我的靠右，
     * 再加一条 1dp 白 0.22 描边，形状上是一类东西、位置上分人。
     *
     * 对比度（深字 #0D141B 压在 0.55 白玻璃上）：
     *   白墙   ≈ #F9FAFC → 16.6:1
     *   中灰   ≈ #9FA2A5 → 6.5:1
     *   全黑   ≈ #8B8D90 → 5.4:1（再叠 0.06 内黑只会更深、字更清楚）
     * 都过 AA（≥4.5:1）。若真机上亮背景仍觉得字发虚，只允许提到 0.60（0x99F1F5FA），不要再高。
     */
    private static final int C_BUBBLE_BG = 0x8CF1F5FA;
    /** 内叠黑 0.06：压住透出来的画面，让字有稳定落点（两边一致）。 */
    private static final int C_BUBBLE_INNER = 0x0F000000;
    /** 气泡描边：rgba(255,255,255,0.22)。 */
    private static final int C_GLASS_STROKE = 0x38FFFFFF;
    /** 系统行/空状态的胶囊：白 0.70 —— 浅底深字，白墙 18.5:1、全黑 8.84:1。 */
    private static final int C_SYS_PILL = 0xB3FFFFFF;

    // ---- 气泡里的语音条（文字下面的那一行）
    /** 语音条的墨色：比正文浅一档（层级），最坏情况（气泡压在全黑画面上）5.05:1。 */
    private static final int C_VOICE_INK = 0xFF1B2733;
    /** 播放中：墨色压深一档 + 条底换成 20% 强调蓝，两个维度同时变（不只靠颜色）。 */
    private static final int C_VOICE_INK_ON = 0xFF0D141B;

    // ---- 输入栏：黑 0.55 + 内叠黑 0.30 + 1dp 白 0.14 描边
    /** 栏底：0.55 的黑。 */
    private static final int C_INPUT_BAR = 0x8C000000;
    /** 内叠：0.30 的黑。叠完对着白墙是 #505050 —— 白字 8.06:1、提示（白 0.75）5.44:1。 */
    private static final int C_INPUT_INNER = 0x4D000000;
    /** 栏描边：rgba(255,255,255,0.14)。 */
    private static final int C_INPUT_STROKE = 0x24FFFFFF;
    /** 聚焦时的描边：同一套强调蓝，透明度 0.40。 */
    private static final int C_INPUT_STROKE_ON = 0x665B9CFF;
    /** 描边：6% 白叠在 0.92 浮层上几乎看不出来，提到 12%。 */
    private static final int C_HAIRLINE = 0x1FFFFFFF;
    /** 设置页卡片：比背景亮一档，不用半透明（叠在渐变上会发灰）。 */
    private static final int C_CARD = 0xFF121A24;
    private static final int C_BUBBLE_TEXT = 0xFF0D141B;
    private static final int C_OK = 0xFF3DDC84;
    private static final int C_WARN = 0xFFF5C451;
    private static final int C_ERR = 0xFFFF5C5C;
    /** 录音中的按钮：正红（深底上够醒目，和"错误红"区分开）。 */
    private static final int C_REC = 0xFFE5484D;
    /** 录音状态的文字：C_REC 当 13sp 文字只有 3.8:1，提亮一档到 6.09:1。 */
    private static final int C_REC_TEXT = 0xFFFF8A8A;
    /** 麦克风空闲态圆底：比输入框底浅一档，看得出是能按的按钮。 */
    private static final int C_MIC = 0xFF243040;
    /** 主按钮的禁用底：不是把蓝色调透明（那样像"正在加载"），是真的换成灰面。 */
    private static final int C_BTN_OFF = 0xFF1A2431;
    /** 聊天层高度下限。设计下限 96dp；内容本身要 94dp，实际取两者较大值（见 panelMinH）。 */
    private static final int PANEL_MIN_DP = 96;
    /** 气泡区最多留多少条（超了从最旧开始丢，屏幕就那么大，留 50 条够翻）。 */
    private static final int BUBBLE_MAX = 50;

    // ---- 聊天面板：两档吸附
    /**
     * 小档 = 见面页可用高度的 40%（v0.11 从 38% 提上来，补偿底部 124dp 的输入区占位）。
     * 大档 = 88%，但绝不顶穿顶部条（顶部条 56 + 上边距 16 + 8 间隙 = 80dp 不许占）。
     * 矮屏上 88% 会被"不顶穿顶部条"的上限收住，实际略小于 88%（见 panelLargeH）。
     */
    private static final float PANEL_SMALL_RATIO = 0.40f;
    private static final float PANEL_LARGE_RATIO = 0.88f;
    /** 变焦胶囊淡入/淡出各 150ms（v0.11：大档允许隐藏，但不要"啪"地消失）。 */
    private static final int ZOOM_FADE_MS = 150;

    // ---- 三档：收起 / 小 / 大（数值就是档位序号，SharedPreferences 里也存这个）
    /** 收起：消息区 0 高，只剩把手 + 状态行 + 输入栏（≈ dock 高度）。 */
    private static final int TIER_COLLAPSED = 0;
    private static final int TIER_SMALL = 1;
    private static final int TIER_LARGE = 2;
    /** 收起档的兜底高度：还没量到子控件时用（G30 + 状态行 26+8 + 输入 44+8 + 底 8）。 */
    private static final int PANEL_DOCK_FALLBACK_DP = 124;
    /** 松开时越过多少 dp 才算"换档"（手指抖一下不算）。 */
    private static final int TIER_MOVE_EPS_DP = 12;
    /** 未读提示：出现 4 秒后淡到 40%，**不消失**（留着等人看）。 */
    private static final int UNREAD_DIM_MS = 4000;
    private static final float UNREAD_DIM_ALPHA = 0.4f;
    /** 面板上沿与顶部条之间至少留这么多，低于它就把面板高度收回来。 */
    private static final int PANEL_TOP_GAP_DP = 8;
    /** 松手时超过这个速度（px/s）就顺着甩的方向吸，不看距离。 */
    private static final float PANEL_FLING_V = 900f;
    /** 顶部条的几何（用来算"胶囊会不会顶到它"）：上边距 16 + 条高 56。 */
    private static final int TOP_BAR_BOTTOM_DP = 72;
    /** 顶部拖拽把手的高度（把手本身 4dp，上下各 13dp 热区）。 */
    private static final int GRIP_H_DP = 30;
    /**
     * her_say 与 her_tts 认亲的时间闸：两条是"同一条消息的两半"，几乎同时到。
     *
     * 过了这个点还在路上的一句 her_tts，只可能是**下一条消息**的语音，
     * 那就不能赖在当前这条（可能只是一句纯文字）气泡上 —— 让它等自己的气泡落地。
     * 桥如果在 her_say 里带了 fromVoice:true（协议已支持），就按标记认，不看时间。
     */
    private static final long VOICE_PAIR_WINDOW_MS = 3500;
    /**
     * 心跳间隔。桥那边"掉线"判定的时间窗是 3 分钟（强杀进程那种），
     * 20 秒一次留了 9 次余量：一次网络抖动/切后台被系统冻住都不会误判。
     */
    private static final long HEARTBEAT_MS = 20000;
    /** 连续失败几次就把状态行改成"连接不稳"（失败不弹错、不打断见面）。 */
    private static final int HEARTBEAT_FAIL_MAX = 3;
    /** 语音占位气泡：灰底灰字——"这条还没转成文字"。 */
    private static final int C_PLACEHOLDER = 0x2E9FB4C8;
    private static final int C_PLACEHOLDER_TEXT = 0xFFC3D2E2;

    // ---- 字号：只有 4 级。
    // 原来有 11/12/13/14/15/16/18/26/46 共 9 级，13 和 14、15 和 16 之间没有可辨的层级差，
    // 纯粹是随手写出来的。
    /** 连接页封面标题（仅此一处）。 */
    private static final float T_HERO = 34f;
    /** 页面标题。 */
    private static final float T_TITLE = 20f;
    /** 正文 / 按钮 / 输入 / 气泡。 */
    private static final float T_BODY = 16f;
    /** 辅助：状态行 / 标签 / 胶囊 / 提示。 */
    private static final float T_CAPTION = 13f;

    // ---- 间距：只用 8 的倍数（原来混着 6 / 10 / 13 / 15 / 18）。
    private static final int S1 = 8;
    private static final int S2 = 16;

    // ---- 圆角：按钮 28 / 浮层·卡片·输入 20 / 气泡 15 / 胶囊 UiKit.pill()
    private static final int R_BTN = 28;
    private static final int R_SURF = 20;
    private static final int R_BUBBLE = 15;

    // ------------------------------------------------------------ 视图

    private FrameLayout root;
    private View pageConnect;
    private View pageMeet;
    private View pageEnd;
    private View pageSettings;

    private TextView connectHint;
    private TextView startBtn;

    // ---- 设置页
    private EditText setBaseInput;
    private EditText setTokenInput;
    private TextView setTestResult;
    private TextView setHint;
    private TextView setOutValue;
    private boolean settingsOpen;

    private CameraController camera;
    private CameraController.Preview camView;
    private TextView cameraFallback;
    private View dot;
    private TextView durationTv;
    private TextView statusTv;
    private View statusDot;
    private TextView emptyHint;
    private LinearLayout bubbleBox;
    private ScrollView bubbleScroll;
    // ---- 底部聊天层（可拖拽调高度）
    //
    // 注意：这块 FrameLayout **不画任何像素**（没有背景、没有圆角、不裁剪）。
    // 它存在的唯一理由是给"拖拽改高度 + 高度动画"一个能设 LayoutParams.height 的对象；
    // 里面的内容（气泡区 / 状态行 / 输入栏）各自带底色，直接压在相机画面上。
    private FrameLayout panel;
    /** 正在采集九宫格：这时预览回调要一直挂着。 */
    private boolean motionOn;
    /** 宫格采集器（只抓帧、打分、选帧，不接 UI）。 */
    private SheetGrabber sheet;
    /** 采集进行中。 */
    private boolean sheetRunning;
    /** 采集结束后正在拼图/上传：这段期间来新的 capture 直接走单张，别覆盖帧池。 */
    private boolean sheetBusy;
    /** 后台拼图/编码。 */
    private ExecutorService sheetExec;
    /** 一帧都没来的兜底。 */
    private Runnable sheetWatchdog;
    private int panelH;
    /** 当前停靠档位（收起 / 小 / 大），落盘在 SharedPreferences 里。 */
    private int panelTier = TIER_SMALL;
    /** 这次手势从哪一档开始（决定"往下拉是收起还是小档"）。 */
    private int dragStartTier = TIER_SMALL;
    /** 收起态"新消息 N"提示；没东西要提示时 GONE，不占像素。 */
    private TextView newPill;
    /** 未读数（只统计"收起态"收到的）。 */
    private int unread;
    /** 未读角标（小/大档在翻历史时收到新消息用），右下角 28dp 圆。 */
    private TextView listBadge;
    /** 角标计数（跟"收起态"的 unread 分开：一个管列表，一个管面板）。 */
    private int unreadList;
    /** 这条新消息落下时，列表是不是"正贴着底部"（决定直接出现还是只记角标）。 */
    private boolean stickToBottom = true;
    /** 面板内容容器（收起档高度要按它的子控件实时量）。 */
    private LinearLayout panelContent;
    private int dragStartH;
    private float dragStartY;
    private boolean panelDragging;
    private VelocityTracker dragV;
    /** 面板变高时"滚到最新"的排队标记（同一帧只排一次）。 */
    private boolean scrollQueued;
    private ValueAnimator panelAnim;
    /** 见面页上一次量到的高度。键盘弹起（adjustResize）会让它变矮，靠它判断"键盘上来了"。 */
    private int lastMeetH;
    private boolean kbWasUp;
    /** 键盘弹起前的浮层高度：收起后要恢复，不能把用户拖到的高度弄丢。 */
    private int panelBeforeKb;
    private EditText input;
    private UiKit.Glyph sendBtn;
    private UiKit.Glyph micBtn;
    private UiKit.Glyph speakerBtn;
    /** 「推给她」：单击推一张、长按推一段。 */
    private PushButton pushBtn;
    /** 一次「推」正在进行（含拍/拼/传）：这期间按钮转圈、再点无效。 */
    private boolean pushBusy;
    /** 正在跑的这一轮 motion 采集是不是「推」发起的（上传时要带 push:true）。 */
    private boolean motionPush;

    // ---- 相机控制
    private UiKit.Glyph flashBtn;
    private TextView evPill;
    private TextView evMinus;
    private TextView evPlus;
    private LinearLayout evGroup;
    /** 顶部条中间的「● 计时」：weight=1 的占位段，EV 展开时左侧会撑宽，得把它让出来。 */
    private LinearLayout topCenter;
    /** 屏宽 ≤360dp：按钮 36dp、EV 只留数字。 */
    private boolean narrowBar;
    private LinearLayout zoomRow;
    /** 胶囊"该不该显示"的当前状态（只在翻转时启动一次 150ms 淡入/淡出）。 */
    private boolean zoomWant;
    /** 是否已经摆过一次位置：第一次直接到位，避免进页面时闪一下。 */
    private boolean zoomInited;
    private TextView[] zoomPills;
    private TextView zoomHint;
    private View focusBox;
    private android.view.ScaleGestureDetector scaleDetector;
    private float pinchBase;
    private float pinchAccum;
    private boolean pinched;
    private float touchDownX;
    private float touchDownY;

    // ------------------------------------------------------------ 运行时

    private final NetClient net = new NetClient();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ExecutorService control;   // join / frame / paused / leave
    private ExecutorService sender;    // say 串行队列
    private ExecutorService voiceExec; // voice 上传（单独一条，别把 say 的队伍堵住）
    private ExecutorService ttsExec;   // her_tts 下载（再单独一条，录音上传不挡播放）
    private EventLoop loop;

    private AudioRecorder recorder;
    private VoicePlayer player;
    private AudioRouter audio;

    private int state = STATE_CONNECT;
    private int connState = EventLoop.CONNECTED;
    private String herStatus = "已连接";
    private int herTone = C_DIM;

    private boolean joined;
    private boolean offline;   // 调试开关打开且 join 失败时的「只看相机」模式
    /** 正在因为 409 重新 join（同一时刻只允许一条，免得连着重登）。 */
    private boolean rejoining;
    /** 见面页当前是不是在后台（息屏/切走）。心跳的 state 和重连是否起轮询都看它。 */
    private boolean pausedNow;
    /** 心跳连续失败次数（成功一次就归零）。 */
    private int hbFails;
    /** 是否已经因为心跳失败把状态行改成"连接不稳"（用来做去重，别每 20 秒写一次）。 */
    private boolean hbUnstable;

    private long meetStartAt;
    private long sinceSeq;

    // ---- 语音
    private boolean recActive;        // 正在录（手指还按着）
    private boolean recCancelArmed;   // 上滑过了取消线
    private float recDownY;
    private boolean ttsActive;        // 正在放她的语音
    private int ttsReq;               // 第几条 her_tts，用来丢掉过期的下载结果
    private boolean volZero;          // 播放时那条流的音量是 0（放得出但听不到）
    /** 最近一条"她说的"气泡：等她的 her_tts 落下来，把语音条挂到这条上。 */
    private FrameLayout lastHerBubble;
    /** 正在放的那条气泡（播放中要换角标；换了/停了就熄掉）。 */
    private FrameLayout playingBubble;
    /** 本次请求对应的气泡：下载回来发现被顶掉时，要把它那条的"播放中"熄掉。 */
    private FrameLayout ttsReqBubble;
    /** 先到的 her_tts（她发的语音条）：等对应的 her_say 落下来再挂角标。 */
    private String pendingVoiceUrl;
    private long pendingVoiceAt;
    private long lastHerAt;
    /**
     * 正在播的那条语音 url：播放中切听筒/扬声器要按新配对重播一次。
     * 注意它不是"最近一条她说的语音"的全局槽 —— 每条气泡自己记自己的（见 VoiceNote.ttsUrl），
     * 这里只是"当前这一次播放"的副本，停播/离开见面页就清掉。
     */
    private String playingUrl;
    private boolean autoPlay = true;  // 自动播报开关，默认开
    private boolean askedAudio;       // 已经弹过一次录音权限（用来区分"首次"和"被永久拒绝"）

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (state != STATE_MEET) {
                return;
            }
            long ms = SystemClock.elapsedRealtime() - meetStartAt;
            int sec = (int) (ms / 1000);
            if (durationTv != null) {
                durationTv.setText(String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60));
            }
            ui.postDelayed(this, 500);
        }
    };

    private final Runnable thinkTimeout = new Runnable() {
        @Override
        public void run() {
            setHerStatus("已连接");
        }
    };

    /**
     * 短暂提示（"没听清""已关闭自动播报"）的回收。
     * 单独一条，不要和 thinkTimeout 共用 —— 否则会把"她在想…"的 20 秒计时提前掐掉。
     */
    private final Runnable hintTimeout = new Runnable() {
        @Override
        public void run() {
            setHerStatus("已连接");
        }
    };

    /** 重新 join 失败后的重试（4 秒一次，直到成功 / 离开见面页）。 */
    private final Runnable rejoinRetry = new Runnable() {
        @Override
        public void run() {
            rejoinAfterStale();
        }
    };

    /**
     * 心跳节拍。注意它**不随 onPause 停**：进后台照发，只是 state 变 paused ——
     * 桥靠这个和 /paused 一起判断"现在能不能拍"。真要走人（endMeet / onDestroy）
     * 才 removeCallbacks 掉。
     */    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (state != STATE_MEET) {
                return;
            }
            sendHeartbeat();
            ui.postDelayed(this, HEARTBEAT_MS);
        }
    };

    /**
     * 「推」的兜底：相机没开好 / takeJpeg 不回调 / 拼图线程被卡住时，
     * 按钮不能永远转圈（那样只能杀进程）。25 秒没有结果就按失败收尾。
     */
    private final Runnable pushWatchdog = new Runnable() {
        @Override
        public void run() {
            if (!pushBusy) {
                return;
            }
            MeetLog.i("push", "25 秒没有结果，按失败收尾");
            finishPush(false);
        }
    };

    private final EventLoop.Listener eventListener = new EventLoop.Listener() {
        @Override
        public void onEvent(String type, JSONObject event) {
            handleEvent(type, event);
        }

        @Override
        public void onConnState(int s) {
            connState = s;
            if (s == EventLoop.CONNECTED) {
                setDot(C_OK);
            } else if (s == EventLoop.RECONNECTING) {
                setDot(C_WARN);
            } else {
                setDot(C_ERR);
            }
            renderStatus();
        }

        @Override
        public void onStale() {
            rejoinAfterStale();
        }
    };

    // ------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Settings.init(this);
        MeetLog.init(this);
        MeetLog.i("app", "onCreate 日志开始：" + MeetLog.path());
        autoPlay = Settings.autoPlay();

        control = Executors.newFixedThreadPool(2);
        sender = Executors.newSingleThreadExecutor();
        voiceExec = Executors.newSingleThreadExecutor();
        ttsExec = Executors.newSingleThreadExecutor();
        sheetExec = Executors.newSingleThreadExecutor();  // 宫格拼图/编码，独立一条

        audio = new AudioRouter(this, ui, Settings.speaker());
        player = new VoicePlayer();
        player.setListener(new VoicePlayer.Listener() {
            @Override
            public void onStart() {
                ttsActive = true;
                MeetLog.i("tts", "playing (mode=" + (audio == null ? "?" : audio.mode())
                        + " stream=" + (audio == null ? "?" : audio.streamType()) + ")");
                renderStatus();
            }

            @Override
            public void onDuration(int ms) {
                // 拿到真实时长：把"语音"换成 0:06（气泡里那条文字）
                FrameLayout b = ttsReqBubble;
                Object t = b == null ? null : b.getTag();
                if (!(t instanceof VoiceNote)) {
                    return;
                }
                VoiceNote n = (VoiceNote) t;
                if (ms > 0 && n.durMs != ms) {
                    n.durMs = ms;
                    if (!n.playing) {
                        n.label.setText(durText(ms));
                    }
                }
            }

            @Override
            public void onFinished() {
                // 不管这条有没有真的出声（prepare 失败也会走到这），都要结算一次会话，
                // 否则 MODE_IN_COMMUNICATION 会被一直占着
                boolean wasPlaying = ttsActive;
                ttsActive = false;
                volZero = false;
                playingUrl = null;
                setVoicePlaying(playingBubble, false);
                setVoicePlaying(ttsReqBubble, false);
                MeetLog.i("tts", "finished, restore mode");
                if (audio != null) {
                    audio.endSession();
                }
                if (wasPlaying && !recActive) {
                    setHerStatus("已连接");
                } else {
                    renderStatus();
                }
            }
        });
        recorder = new AudioRecorder(ui, new AudioRecorder.Listener() {
            @Override
            public void onMaxReached(byte[] wav) {
                // 30 秒到点自动停：按"松开"处理，录音有效就照常上传
                if (!recActive || state != STATE_MEET) {
                    return;
                }
                recActive = false;
                recCancelArmed = false;
                resetMicLook();
                setHerStatus("到 30 秒了，正在识别…", C_ACCENT);
                if (wav != null && wav.length > 44) {
                    uploadVoice(wav);
                }
            }
        });

        camera = new CameraController();
        camera.setStateListener(new CameraController.StateListener() {
            @Override
            public void onCameraState(boolean opened) {
                if (cameraFallback == null) {
                    return;
                }
                // 只在见面页期间提示，别在其它状态闪一下
                boolean show = !opened && state == STATE_MEET;
                cameraFallback.setVisibility(show ? View.VISIBLE : View.GONE);
                if (opened) {
                    // 新打开的镜头能力可能不同（前置没有补光、有的不支持变焦）
                    refreshCameraChrome();
                }
            }
        });
        buildUi();
        syncSoftInputMode();
        // 首次启动也进连接页：先让人看到"见面"这件事本身。
        // 服务器配没配好不靠"直接塞进设置页"来表达，而是让「开始见面」置灰 + 一行指路。
        showPage(pageConnect);
        askCameraPermission();
        refreshConnectState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (state == STATE_MEET) {
            // 回前台：相机恢复 + 通知服务端恢复 + 事件循环重启
            pausedNow = false;
            postPaused(false);
            if (camera != null && !Config.DEMO_MODE) {
                camera.ensureOpen();
            }
            startRolling();   // 回前台：重新开始留最近 6 秒
            refreshCameraChrome();
            startLoop();
            pingNow();   // 心跳立刻报一次 active
            setPanelHeight(panelH);
            ui.removeCallbacks(ticker);
            ui.post(ticker);
        } else if (state == STATE_CONNECT) {
            // 从设置页保存回来、从系统权限页切回来，都按最新的 Settings / 权限重算一遍。
            // 之前只在"有权限且按钮禁用"时才刷，所以"填完保存回来，提示还在"。
            refreshConnectState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 切后台：录音、播放、通话通道全部收掉。收音和占通话通道都不该在后台继续
        teardownAudio();
        if (state == STATE_MEET) {
            // 不硬扛偷拍，释放相机并告诉服务端
            pausedNow = true;
            ui.removeCallbacks(ticker);
            stopLoop();
            stopMotionCapture();
            stopRolling();   // 切后台就不留那 6 秒（她定的边界）
            if (camera != null) {
                camera.release();
            }
            postPaused(true);
            pingNow();   // 立刻报一次 paused，别等下一个 20 秒
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);   // 心跳 / 重连重试 / 计时器一起清掉
        stopMotionCapture();
        stopRolling();
        // 「关掉 App」的最后一条保证：如果见面还没结束就被系统销毁（从最近任务划掉、
        // 系统回收），endMeet 那条路没走过，这里补发一次 leave —— 她那边才会收到
        // 「（见面）关了」，而不是等 3 分钟的心跳超时判"没声了"。
        // 走 control 队列再 shutdown：shutdown() 会放已排队的任务跑完，不会再接新活。
        if (state == STATE_MEET && joined && !offline) {
            state = STATE_END;
            joined = false;
            control.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        MeetLog.i("leave", "页面被系统销毁，补发 leave（sessionId="
                                + Settings.session() + "）");
                        net.leave("页面被系统销毁");
                    } catch (Throwable t) {
                        MeetLog.i("leave", "补发 leave 失败：" + t);
                    }
                    Settings.clearSession();
                }
            });
        }
        teardownAudio();
        stopLoop();
        if (camera != null) {
            camera.shutdown();
            camera = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        if (control != null) {
            control.shutdown();      // 让已排队的 leave 跑完，不再接新活
        }
        if (sender != null) {
            sender.shutdown();
        }
        if (voiceExec != null) {
            voiceExec.shutdown();
        }
        if (ttsExec != null) {
            ttsExec.shutdown();
        }
        if (sheetExec != null) {
            sheetExec.shutdown();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (settingsOpen) {
            closeSettings();
            return;
        }
        if (state == STATE_MEET) {
            endMeet(true);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------ 界面搭建

    private void buildUi() {
        // 360dp 及更窄按紧凑档排版（详见 buildMeetPage 顶部的宽度推演）
        narrowBar = getResources().getConfiguration().screenWidthDp <= 360;

        root = new FrameLayout(this);
        root.setBackgroundColor(C_BG);
        setContentView(root);

        pageConnect = buildConnectPage();
        pageMeet = buildMeetPage();
        pageEnd = buildEndPage();
        pageSettings = buildSettingsPage();

        addPage(pageConnect);
        addPage(pageMeet);
        addPage(pageEnd);
        addPage(pageSettings);

        pageMeet.setVisibility(View.GONE);
        pageEnd.setVisibility(View.GONE);
        pageSettings.setVisibility(View.GONE);
    }

    private void addPage(View p) {
        root.addView(p, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private int dp(float v) {
        return UiKit.dp(this, v);
    }

    // ---- 状态 A：连接页

    private View buildConnectPage() {
        FrameLayout page = new FrameLayout(this);
        page.setBackground(pageBg());

        // 背景光晕：标题后面一团很淡的强调色，避免纯黑平板感。
        // 亮度收一档、半径收一点——原来那团在暗色渐变上偏"发光球"。
        GradientDrawable glow = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x2E5B9CFF, 0x075B9CFF, 0x005B9CFF});
        glow.setShape(GradientDrawable.OVAL);
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientRadius(dp(238));
        glow.setGradientCenter(0.5f, 0.5f);
        View halo = new View(this);
        halo.setBackground(glow);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(dp(520), dp(520));
        hlp.gravity = Gravity.CENTER;
        // 往上挪一点，光心落在标题后面，而不是飘在屏幕顶上
        hlp.topMargin = -dp(96);
        page.addView(halo, hlp);

        // 右上角齿轮：进设置（改服务器地址 / 令牌）
        UiKit.Glyph gear = new UiKit.Glyph(this, UiKit.Glyph.GEAR);
        gear.setStyle(0x14FFFFFF, C_DIM);
        gear.setContentDescription("设置");
        gear.setHitSlop(dp(4));          // 40dp 视觉 / 48dp 热区
        gear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(40), dp(40));
        glp.gravity = Gravity.TOP | Gravity.END;
        glp.topMargin = dp(8);
        glp.rightMargin = dp(8);
        page.addView(gear, glp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.leftMargin = dp(32);
        clp.rightMargin = dp(32);
        page.addView(col, clp);

        TextView title = UiKit.text(this, "迟见", T_HERO, C_TITLE, true);
        title.setLetterSpacing(0.10f);
        title.setGravity(Gravity.CENTER);
        col.addView(title);

        TextView sub = UiKit.text(this, "和你的 AI 伙伴分享眼前的世界", T_BODY, C_DIM, false);
        sub.setLetterSpacing(0.03f);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(16);
        col.addView(sub, slp);

        View spacer = new View(this);
        col.addView(spacer, new LinearLayout.LayoutParams(dp(1), dp(48)));

        startBtn = UiKit.text(this, "开始见面", T_BODY, Color.WHITE, true);
        startBtn.setGravity(Gravity.CENTER);
        startBtn.setBackground(UiKit.rippled(this, dp(R_BTN), C_ACCENT_DEEP, 0x40FFFFFF));
        startBtn.setClickable(true);
        startBtn.setFocusable(true);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStartClick();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        col.addView(startBtn, blp);

        connectHint = UiKit.text(this, "把镜头对准你想让她看的东西", T_CAPTION, C_FAINT, false);
        connectHint.setGravity(Gravity.CENTER);
        connectHint.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams hlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp2.topMargin = dp(16);
        col.addView(connectHint, hlp2);

        return page;
    }

    // ---- 底部浮层的三个停靠高度：最小 / 35% / 60%

    /**
     * 聊天层能到的最小高度。
     *
     * 面板删掉、把手删掉、分隔线删掉之后内容只剩下的部分：
     * 状态行 26 + 上边距 8 + 输入行 44 + 上边距 8 + 下内边距 8 = 94dp。
     * LinearLayout 量的是 EXACTLY，再矮就把输入行直接切掉，所以取 104（含 10dp 余量，
     * 不同 ROM 的字高差一两像素也不会切到）。
     *
     * 收到 104 的直接好处：收起时留给相机画面的高度比上一版（136）多 32dp。
     */
    private int panelMinH() {
        return Math.max(dp(PANEL_MIN_DP), dp(104));
    }

    /**
     * 见面页当前的实际高度。
     * 键盘弹起时 adjustResize 会把窗口缩短，这里读到的就是"键盘上方还剩多少"，
     * 所以浮层的高度上限必须按它算，不能按屏幕物理高度算 —— 否则展开到 60% 会顶穿顶部条。
     */
    private int meetH() {
        int h = pageMeet == null ? 0 : pageMeet.getHeight();
        if (h > 0) {
            return h;
        }
        try {
            return getResources().getDisplayMetrics().heightPixels;
        } catch (Throwable t) {
            return dp(640);
        }
    }

    /**
     * 收起档高度 = 把手 + 状态行 + 输入栏 + 内边距，**消息区恰好 0**。
     *
     * 题面写"约 20%"：640dp 屏上这一坨是 124dp ≈ 19.4%，正好就是 20%；
     * 但 800dp 屏的 20% 是 160dp，会比这儿多出 36dp 空白 —— 那就违反了
     * "不留一条消息、不留空白"。所以收起档恒等于这份"底座高度"，不按屏幕比例算。
     *
     * 高度是实时按子控件量的（不同 ROM 字高差一两像素也不会切掉输入行）；
     * 还没量到时才用 PANEL_DOCK_FALLBACK_DP 兜底。
     */
    private int panelCollapsedH() {
        if (panelContent != null) {
            int sum = panelContent.getPaddingBottom();
            for (int i = 0; i < panelContent.getChildCount(); i++) {
                View c = panelContent.getChildAt(i);
                if (c == bubbleScroll) {
                    continue;   // 消息区不算：收起态它就是 0
                }
                int hgt = c.getHeight();
                ViewGroup.LayoutParams lp = c.getLayoutParams();
                if (hgt <= 0 && lp != null) {
                    hgt = lp.height;   // 还没量到：先用声明高度
                }
                sum += Math.max(0, hgt);
                if (lp instanceof LinearLayout.LayoutParams) {
                    sum += ((LinearLayout.LayoutParams) lp).topMargin
                            + ((LinearLayout.LayoutParams) lp).bottomMargin;
                }
            }
            if (sum > 0) {
                return Math.max(dp(96), sum);
            }
        }
        return dp(PANEL_DOCK_FALLBACK_DP);
    }

    /** 某一档对应的高度。三档只有这一处换算，别在别处再算一遍。 */
    private int panelHeightForTier(int tier) {
        if (tier == TIER_COLLAPSED) {
            return panelCollapsedH();
        }
        if (tier == TIER_LARGE) {
            return panelMaxH();
        }
        return panelSmallH();
    }

    /** 这个高度离哪一档最近（动画中间也能给个大致答案，给"从大档往下拖"用）。 */
    private int tierOf(int h) {
        int best = TIER_COLLAPSED;
        int d = Math.abs(h - panelCollapsedH());
        if (Math.abs(h - panelSmallH()) < d) {
            d = Math.abs(h - panelSmallH());
            best = TIER_SMALL;
        }
        if (Math.abs(h - panelMaxH()) < d) {
            best = TIER_LARGE;
        }
        return best;
    }

    private static String tierName(int tier) {
        return tier == TIER_COLLAPSED ? "收起" : (tier == TIER_LARGE ? "大档" : "小档");
    }

    /** 记档位并落盘（SharedPreferences 的 panel_tier）。 */
    private void setPanelTier(int tier) {
        if (tier < TIER_COLLAPSED || tier > TIER_LARGE) {
            tier = TIER_SMALL;
        }
        panelTier = tier;
        Settings.setPanelTier(tier);
    }

    /**
     * 小档高度（= 题面的"现在的高度"，约占可用高度 40%）。
     * 同时它就是面板的**下限**：再往下拖没有意义（下面的输入行会被切掉）。
     */
    private int panelSmallH() {
        return Math.max(panelMinH(), (int) (meetH() * PANEL_SMALL_RATIO));
    }

    /**
     * 大档高度（≈88%）。两个约束：
     * 1. 不能顶穿顶部条：上沿至少留 16（上边距）+ 56（条高）+ 8（间隙）= 80dp；
     * 2. 永远比小档高（键盘把页面压矮时也不会出现"大档比小档还小"）。
     */
    private int panelLargeH() {
        int avail = meetH();
        int byRatio = (int) (avail * PANEL_LARGE_RATIO);
        int cap = avail - dp(TOP_BAR_BOTTOM_DP + PANEL_TOP_GAP_DP) - dp(16);   // 16 = 底部外边距
        return Math.max(panelSmallH() + dp(48), Math.min(byRatio, cap));
    }

    /** 面板最大高度（键盘收敛、拖拽上限都用它）。 */
    private int panelMaxH() {
        return panelLargeH();
    }

    /**
     * 设高度。拖拽时每帧调，动画时也调，两条路只有这一个出口。
     *
     * 面板变高 = 可视区变大，这时候必须把最新一条滚出来（题面第 1 条最后一句）。
     * 用一次 coalesce 过的 post：拖动时每帧只排一次，不会堆一队 fullScroll。
     */
    private void setPanelHeight(int h) {
        if (panel == null) {
            return;
        }
        // 三档就是三档：收起就是下限（再往下就该把面板整个关掉了，那是另一个功能）
        int min = panelCollapsedH();
        int max = panelMaxH();
        h = Math.max(min, Math.min(h, max));
        int before = panelH;
        panelH = h;
        ViewGroup.LayoutParams lp = panel.getLayoutParams();
        if (lp != null && lp.height != h) {
            lp.height = h;
            panel.setLayoutParams(lp);
        }
        // 收起态：消息区**高度 0**。用 GONE 而不是"高度设 0"—— 后者还会留着空状态
        // 提示那两行（它也在 ScrollView 里，但 ScrollView 有最小内容高，偶尔会漏出半条）。
        if (bubbleScroll != null) {
            boolean show = h > panelCollapsedH();
            boolean shown = bubbleScroll.getVisibility() == View.VISIBLE;
            if (show != shown) {
                bubbleScroll.setVisibility(show ? View.VISIBLE : View.GONE);
            }
            if (!show) {
                // 收起后没有列表可看：角标没意义，顺手把"贴底"复位（再展开时回到最新）
                clearListBadge();
                stickToBottom = true;
            }
        }
        // 未读胶囊贴着把手上沿：高度一变它就跟着走（translation 不是独立动画，跟手）
        syncUnreadPillPosition();
        // 跟着动的另一件东西（变焦胶囊位置 / 是否该藏），不带动画，就是一帧的事
        syncZoomPlacement();
        // 收起态不滚屏（题面：只做轻提示，不展开、不滚屏）；展开了才把最新一条带出来
        if (h > before && h > panelCollapsedH()) {
            scrollToBottomSoon();
        }
    }

    /** 面板变高时把最新一条滚出来（同一帧只排一次）。收起态不滚（题面：不滚屏）。 */
    private void scrollToBottomSoon() {
        if (bubbleScroll == null || scrollQueued
                || bubbleScroll.getVisibility() != View.VISIBLE) {
            return;
        }
        scrollQueued = true;
        bubbleScroll.post(new Runnable() {
            @Override
            public void run() {
                scrollQueued = false;
                if (bubbleScroll != null) {
                    bubbleScroll.fullScroll(View.FOCUS_DOWN);
                }
            }
        });
    }

    // ---- 收起态的未读提示
    //
    // 题面重点：收起态收到她的新消息，**不展开、不弹、不滚屏、不改变相机布局**。
    // 所以这条路径上不碰 panel 高度、不碰 bubbleScroll、不碰相机，只做三件事：
    // 计数、把小胶囊亮出来（贴着把手上沿）、4 秒后淡到 40% 留着。

    /** 她来了一条消息。收起态才需要提示；其它档她这条就摆在眼前。 */
    private void onHerMessageArrived() {
        if (panelTier != TIER_COLLAPSED || newPill == null) {
            return;
        }
        unread++;
        updateUnreadPill();
        showUnreadPill();
    }

    private void updateUnreadPill() {
        if (newPill == null) {
            return;
        }
        newPill.setText(unread > 99 ? "新消息 99+" : "新消息 " + unread);
    }

    private void showUnreadPill() {
        if (newPill == null) {
            return;
        }
        syncUnreadPillPosition();
        newPill.setVisibility(View.VISIBLE);
        newPill.animate().cancel();
        // 新消息到 → 重新亮到 1（包含"刚才已经淡到 40% 又来了新的"）
        newPill.animate().alpha(1f).setDuration(150).start();
        scheduleUnreadDim();
    }

    private void scheduleUnreadDim() {
        if (newPill == null) {
            return;
        }
        newPill.removeCallbacks(unreadDim);
        newPill.postDelayed(unreadDim, UNREAD_DIM_MS);
    }

    /** 4 秒后淡到 40%，**不消失**：这是"还有没看的"，不是 toast（题面明确要求留着）。 */
    private final Runnable unreadDim = new Runnable() {
        @Override
        public void run() {
            if (newPill == null || unread <= 0) {
                return;
            }
            newPill.animate().cancel();
            newPill.animate().alpha(UNREAD_DIM_ALPHA).setDuration(300).start();
        }
    };

    /** 清未读：点胶囊展开、手动上拉展开都会走这里。没有可清的就不动（免得反复触发淡出）。 */
    private void clearUnread() {
        unread = 0;
        if (newPill == null) {
            return;
        }
        newPill.removeCallbacks(unreadDim);
        if (newPill.getVisibility() != View.VISIBLE) {
            return;
        }
        newPill.animate().cancel();
        newPill.animate().alpha(0f).setDuration(150).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (newPill != null && unread == 0) {
                    newPill.setVisibility(View.GONE);
                }
            }
        }).start();
    }

    /** 点胶囊：展开到小档 + 滚到最新 + 清计数。 */
    private void expandFromCollapsed() {
        clearUnread();
        if (panelTier == TIER_COLLAPSED) {
            setPanelTier(TIER_SMALL);
            animatePanelTo(panelSmallH());
        }
        scrollToBottomSoon();
        MeetLog.i("panel", "点未读胶囊展开到小档");
    }

    /**
     * 未读胶囊贴在把手上沿（面板上沿之上 6dp）。
     *
     * 收起态的变焦胶囊正好也占这块位置，所以要看一眼它：显示时把未读胶囊再抬一行
     * （6 + 上间距 8 + 32 + 与面板 12 = 58dp），两只胶囊不会叠在一起。
     * 抬起来也只是一行高，离画面中心很远（题面：不能挡相机中间区域）。
     */
    private void syncUnreadPillPosition() {
        if (newPill == null) {
            return;
        }
        int lift = panelH + dp(6);
        if (zoomRow != null && zoomRow.getVisibility() == View.VISIBLE
                && zoomRow.getAlpha() > 0.05f) {
            lift += dp(S1 + 32 + 12);
        }
        newPill.setTranslationY(-lift);
    }

    // ---- 小/大档的未读角标（补充 A）
    //
    // "在不在底部"只按**滚动实际位置**判断（canScrollVertically(1)），
    // 不看"有没有新消息"：后者会让"刚来了一条但我已经滚到底"也冒出角标。

    /** 列表是不是正贴着底部（内容没超出、或者已经滚到底）。 */
    private boolean isListAtBottom() {
        return bubbleScroll == null || !bubbleScroll.canScrollVertically(1);
    }

    /** 在翻历史时来了新消息：右下角记一笔，**不把她拽回底部**。 */
    private void showListBadge() {
        if (listBadge == null || panelTier == TIER_COLLAPSED) {
            return;
        }
        unreadList++;
        updateListBadge();
        if (listBadge.getVisibility() == View.VISIBLE) {
            return;   // 已经在了：只更新数字，不重播动画
        }
        listBadge.setVisibility(View.VISIBLE);
        listBadge.setAlpha(0f);
        listBadge.setScaleX(0.8f);
        listBadge.setScaleY(0.8f);
        listBadge.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start();
    }

    private void updateListBadge() {
        if (listBadge == null) {
            return;
        }
        listBadge.setText(unreadList > 99 ? "99+" : String.valueOf(unreadList));
    }

    /** 清角标：点它、手动划回底部、或者收成一条，都走这里。 */
    private void clearListBadge() {
        unreadList = 0;
        if (listBadge == null || listBadge.getVisibility() != View.VISIBLE) {
            return;
        }
        listBadge.animate().cancel();
        listBadge.animate().alpha(0f).setDuration(120).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (listBadge != null && unreadList == 0) {
                    listBadge.setVisibility(View.GONE);
                }
            }
        }).start();
    }

    /**
     * 聊天层拖拽的唯一实现（顶部把手 / 消息区空白处 / 消息不多时的整块消息区）。
     *
     * 4dp 死区：手指刚落下的微小抖动不改高度。
     * 跟手：MOVE 里直接 setPanelHeight，没有任何动画/延时。
     * 松手：位置 + 速度一起决定吸附到哪一档（见 snapPanel）。
     */
    private boolean chatDrag(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (panelAnim != null) {
                    panelAnim.cancel();
                    panelAnim = null;
                }
                dragStartH = panelH;
                dragStartTier = tierOf(panelH);   // 从哪一档开始拉，决定"往下是收起还是小档"
                dragStartY = e.getRawY();
                panelDragging = false;   // 还没过死区
                dragV = VelocityTracker.obtain();
                dragV.addMovement(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragV != null) {
                    dragV.addMovement(e);
                }
                float dy = dragStartY - e.getRawY();
                if (!panelDragging) {
                    if (Math.abs(dy) < dp(4)) {
                        return true;
                    }
                    panelDragging = true;
                }
                setPanelHeight((int) (dragStartH + dy));
                return true;
            case MotionEvent.ACTION_UP:
                float vy = 0f;
                if (dragV != null) {
                    dragV.computeCurrentVelocity(1000);
                    vy = dragV.getYVelocity();   // 向上甩是负值（屏幕坐标）
                    dragV.recycle();
                    dragV = null;
                }
                if (panelDragging) {
                    // 转成"向上为正"，跟高度增长的符号一致。展开到非收起档 = 她那些消息被看到了
                    int target = snapPanel(-vy, dragStartTier);
                    if (target != TIER_COLLAPSED) {
                        clearUnread();
                    }
                }
                panelDragging = false;
                v.performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragV != null) {
                    dragV.recycle();
                    dragV = null;
                }
                if (panelDragging) {
                    snapPanel(0f, dragStartTier);
                }
                panelDragging = false;
                return true;
            default:
                return false;
        }
    }

    /**
     * 松手吸附：三档（收起 / 小 / 大）。
     *
     * 规则就是题面那三条：
     *   1. 从"小"继续往下拉 → 收起；从"收起"往上拉 → 小（只认方向，不用拖过一半）；
     *   2. 大档**快速猛下拉** → 直接到小档，不一路滑到收起（太快会误收）；
     *   3. 其余按"离哪个停靠点近"吸（大档往下慢慢拖，就按位置定）。
     *
     * 速度优先于位置：600dp 的落差按位置判断，手指一甩会甩过头。
     *
     * @return 吸附到哪一档（调用方据此决定要不要清未读）
     */
    private int snapPanel(float vy, int startTier) {
        int collapsed = panelCollapsedH();
        int small = panelSmallH();
        int large = panelMaxH();
        int target;
        if (vy > PANEL_FLING_V) {
            // 快速上甩：收起 → 小；小/大 → 大
            target = startTier == TIER_COLLAPSED ? TIER_SMALL : TIER_LARGE;
        } else if (vy < -PANEL_FLING_V) {
            // 快速下甩：大档 → 小档（绝不直接到收起，太快会误收）；小/收起 → 收起
            target = startTier == TIER_LARGE ? TIER_SMALL : TIER_COLLAPSED;
        } else if (startTier == TIER_COLLAPSED) {
            // 从收起往上带一点就展开（收起是"贴着底"的，不设 12dp 死区就永远出不来）
            target = panelH > collapsed + dp(TIER_MOVE_EPS_DP) ? TIER_SMALL : TIER_COLLAPSED;
        } else if (startTier == TIER_SMALL) {
            if (panelH < small - dp(TIER_MOVE_EPS_DP)) {
                target = TIER_COLLAPSED;   // 继续往下拉 = 收起
            } else if (panelH - small < large - panelH) {
                target = TIER_SMALL;
            } else {
                target = TIER_LARGE;
            }
        } else {
            // 从大档出发、速度不够：按位置就近（可能回到小档，也可能直接到收起）
            target = tierOf(panelH);
        }
        setPanelTier(target);
        MeetLog.i("panel", "吸附到" + tierName(target) + " h=" + panelHeightForTier(target)
                + " v=" + Math.round(vy) + " 起点=" + tierName(startTier));
        animatePanelTo(panelHeightForTier(target));
        return target;
    }

    /** 200ms 过渡（高度和浓度一起变）。 */
    private void animatePanelTo(final int target) {
        if (panelAnim != null) {
            panelAnim.cancel();
            panelAnim = null;
        }
        final int from = panelH;
        if (from == target) {
            setPanelHeight(target);
            return;
        }
        ValueAnimator a = ValueAnimator.ofInt(from, target);
        a.setDuration(200);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                Object v = va.getAnimatedValue();
                if (v instanceof Integer) {
                    setPanelHeight((Integer) v);
                }
            }
        });
        panelAnim = a;
        a.start();
    }

    // ---- 预览帧旁路（只给九宫格用）
    //
    // v0.7 删掉了"聊天区模糊背景"整条链路：它每 250ms 在 UI 线程合成一次位图，
    // 滑动消息时掉帧。现在这条旁路只剩一个用途 —— 她在看"动的东西"时给
    // SheetGrabber 供帧，采集结束就立刻把相机回调摘掉（见 syncFrameTap）。

    /** 预览帧旁路：九宫格采集期间挂着；见面页挂着时也用它留最近 6 秒。 */
    private PreviewFrames frames;
    /** 最近 6 秒的预览缓冲（她要看「刚才那一下」时先喂给拼图）。 */
    private RollingFrames rolling;
    private boolean rollingOn;

    private void initFrameTap() {
        if (frames != null) {
            return;
        }
        frames = new PreviewFrames();
    }

    /**
     * 开启 6 秒缓冲：只在见面页、相机在预览时收帧。
     *
     * <p>她 2026-12-05 定的边界：这个缓冲只在 App 挂着时留，切后台 / 结束见面立刻清空。
     */
    private void startRolling() {
        if (Config.DEMO_MODE || state != STATE_MEET) {
            return;
        }
        initFrameTap();
        if (rolling == null) {
            rolling = new RollingFrames();
        }
        if (frames != null) {
            frames.setRolling(rolling);
        }
        rollingOn = true;
        if (frames != null) {
            frames.setRollingOn(true);
        }
        syncFrameTap();
        MeetLog.i("roll", "6 秒缓冲 开");
    }

    /** 关缓冲并清内存（切后台、结束见面都要走这里）。 */
    private void stopRolling() {
        if (!rollingOn && rolling == null) {
            return;
        }
        rollingOn = false;
        if (frames != null) {
            frames.setRollingOn(false);
        }
        if (rolling != null) {
            rolling.clear();
        }
        syncFrameTap();
        MeetLog.i("roll", "6 秒缓冲 关（已清空）");
    }

    /** 谁需要预览帧就挂上，都不需要就摘掉 —— 相机回调不是免费的。 */
    private void syncFrameTap() {
        if (camera == null) {
            return;
        }
        camera.setYTap((motionOn || rollingOn) ? frames : null);
    }


    // ---- 状态 B：见面页

    private View buildMeetPage() {
        FrameLayout page = new FrameLayout(this);
        camView = camera.createPreview(this);
        if (!Config.DEMO_MODE) {
            camera.bindPreview(camView);
        }
        FrameLayout.LayoutParams cvp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        cvp.gravity = Gravity.CENTER;
        page.addView(camView, cvp);

        // 演示模式：不申请相机权限、不开相机，用一层深色渐变盖住预览。
        // 截图/录屏/给别人演示时用，画面里不会出现真实环境。
        if (Config.DEMO_MODE) {
            View backdrop = new View(this);
            backdrop.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF0B0F14, 0xFF152840, 0xFF0D1A2B, 0xFF0B0F14}));
            page.addView(backdrop, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // 兜底提示叠在预览之上：预览是 TextureView（普通视图，跟其它子视图一起合成），
        // 顺序在后就画在上面；不靠"打洞"，所以这里放上面是可靠的
        cameraFallback = UiKit.text(this, "相机不可用\n检查权限后再试", T_BODY, C_DIM, false);
        cameraFallback.setGravity(Gravity.CENTER);
        cameraFallback.setVisibility(View.GONE);
        page.addView(cameraFallback, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 点按对焦的方框：40dp，1 秒淡出。加在浮层之前，会被浮层盖住（本来就该盖住）
        focusBox = new View(this);
        focusBox.setBackground(UiKit.stroke(dp(4), 0x00000000, C_ACCENT, dp(2)));
        focusBox.setVisibility(View.GONE);
        page.addView(focusBox, new FrameLayout.LayoutParams(dp(40), dp(40)));

        // 预览手势：双指捏合变焦，单指点按对焦
        scaleDetector = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(android.view.ScaleGestureDetector d) {
                        if (camera == null || !camera.supportsZoom()) {
                            return false;
                        }
                        pinched = true;
                        pinchBase = camera.getZoomFactor();
                        pinchAccum = 1f;
                        return true;
                    }

                    @Override
                    public boolean onScale(android.view.ScaleGestureDetector d) {
                        if (camera == null) {
                            return false;
                        }
                        pinchAccum *= d.getScaleFactor();
                        float factor = pinchBase * pinchAccum;
                        camera.setZoomLevel((factor - 1f) / 3f);
                        showZoomHint(camera.getZoomFactor());
                        syncZoomPills();
                        return true;
                    }

                    @Override
                    public void onScaleEnd(android.view.ScaleGestureDetector d) {
                        hideZoomHintSoon();
                    }
                });
        camView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (scaleDetector != null) {
                    scaleDetector.onTouchEvent(e);
                }
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        touchDownX = e.getX();
                        touchDownY = e.getY();
                        pinched = false;
                        return true;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        pinched = true;
                        return true;
                    case MotionEvent.ACTION_UP:
                        boolean tap = !pinched
                                && (scaleDetector == null || !scaleDetector.isInProgress())
                                && Math.abs(e.getX() - touchDownX) < dp(8)
                                && Math.abs(e.getY() - touchDownY) < dp(8);
                        if (tap) {
                            doTapFocus(e.getX(), e.getY());
                        }
                        pinched = false;
                        return true;
                    default:
                        return true;
                }
            }
        });

        // ---- 顶部浮层：左 [手电筒][EV]  中 [● 计时]  右 [切镜头][音频输出][关闭]
        //
        // 三段式（左 wrap | 中 weight=1 | 右 wrap）是这一版的关键。
        // 上一版把计时做成"绝对居中"的独立子视图，360dp 屏上右组三个 40dp 圆底按钮
        // 会直接压到计时数字上（"相机圆底盖住 00:23"）。换成 weight 占位之后，
        // 中段拿到的就是"左右两组之外剩下的宽度"，几何上不可能被覆盖。
        //
        // 宽度推演（外边距 16dp、组内 8dp、按钮 40dp；条内可用 = 屏宽 - 32）：
        //   412dp → 可用 380｜左 104 + 右 136 → 中剩 140，计时 60 富余
        //   393dp → 可用 361｜中剩 121，富余
        //   360dp → 可用 328｜左 88 + 右 136 → 中剩 104，仍够 60
        //   360dp 且 EV 展开 → 左 168｜中剩 24，计时被挤（展开期间本来就隐去）
        //   320dp → 可用 288｜中剩 64，够但很紧，所以再收一档（按钮 36 / EV 只留数字）
        FrameLayout top = new FrameLayout(this);
        top.setBackground(UiKit.stroke(dp(R_SURF), C_GLASS_CHROME, C_HAIRLINE, dp(1)));
        top.setClipChildren(true);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        tlp.gravity = Gravity.TOP;
        // 左右外边距 16dp：让图标（不是条边缘）对齐屏幕内容区的 16dp 网格
        tlp.setMargins(dp(16), dp(16), dp(16), 0);
        page.addView(top, tlp);

        // 360dp 及更窄：按钮 36dp、EV 只留数字 —— 40dp × 6 + 间距在 328dp 里放不下
        int btn = dp(narrowBar ? 36 : 40);
        int btnHit = dp(narrowBar ? 6 : 4);   // 36dp 视觉 + 两侧 6dp = 48dp 热区

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(barRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 左：手电筒（不支持/前置时隐藏）+ EV 胶囊
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        barRow.addView(left, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        flashBtn = new UiKit.Glyph(this, UiKit.Glyph.FLASH);
        flashBtn.setStyle(0x1FFFFFFF, C_TEXT);
        flashBtn.setHitSlop(btnHit);
        flashBtn.setContentDescription("手电筒");
        flashBtn.setVisibility(View.GONE);   // refreshCameraChrome() 按能力决定
        flashBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTorch();
            }
        });
        left.addView(flashBtn, new LinearLayout.LayoutParams(btn, btn));

        // EV 胶囊：平时只有一个「EV 0.0」，点开变成 − [EV 0.0] +，2 秒后自动收起
        evGroup = new LinearLayout(this);
        evGroup.setOrientation(LinearLayout.HORIZONTAL);
        evGroup.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams evgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        evgLp.leftMargin = dp(S1);
        left.addView(evGroup, evgLp);

        evMinus = evChip("−");
        evMinus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepEv(-1);
            }
        });
        LinearLayout.LayoutParams evmLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        evmLp.rightMargin = dp(S1);
        evGroup.addView(evMinus, evmLp);

        evPill = UiKit.text(this, narrowBar ? "0.0" : "EV 0.0", T_CAPTION, C_TEXT, true);
        evPill.setGravity(Gravity.CENTER);
        evPill.setBackground(UiKit.stroke(1000f, 0x1FFFFFFF, C_HAIRLINE, dp(1)));
        evPill.setPadding(dp(S1), 0, dp(S1), 0);
        evPill.setMinHeight(dp(32));
        evPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setEvExpanded(evMinus.getVisibility() != View.VISIBLE);
            }
        });
        evGroup.addView(evPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

        evPlus = evChip("+");
        evPlus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepEv(+1);
            }
        });
        LinearLayout.LayoutParams evpLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        evpLp.leftMargin = dp(S1);
        evGroup.addView(evPlus, evpLp);

        // 中：连接点 + 计时。weight=1 吃掉左右之外的全部空间，内容在中间居中；
        // clipChildren 保证被挤到 0 时计时是被裁掉，而不是画到别人的按钮底下。
        topCenter = new LinearLayout(this);
        topCenter.setOrientation(LinearLayout.HORIZONTAL);
        topCenter.setGravity(Gravity.CENTER);
        topCenter.setClipChildren(true);
        barRow.addView(topCenter, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        dot = new View(this);
        dot.setBackground(UiKit.oval(C_OK));
        topCenter.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));

        durationTv = UiKit.text(this, "00:00", T_BODY, C_TEXT, true);
        durationTv.setGravity(Gravity.CENTER);
        durationTv.setSingleLine(true);
        durationTv.setFontFeatureSettings("tnum");   // 等宽数字：跑秒时不左右跳
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtLp.leftMargin = dp(8);
        topCenter.addView(durationTv, dtLp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        barRow.addView(right, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        UiKit.Glyph switchBtn = new UiKit.Glyph(this, UiKit.Glyph.CAMERA_FLIP);
        switchBtn.setStyle(0x1FFFFFFF, C_TEXT);
        switchBtn.setHitSlop(btnHit);
        switchBtn.setContentDescription("切换前后摄像头");
        switchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onSwitchCamera();
            }
        });
        right.addView(switchBtn, new LinearLayout.LayoutParams(btn, btn));

        // 喇叭：点一下 = 扬声器 ⇄ 听筒；长按 = 自动播报开关
        speakerBtn = new UiKit.Glyph(this, UiKit.Glyph.SPEAKER);
        speakerBtn.setStyle(0x1FFFFFFF, C_TEXT);
        speakerBtn.setHitSlop(btnHit);
        speakerBtn.setContentDescription("音频输出");
        updateSpeakerIcon();
        speakerBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSpeaker();
            }
        });
        speakerBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                toggleAutoPlay();
                return true;   // 吃掉，别再触发 click
            }
        });
        LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(btn, btn);
        splp.leftMargin = dp(S1);
        right.addView(speakerBtn, splp);

        UiKit.Glyph endBtn = new UiKit.Glyph(this, UiKit.Glyph.CLOSE);
        endBtn.setStyle(0x1FFFFFFF, C_TEXT);
        endBtn.setHitSlop(btnHit);
        endBtn.setContentDescription("结束见面");
        endBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                endMeet(true);
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(btn, btn);
        elp.leftMargin = dp(S1);
        right.addView(endBtn, elp);

        // ---- 变焦提示：捏合时冒出来的「1.8x」，1.5 秒淡出
        // 始终 VISIBLE（靠 alpha 控制）—— 让它在布局里一直占着位，
        // 捏合过程中浮层高度不会跳，否则底下的输入框会跟着上下抖。
        zoomHint = UiKit.text(this, "", T_CAPTION, C_TEXT, true);
        zoomHint.setGravity(Gravity.CENTER);
        zoomHint.setBackground(UiKit.pill(C_GLASS_CHIP));
        zoomHint.setPadding(dp(S2), dp(S1), dp(S2), dp(S1));
        zoomHint.setAlpha(0f);
        zoomHint.setVisibility(View.GONE);   // 不支持变焦时不占位

        // ---- 底部：悬空的一行变焦胶囊 + 对话浮层
        LinearLayout bottomWrap = new LinearLayout(this);
        bottomWrap.setOrientation(LinearLayout.VERTICAL);
        bottomWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.gravity = Gravity.BOTTOM;
        // 左右 0：气泡要贴到离屏幕 12dp 的位置（题面第 5 条）。这 12dp 由 content 的内边距给，
        // 不能在这里再叠一层，否则左边距会变成 16 + 12 = 28dp。
        wlp.setMargins(0, 0, 0, dp(16));
        page.addView(bottomWrap, wlp);

        bottomWrap.addView(zoomHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        zoomRow = new LinearLayout(this);
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.setGravity(Gravity.CENTER);
        zoomRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams zrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zrLp.topMargin = dp(S1);
        // 胶囊底与面板上沿固定 12dp（题面第 2 条）；面板变高时它跟着往上走，
        // 顶到顶部条就由 syncZoomPlacement() 藏起来（不再靠"多留一排"硬挤）。
        zrLp.bottomMargin = dp(12);
        bottomWrap.addView(zoomRow, zrLp);

        zoomPills = new TextView[3];
        final float[] levels = new float[]{0f, 1f / 3f, 1f};
        final String[] labels = new String[]{"1x", "2x", "4x"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            UiKit.Tap pill = UiKit.text(this, labels[i], T_CAPTION, C_DIM, true);
            pill.setGravity(Gravity.CENTER);
            pill.setMinWidth(dp(56));
            pill.setMinHeight(dp(32));
            pill.setPadding(dp(16), 0, dp(16), 0);
            pill.setBackground(UiKit.pill(C_GLASS_CHIP));
            pill.setClickable(true);
            pill.setHitSlop(dp(S1));   // 32dp 高 / 48dp 热区
            pill.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (camera == null || !camera.supportsZoom()) {
                        return;
                    }
                    camera.setZoomLevel(levels[idx]);
                    syncZoomPills();
                }
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            if (i > 0) {
                plp.leftMargin = dp(8);
            }
            zoomRow.addView(pill, plp);
            zoomPills[i] = pill;
        }

        // ---- 底部聊天层：可拖拽调高度 + 消息列表可滚动
        //
        // 结构（FrameLayout 只是为了"高度可设"这一个目的，它自己不画任何像素）：
        //   panel ─ content ─┬─ 拖拽带（20dp 高的透明条，只有触摸，没有视觉）
        //                    ├─ ScrollView（weight=1，收缩到 0 也不会挤坏下面）
        //                    │     └─ 气泡区 + 空状态提示
        //                    ├─ 状态行（自带 0.94 深色胶囊）
        //                    └─ 输入行（输入栏自带黑 0.55 + 内叠 0.30）
        //
        // 上一版这里有 blurView + blurScrim + 20dp 圆角 + 描边，整块是一张
        // "相机画面的模糊快照"。删掉之后聊天内容直接浮在相机上 —— 这是这一版
        // 唯一的目的：见面页除了气泡/状态行/输入栏/顶部条/变焦胶囊，不许有别的东西盖住画面。

        panel = new FrameLayout(this);
        // 恢复上次停的档位（SharedPreferences 的 panel_tier）：退出再进还是那一档。
        // 收起档的高度要按量到的子控件算，构建期还没量到 → 先用兜底值，layout 后校正（见本函数末尾）。
        panelTier = Settings.panelTier();
        panelH = panelHeightForTier(panelTier);
        bottomWrap.addView(panel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, panelH));

        LinearLayout content = new LinearLayout(this);
        panelContent = content;   // 收起档高度要按它的子控件实时量（见 panelCollapsedH）
        content.setOrientation(LinearLayout.VERTICAL);
        // 面板容器本身不再左右内缩：气泡的 12dp 由 bubbleScroll 的内边距给
        // （题面第 5 条要的是"气泡离屏幕 12dp"，不是"整个面板缩 12dp"）。
        content.setPadding(0, 0, 0, dp(S1));
        panel.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 拖拽：**没有任何视觉**。
        //
        // 上一版这里画了一个 40×6 的白把手，还专门做了 48dp 热区；面板一删，把手就成了
        // "除气泡之外还盖住画面的东西"，视觉全去掉，手势留下：手指落在"没有别的控件接管
        // 的空白处"（气泡之间、状态行左右）往上拖 = 聊天区变高。
        // LinearLayout 只有在子控件都不吃这个事件时才收到 onTouchEvent —— 气泡是 clickable、
        // 输入框/麦克风/发送都在吃触摸，所以这里天然就是"空白处"。
        content.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                return chatDrag(v, e);
            }
        });

        // ---- 顶部拖拽把手（题面第 1 条）
        //
        // 上一版为了"不盖住画面"把把手整个删了，结果没人知道这面板还能拉 —— 这一版把它请回来：
        // 只是一条 40×4 的白 0.55 圆角横杠，贴在面板最上沿，整条 30dp 都是热区。
        // 往上拖 = 变大档，往下拖 = 回小档；跟手（MOVE 里直接改高度），松手按位置+速度吸附。
        FrameLayout grip = new FrameLayout(this);
        View gripBar = new View(this);
        gripBar.setBackground(UiKit.pill(0x8CFFFFFF));
        FrameLayout.LayoutParams gblp = new FrameLayout.LayoutParams(dp(40), dp(4));
        gblp.gravity = Gravity.CENTER;
        grip.addView(gripBar, gblp);
        grip.setContentDescription("拖动调整对话区高度");
        grip.setClickable(true);
        grip.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                return chatDrag(v, e);
            }
        });
        content.addView(grip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(GRIP_H_DP)));

        bubbleScroll = new ScrollView(this);
        bubbleScroll.setVerticalScrollBarEnabled(false);   // 空白层上挂根滚动条很脏，靠手势滚
        // 消息区左右各 12dp：气泡贴到离屏幕 12dp（题面第 5 条），
        // 而状态行/输入栏保持原来的 32dp 内缩不动。
        bubbleScroll.setPadding(dp(12), 0, dp(12), 0);
        bubbleScroll.setFillViewport(false);
        // 消息还没多到要滚的时候，整块消息区都能用来拖高度（往上 = 聊天区变高）。
        // 一旦内容超出可视区，就把手势还给 ScrollView —— 滚动优先，别抢。
        bubbleScroll.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (bubbleScroll.canScrollVertically(1) || bubbleScroll.canScrollVertically(-1)) {
                    return false;   // 能滚：不接管
                }
                return chatDrag(v, e);
            }
        });
        content.addView(bubbleScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // 滚一下就知道用户是不是在翻历史：这决定新消息"直接出现"还是"只记角标"；
        // 手动划回底部也在这里把角标清掉（补充 A）。
        bubbleScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int x, int y, int ox, int oy) {
                boolean bottom = !bubbleScroll.canScrollVertically(1);
                stickToBottom = bottom;
                if (bottom) {
                    clearListBadge();
                }
            }
        });

        // 上次停在收起：进来就直接是收起态（消息区高度 0，连空状态提示都不留）
        if (panelTier == TIER_COLLAPSED) {
            bubbleScroll.setVisibility(View.GONE);
        }

        LinearLayout bubbleColumn = new LinearLayout(this);
        bubbleColumn.setOrientation(LinearLayout.VERTICAL);
        bubbleScroll.addView(bubbleColumn, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bubbleBox = new LinearLayout(this);
        bubbleBox.setOrientation(LinearLayout.VERTICAL);
        bubbleBox.setGravity(Gravity.START);
        bubbleBox.setVisibility(View.GONE);   // 空状态时让位给下面那句提示
        bubbleColumn.addView(bubbleBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 空状态：一条消息都还没有时，这里不能是空白（用户不知道下一步做什么）。
        // 第二行顺带说明"往上拖"这个手势 —— 拖拽已经没有把手了（见上），
        // 不说一句就没人知道它还留着。
        emptyHint = UiKit.text(this,
                "说点什么，或者按住左边的麦克风\n往上拖空白处可以放大对话区",
                T_CAPTION, C_BUBBLE_TEXT, false);
        emptyHint.setLineSpacing(dp(4), 1f);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setBackground(UiKit.pill(C_SYS_PILL));
        emptyHint.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams ehlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ehlp.gravity = Gravity.CENTER_HORIZONTAL;
        ehlp.bottomMargin = dp(S1);
        bubbleColumn.addView(emptyHint, ehlp);

        // 状态行 = 状态点 + 文字。6 个状态（录音/她在看/她在想/她在说/重连/断开）
        // 光靠文字区分不够，所以每个状态都有自己的颜色，点是同一套色的实心版。
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(UiKit.oval(C_DIM));
        statusRow.addView(statusDot, new LinearLayout.LayoutParams(dp(6), dp(6)));

        statusTv = UiKit.text(this, "已连接", T_CAPTION, C_DIM, false);
        // 1px 黑 0.6 阴影：状态行压在相机画面上，阴影让它从画面里"浮"起来一层
        statusTv.setShadowLayer(1f, 1f, 1f, 0x99000000);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = dp(S1);
        statusRow.addView(statusTv, stlp);

        // 状态行自带深色胶囊：它是"浮在画面上"的东西，必须有定值载体
        // （0.94 深底：白墙上 C_ERR 5.36:1、C_DIM 6.04:1，暗处只会更好）。
        // 上一版这里还有一条 1dp 头发丝线把"对话区"和"状态+输入"分开 —— 面板没了之后
        // 这条线就变成"多盖一层画面"，一并删掉：分隔靠胶囊自带的边界。
        statusRow.setBackground(UiKit.pill(C_GLASS_CHIP));
        statusRow.setPadding(dp(10), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(S1);
        srlp.leftMargin = dp(32);   // 保持原来离屏幕 32dp（面板不再自己缩 16dp）
        content.addView(statusRow, srlp);

        // ---- 输入行
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        rlp.topMargin = dp(S1);
        rlp.leftMargin = dp(32);
        rlp.rightMargin = dp(32);   // 输入栏位置不动（原来就是离屏幕 32dp）
        content.addView(row, rlp);

        // 「推给她」：输入行最左边，和麦克风并排（不额外占一行 —— 多一行就多盖一条画面）。
        // 蓝色实心 + 眼睛，和深色实心的麦克风一眼分得开：一个是"让她看"，一个是"说给她听"。
        // 360dp 屏上这一行的横向预算：左右内边距 32 + 推 44 + 间距 6 + 麦克风 44 + 间距 8
        // + 发送 44 + 间距 8 = 186，输入框还剩 174dp（约 8 个汉字），够用。
        pushBtn = new PushButton(this);
        pushBtn.setPushListener(new PushButton.Listener() {
            @Override
            public void onTap() {
                pushOnce();
            }

            @Override
            public void onLongPress() {
                pushClip();
            }
        });
        row.addView(pushBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // 按住说话：圆形麦克风，和右边发送钮对称（都是 44dp）
        micBtn = new UiKit.Glyph(this, UiKit.Glyph.MIC);
        micBtn.setStyle(C_MIC, C_TEXT);
        micBtn.setContentDescription("按住说话");
        micBtn.setHitSlop(dp(2));        // 44dp 视觉 / 48dp 热区
        micBtn.setPressFeedback(false);   // 颜色/缩放由按住逻辑接管，别和系统按压反馈打架
        micBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        recDownY = e.getRawY();
                        recCancelArmed = false;
                        beginRecord();
                        return true;      // 必须吃掉，否则收不到 MOVE/UP
                    case MotionEvent.ACTION_MOVE:
                        if (recActive) {
                            // 手指往上是负位移：上滑超过 60dp 就切到"松开取消"
                            boolean armed = (recDownY - e.getRawY()) > dp(CANCEL_SLIDE_DP);
                            if (armed != recCancelArmed) {
                                recCancelArmed = armed;
                                renderStatus();
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.performClick();   // 无障碍服务要的"可点击"语义（这里没有 onClick 逻辑）
                        if (recCancelArmed) {
                            cancelRecord();
                        } else {
                            finishRecord();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        // 被系统/父容器抢走触摸（来电、手势导航）：按取消处理，不上传
                        cancelRecord();
                        return true;
                    default:
                        return true;
                }
            }
        });
        row.addView(micBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        // 推 和 麦克风 之间 6dp：两个圆按钮挨太近会误触（尤其单手拇指）
        {
            LinearLayout.LayoutParams mlp = (LinearLayout.LayoutParams) micBtn.getLayoutParams();
            mlp.leftMargin = dp(6);
            micBtn.setLayoutParams(mlp);
        }
        input = new EditText(this);
        input.setHint("跟她说点什么…");
        input.setTextSize(T_BODY);
        input.setTextColor(Color.WHITE);
        // 提示文字：白 0.75。叠完的输入栏对着白墙是 #505050 —— 白字 8.06:1、提示 5.44:1，
        // 两个都过 AA，且"提示比正文淡"这件事还看得出来。
        input.setHintTextColor(0xC0FFFFFF);
        input.setSingleLine(true);
        input.setMaxLines(1);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setBackground(inputBack(false));
        input.setPadding(dp(S2), 0, dp(S2), 0);
        input.setMinHeight(dp(44));
        input.setGravity(Gravity.CENTER_VERTICAL);
        input.setIncludeFontPadding(false);
        // 聚焦时描边亮起来：告诉人"这里能打字"
        input.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                input.setBackground(inputBack(hasFocus));
            }
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                updateSendState(s != null && s.toString().trim().length() > 0);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent e) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (e != null && e.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                    sendSay();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        ilp.leftMargin = dp(8);
        row.addView(input, ilp);

        sendBtn = new UiKit.Glyph(this, UiKit.Glyph.SEND);
        sendBtn.setStyle(C_ACCENT_DEEP, Color.WHITE);
        sendBtn.setContentDescription("发送");
        sendBtn.setHitSlop(dp(2));
        sendBtn.setClickable(true);
        sendBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendSay();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(44), dp(44));
        slp.leftMargin = dp(8);
        row.addView(sendBtn, slp);
        updateSendState(false);

        // ---- 键盘联动
        // adjustResize 会把整个窗口缩短，页面跟着变矮 → 底部浮层自然被顶到键盘上方。
        // 但浮层自己是定高的：页面变矮后原来的高度可能已经顶到顶部条，所以这里再收敛一次；
        // 键盘收起时把用户之前拖到的高度还回去。
        // ---- 收起态的未读提示（题面：只在收起态出现，一行高，贴着把手上沿）
        //
        // 为什么挂在 page 上而不是塞进 bottomWrap：塞进去会把这个竖向布局撑高，
        // 面板和变焦胶囊的位置都会跟着抖 —— 题面明确"不改变相机布局"。
        // 挂在 page 上、用 translationY 跟着面板走，相机那一层一个像素都不动。
        //
        // 底色沿用状态行那套 0.94 深胶囊（白墙上文字对比够），只占一行（32dp）。
        newPill = UiKit.text(this, "", T_CAPTION, C_TEXT, true);
        newPill.setGravity(Gravity.CENTER);
        newPill.setMinHeight(dp(32));
        newPill.setPadding(dp(14), dp(3), dp(14), dp(3));
        newPill.setBackground(UiKit.pill(C_GLASS_CHIP));
        newPill.setShadowLayer(1f, 1f, 1f, 0x99000000);
        newPill.setClickable(true);
        newPill.setFocusable(true);
        newPill.setContentDescription("有新消息，点一下展开对话");
        newPill.setVisibility(View.GONE);
        newPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 点胶囊 = 展开到小档 + 滚到最新 + 清计数（跟"手动上拉"一个去处）
                expandFromCollapsed();
            }
        });
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        nlp.bottomMargin = dp(16);   // 与面板的底部外边距对齐，具体高度由 translationY 抬上去
        page.addView(newPill, nlp);
        syncUnreadPillPosition();

        // ---- 小/大档的未读角标（补充 A）
        //
        // 场景：用户正在往上翻历史，她来了新消息。这时候**不能把她拽回底部**
        // （那等于把用户正在看的东西抢走），只在右下角记一个 28dp 的圆。
        // 位置：输入栏上方 12dp。输入行底边在面板底之上 8dp（内边距），行高 44
        // → 行顶在面板底之上 52dp，再留 12dp = 64dp；加上面板自己的底边距 16 = 80dp。
        listBadge = UiKit.text(this, "", T_CAPTION, C_BUBBLE_TEXT, true);
        listBadge.setGravity(Gravity.CENTER);
        listBadge.setTextSize(11f);
        listBadge.setBackground(UiKit.oval(0xFFFFFFFF));
        listBadge.setShadowLayer(2f, 0f, 1f, 0x55000000);
        listBadge.setMinWidth(dp(28));
        listBadge.setMinHeight(dp(28));
        listBadge.setClickable(true);
        listBadge.setFocusable(true);
        listBadge.setContentDescription("有新消息，点一下回到最新");
        listBadge.setVisibility(View.GONE);
        listBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stickToBottom = true;
                scrollToBottom();
                clearListBadge();
            }
        });
        FrameLayout.LayoutParams lbp = new FrameLayout.LayoutParams(dp(28), dp(28));
        lbp.gravity = Gravity.BOTTOM | Gravity.END;
        lbp.rightMargin = dp(12);
        lbp.bottomMargin = dp(16 + 8 + 44 + 12);   // 输入栏上方 12dp（见上面的算式）
        page.addView(listBadge, lbp);

        // 面板高度依赖"实际量到的子控件高度"（收起档尤其）。恢复的是收起档时，
        // 构建期 panelCollapsedH() 只能给出兜底值，这里等第一次布局完校正一次。
        panel.post(new Runnable() {
            @Override
            public void run() {
                if (panel != null) {
                    setPanelHeight(panelHeightForTier(panelTier));
                }
            }
        });

        page.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r2, int b,
                                       int ol, int ot, int or, int ob) {
                int h = b - t;
                if (h <= 0 || h == lastMeetH) {
                    return;
                }
                int prev = lastMeetH;
                lastMeetH = h;
                if (prev <= 0 || panel == null) {
                    return;
                }
                boolean kbNow = h < prev - dp(60);
                boolean kbBefore = kbWasUp;
                kbWasUp = kbNow;
                if (kbNow && !kbBefore) {
                    panelBeforeKb = panelH;
                }
                if (kbNow) {
                    // 按"键盘上方还剩多少"重新收敛，顺便把最新一条消息滚出来
                    setPanelHeight(panelH);
                    scrollToBottom();
                } else if (kbBefore) {
                    setPanelHeight(Math.max(panelMinH(), panelBeforeKb));
                    scrollToBottom();
                }
            }
        });

        return page;
    }

    // ---- 状态 C：结束页

    private View buildEndPage() {
        FrameLayout page = new FrameLayout(this);
        // 不透明底：结束页要盖住上一屏，别透出相机画面
        page.setBackground(pageBg());

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.leftMargin = dp(32);
        clp.rightMargin = dp(32);
        page.addView(col, clp);

        UiKit.Glyph mark = new UiKit.Glyph(this, UiKit.Glyph.CHECK);
        mark.setStyle(0x1F5B9CFF, C_ACCENT);
        col.addView(mark, new LinearLayout.LayoutParams(dp(72), dp(72)));

        TextView title = UiKit.text(this, "见面结束", T_TITLE, C_TITLE, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(24);
        col.addView(title, tlp);

        // 三行小字，顺序固定（少一行人就不知道下一步做什么）：
        //   1. 这次见面已经记进她的记忆
        //   2. 回到 QQ，她还记得刚才看到的东西
        //   3. 她要是跟你道别，会在 QQ 里说
        TextView sub = UiKit.text(this, "这次见面已经记进她的记忆", T_BODY, C_DIM, false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(S1);
        col.addView(sub, slp);

        // 用户流程的最后一步：关掉 App 回 QQ 继续聊 —— 这句得写在结束页上，不然人会愣在那儿
        TextView back = UiKit.text(this, "回到 QQ，她还记得刚才看到的东西", T_CAPTION, C_DIM, false);
        back.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp2.topMargin = dp(8);
        col.addView(back, blp2);

        // 桥已经改了：结束见面会撤掉设备回合，她的回复回到 QQ。
        // 不写这句，人会留在结束页等她说"再见"，等不到。
        TextView bye = UiKit.text(this, "她要是跟你道别，会在 QQ 里说", T_CAPTION, C_DIM, false);
        bye.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bylp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bylp.topMargin = dp(8);
        col.addView(bye, bylp);

        // 主按钮：再会一面（不退出 App 直接开第二场）
        TextView again = UiKit.text(this, "再会一面", T_BODY, Color.WHITE, true);
        again.setGravity(Gravity.CENTER);
        again.setBackground(UiKit.rippled(this, dp(R_BTN), C_ACCENT_DEEP, 0x40FFFFFF));
        again.setClickable(true);
        again.setFocusable(true);
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restartMeet();
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        alp.topMargin = dp(40);
        col.addView(again, alp);

        TextView done = UiKit.text(this, "完成", T_BODY, 0xFFDCE7F3, true);
        done.setGravity(Gravity.CENTER);
        done.setBackground(UiKit.rippled(this, dp(R_BTN), 0xFF1A2431, 0x33FFFFFF));
        done.setClickable(true);
        done.setFocusable(true);
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        // 和「再会一面」等宽，两个按钮左右边缘对齐
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        dlp.topMargin = dp(16);
        col.addView(done, dlp);

        return page;
    }

    // ---- 状态 D：设置页

    /** 连接页 / 结束页 / 设置页共用：垂直渐变 #0B0F14 → #0D1420。 */
    private Drawable pageBg() {
        return UiKit.vertical(new int[]{C_BG, C_BG_2});
    }

    private View buildSettingsPage() {
        FrameLayout page = new FrameLayout(this);
        page.setBackground(pageBg());

        // 顶部：返回箭头 + 标题
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(8), dp(8), dp(16), 0);
        FrameLayout.LayoutParams headLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        headLp.gravity = Gravity.TOP;
        page.addView(head, headLp);

        UiKit.Glyph back = new UiKit.Glyph(this, UiKit.Glyph.BACK);
        back.setStyle(0, C_TEXT);
        back.setHitSlop(dp(2));
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSettings();
            }
        });
        head.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = UiKit.text(this, "设置", T_TITLE, C_TITLE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(S1);
        head.addView(title, tlp);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        svLp.topMargin = dp(56);
        page.addView(sv, svLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(8), dp(16), dp(24));
        sv.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setHint = UiKit.text(this, "先填服务器地址和令牌", T_CAPTION, C_WARN, false);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.bottomMargin = dp(16);
        col.addView(setHint, hintLp);

        // ---- 卡片一：服务器
        LinearLayout card1 = card();
        col.addView(card1, cardLp());

        card1.addView(fieldLabel("服务器地址"));

        setBaseInput = field(Config.BASE, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        setBaseInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        card1.addView(setBaseInput, inputLp(dp(8)));

        TextView tokenLabel = fieldLabel("访问令牌");
        LinearLayout.LayoutParams tlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlLp.topMargin = dp(16);
        card1.addView(tokenLabel, tlLp);

        LinearLayout tokenRow = new LinearLayout(this);
        tokenRow.setOrientation(LinearLayout.HORIZONTAL);
        tokenRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(8);
        card1.addView(tokenRow, trLp);

        setTokenInput = field("x-phone-token 的值",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        setTokenInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        tokenRow.addView(setTokenInput, new LinearLayout.LayoutParams(0, dp(48), 1f));

        final UiKit.Glyph eye = new UiKit.Glyph(this, UiKit.Glyph.EYE);
        eye.setStyle(0, C_DIM);
        eye.setHitSlop(dp(2));
        eye.setContentDescription("显示令牌");
        eye.setFilled(true);   // 默认隐藏状态：带斜线
        eye.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                eyeball = !eyeball;
                setTokenInput.setInputType(InputType.TYPE_CLASS_TEXT
                        | (eyeball ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                setTokenInput.setTypeface(android.graphics.Typeface.MONOSPACE);
                setTokenInput.setSelection(setTokenInput.getText().length());
                eye.setFilled(!eyeball);
                eye.setContentDescription(eyeball ? "隐藏令牌" : "显示令牌");
            }
        });
        LinearLayout.LayoutParams eyeLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        eyeLp.leftMargin = dp(8);
        tokenRow.addView(eye, eyeLp);

        TextView testBtn = UiKit.text(this, "测试连接", T_BODY, C_ACCENT, true);
        testBtn.setGravity(Gravity.CENTER);
        testBtn.setBackground(UiKit.rippled(this, dp(R_BTN), 0x145B9CFF, 0x335B9CFF));
        testBtn.setClickable(true);
        testBtn.setFocusable(true);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testConnection();
            }
        });
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        testLp.topMargin = dp(16);
        card1.addView(testBtn, testLp);

        setTestResult = UiKit.text(this, "", T_CAPTION, C_DIM, false);
        setTestResult.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resLp.topMargin = dp(8);
        card1.addView(setTestResult, resLp);

        // ---- 保存
        TextView save = UiKit.text(this, "保存", T_BODY, Color.WHITE, true);
        save.setGravity(Gravity.CENTER);
        save.setBackground(UiKit.rippled(this, dp(R_BTN), C_ACCENT_DEEP, 0x40FFFFFF));
        save.setClickable(true);
        save.setFocusable(true);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveSettings();
            }
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        saveLp.topMargin = dp(16);
        col.addView(save, saveLp);

        // ---- 卡片二：偏好
        LinearLayout card2 = card();
        LinearLayout.LayoutParams c2Lp = cardLp();
        c2Lp.topMargin = dp(16);
        col.addView(card2, c2Lp);

        LinearLayout row1 = prefRow();
        card2.addView(row1);

        LinearLayout row1Text = prefText("自动播报", "她的语音到了自动播出来");
        row1.addView(row1Text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch autoSw = styledSwitch(Settings.autoPlay());
        autoSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                autoPlay = checked;
                Settings.setAutoPlay(checked);
                if (!checked) {
                    stopVoice();
                }
            }
        });
        row1.addView(autoSw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(C_HAIRLINE);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        divLp.topMargin = dp(8);
        divLp.bottomMargin = dp(8);
        card2.addView(divider, divLp);

        LinearLayout row2 = prefRow();
        card2.addView(row2);

        LinearLayout row2Text = prefText("默认输出",
                Settings.speaker() ? "扬声器" : "听筒");
        row2.addView(row2Text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setOutValue = (TextView) row2Text.getChildAt(1);

        Switch outSw = styledSwitch(Settings.speaker());
        outSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                Settings.setSpeaker(checked);
                if (audio != null) {
                    audio.setSpeakerPreference(checked);
                }
                renderOutValue();
                updateSpeakerIcon();
            }
        });
        row2.addView(outSw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        renderOutValue();
        return page;
    }

    /**
     * 本次种下的令牌显隐状态。
     * 放在字段里而不是闭包里：重新进设置页要回到"隐藏"。
     */
    private boolean eyeball;

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiKit.stroke(dp(R_SURF), C_CARD, C_HAIRLINE, dp(1)));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView fieldLabel(String s) {
        return UiKit.text(this, s, T_CAPTION, C_DIM, false);
    }

    private LinearLayout.LayoutParams inputLp(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(topMarginDp);
        return lp;
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(C_FAINT);
        e.setTextSize(T_BODY);
        e.setTextColor(C_TEXT);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setBackground(UiKit.stroke(dp(R_SURF), C_INPUT, C_INPUT_LINE, dp(1)));
        e.setPadding(dp(16), 0, dp(16), 0);
        e.setIncludeFontPadding(false);
        e.setGravity(Gravity.CENTER_VERTICAL);
        return e;
    }

    private LinearLayout prefRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(48));
        return r;
    }

    /** 标题 + 说明两行，返回容器（第二行是说明，可能为空）。 */
    private LinearLayout prefText(String title, String sub) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(UiKit.text(this, title, T_BODY, C_TEXT, false));
        TextView s = UiKit.text(this, sub, T_CAPTION, C_FAINT, false);
        if (sub.length() == 0) {
            s.setVisibility(View.GONE);
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(8);
        l.addView(s, slp);
        return l;
    }

    private Switch styledSwitch(boolean checked) {
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        // Switch 自测高度只有 32dp 左右，热区补到 48（整行可点更稳）
        sw.setMinHeight(dp(48));
        sw.setMinWidth(dp(48));
        try {
            int[][] states = new int[][]{
                    new int[]{android.R.attr.state_checked},
                    new int[]{}};
            sw.setThumbTintList(new ColorStateList(states,
                    new int[]{C_ACCENT, 0xFF5A6B7D}));
            sw.setTrackTintList(new ColorStateList(states,
                    new int[]{0x995B9CFF, 0x334A5A6C}));
        } catch (Throwable ignored) {
            // 个别 ROM 不支持 tint：用默认配色，功能不受影响
        }
        return sw;
    }

    private void renderOutValue() {
        if (setOutValue != null) {
            setOutValue.setText(Settings.speaker() ? "扬声器" : "听筒");
        }
    }

    private void openSettings() {
        settingsOpen = true;
        eyeball = false;
        if (setBaseInput != null) {
            setBaseInput.setText(Settings.base());
        }
        if (setTokenInput != null) {
            setTokenInput.setText(Settings.token());
            setTokenInput.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            setTokenInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        }
        if (setHint != null) {
            setHint.setVisibility(Settings.configured() ? View.GONE : View.VISIBLE);
        }
        if (setTestResult != null) {
            setTestResult.setText("");
        }
        renderOutValue();
        showPage(pageSettings);
    }

    private void closeSettings() {
        settingsOpen = false;
        hideKeyboard();
        showPage(pageConnect);
        // 保存/返回都重算一遍：填完保存回来按钮要立刻变蓝，提示要消失
        refreshConnectState();
    }

    private void saveSettings() {
        String base = setBaseInput == null ? "" : setBaseInput.getText().toString();
        String token = setTokenInput == null ? "" : setTokenInput.getText().toString();
        String nb = Settings.normalizeBase(base);
        if (nb.length() == 0) {
            toast("服务器地址不能为空");
            return;
        }
        Settings.save(nb, token);
        autoPlay = Settings.autoPlay();
        hideKeyboard();
        toast("已保存");
        closeSettings();
    }

    /**
     * 测试连接：用输入框里的地址和令牌真正打一次 join，不落盘。
     * 失败时把 HTTP 码和响应片段显示出来 —— 排障就靠这一行。
     */
    private void testConnection() {
        if (setBaseInput == null || setTestResult == null) {
            return;
        }
        final String base = Settings.normalizeBase(setBaseInput.getText().toString());
        final String token = setTokenInput.getText().toString().trim();
        if (base.length() == 0) {
            setTestResult.setTextColor(C_ERR);
            setTestResult.setText("先填服务器地址");
            return;
        }
        setTestResult.setTextColor(C_DIM);
        setTestResult.setText("正在连接…");
        control.execute(new Runnable() {
            @Override
            public void run() {
                String okText = null;
                String errText = null;
                try {
                    JSONObject res = new NetClient(base, token).join();
                    if (res.optBoolean("ok", false)) {
                        String greet = res.optString("greeting", "");
                        okText = greet.length() > 0
                                ? "连接成功\n她会先跟你说：" + greet
                                : "连接成功";
                    } else {
                        errText = "连上了，但服务器没让进\n多半是令牌不对，核对后再试";
                    }
                } catch (Throwable t) {
                    String m = t.getMessage();
                    if (m == null || m.trim().length() == 0) {
                        m = t.getClass().getSimpleName();
                    }
                    errText = actionableError(m);
                }
                final String ok1 = okText;
                final String err1 = errText;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (setTestResult == null) {
                            return;
                        }
                        if (ok1 != null) {
                            setTestResult.setTextColor(C_OK);
                            setTestResult.setText(ok1);
                        } else {
                            setTestResult.setTextColor(C_ERR);
                            setTestResult.setText(err1);
                        }
                    }
                });
            }
        });
    }

    /**
     * 把底层异常翻成「下一步该做什么」。
     * 原来把 SSLHandshakeException / ConnectException 原文直接甩在界面上，
     * 用户只看到一串英文类名，不知道是改地址还是改令牌。
     */
    private static String actionableError(String m) {
        String low = m == null ? "" : m.toLowerCase(Locale.US);
        if (low.contains("ssl") || low.contains("certificate") || low.contains("hostname")) {
            return "证书没对上\n地址要和证书上的域名一致（连 IP 会校验证书）";
        }
        if (low.contains("401") || low.contains("403") || low.contains("token")) {
            return "服务器说令牌不对\n核对访问令牌后再试";
        }
        if (low.contains("timeout") || low.contains("timed out")) {
            return "连接超时\n检查地址和网络后再试";
        }
        if (low.contains("unknownhost") || low.contains("resolve")) {
            return "找不到这个地址\n检查域名有没有写错";
        }
        if (low.contains("refused")) {
            return "端口上没有服务\n确认地址和端口";
        }
        return "连接失败\n检查地址、令牌和网络：" + trim(m);
    }

    private static String trim(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replace('\n', ' ').trim();
        return t.length() > 140 ? t.substring(0, 140) + "…" : t;
    }

    private void showPage(View target) {
        View[] pages = new View[]{pageConnect, pageMeet, pageEnd, pageSettings};
        for (final View p : pages) {
            if (p == target) {
                if (p.getVisibility() != View.VISIBLE) {
                    // 见面页现在是 TextureView（普通视图，不再"打洞"），可以正常淡入：
                    // 从 root 的深色底淡到取景画面，比硬切一下舒服。
                    p.setAlpha(0f);
                    p.setVisibility(View.VISIBLE);
                    p.animate().alpha(1f).setDuration(p == pageMeet ? 260 : 220).start();
                } else {
                    p.animate().alpha(1f).setDuration(120).start();
                }
            } else if (p.getVisibility() == View.VISIBLE) {
                p.animate().alpha(0f).setDuration(150).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (p.getAlpha() < 0.05f) {
                            p.setVisibility(View.GONE);
                            p.setAlpha(1f);
                        }
                    }
                }).start();
            }
        }
    }

    private void syncSoftInputMode() {
        // 键盘弹出时把底栏顶上来，别盖住输入框
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    // ------------------------------------------------------------ 权限

    private boolean hasCameraPermission() {
        if (Config.DEMO_MODE) {
            // 演示模式不用相机，别弹权限、也别把开始按钮判成不可点
            return true;
        }
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasAudioPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 录音权限。拒了要说清楚、并且给一条能走的路：
     *  - 第一次 / 之前只是暂时拒 → 弹系统窗口
     *  - 已经拒过且系统不再弹窗（永久拒绝）→ 直接带他去应用设置
     */
    private void askAudioPermission() {
        boolean canAskAgain = !askedAudio
                || shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        if (!canAskAgain) {
            toast("麦克风权限被关掉了，只能打字了");
            setHerStatus("没有麦克风权限：到系统设置里打开，或直接打字", C_WARN);
            openAppSettings();
            return;
        }
        askedAudio = true;
        toast("按住说话需要麦克风权限");
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
    }

    private void askCameraPermission() {
        if (hasCameraPermission()) {
            applyPermissionUi(true);
            return;
        }

        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_AUDIO) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                toast("可以按住说话了");
                if (state == STATE_MEET) {
                    setHerStatus("已连接");
                }
            } else {
                toast("没有麦克风权限，只能打字");
                if (state == STATE_MEET) {
                    setHerStatus("没有麦克风权限，打字也能聊", C_WARN);
                }
            }
            return;
        }
        if (requestCode != REQ_CAMERA) {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        applyPermissionUi(granted);
    }

    /**
     * 连接页的按钮状态只有这一个出口：地址/令牌是否齐、有没有相机权限，一起看。
     *
     * 之前权限和配置各写一套，保存完设置回来时只走到"权限"那一支，提示就赖着不走。
     * granted 参数保留只为不动调用点；真实状态以 checkSelfPermission 为准。
     */
    private void applyPermissionUi(boolean granted) {
        refreshConnectState();
    }

    /**
     * 重算连接页：三种状态。
     *  1. 地址或令牌空着 → 灰按钮 + 指路（点了也没用，join 必被拒）
     *  2. 有配置但没相机权限 → 灰按钮 + 那行提示变成"去系统设置"的入口
     *  3. 都齐 → 蓝按钮可点
     */
    private void refreshConnectState() {
        if (startBtn == null || connectHint == null) {
            return;
        }
        boolean hasBase = Settings.base().trim().length() > 0;
        boolean hasToken = Settings.token().trim().length() > 0;
        // 无论哪种状态都留 8dp 内边距：可点时热区才够 48dp
        connectHint.setPadding(dp(S1), dp(S1), dp(S1), dp(S1));

        if (!hasBase || !hasToken) {
            startBtn.setEnabled(false);
            startBtn.setAlpha(1f);
            startBtn.setBackground(UiKit.rippled(this, dp(R_BTN), C_BTN_OFF, 0x33FFFFFF));
            startBtn.setTextColor(C_FAINT);
            connectHint.setTextColor(C_WARN);
            connectHint.setMinHeight(0);
            connectHint.setText(hasBase
                    ? "还没设置访问令牌\n点右上角齿轮填一下"
                    : "还没设置服务器地址\n点右上角齿轮填一下");
            connectHint.setOnClickListener(null);
            return;
        }

        // 有配置了：按钮恢复成主按钮的样子
        startBtn.setBackground(UiKit.rippled(this, dp(R_BTN), C_ACCENT_DEEP, 0x40FFFFFF));
        startBtn.setTextColor(Color.WHITE);

        if (!hasCameraPermission()) {
            startBtn.setEnabled(false);
            startBtn.setAlpha(1f);
            startBtn.setBackground(UiKit.rippled(this, dp(R_BTN), C_BTN_OFF, 0x33FFFFFF));
            startBtn.setTextColor(C_FAINT);
            connectHint.setText("没有相机权限，见面开不了\n点这里去系统设置里打开");
            connectHint.setTextColor(C_ERR);
            connectHint.setMinHeight(dp(48));   // 这行现在可点，热区要够
            connectHint.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAppSettings();
                }
            });
            return;
        }

        startBtn.setEnabled(true);
        startBtn.setAlpha(1f);
        connectHint.setText("把镜头对准你想让她看的东西");
        connectHint.setTextColor(C_FAINT);
        connectHint.setMinHeight(0);
        connectHint.setOnClickListener(null);
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 连接页动作

    private void onStartClick() {
        if (!hasCameraPermission()) {
            askCameraPermission();
            return;
        }
        startBtn.setEnabled(false);
        startBtn.setAlpha(0.5f);
        connectHint.setTextColor(C_FAINT);
        connectHint.setText("正在连接…");
        control.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = net.join();
                    if (!res.optBoolean("ok", false)) {
                        // 服务端明确拒绝（token 不对之类），按失败处理，别装作已连接
                        throw new java.io.IOException("join rejected: " + res);
                    }
                    final String sid = res.optString("sessionId", "");
                    final String greeting = res.optString("greeting", "");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onJoined(sid, greeting);
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onJoinFailed();
                        }
                    });
                }
            }
        });
    }

    private void onJoined(String sessionId, String greeting) {
        if (state != STATE_CONNECT) {
            return;
        }
        joined = true;
        sinceSeq = 0;
        rejoining = false;
        // 会话 id 从这里开始跟着每一个请求走（请求头 x-phone-session），
        // 内存 + SharedPreferences 两份都写：进程被杀后冷启动还能认出"哪一次见面"。
        Settings.setSession(sessionId);
        MeetLog.i("session", "join ok sessionId=" + sessionId);
        state = STATE_MEET;
        connState = EventLoop.CONNECTED;
        herStatus = "已连接";
        cleanTtsCache();

        bubbleBox.removeAllViews();
        lastHerBubble = null;
        playingBubble = null;
        ttsReqBubble = null;
        pendingVoiceUrl = null;
        // 播放状态整块清空：新会话不会"接着上一轮的声音"往下放，
        // 气泡也都是新的（没有任何历史气泡带着旧 url 进来）。
        ttsReq++;             // 还在下载的那条作废，别在见面刚开始时突然出声
        ttsActive = false;
        volZero = false;
        playingUrl = null;
        if (player != null) {
            player.stop();
        }
        syncEmptyHint();
        if (greeting != null && greeting.trim().length() > 0) {
            addSysLine(greeting);
        }

        setDot(C_OK);
        renderStatus();
        durationTv.setText("00:00");
        meetStartAt = SystemClock.elapsedRealtime();

        showPage(pageMeet);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (camView != null) {
            // 上一轮结束时把预览藏了（TextureView 隐藏即销毁预览面），再见面要放回来
            camView.setVisibility(View.VISIBLE);
        }
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        startLoop();
        startHeartbeat();
        resetPush();
        // 聊天层高度一直是同一个数，但上限要按"这次的可用高度"重算一次
        setPanelHeight(panelH);
        startRolling();   // 见面开始就把最近 6 秒留起来，她要"刚才那一下"时才抓得到
    }

    private void onJoinFailed() {
        if (state != STATE_CONNECT) {
            return;
        }
        if (Config.OFFLINE_PREVIEW) {
            enterOfflinePreview();
            return;
        }
        startBtn.setEnabled(true);
        startBtn.setAlpha(1f);
        connectHint.setTextColor(C_ERR);
        connectHint.setText("连不上服务器\n检查网络后再点一次");
    }

    /**
     * 只在本机验证相机/界面时用（Config.OFFLINE_PREVIEW = true）：
     * 跳过连接，进见面页但不启动事件循环，所有网络动作空转。
     */
    private void enterOfflinePreview() {
        offline = true;
        joined = false;
        state = STATE_MEET;
        herStatus = "离线预览";

        bubbleBox.removeAllViews();
        playingBubble = null;
        ttsReqBubble = null;
        syncEmptyHint();
        addSysLine("离线预览：没连上服务器，相机和界面可以正常用，收不到她的消息。");

        durationTv.setText("00:00");
        meetStartAt = SystemClock.elapsedRealtime();
        showPage(pageMeet);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (camView != null) {
            camView.setVisibility(View.VISIBLE);
        }
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        setPanelHeight(panelH);
        setDot(C_ERR);
        renderStatus();
        startRolling();
    }

    /**
     * 结束页 →「再会一面」：把状态重置回连接页并立刻重新 join。
     * 不退出 App，第二次见面不用重新打开。
     */
    private void restartMeet() {
        if (state != STATE_END) {
            return;
        }
        offline = false;
        joined = false;
        state = STATE_CONNECT;
        herStatus = "";
        bubbleBox.removeAllViews();
        playingBubble = null;
        ttsReqBubble = null;
        syncEmptyHint();
        durationTv.setText("00:00");
        connectHint.setTextColor(C_FAINT);
        connectHint.setText("把镜头对准你想让她看的东西");
        startBtn.setEnabled(true);
        startBtn.setAlpha(1f);
        setDot(C_WARN);
        showPage(pageConnect);
        onStartClick();
    }

    // ------------------------------------------------------------ 见面页动作

    private void startLoop() {
        if (loop != null || !joined) {
            return;
        }
        loop = new EventLoop(net, eventListener, ui, sinceSeq);
        loop.start();
    }

    private void stopLoop() {
        if (loop == null) {
            return;
        }
        sinceSeq = loop.getSince();
        loop.stop();
        loop = null;
    }

    // ---- 会话被顶掉（409 stale_session）

    /**
     * 服务端说 sessionId 过期了：重新 join 拿一个新的，然后把事件轮询接回去。
     *
     * 为什么会发生：另一台设备 join 了同一个 token；或者曾经开着的旧页面（旧 sessionId）
     * 又发了一次请求。桥那边只认"最后 join 的那个 sessionId"，其余一律 409。
     *
     * 处理路径（只有这一条，别处不要各写一遍）：
     *   stopLoop → POST join（不带旧 sessionId）→ 存新 id → 重起轮询 → 状态行"已重新连接"
     * 失败就 4 秒后重试，直到成功或离开见面页（rejoinRetry）。
     */
    private void rejoinAfterStale() {
        if (state != STATE_MEET || offline || rejoining) {
            return;
        }
        rejoining = true;
        ui.removeCallbacks(rejoinRetry);
        // 先把旧循环掐掉：它的 since 是旧会话的序号，新会话要从 0 重新拉
        stopLoop();
        sinceSeq = 0;
        setHerStatus("正在重新连接…", C_WARN);
        MeetLog.i("session", "开始重新 join（旧 sessionId=" + Settings.session() + "）");

        control.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final JSONObject res = net.join();
                    if (!res.optBoolean("ok", false)) {
                        throw new java.io.IOException("join rejected: " + res);
                    }
                    final String sid = res.optString("sessionId", "");
                    Settings.setSession(sid);
                    MeetLog.i("session", "重新 join ok sessionId=" + sid);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            rejoining = false;
                            if (state != STATE_MEET) {
                                return;
                            }
                            // 后台（息屏/切走）里不重起轮询：等 onResume 再起。
                            // 但 sessionId 已经换新了，心跳会带着新的继续发。
                            if (!pausedNow) {
                                // 先收掉可能存在的旧循环（rejoin 期间 onResume 可能起过一轮），
                                // 新会话的序号从 0 开始 —— 旧会话的 since 在新会话里没有意义。
                                stopLoop();
                                sinceSeq = 0;
                                startLoop();
                            }
                            setHerStatus("已重新连接", C_OK);
                            ui.removeCallbacks(hintTimeout);
                            ui.postDelayed(hintTimeout, 4000);
                        }
                    });
                } catch (final Throwable t) {
                    MeetLog.i("session", "重新 join 失败：" + t);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            rejoining = false;
                            if (state != STATE_MEET) {
                                return;
                            }
                            setHerStatus("重连失败，稍后再试", C_ERR);
                            ui.removeCallbacks(rejoinRetry);
                            ui.postDelayed(rejoinRetry, 4000);
                        }
                    });
                }
            }
        });
    }

    /**
     * 网络失败里只要有一类需要特殊处理：409 就重新 join，其余交给调用点自己决定。
     *
     * 「迟到 409」要挡掉：重新 join 之前发出去的请求（照片上传、paused、say、voice）
     * 带的还是旧 sessionId，它们的 409 会在新会话建立之后才回来。照单全收就会
     * 再 join 一次 → 把刚拿到的新会话又顶掉 → 来回震荡。所以只认"发出去的那个 id
     * 就是当前 id"的 409。
     */
    private void checkStale(Throwable t) {
        if (!(t instanceof NetClient.StaleSessionException)) {
            return;
        }
        NetClient.StaleSessionException s = (NetClient.StaleSessionException) t;
        String cur = Settings.session();
        if (!s.isCurrent(cur)) {
            MeetLog.i("session", "忽略旧会话的迟到 409（sent=" + s.sentSession
                    + "，当前=" + cur + "）");
            return;
        }
        ui.post(rejoinRetry);   // 复用同一个入口，rejoining 会做去重
    }

    // ---- 心跳（每 20 秒）

    /** 起搏。进见面页 / 回前台都走这里；只会有一条链（先 remove 再 post）。 */
    private void startHeartbeat() {
        ui.removeCallbacks(heartbeat);
        hbFails = 0;
        hbUnstable = false;
        MeetLog.i("hb", "心跳开始，间隔 " + (HEARTBEAT_MS / 1000) + "s，sessionId="
                + Settings.session());
        ui.postDelayed(heartbeat, HEARTBEAT_MS);
    }

    /** 停搏：结束见面、退出 App 时调 —— 心跳停了，桥那边才会在 3 分钟内判"没声了"。 */
    private void stopHeartbeat() {
        ui.removeCallbacks(heartbeat);
        hbFails = 0;
        hbUnstable = false;
    }

    /** 立刻发一次（切前台/切后台时用：状态变了要尽快告诉桥，别等下一个 20 秒）。 */
    private void pingNow() {
        ui.removeCallbacks(heartbeat);
        ui.post(heartbeat);
    }

    /**
     * 发一次心跳。失败**不弹错**（见面还在继续，弹个红字只会让人慌），
     * 只记日志；连续 3 次失败才把状态行改成"连接不稳"。
     * 409 是例外：会话被顶掉了，走重新 join 那条路。
     */
    private void sendHeartbeat() {
        if (offline) {
            return;
        }
        final String sid = Settings.session();
        if (sid.length() == 0) {
            return;   // 还没 join / 已经 leave：没有会话可报
        }
        final boolean p = pausedNow;
        control.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    net.heartbeat(sid, p);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hbFails = 0;
                            if (hbUnstable) {
                                hbUnstable = false;
                                if (state == STATE_MEET && !recActive && "连接不稳".equals(herStatus)) {
                                    setHerStatus("已连接");
                                }
                            }
                        }
                    });
                } catch (NetClient.StaleSessionException s) {
                    MeetLog.i("hb", "心跳 409 stale_session → 重新 join");
                    ui.post(rejoinRetry);
                } catch (Throwable t) {
                    MeetLog.i("hb", "心跳失败（" + (p ? "paused" : "active") + "）：" + t);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (state != STATE_MEET) {
                                return;
                            }
                            hbFails++;
                            if (hbFails >= HEARTBEAT_FAIL_MAX && !hbUnstable) {
                                hbUnstable = true;
                                if (!recActive) {
                                    setHerStatus("连接不稳", C_WARN);
                                }
                            }
                        }
                    });
                }
            }
        });
    }

    private void onSwitchCamera() {
        if (camera == null) {
            return;
        }
        if (!camera.hasMultipleCameras()) {
            toast("这台设备只有一个摄像头");
            return;
        }
        // 切镜头前先关灯：换到前置就没有补光了，开着会一直亮
        camera.torchOffQuietly();
        if (!camera.switchCamera()) {
            toast("切换摄像头失败");
            refreshCameraChrome();
            return;
        }
        camera.resetZoom();
        refreshCameraChrome();
    }

    // ---- 手电筒 / EV / 变焦 / 对焦

    private TextView evChip(String s) {
        UiKit.Tap t = UiKit.text(this, s, T_BODY, C_TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(UiKit.rippledCircle(this, 0x1FFFFFFF, 0x33FFFFFF));
        t.setVisibility(View.GONE);
        t.setClickable(true);
        t.setHitSlop(dp(S1));   // 32dp 视觉 / 48dp 热区
        return t;
    }

    private void toggleTorch() {
        if (camera == null) {
            return;
        }
        boolean want = !camera.isTorchOn();
        if (!camera.setTorch(want)) {
            toast(want ? "这个镜头开不了补光" : "关补光失败");
        }
        refreshTorchIcon();
    }

    private void refreshTorchIcon() {
        if (flashBtn == null) {
            return;
        }
        boolean has = camera != null && camera.hasTorch();
        boolean on = has && camera.isTorchOn();
        flashBtn.setVisibility(has ? View.VISIBLE : View.GONE);
        flashBtn.setFilled(on);
        // 开着：实心黄；关着：描边灰
        flashBtn.setStyle(0x1FFFFFFF, on ? C_WARN : C_DIM);
    }

    /**
     * 变焦胶囊锚在面板上沿之上 12dp，并且**只由面板高度决定**。
     *
     * 为什么不做"位移量 = 面板增量"的动画：胶囊和面板本来就在同一个 bottomWrap 里，
     * 面板高度一变，LinearLayout 下一帧就把它摆到新的位置 —— 这就是跟手，
     * 再加一层 translation 动画只会让它比面板慢半拍（题面明确说别加延迟动画）。
     *
     * 这里负责三件事：
     *   1. 间距固定 12dp（见 buildUi 里的 bottomMargin）；
     *   2. 大档顶到顶部条 → 淡出 150ms 后转 INVISIBLE（保留槽位，拖回小档不抖）；
     *   3. 下拉时**一够位置就淡入**，不等吸附动画跑完 —— 因为 setPanelHeight()
     *      每帧都会调到这里，吸附动画的每一帧也算"够位置了"的那一刻（见 applyZoomVisible）。
     *
     * v0.11 定案：大档允许看不见胶囊，不为了它压低面板（13.7 第①条的取舍）。
     */
    private void syncZoomPlacement() {
        if (zoomRow == null) {
            return;
        }
        boolean canZoom = camera != null && camera.supportsZoom();
        if (!canZoom) {
            // 这个镜头根本不能变焦：不做淡出，直接收走（它不是"被面板挡住"，是本来就没有）
            zoomRow.animate().cancel();
            zoomRow.setVisibility(View.GONE);
            zoomWant = false;
            return;
        }
        // 面板上沿在页面坐标里的位置（底部外边距 16dp）
        int panelTop = meetH() - dp(16) - panelH;
        // 胶囊行占位 = 胶囊 32 + 上间距 8 + 下间距 12
        int zoomTop = panelTop - dp(32 + S1 + 12);
        boolean fits = zoomTop >= dp(TOP_BAR_BOTTOM_DP + 4);
        if (!fits && zoomHint != null) {
            hideZoomHint();   // 胶囊都藏了，捏合提示更没有地方站
        }
        applyZoomVisible(fits);
    }

    /**
     * 胶囊的显隐：只在"翻转"的那一帧启动动画，拖动时每帧调也不会把动画一顿一顿地重启。
     *
     * 淡出结束后才转 INVISIBLE（不是 GONE）：保留槽位，胶囊的位置不会因为重新布局跳一格。
     * 反过来，只要面板矮到"够位置了"，这一帧就开始淡入 —— 拖拽过程中跟手回来，
     * 吸附动画途中也照样回来，不用等它停稳。
     */
    private void applyZoomVisible(boolean want) {
        if (zoomRow == null) {
            return;
        }
        if (!zoomInited) {
            // 第一次摆位：直接到位（进页面时不该有一次莫名的淡入）
            zoomInited = true;
            zoomWant = want;
            zoomRow.animate().cancel();
            zoomRow.setAlpha(want ? 1f : 0f);
            zoomRow.setVisibility(want ? View.VISIBLE : View.INVISIBLE);
            return;
        }
        if (want == zoomWant) {
            return;
        }
        zoomWant = want;
        zoomRow.animate().cancel();
        MeetLog.i("zoom", want ? "胶囊淡入（面板让出位置）" : "胶囊淡出（顶到顶部条）");
        if (want) {
            // 淡入：先占位但全透明，150ms 到 1
            zoomRow.setAlpha(0f);
            zoomRow.setVisibility(View.VISIBLE);
            zoomRow.animate().alpha(1f).setDuration(ZOOM_FADE_MS).start();
        } else {
            // 淡出：alpha 到 0 之后才收成 INVISIBLE
            zoomRow.animate().alpha(0f).setDuration(ZOOM_FADE_MS)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (!zoomWant && zoomRow != null) {
                                zoomRow.setVisibility(View.INVISIBLE);
                            }
                        }
                    }).start();
        }
    }

    /** 相机换过 / 打开之后，把只有某些镜头才有的控件（手电筒、EV、变焦）同步一遍。 */
    private void refreshCameraChrome() {
        refreshTorchIcon();
        if (evPill != null) {
            boolean ev = camera != null && camera.supportsEv();
            evPill.setVisibility(ev ? View.VISIBLE : View.GONE);
            if (!ev) {
                setEvExpanded(false);
            }
        }
        refreshEvLabel();

        boolean zoom = camera != null && camera.supportsZoom();
        if (zoomHint != null && !zoom) {
            zoomHint.setVisibility(View.GONE);
        }
        if (!zoom) {
            hideZoomHint();
        }
        // 可见性统一由 syncZoomPlacement 决定：既要看"镜头支不支持变焦"，
        // 也要看"面板当前高度会不会把胶囊顶到顶部条上"。
        syncZoomPlacement();
        syncZoomPills();
    }

    private final Runnable evCollapse = new Runnable() {
        @Override
        public void run() {
            setEvExpanded(false);
        }
    };

    private void setEvExpanded(boolean open) {
        if (evMinus == null || evPlus == null) {
            return;
        }
        boolean can = camera != null && camera.supportsEv();
        int vis = (open && can) ? View.VISIBLE : View.GONE;
        evMinus.setVisibility(vis);
        evPlus.setVisibility(vis);
        // EV 展开后左侧 186dp + 中 60dp + 右 144dp = 390dp，360dp 屏的条只有 328dp，
        // 会把计时压到左半边。展开期间隐去计时（alpha 不动布局，收起即恢复）。
        if (topCenter != null) {
            topCenter.setAlpha(vis == View.VISIBLE ? 0f : 1f);
        }
        ui.removeCallbacks(evCollapse);
        if (vis == View.VISIBLE) {
            // 2 秒后自动收起，省得一直占着顶部条
            ui.postDelayed(evCollapse, 2000);
        }
    }

    private void stepEv(int delta) {
        if (camera == null) {
            return;
        }
        camera.stepEv(delta);
        refreshEvLabel();
        ui.removeCallbacks(evCollapse);
        ui.postDelayed(evCollapse, 2000);
    }

    private void refreshEvLabel() {
        if (evPill == null) {
            return;
        }
        float v = camera == null ? 0f : camera.getEvValue();
        boolean zero = Math.abs(v) < 0.05f;
        // 窄屏去掉 "EV " 前缀：一个胶囊省下 26dp，正好是计时需要的那点余量
        if (narrowBar) {
            evPill.setText(zero ? "0.0" : String.format(Locale.US, "%+.1f", v));
        } else {
            evPill.setText(zero ? "EV 0.0" : String.format(Locale.US, "EV %+.1f", v));
        }
    }

    private void syncZoomPills() {
        if (zoomPills == null) {
            return;
        }
        float level = camera == null ? 0f : camera.getZoomLevel();
        float[] targets = new float[]{0f, 1f / 3f, 1f};
        int best = -1;
        float bestDiff = 0.06f;
        for (int i = 0; i < targets.length; i++) {
            float d = Math.abs(level - targets[i]);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        for (int i = 0; i < zoomPills.length; i++) {
            boolean on = i == best;
            zoomPills[i].setTextColor(on ? Color.WHITE : C_DIM);
            zoomPills[i].setBackground(UiKit.pill(on ? C_ACCENT_DEEP : C_GLASS_CHIP));
        }
    }

    private final Runnable hideZoom = new Runnable() {
        @Override
        public void run() {
            if (zoomHint != null) {
                zoomHint.animate().alpha(0f).setDuration(300).start();
            }
        }
    };

    private void showZoomHint(float factor) {
        if (zoomHint == null) {
            return;
        }
        zoomHint.setVisibility(View.VISIBLE);
        zoomHint.setText(String.format(Locale.US, "%.1fx", factor));
        zoomHint.animate().cancel();
        zoomHint.setAlpha(1f);
        ui.removeCallbacks(hideZoom);
        ui.postDelayed(hideZoom, 1500);
    }

    private void hideZoomHintSoon() {
        ui.removeCallbacks(hideZoom);
        ui.postDelayed(hideZoom, 1500);
    }

    private void hideZoomHint() {
        ui.removeCallbacks(hideZoom);
        if (zoomHint != null) {
            zoomHint.setAlpha(0f);
            zoomHint.setText("");
        }
    }

    private void doTapFocus(float x, float y) {
        if (camera == null || camView == null) {
            return;
        }
        int w = camView.getWidth();
        int h = camView.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        camera.focusAt(x / w, y / h);
        showFocusBox(camView.getLeft() + x, camView.getTop() + y);
    }

    private void showFocusBox(float px, float py) {
        if (focusBox == null) {
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) focusBox.getLayoutParams();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = Math.round(px - dp(20));
        lp.topMargin = Math.round(py - dp(20));
        focusBox.setLayoutParams(lp);
        focusBox.setVisibility(View.VISIBLE);
        focusBox.animate().cancel();
        focusBox.setAlpha(1f);
        focusBox.animate().alpha(0f).setStartDelay(400).setDuration(600)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (focusBox != null) {
                            focusBox.setVisibility(View.GONE);
                        }
                    }
                }).start();
    }

    private void sendSay() {
        if (state != STATE_MEET) {
            return;
        }
        final String text = input.getText().toString().trim();
        if (text.length() == 0) {
            return;
        }
        input.setText("");
        addBubble(text, true);
        if (offline) {
            setHerStatus("离线预览：发不出去", C_ERR);
            return;
        }
        setHerStatus("她在想…", C_ACCENT);
        ui.removeCallbacks(thinkTimeout);
        ui.postDelayed(thinkTimeout, 20000);
        sender.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    net.say(text);
                } catch (Throwable t) {
                    checkStale(t);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (state != STATE_MEET) {
                                return;
                            }
                            setHerStatus("消息没发出去，正在重试…", C_WARN);
                            ui.removeCallbacks(thinkTimeout);
                            ui.postDelayed(thinkTimeout, 6000);
                        }
                    });
                }
            }
        });
    }

    // ------------------------------------------------------------ 语音：按住说话

    private void beginRecord() {
        if (state != STATE_MEET) {
            return;
        }
        if (!hasAudioPermission()) {
            askAudioPermission();
            return;
        }
        // 她正在说话就先掐掉：一边放一边录，麦克风会把她的声音收进去
        if (ttsActive) {
            stopVoice();
        }
        hideKeyboard();
        if (!recorder.start()) {
            toast("麦克风打不开，可能被别的应用占着");
            setHerStatus("麦克风打不开，先打字吧", C_ERR);
            return;
        }
        recActive = true;
        recCancelArmed = false;
        if (micBtn != null) {
            micBtn.setStyle(C_REC, Color.WHITE);
            micBtn.animate().scaleX(1.12f).scaleY(1.12f).setDuration(110).start();
        }
        renderStatus();
    }

    /** 松手（没上滑到取消线）：结束录音并上传。 */
    private void finishRecord() {
        if (!recActive) {
            return;
        }
        recActive = false;
        recCancelArmed = false;
        resetMicLook();
        renderStatus();

        // stop() 会等读线程收尾（一次读 100 ms，正常半秒内返回）
        byte[] wav = recorder.stop();
        if (wav == null || wav.length <= 44) {
            toast("没录到声音");
            return;
        }
        uploadVoice(wav);
    }

    /** 上滑取消 / 触摸被抢走 / 切后台：丢弃这段录音，不上传、不留气泡。 */
    private void cancelRecord() {
        recActive = false;
        recCancelArmed = false;
        resetMicLook();
        if (recorder != null && recorder.isRecording()) {
            recorder.cancel();
        }
        renderStatus();
    }

    private void resetMicLook() {
        if (micBtn == null) {
            return;
        }
        micBtn.setStyle(C_MIC, C_TEXT);
        micBtn.setScaleX(1f);
        micBtn.setScaleY(1f);
    }

    /**
     * 上传一段录音。
     *
     * 先插灰色「语音…」占位（让人马上看到"我这条发出去了"），
     * 转写回来再原地替换成文字 —— 嘈杂环境下听不清也能看字。
     */
    private void uploadVoice(final byte[] wav) {
        final TextView ph = addVoiceBubble("语音…", true);
        if (offline) {
            fillVoiceBubble(ph, "离线预览：语音发不出去", true);
            return;
        }
        voiceExec.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String text = "";
                String err = "";
                try {
                    JSONObject res = net.voice(wav);
                    ok = res.optBoolean("ok", false);
                    text = res.optString("text", "");
                    err = res.optString("error", "");
                    if (ok && text.trim().length() == 0) {
                        // 回了 ok 却没有文字：按没听清处理，别留一个空气泡
                        ok = false;
                    }
                } catch (Throwable t) {
                    checkStale(t);
                    err = "";
                }
                final boolean fOk = ok;
                final String fText = text;
                final String fErr = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        onVoiceResult(ph, fOk, fText, fErr);
                    }
                });
            }
        });
    }

    private void onVoiceResult(TextView ph, boolean ok, String text, String error) {
        if (state != STATE_MEET) {
            return;
        }
        if (ok) {
            fillVoiceBubble(ph, text, false);
            // 30 秒自动停时状态行是"正在识别…"，这里要收回来
            setHerStatus("已连接");
            return;
        }
        String msg = (error != null && error.trim().length() > 0) ? error.trim() : "语音没听清";
        fillVoiceBubble(ph, msg, true);
        setHerStatus(msg, C_WARN);
        ui.removeCallbacks(hintTimeout);
        ui.postDelayed(hintTimeout, 4000);
    }

    /** 语音气泡：右对齐，gray=true 用灰底灰字（占位/失败），false 用正常"我说的"样式。 */
    private TextView addVoiceBubble(String text, boolean gray) {
        if (bubbleBox == null) {
            return null;
        }
        TextView tv = UiKit.text(this, text, T_BODY,
                gray ? C_PLACEHOLDER_TEXT : C_BUBBLE_TEXT, false);
        tv.setMaxLines(3);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLineSpacing(dp(4), 1f);
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
        tv.setBackground(gray ? UiKit.solid(dp(R_BUBBLE), C_PLACEHOLDER) : glassBubble());
        tv.setMaxWidth(bubbleMaxW());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        lp.gravity = Gravity.END;
        bubbleBox.addView(tv, lp);
        trimBubbles();

        tv.setAlpha(0f);
        tv.setTranslationY(dp(8));
        tv.animate().alpha(1f).translationY(0f).setDuration(190).start();
        return tv;
    }

    private void fillVoiceBubble(TextView tv, String text, boolean gray) {
        if (tv == null) {
            return;
        }
        String t = text == null ? "" : text.trim();
        if (tv.getParent() == null) {
            // 上传期间被挤出气泡区了：补一条新的，别让这句话凭空消失
            if (t.length() > 0) {
                addBubble(t, true);
            }
            return;
        }
        tv.setText(t);
        tv.setTextColor(gray ? C_PLACEHOLDER_TEXT : C_BUBBLE_TEXT);
        tv.setBackground(gray ? UiKit.solid(dp(R_BUBBLE), C_PLACEHOLDER) : glassBubble());
    }

    // ------------------------------------------------------------ 语音：播放与路由

    /**
     * 把一条 her_tts 配给它自己那条气泡。
     *
     * 只认一个候选：**最近那条"她说的"气泡**，而且它还没挂语音 —— 不往回翻。
     * 往回翻就是"点历史消息却播最新那条语音"的根：先来一句纯文字，紧跟一条新语音，
     * 一旦允许往上找，新语音就会挂到更早的（已经翻过去的）气泡上，点它就播出了最新那条。
     *
     * 最近这条已经挂过语音 → 说明新语音属于还没落地的下一条，先记 pending，
     * 等下一个 her_say 落地时再挂（见 addHerBubble）。
     */
    private boolean pairVoice(String u) {
        long now = SystemClock.elapsedRealtime();
        boolean paired = false;
        if (lastHerBubble != null && lastHerBubble.getParent() != null) {
            Object t = lastHerBubble.getTag();
            if (t instanceof VoiceNote) {
                VoiceNote n = (VoiceNote) t;
                boolean empty = n.ttsUrl == null || n.ttsUrl.length() == 0;
                long ago = now - lastHerAt;
                if (empty && (n.expectVoice || ago < VOICE_PAIR_WINDOW_MS)) {
                    attachVoice(lastHerBubble, u);
                    paired = true;
                    MeetLog.i("tts", "挂到最新气泡 ago=" + ago + "ms expect=" + n.expectVoice);
                }
            }
        }
        if (!paired) {
            pendingVoiceUrl = u;
            pendingVoiceAt = now;
            MeetLog.i("tts", "先记下，等它自己的气泡落地 url=" + u);
        }
        return paired;
    }

    /** 正在播的那条气泡自己的 url；气泡没了才退回 playingUrl（切音频通道时重播用）。 */
    private String playingVoiceUrl() {
        String u = voiceUrlOf(playingBubble);
        if (u != null && u.length() > 0) {
            return u;
        }
        return playingUrl;
    }

    /**
     * her_tts：先停旧的再放新的。
     * 关掉自动播报 / 正在录音时都不播（文字照常显示），但角标照挂 —— 手动点还能听。
     *
     * 先把 mp3 下到本地再交给 MediaPlayer：MediaPlayer 的流播用的是它自己的
     * 网络栈，不认我们"按证书 SAN 核对"的那套（我们连 IP、证书签的是域名），
     * 流播很容易直接失败。走同一条已验证可用的下载通道更稳。
     *
     * 播放路由这一版改了（见 AudioRouter 头注释）：mode 和 stream 由同一个开关推导，
     * 播放器只拿 AudioRouter.streamType()，不再自己挑、不再"换流重试"。
     *
     * 音量为 0 时不拦着播放（人可能正在调音量），但状态行要说清楚，日志要留证据：
     * "有声但听不到"和"根本没播"是两种完全不同的故障，不能混着猜。
     */
    private void handleTts(String url, boolean fromVoice, boolean manual) {
        handleTts(url, "", fromVoice, manual);
    }

    /**
     * @param text her_tts 带下来的那句话（新桥）。非空 = 这一条消息的文字和语音一起到，
     *             直接在**同一条气泡**里画成"上文字、下语音条"；空 = 只有语音条。
     *             手动重播时传空串（气泡早就画好了）。
     */
    private void handleTts(String url, String text, boolean fromVoice, boolean manual) {
        if (state != STATE_MEET) {
            return;
        }
        String u = resolveVoiceUrl(url);
        if (u.length() == 0) {
            return;
        }

        // 语音条先挂：这条到底有没有语音，跟"要不要播"是两件事。
        if (!manual) {
            String t = text == null ? "" : text.trim();
            if (t.length() > 0) {
                // 新桥：文字 + 语音一起到 —— 一条气泡，绝不 her_say / her_tts 各画一条。
                //
                // 先把这个"还没认领的语音"作废：它是上一条事件的，不能趁这次建气泡
                // 被 attachPendingVoice() 顺手挂上（那样会挂错 url，且新 url 反而挂不上）。
                pendingVoiceUrl = null;
                FrameLayout b = null;
                boolean duplicate = false;
                VoiceNote last = noteOf(lastHerBubble);
                long ago = SystemClock.elapsedRealtime() - lastHerAt;
                boolean fresh = ago >= 0 && ago < VOICE_PAIR_WINDOW_MS;
                if (last != null && lastHerBubble.getParent() != null && t.equals(last.text)) {
                    boolean empty = last.ttsUrl == null || last.ttsUrl.length() == 0;
                    if (empty && (fresh || last.expectVoice)) {
                        b = lastHerBubble;   // 字幕先到：就是这一条，补上语音即可
                    } else if (!empty && fresh) {
                        duplicate = true;    // 桥重发/回放：同文同语音已经画过一条了
                    }
                }
                if (!duplicate) {
                    if (b == null) {
                        b = addHerBubble(t, fromVoice);
                    }
                    if (b != null) {
                        VoiceNote n = noteOf(b);
                        attachVoice(b, u);
                        if (n != null) {
                            n.fromTts = true;
                        }
                    }
                } else {
                    MeetLog.i("tts", "重复的 her_tts（同文同语音），不再画第二条");
                }
            } else {
                // 旧桥/只有语音：能配给最近那条就配，配不上就当场建一条"只有语音条"的
                if (!pairVoice(u)) {
                    pendingVoiceUrl = null;   // 已经用掉了，别再挂到下一句上
                    FrameLayout b = addHerVoiceOnlyBubble();
                    if (b != null) {
                        attachVoice(b, u);
                    }
                }
            }
        }

        if (!manual && !autoPlay) {
            MeetLog.i("tts", "skip: 自动播报已关 url=" + u);
            return;
        }
        if (!manual && recActive) {
            MeetLog.i("tts", "skip: 正在录音 url=" + u);
            return;   // 录音期间播出来会被自己录进去
        }
        // 补充 B：**不打断**。正在放另一条时来新语音，当前这条继续播完，
        // 新的只标"未播放 + 未读"，等她自己点（点它才走 manual 路径，先停再播）。
        if (!manual && ttsActive) {
            markVoiceUnread(findVoiceBubble(u));
            MeetLog.i("tts", "正在播另一条，不打断；新的标未播放 url=" + u);
            return;
        }
        // 补充 B：正在打字（输入框有焦点或者已经有字）也不自动播 ——
        // 一句话念到一半被按键盘打断，比不播更烦。
        if (!manual && typingNow()) {
            markVoiceUnread(findVoiceBubble(u));
            MeetLog.i("tts", "正在打字，不自动播；标未播放 url=" + u);
            return;
        }

        MeetLog.i("tts", "event fromVoice=" + fromVoice + " manual=" + manual + " url=" + u);
        playingUrl = u;

        // 上一条的"播放中"先熄掉（新的一条永远优先）
        setVoicePlaying(playingBubble, false);
        ttsReqBubble = findVoiceBubble(u);
        setVoicePlaying(ttsReqBubble, true);

        // 新的一条永远优先：旧的立刻停
        if (player != null) {
            player.stop();
        }
        ttsActive = false;
        volZero = false;
        renderStatus();

        final String target = u;
        final int myReq = ++ttsReq;
        ttsExec.execute(new Runnable() {
            @Override
            public void run() {
                File f = null;
                String why = "";
                try {
                    f = net.downloadAudio(target, getCacheDir());
                } catch (Throwable t) {
                    why = String.valueOf(t);
                    f = null;
                }
                final File ff = f;
                final String fwhy = why;
                if (ff != null) {
                    MeetLog.i("tts", "downloaded bytes=" + ff.length() + " url=" + target);
                } else {
                    MeetLog.i("tts", "download failed: " + fwhy + " url=" + target);
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (myReq != ttsReq || state != STATE_MEET) {
                            // 已经被更新的一句顶掉 / 已经离开见面页：删掉，别播
                            if (ff != null) {
                                ff.delete();
                            }
                            setVoicePlaying(ttsReqBubble, false);
                            MeetLog.i("tts", "dropped (stale or left page) url=" + target);
                            return;
                        }
                        if (ff == null) {
                            // 下载失败：静默降级，文字那条照常显示。
                            // 但这次会话得结算掉，否则通话通道会一直被占着。
                            setVoicePlaying(ttsReqBubble, false);
                            if (audio != null) {
                                audio.endSession();
                            }
                            return;
                        }
                        // ---- 路由：mode 与流配对，音量先查
                        if (audio != null) {
                            audio.beginSession();
                        }
                        int vol = audio == null ? -1 : audio.volume();
                        int vmax = audio == null ? -1 : audio.volumeMax();
                        MeetLog.i("tts", "route mode=" + (audio == null ? -1 : audio.mode())
                                + " stream=" + (audio == null ? -1 : audio.streamType())
                                + " speaker=" + (audio == null || audio.isSpeaker())
                                + " vol=" + vol + "/" + vmax);
                        if (vol == 0) {
                            volZero = true;
                            MeetLog.i("tts", "volume is 0 —— 放得出来也听不到");
                            renderStatus();
                        }
                        player.play(ff, audio == null ? AudioManager.STREAM_MUSIC : audio.streamType(), target);
                    }
                });
            }
        });
    }

    private void stopVoice() {
        if (player != null) {
            player.stop();
        }
        volZero = false;
        playingUrl = null;
        setVoicePlaying(playingBubble, false);
        setVoicePlaying(ttsReqBubble, false);
        if (ttsActive) {
            ttsActive = false;
            if (audio != null) {
                audio.endSession();
            }
        }
        renderStatus();
    }

    private String resolveVoiceUrl(String url) {
        if (url == null) {
            return "";
        }
        String u = url.trim();
        if (u.length() == 0) {
            return "";
        }
        if (u.startsWith("http://") || u.startsWith("https://")) {
            return u;
        }
        if (u.startsWith("/")) {
            String base = Settings.base();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + u;
        }
        return u;
    }

    private void toggleSpeaker() {
        if (audio == null) {
            return;
        }
        final boolean toSpeaker = !audio.isSpeaker();
        // 正在放的时候切路由，只是改 mode 不改流 = 又回到"会静音"的混搭组合。
        // 所以先记下这条，切完按新配对重播（从头念一遍，比哑着强）。
        // 取的是"正在放的那条气泡自己的 url"；气泡已经被清掉（理论上不会）才退回 playingUrl。
        final String replay = ttsActive ? playingVoiceUrl() : null;
        if (!audio.setSpeaker(toSpeaker)) {
            toast("这台设备不支持切换音频通道");
            return;
        }
        Settings.setSpeaker(toSpeaker);
        updateSpeakerIcon();
        renderOutValue();
        toast(toSpeaker ? "已切到扬声器" : "已切到听筒");
        if (replay != null && replay.length() > 0) {
            handleTts(replay, true, true);
        }
    }

    private void updateSpeakerIcon() {
        if (speakerBtn == null || audio == null) {
            return;
        }
        boolean sp = audio.isSpeaker();
        speakerBtn.setGlyph(sp ? UiKit.Glyph.SPEAKER : UiKit.Glyph.EARPIECE);
        // 听筒态除了图案多一道斜线，整枚也压暗一档——两种状态都得一眼看出来
        speakerBtn.setStyle(0x1FFFFFFF, sp ? C_TEXT : 0xFFC3D2E2);
    }

    private void toggleAutoPlay() {
        autoPlay = !autoPlay;
        Settings.setAutoPlay(autoPlay);
        if (autoPlay) {
            toast("已开启自动播报");
            setHerStatus("已开启自动播报");
        } else {
            stopVoice();   // 立刻停，别让人以为开关没反应
            toast("已关闭自动播报");
            setHerStatus("已关闭自动播报");
        }
        // 4 秒后回到常态；用 hintTimeout 不动"她在想…"的计时
        ui.removeCallbacks(hintTimeout);
        ui.postDelayed(hintTimeout, 4000);
    }

    /**
     * 收掉一切正在用的音频：录音、播放、通话通道。
     * 结束见面、切后台、Activity 销毁都必须走这里 —— 尤其是 audio.restore()，
     * 不然 MODE_IN_COMMUNICATION 会把通话通道一直占着，别的 App 出不了声。
     */
    private void teardownAudio() {
        recActive = false;
        recCancelArmed = false;
        ttsReq++;   // 还在下载的那条作废，别在离开之后突然出声
        if (recorder != null && recorder.isRecording()) {
            recorder.cancel();
        }
        if (player != null) {
            player.stop();
        }
        ttsActive = false;
        volZero = false;
        playingUrl = null;
        if (audio != null) {
            audio.restore();
        }
        resetMicLook();
        renderStatus();
    }

    /**
     * 清掉上一次见面残留的 tts-*.mp3。
     * 正常路径下播完就删，但进程被杀时来不及删，久了会在缓存里堆垃圾。
     */
    private void cleanTtsCache() {
        try {
            File[] fs = getCacheDir().listFiles();
            if (fs == null) {
                return;
            }
            for (File f : fs) {
                if (f != null && f.getName().startsWith("tts-") && f.length() > 0) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            View f = getCurrentFocus();
            if (imm != null && f != null) {
                imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
            }
            if (f != null) {
                f.clearFocus();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---- 「推给她」
    //
    // 单击 = 推一张高清（takePicture → 长边 1280 / q80 → mode:"detail" + push:true）
    // 长按 = 推一段（连拍 1.5–8 秒 → 拼图 → mode:"motion" + push:true）
    //
    // 两条路都必须走 capture* 那套已有逻辑（拍照转正、宫格取帧、两种版式都在里面），
    // 这里只做三件事：判"现在能不能推"、把按钮置成忙、把结果写回状态行。
    // push 标记沿参数往下传（不是一个全局开关）—— 免得她刚好在这时候要一张图，
    // 那张也被标成"他主动推的"。

    /** 单击：推一张。 */
    private void pushOnce() {
        if (state != STATE_MEET || pushBusy) {
            return;
        }
        if (offline || camera == null) {
            setHerStatus("没推出去", C_ERR);
            return;
        }
        if (sheetRunning || sheetBusy) {
            // 正在给她拍一段：这时候插一张会跟宫格抢帧池，等这一轮收尾
            flashStatus("稍等一下，正在拍");
            return;
        }
        MeetLog.i("push", "单击：推一张");
        beginPush("正在推给她…");
        captureAndSend(true);
    }

    /** 长按：推一段（复用 motion 那套抓帧/拼图）。 */
    private void pushClip() {
        if (state != STATE_MEET || pushBusy) {
            return;
        }
        if (offline || camera == null) {
            setHerStatus("没推出去", C_ERR);
            return;
        }
        if (sheetRunning || sheetBusy) {
            flashStatus("稍等一下，正在拍");
            return;
        }
        MeetLog.i("push", "长按：推一段");
        beginPush("正在拍一段…");
        startMotionCapture("motion", true);
    }

    private void beginPush(String status) {
        pushBusy = true;
        if (pushBtn != null) {
            pushBtn.setBusy(true);
        }
        setHerStatus(status, C_ACCENT);
        ui.removeCallbacks(pushWatchdog);
        ui.postDelayed(pushWatchdog, 25000);
    }

    /** 推结束（成功/失败都走这里）：收按钮、清标记、写状态行。 */
    private void finishPush(boolean ok) {
        pushBusy = false;
        motionPush = false;
        ui.removeCallbacks(pushWatchdog);
        if (pushBtn != null) {
            pushBtn.setBusy(false);
        }
        if (state != STATE_MEET) {
            return;
        }
        // 这里不判"是不是已经收过"：watchdog 先按失败收尾、上传随后才成功的情况
        // 真的会发生，那时应该把状态改成"已经推给她了"—— 以最后一次结果为准。
        MeetLog.i("push", ok ? "推成功" : "推失败");
        setHerStatus(ok ? "已经推给她了" : "没推出去", ok ? C_OK : C_ERR);
        // 5 秒后回到常态；用 hintTimeout 不动"她在想…"的计时
        ui.removeCallbacks(hintTimeout);
        ui.postDelayed(hintTimeout, 5000);
    }

    /** 收掉推的一切状态（结束见面 / 页面销毁）：按钮不能留着转圈。 */
    private void resetPush() {
        pushBusy = false;
        motionPush = false;
        ui.removeCallbacks(pushWatchdog);
        if (pushBtn != null) {
            pushBtn.setBusy(false);
        }
    }

    /** 一句短提示，自己会收（不占用 herStatus 的长期语义）。 */
    private void flashStatus(String s) {
        setHerStatus(s, C_WARN);
        ui.removeCallbacks(hintTimeout);
        ui.postDelayed(hintTimeout, 2500);
    }

    private void captureAndSend() {
        captureAndSend(false);
    }

    /**
     * 拍一张高清（长边 1280 / q80，转正由 CameraController 做）并上传。
     *
     * @param push true = 用户按了「推给她」：上传带 push:true，失败重试一次，
     *             结果写"已经推给她了 / 没推出去"。false = 她要看：老行为不变。
     */
    private void captureAndSend(final boolean push) {
        if (camera == null) {
            if (push) {
                finishPush(false);
            } else {
                setHerStatus("已连接");
            }
            return;
        }
        camera.takeJpeg(new CameraController.JpegCallback() {
            @Override
            public void onJpeg(final byte[] jpeg) {
                if (state != STATE_MEET) {
                    if (push) {
                        finishPush(false);
                    }
                    return;
                }
                if (jpeg == null || jpeg.length == 0) {
                    // 相机没开好、也没有上一张：这一眼跳过，不崩
                    if (push) {
                        finishPush(false);
                    } else {
                        setHerStatus("已连接");
                    }
                    return;
                }
                control.execute(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = false;
                        try {
                            net.postFrame(jpeg, "detail", push);
                            ok = true;
                        } catch (Throwable t) {
                            checkStale(t);
                        }
                        if (!ok && push) {
                            // 推是用户明确的动作，值得再试一次（她那边正等着看）
                            try {
                                net.postFrame(jpeg, "detail", true);
                                ok = true;
                            } catch (Throwable t) {
                                checkStale(t);
                            }
                        }
                        final boolean sent = ok;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (push) {
                                    finishPush(sent);
                                    return;
                                }
                                if (state == STATE_MEET && "她在看…".equals(herStatus)) {
                                    setHerStatus("已连接");
                                }
                            }
                        });
                    }
                });
            }
        });
    }

    // ---- 宫格：她在看"动的东西"
    //
    // capture 带 mode=motion（或 auto / 空，由这边自己判断）时：
    //   SheetGrabber 从预览流抓 1.5–8 秒 → 打分选帧 → 拼图 → 上传 mode:"motion"。
    // 单张 detail 那条路一行没动（takePicture → 长边 1280 → mode:"detail"）。
    //
    // 为什么采集期间还要"互斥"：帧池是复用的（8 秒约 22 张 640×480，占 6.7MB）。
    // 拼图还没读完就又开一轮，池会被覆盖，拼出来就是花的。所以拼图+上传算"忙"，
    // 这期间的 capture 直接给她一张单张 —— 她等不了就先用单张顶着。

    /** 预览帧入口（相机线程）：只转交，不碰 UI。 */
    private final PreviewFrames.MotionSink motionSink = new PreviewFrames.MotionSink() {
        @Override
        public void onMotion(byte[] small, int sw, int sh, byte[] big, int bw, int bh, long tsMs) {
            SheetGrabber g = sheet;
            if (g != null && sheetRunning) {
                g.feed(small, big, tsMs);
            }
        }
    };

    private void startMotionCapture(String mode) {
        startMotionCapture(mode, false);
    }

    /**
     * @param push true = 用户长按「推给她」发起：上传带 push:true，收尾时写推送状态。
     *             她主动要的那条路（capture 事件）永远 false。
     */
    private void startMotionCapture(String mode, final boolean push) {
        if (state != STATE_MEET || camera == null) {
            captureAndSend(push);
            return;
        }
        if (sheetRunning || sheetBusy) {
            // 正在采集 / 正在拼图：这次先给单张，别让她干等
            MeetLog.i("sheet", "上一轮还没收尾，这次走单张");
            captureAndSend(push);
            return;
        }
        initFrameTap();
        if (sheet == null) {
            sheet = new SheetGrabber();
        }
        motionPush = push;
        sheetRunning = true;
        motionOn = true;
        if (frames != null) {
            frames.setMotionSink(motionSink);
            frames.setMotionOn(true);
        }
        syncFrameTap();
        MeetLog.i("sheet", "capture mode=" + (mode == null || mode.length() == 0 ? "auto" : mode)
                + "，开始抓帧"
                + (camera == null ? "" : "（" + (camera.isFront() ? "前置" : "后置")
                + " rot=" + camera.frameRotation() + "）"));

        if (sheetWatchdog == null) {
            sheetWatchdog = new Runnable() {
                @Override
                public void run() {
                    if (!sheetRunning) {
                        return;
                    }
                    // 9 秒还没结果（一帧都没来 / ROM 不给帧）：退回单张，别让她等
                    MeetLog.i("sheet", "9 秒没有结果，退回单张");
                    boolean p = motionPush;
                    stopMotionCapture();
                    captureAndSend(p);   // 推的那一轮：单张也算推到了
                }
            };
        }
        ui.removeCallbacks(sheetWatchdog);
        ui.postDelayed(sheetWatchdog, 9000);

        sheet.start(8000, new SheetGrabber.Listener() {
            @Override
            public void onDone(java.util.List<SheetGrabber.Frame> list, final int layout) {
                finishMotion(list, layout);   // 这个回调在相机线程
            }
        });

        // 先把"刚才那 6 秒"喂进去：她要的往往是刚发生的事，
        // 从收到请求才开始抓，抓到的全是之后的反应。
        seedFromRolling();
    }

    /** 把环形缓冲里的帧按时间顺序喂给拼图器（相机线程/UI 线程都安全：feed 内部有锁）。 */
    private void seedFromRolling() {
        RollingFrames rf = rolling;
        SheetGrabber g = sheet;
        if (rf == null || g == null || !rollingOn) {
            return;
        }
        java.util.List<RollingFrames.Frame> pre = rf.snapshot();
        if (pre.size() < 2) {
            return;
        }
        long spanMs = pre.get(pre.size() - 1).ts - pre.get(0).ts;
        for (int i = 0; i < pre.size(); i++) {
            RollingFrames.Frame f = pre.get(i);
            g.feed(f.small, f.big, f.ts);
        }
        MeetLog.i("roll", "预卷 " + pre.size() + " 帧 / " + spanMs + "ms 喂进拼图");
    }

    /** 采集结束（相机线程）→ 回 UI 线程收尾。 */
    private void finishMotion(final java.util.List<SheetGrabber.Frame> list, final int layout) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                ui.removeCallbacks(sheetWatchdog);
                if (!sheetRunning) {
                    return;   // 已经被 stop（结束见面 / 兜底）处理过
                }
                sheetRunning = false;
                motionOn = false;
                if (frames != null) {
                    frames.setMotionOn(false);
                }
                syncFrameTap();
                if (state != STATE_MEET) {
                    return;
                }
                // 宫格至少要 4 张才有"过程"的意思（她看 2 张和看 1 张区别不大）；
                // 纵排 3 张本身就是 3 帧的版式，2 张也认。
                int need = layout == SheetGrabber.COLUMN_3 ? 2 : 4;
                boolean push = motionPush;
                if (list == null || list.size() < need) {
                    MeetLog.i("sheet", "只选到 " + (list == null ? 0 : list.size())
                            + " 帧，退化成单张");
                    captureAndSend(push);
                    return;
                }
                composeAndSend(list, layout, push);
            }
        });
    }

    /** 后台拼图 → 上传（失败重试一次 → 静默）。全程不碰 UI 线程。 */
    private void composeAndSend(final java.util.List<SheetGrabber.Frame> list, final int layout,
                                final boolean push) {
        final ExecutorService ex = sheetExec;
        if (ex == null) {
            captureAndSend(push);
            return;
        }
        sheetBusy = true;
        ex.execute(new Runnable() {
            @Override
            public void run() {
                byte[] jpeg = null;
                try {
                    jpeg = SheetComposer.compose(list, layout);
                } catch (Throwable t) {
                    jpeg = null;
                }
                if (jpeg == null) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            sheetBusy = false;
                            if (state == STATE_MEET) {
                                captureAndSend(push);
                            }
                        }
                    });
                    return;
                }
                final byte[] out = jpeg;
                // 上传走 control（和单张同一条队列）：不跟事件轮询抢线程
                control.execute(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok;
                        try {
                            net.postFrame(out, "motion", push);
                            ok = true;
                        } catch (Throwable t) {
                            checkStale(t);
                            ok = false;
                        }
                        if (!ok) {
                            try {
                                net.postFrame(out, "motion", push);
                                ok = true;
                            } catch (Throwable t) {
                                checkStale(t);
                                ok = false;
                            }
                        }
                        final boolean sent = ok;
                        if (!ok) {
                            MeetLog.i("sheet", (push ? "推送宫格" : "宫格")
                                    + "上传两次都失败，静默放弃（她那边会等到超时）");
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                sheetBusy = false;
                                if (push) {
                                    finishPush(sent);
                                    return;
                                }
                                if (state == STATE_MEET && "她在看…".equals(herStatus)) {
                                    setHerStatus("已连接");
                                }
                            }
                        });
                    }
                });
            }
        });
    }

    /** 结束采集（不动正在跑的拼图线程，它自己会收尾）。 */
    private void stopMotionCapture() {
        if (!sheetRunning && !sheetBusy) {
            return;
        }
        sheetRunning = false;
        sheetBusy = false;
        motionOn = false;
        if (sheet != null) {
            sheet.stop();
        }
        if (frames != null) {
            frames.setMotionOn(false);
        }
        if (sheetWatchdog != null) {
            ui.removeCallbacks(sheetWatchdog);
        }
        syncFrameTap();
    }

    private void endMeet(boolean notifyServer) {
        if (state != STATE_MEET) {
            return;
        }
        final boolean doLeave = joined && notifyServer;
        state = STATE_END;
        joined = false;
        rejoining = false;
        ui.removeCallbacks(rejoinRetry);
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(thinkTimeout);
        ui.removeCallbacks(hintTimeout);
        stopHeartbeat();
        stopLoop();
        stopMotionCapture();
        stopRolling();   // 结束见面：那 6 秒一起清掉，不留痕迹
        resetPush();
        // 录音 / 播放 / 通话通道一并收掉：结束见面后不能还占着音频通道
        teardownAudio();
        if (camera != null) {
            camera.release();
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (camView != null) {
            // 藏掉预览面（TextureView 隐藏时会销毁 SurfaceTexture，相机随之释放）
            camView.setVisibility(View.GONE);
        }
        showPage(pageEnd);

        if (doLeave) {
            control.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        // leave 带着 sessionId（头 + body）：服务端据此判断"要关的是不是当前会话"，
                        // 旧页面退出时不会把刚建立的新会话关掉。
                        MeetLog.i("leave", "结束见面，发 leave（sessionId=" + Settings.session() + "）");
                        net.leave("");
                    } catch (Throwable t) {
                        MeetLog.i("leave", "leave 失败（她那边会按心跳超时判掉）：" + t);
                    }
                    // 会话已经结束（或者服务端本来就不认了）：把 id 清掉，
                    // 免得下一次启动还带着一个死 id 发请求。
                    Settings.clearSession();
                }
            });
        }
    }

    private void postPaused(final boolean paused) {
        if (offline) {
            return;
        }
        control.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    net.paused(paused);
                } catch (Throwable t) {
                    checkStale(t);
                }
            }
        });
    }

    // ------------------------------------------------------------ 事件

    private void handleEvent(String type, JSONObject ev) {
        if ("her_say".equals(type)) {
            if (ev != null) {
                // 语音条的转写文字也只当字幕：这里没有任何"再播一次"的动作。
                // 先问一句"这条是不是已经被 her_tts 画过了/该补进语音气泡" —— 是就不另起一条。
                String t = ev.optString("text", "");
                boolean fv = ev.optBoolean("fromVoice", false);
                if (!absorbHerSay(t, fv)) {
                    addHerBubble(t, fv);
                }
            }
            ui.removeCallbacks(thinkTimeout);
            setHerStatus("已连接");
        } else if ("capture".equals(type)) {
            setHerStatus("她在看…", C_ACCENT);
            String mode = ev == null ? "" : ev.optString("mode", "");
            if ("detail".equals(mode)) {
                captureAndSend();
            } else {
                startMotionCapture(mode);   // motion / auto / 空：先抓一段再说
            }
        } else if ("her_tts".equals(type)) {
            // 她的语音：fromVoice=true 是她本人在 QQ 发的语音条（真声），
            // 没有这个字段是桥合成的。两种都当同一件事处理，只是日志里分开记。
            //
            // 新桥在这条事件里带 text（这句话本身）：文字和语音条画进**同一条气泡**，
            // 随后到的那条 her_say 会被 absorbHerSay() 吞掉，所以屏幕上只有一条。
            boolean fromVoice = ev != null && ev.optBoolean("fromVoice", false);
            String url = ev == null ? "" : ev.optString("url", "");
            String text = ev == null ? "" : ev.optString("text", "");
            handleTts(url, text, fromVoice, false);
        } else if ("end".equals(type)) {
            endMeet(false);
        }
        // paused_ack：只是服务端回执，不用处理
    }

    // ------------------------------------------------------------ 小工具

    private void setHerStatus(String s) {
        setHerStatus(s, C_DIM);
    }

    /** 带色调的状态：状态行必须"颜色 + 文字"两维都能区分，只改字是不够的。 */
    private void setHerStatus(String s, int tone) {
        herStatus = s;
        herTone = tone;
        renderStatus();
    }

    private void renderStatus() {
        if (statusTv == null) {
            return;
        }
        String s;
        int tone;
        if (recActive) {
            // 录音时状态行归录音独占：这是"正在发生"的事，不能被别的话盖掉
            // 红字 + 麦克风变红放大；上滑到取消线转黄并换文案 —— 两个维度同时变
            if (recCancelArmed) {
                s = "松开取消";
                tone = C_WARN;
            } else {
                s = "正在听…";
                tone = C_REC_TEXT;
            }
        } else if (volZero) {
            // "有声但听不到"和"根本没播"是两种故障，状态行必须分得开
            s = "媒体音量为 0，调大才听得到";
            tone = C_WARN;
        } else if (ttsActive) {
            s = "她在说…";
            tone = C_OK;
        } else if (offline) {
            s = "离线预览，没有连接服务器";
            tone = C_ERR;
        } else if (connState == EventLoop.CONNECTED) {
            s = herStatus;
            tone = herTone;
        } else if (connState == EventLoop.RECONNECTING) {
            s = "正在重连…";
            tone = C_WARN;
        } else {
            s = "连接断开，正在重试…";
            tone = C_ERR;
        }
        statusTv.setText(s);
        statusTv.setTextColor(tone);
        if (statusDot != null) {
            // 点和小字同一个墨色：底下是 0.94 的深色胶囊，所有 tone 都在 5.3:1 以上
            statusDot.setBackground(UiKit.oval(tone));
        }
    }

    private void setDot(int color) {
        if (dot == null) {
            return;
        }
        dot.setBackground(UiKit.oval(color));
    }

    private void updateSendState(boolean enabled) {
        if (sendBtn == null) {
            return;
        }
        sendBtn.setEnabled(enabled);
        sendBtn.setClickable(enabled);
        sendBtn.setAlpha(enabled ? 1f : 0.32f);
    }

    /**
     * 系统提示行：居中小字、无气泡。
     * 用来显示「连上了」「她在看」这类状态，不要用对话气泡——那是"她说的"。
     */
    private void addSysLine(String text) {
        if (bubbleBox == null || text == null) {
            return;
        }
        String t = text.trim();
        if (t.length() == 0) {
            return;
        }
        // 系统行 = 浅色胶囊 + 深字。面板底只有 0.30 的深度，对着白墙时"亮字压亮底"
        // 怎么加阴影都不够，所以给它自带一块载体（白 0.55：白墙 13.9:1、暗处 6.4:1）。
        TextView tv = UiKit.text(this, t, T_CAPTION, C_BUBBLE_TEXT, false);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(3);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLineSpacing(dp(2), 1f);
        tv.setBackground(UiKit.pill(C_SYS_PILL));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(8);
        bubbleBox.addView(tv, lp);
        syncEmptyHint();
        scrollToBottom();
        while (bubbleBox.getChildCount() > BUBBLE_MAX) {
            bubbleBox.removeViewAt(0);
        }
    }

    /**
     * 她说的：一个气泡，两块内容。
     *
     * <pre>
     *   ┌───────────────────────────┐
     *   │ 我今天路过那家花店了          │  ← 文字（字幕）
     *   │ ┌─────────────────────┐   │
     *   │ │ 🔈 0:06   ▁▃▅        │   │  ← 语音条（只有"语音条"的消息才有）
     *   │ └─────────────────────┘   │
     *   └───────────────────────────┘
     * </pre>
     *
     * 上一版是"文字气泡 + 右下角一个小喇叭角标"，读起来像两张东西拼在一起。
     * 这一版把语音条做成气泡内部的第二行：同一个圆角、同一个底色，点气泡任意位置
     * 都能重听 —— 这条消息本来就是"一段语音 + 它的字幕"。
     *
     * her_say 和 her_tts 到达顺序不定，所以气泡先建好、语音条后挂（见 attachVoice）。
     * 没有语音的消息不挂语音条，也不可点（点击无动作，见 installBubbleTap）。
     *
     * 每条气泡一落地就带着自己的 VoiceNote（ttsUrl=null）：
     * "这条有没有语音"只有一个真值来源，就是气泡自己；不存在"最近一条语音"的全局槽。
     * 历史消息（连上之前就存在 / 重连后回放出来的旧气泡）没有 her_tts 来认领，
     * 它们的 ttsUrl 就一直是 null —— 点上去什么都不会发生。
     *
     * @param fromVoice her_say 是否标了"这是一条语音条的字幕"（协议里的 fromVoice）。
     *                  标了的话，late 到的 her_tts 也算它的，不受时间闸限制。
     */
    private FrameLayout addHerBubble(String text, boolean fromVoice) {
        if (bubbleBox == null || text == null) {
            return null;
        }
        String t = text.trim();
        if (t.length() == 0) {
            return null;
        }
        FrameLayout wrap = newHerBubbleShell(fromVoice);
        if (wrap == null) {
            return null;
        }
        VoiceNote note = (VoiceNote) wrap.getTag();
        TextView tv = UiKit.text(this, t, T_BODY, C_BUBBLE_TEXT, false);
        tv.setMaxLines(3);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLineSpacing(dp(4), 1f);
        tv.setMaxWidth(bubbleMaxW());
        note.column.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        note.text = t;
        note.textView = tv;

        mountHerBubble(wrap);
        // 先到的那一半 her_tts：现在补挂（太旧的不认，免得挂到下一句上）
        attachPendingVoice(wrap, fromVoice);
        showBubble(wrap);
        return wrap;
    }

    /**
     * 只有语音条的一条气泡（her_tts 的 text 为空）。
     *
     * 题面：text 为空 → 只显示语音条。这种气泡没有 TextView，后面如果补来同一句的字幕
     * （老桥"先语音、后字幕"的顺序），由 fillVoiceOnlyText() 把文字插到语音条**上面** ——
     * 还是同一条气泡，不会变成"一条文字 + 一条语音"。
     */
    private FrameLayout addHerVoiceOnlyBubble() {
        FrameLayout wrap = newHerBubbleShell(false);
        if (wrap == null) {
            return null;
        }
        VoiceNote n = (VoiceNote) wrap.getTag();
        n.voiceOnly = true;
        n.text = "";
        mountHerBubble(wrap);
        showBubble(wrap);
        return wrap;
    }

    /** 气泡的外壳：竖排容器（底色/圆角/内边距在这）+ FrameLayout + 自己的 VoiceNote + 点击。 */
    private FrameLayout newHerBubbleShell(boolean fromVoice) {
        if (bubbleBox == null) {
            return null;
        }
        // 竖排容器 = 气泡本体（底色、圆角、内边距都在它身上，所以文字和语音条是"同一个气泡"）
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(14), dp(10), dp(14), dp(10));
        column.setBackground(glassBubble());

        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 按下的即时反馈：气泡没有 ripple 资源可用，用一层 8% 黑的前景盖一下
        wrap.setForeground(pressVeil());

        // 每条气泡自己的语音状态。ttsUrl=null = 这条没有语音（历史消息、纯文字消息都是这样）。
        VoiceNote note = new VoiceNote();
        note.column = column;
        note.expectVoice = fromVoice;
        wrap.setTag(note);
        installBubbleTap(wrap);
        return wrap;
    }

    private void mountHerBubble(FrameLayout wrap) {
        // 加这条之前列表在不在底部：在 → 新消息直接出现；不在（在翻历史）→ 只记角标，不跳走
        stickToBottom = isListAtBottom();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        lp.gravity = Gravity.START;
        bubbleBox.addView(wrap, lp);
        lastHerBubble = wrap;    // 后面到的 her_tts 要挂到这条上
        lastHerAt = SystemClock.elapsedRealtime();
        trimBubbles();
        // 收起态：她这条不会让面板展开，只把把手上方的小胶囊亮起来（题面重点）
        onHerMessageArrived();
    }

    private void attachPendingVoice(FrameLayout wrap, boolean fromVoice) {
        if (pendingVoiceUrl == null) {
            return;
        }
        String u = pendingVoiceUrl;
        long age = lastHerAt - pendingVoiceAt;
        pendingVoiceUrl = null;
        if (age >= 0 && (fromVoice || age < VOICE_PAIR_WINDOW_MS)) {
            attachVoice(wrap, u);
            // 极端情况：她的语音已经在放了，字幕才落下来 —— 这时候也要点亮"播放中"，
            // 否则会出现"听着声音、那条却写着未播放"。
            if (u.equals(playingUrl) && ttsActive) {
                setVoicePlaying(wrap, true);
            }
        }
    }

    private void showBubble(FrameLayout wrap) {
        wrap.setAlpha(0f);
        wrap.setTranslationY(dp(8));
        wrap.animate().alpha(1f).translationY(0f).setDuration(190).start();
        if (stickToBottom) {
            // 本来就在底部：新消息直接出现（题面：这种情况不显示角标）
            scrollToBottom();
        } else {
            // 正翻着历史：不把她拽回底部，只在右下角记一笔
            showListBadge();
        }
    }

    /**
     * 把字幕补进"只有语音条"的气泡（插在第 0 个位置 = 语音条上面）。
     * 只补一次；补完 voiceOnly 就置 false，再来的 her_say 一律按新消息处理。
     */
    private boolean fillVoiceOnlyText(FrameLayout wrap, String text, boolean fromVoice) {
        VoiceNote n = noteOf(wrap);
        if (n == null || !n.voiceOnly || n.textView != null) {
            return false;
        }
        String t = text == null ? "" : text.trim();
        if (t.length() == 0) {
            return false;
        }
        TextView tv = UiKit.text(this, t, T_BODY, C_BUBBLE_TEXT, false);
        tv.setMaxLines(3);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLineSpacing(dp(4), 1f);
        tv.setMaxWidth(bubbleMaxW());
        n.column.addView(tv, 0, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        n.textView = tv;
        n.text = t;
        n.voiceOnly = false;
        n.expectVoice = fromVoice;
        return true;
    }

    /**
     * her_say 要不要被"吸收"掉（不另起一条气泡）。三种情况：
     *
     * 1. 这条 her_tts 已经带着同样的文字画过一条了（新桥：一条消息只有一个事件组）→ 跳过；
     * 2. 刚建了一条"只有语音条"的气泡，字幕现在才到（老桥顺序）→ 把文字补进同一条；
     * 3. 其余一律返回 false，交给 addHerBubble 正常画。
     *
     * 时间闸沿用 VOICE_PAIR_WINDOW_MS：隔了很久再来的同文字，可能是她真的又说了一遍，
     * 不能被吞掉。
     */
    private boolean absorbHerSay(String text, boolean fromVoice) {
        if (lastHerBubble == null || lastHerBubble.getParent() == null) {
            return false;
        }
        VoiceNote n = noteOf(lastHerBubble);
        if (n == null) {
            return false;
        }
        String t = text == null ? "" : text.trim();
        if (t.length() == 0) {
            return false;
        }
        long age = SystemClock.elapsedRealtime() - lastHerAt;
        if (age < 0 || age >= VOICE_PAIR_WINDOW_MS) {
            return false;
        }
        if (n.voiceOnly && fillVoiceOnlyText(lastHerBubble, t, fromVoice)) {
            MeetLog.i("tts", "字幕补进语音气泡（不另起一条）");
            return true;
        }
        if (n.fromTts && t.equals(n.text)) {
            n.fromTts = false;   // 同一条只吸收一次，她真的重复说一遍仍然画出来
            MeetLog.i("tts", "her_say 与 her_tts 是同一条，跳过重复气泡");
            return true;
        }
        return false;
    }

    /**
     * 气泡点击 = 重听**这一条自己的**语音。
     *
     * ttsUrl == null（纯文字、历史消息、语音还没落地）→ 什么都不做：
     * 不去猜"最近一条语音是谁的"，也就不会出现"点旧消息却播最新那条"。
     * 没有语音的气泡连 clickable 都不打开（见 attachVoice），点击连涟漪都没有。
     */
    private void installBubbleTap(final FrameLayout wrap) {
        wrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Object t = v.getTag();
                if (!(t instanceof VoiceNote)) {
                    return;
                }
                VoiceNote n = (VoiceNote) t;
                if (n.ttsUrl == null || n.ttsUrl.length() == 0) {
                    // 历史消息 / 纯文字消息走到这里：点它就该什么都不发生
                    MeetLog.i("tts", "点气泡：这条没有自己的语音，忽略");
                    return;
                }
                if (n.playing) {
                    stopVoice();   // 正在放这一条：再点一下就是停
                    return;
                }
                // 手动点：不看自动播报开关，正在录音也照播（这是明确的动作）
                handleTts(n.ttsUrl, true, true);
            }
        });
        // 没挂语音之前不可点也不可聚焦（attachVoice 挂上才打开），
        // 免得 TalkBack 把纯文字气泡念成一个按不动的按钮
        wrap.setClickable(false);
        wrap.setFocusable(false);
    }

    /** 按下变暗的一层前景（10% 黑），没有按压反馈的整条气泡也能"摸得到"。 */
    private Drawable pressVeil() {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setCornerRadius(dp(R_GLASS_BUBBLE));
        normal.setColor(0x00000000);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setShape(GradientDrawable.RECTANGLE);
        pressed.setCornerRadius(dp(R_GLASS_BUBBLE));
        pressed.setColor(0x1A000000);

        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, pressed);
        s.addState(new int[]{}, normal);
        return s;
    }

    /**
     * 给"她说的"气泡挂上语音条：喇叭 + 时长 + 播放中的动点，点整条重播。
     *
     * 挂的是**这条气泡自己的** url（VoiceNote.ttsUrl）：同一条气泡第二次 her_tts 来
     * 既不会长出第二条，也不会把已有的 url 覆盖掉 —— 语音归谁，只有气泡自己说了算。
     */
    private void attachVoice(FrameLayout wrap, String url) {
        if (wrap == null || url == null || url.trim().length() == 0) {
            return;
        }
        String u = url.trim();
        Object tag = wrap.getTag();
        VoiceNote note;
        if (tag instanceof VoiceNote) {
            note = (VoiceNote) tag;
            if (note.ttsUrl != null && note.ttsUrl.length() > 0) {
                MeetLog.i("tts", "气泡已有语音，忽略重复挂载 url=" + u);
                return;
            }
        } else {
            note = new VoiceNote();   // 兜底：正常路径上 addHerBubble 已经建好了
            wrap.setTag(note);
        }
        LinearLayout column = note.column;
        if (column == null) {
            if (wrap.getChildCount() == 0 || !(wrap.getChildAt(0) instanceof LinearLayout)) {
                return;
            }
            column = (LinearLayout) wrap.getChildAt(0);
            note.column = column;
        }
        note.ttsUrl = u;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // 语音条自带 8% 黑：气泡本身就是半透明白，深色墨直接压上去在暗场景只有 6:1，
        // 加这一层是为了让"这是一块可点的东西"有边界（不是靠颜色区分，是形状 + 图标）。
        row.setBackground(UiKit.pill(0x14000000));
        row.setPadding(dp(S1), dp(4), dp(S1), dp(4));
        note.row = row;

        UiKit.Glyph icon = new UiKit.Glyph(this, UiKit.Glyph.SPEAKER);
        icon.setStyle(0, C_VOICE_INK);
        icon.setPressFeedback(false);
        icon.setClickable(false);
        icon.setFocusable(false);
        note.icon = icon;
        row.addView(icon, new LinearLayout.LayoutParams(dp(16), dp(16)));

        TextView label = UiKit.text(this, durText(-1), T_CAPTION, C_VOICE_INK, true);
        label.setSingleLine(true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.leftMargin = dp(6);
        row.addView(label, llp);
        note.label = label;

        // 动点平时不占位、不画：静止态只有「喇叭 + 时长」，一播放才冒出三根跳动的条 ——
        // 状态变化要看得见，而不是一直挂着一个像图标的装饰。
        Bars bars = new Bars(this);
        bars.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(20), dp(12));
        blp.leftMargin = dp(6);
        row.addView(bars, blp);
        note.bars = bars;

        // 未读小点：来的时候没自动播（正在放别的 / 正在打字）就点亮 —— 一行里多 6dp，
        // 不改变语音条的高度，也不碰气泡本身。
        View dot = new View(this);
        dot.setBackground(UiKit.oval(C_ACCENT));
        dot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dlp.leftMargin = dp(6);
        row.addView(dot, dlp);
        note.dot = dot;

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(6);
        column.addView(row, rlp);

        // 有语音了才可点；点击逻辑在 installBubbleTap 里，只认这一条的 ttsUrl
        wrap.setClickable(true);
        wrap.setFocusable(true);
        // 不覆盖整条气泡的 contentDescription：TalkBack 要把字幕读出来，
        // 所以只在语音条这一行上挂说明，它会和字幕一起被念到。
        row.setContentDescription("播放语音");
    }

    /** 取气泡自己的语音状态（不是"她说的"气泡就返回 null）。 */
    private static VoiceNote noteOf(View bubble) {
        Object t = bubble == null ? null : bubble.getTag();
        return t instanceof VoiceNote ? (VoiceNote) t : null;
    }

    /** 气泡里那条语音的 url（这条没有语音就返回 null）。 */
    private static String voiceUrlOf(View bubble) {
        VoiceNote n = noteOf(bubble);
        return n == null ? null : n.ttsUrl;
    }

    /**
     * 气泡最大宽度 = 屏宽 − 左 12 − 右 12 − 8dp 呼吸 = 屏宽 − 32dp（题面第 5 条）。
     * 不按比例算：比例在平板上会留出巨大空白，在小屏上又会顶满。
     */
    private int bubbleMaxW() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return Math.max(dp(120), w - dp(24) - dp(8));
    }

    /** 找到 url 对应的气泡（自动播放时用来点亮"播放中"）。 */
    private FrameLayout findVoiceBubble(String url) {
        if (bubbleBox == null || url == null) {
            return null;
        }
        String u = url.trim();
        for (int i = bubbleBox.getChildCount() - 1; i >= 0; i--) {
            View v = bubbleBox.getChildAt(i);
            if (v == null || !(v.getTag() instanceof VoiceNote)) {
                continue;
            }
            VoiceNote n = (VoiceNote) v.getTag();
            if (u.equals(n.ttsUrl)) {
                return (FrameLayout) v;
            }
        }
        return null;
    }

    /** 点亮 / 熄灭某条气泡的"播放中"状态。传 null = 把当前这条熄掉。 */
    /**
     * 标「未播放 + 未读」：来的时候没自动播（正在放别的 / 正在打字）。
     *
     * 只动这条气泡自己的语音条：标签换「未播放」、点亮 6dp 蓝点、TalkBack 文案改掉。
     * 不碰播放器、不碰别的气泡 —— 正在放的那条必须继续响（补充 B 的核心）。
     */
    private void markVoiceUnread(FrameLayout bubble) {
        VoiceNote n = noteOf(bubble);
        if (n == null || n.row == null || n.ttsUrl == null || n.ttsUrl.length() == 0) {
            return;
        }
        if (n.playing) {
            return;   // 正在播它自己：没有"未读"这回事
        }
        n.unread = true;
        n.label.setText("未播放");
        if (n.dot != null) {
            n.dot.setVisibility(View.VISIBLE);
        }
        n.row.setContentDescription("未播放的语音，点一下播放");
        MeetLog.i("tts", "标记未播放+未读 url=" + n.ttsUrl);
    }

    /** 用户正在打字？（输入框有焦点，或者已经有内容）—— 这时候不自动播她新来的语音。 */
    private boolean typingNow() {
        if (input == null) {
            return false;
        }
        return input.hasFocus() || input.getText().length() > 0;
    }

    private void setVoicePlaying(FrameLayout bubble, boolean playing) {
        if (bubble == null) {
            return;
        }
        Object t = bubble.getTag();
        if (!(t instanceof VoiceNote)) {
            return;
        }
        VoiceNote n = (VoiceNote) t;
        if (n.row == null) {
            return;   // 还没挂上语音条（纯文字 / 历史气泡）：没有可点亮的东西
        }
        if (n.playing == playing) {
            return;
        }
        n.playing = playing;
        if (playing) {
            n.unread = false;   // 开播 = 听过了（补充 B）
        }
        n.row.setBackground(UiKit.pill(playing ? 0x335B9CFF : 0x14000000));
        n.icon.setStyle(0, playing ? C_VOICE_INK_ON : C_VOICE_INK);
        n.label.setText(playing ? "播放中" : (n.unread ? "未播放" : durText(n.durMs)));
        n.bars.setVisibility(playing ? View.VISIBLE : View.GONE);
        n.bars.setActive(playing);
        if (n.dot != null) {
            n.dot.setVisibility(!playing && n.unread ? View.VISIBLE : View.GONE);
        }
        n.row.setContentDescription(!playing && n.unread ? "未播放的语音，点一下播放" : "播放语音");
        if (playing) {
            playingBubble = bubble;
        } else if (playingBubble == bubble) {
            playingBubble = null;
        }
    }

    /** 时长文案：还不知道就是"语音"，知道了是 m:ss。 */
    private static String durText(int durMs) {
        if (durMs <= 0) {
            return "语音";
        }
        int sec = Math.max(1, Math.round(durMs / 1000f));
        return (sec / 60) + ":" + String.format(Locale.US, "%02d", sec % 60);
    }

    /**
     * 一条气泡里的语音状态。每条"她说的"气泡一落地就有自己的一份（挂在 FrameLayout 的 tag 上）——
     * "这条有没有语音（ttsUrl）"和"有没有在放（playing）"都只有一个真值来源，不依赖任何全局变量。
     */
    private static final class VoiceNote {
        /** 这一条气泡自己的语音地址；null = 这条没有语音（纯文字 / 历史消息）。 */
        String ttsUrl;
        /** 这条气泡的文字（用来判断 her_say / her_tts 是不是同一条，见 absorbHerSay）。 */
        String text = "";
        /** 文字控件；"只有语音条"的气泡先为 null，字幕来了再补上。 */
        TextView textView;
        /** 文字是 her_tts 带下来的（新桥）：随后到的那条 her_say 不该再画一条。 */
        boolean fromTts;
        /** 只有语音条、还没有文字（等字幕补进来）。 */
        boolean voiceOnly;
        /** her_say 标了 fromVoice：这条是语音条的字幕，late 到的 her_tts 也算它的。 */
        boolean expectVoice;
        /** 气泡的竖排容器（语音条追加到它里面）。 */
        LinearLayout column;
        int durMs = -1;
        boolean playing;
        /** 这条语音"还没听过"（来的时候在放别的 / 正在打字）：语音条标"未播放"+ 一个小点。 */
        boolean unread;
        LinearLayout row;
        UiKit.Glyph icon;
        TextView label;
        Bars bars;
        /** 未读小点（6dp 蓝点），只在 unread 且没在播时显示。 */
        View dot;
    }

    /**
     * "播放中"的动点：三根竖条按相位起伏。
     *
     * 为什么要自己画：零第三方、也零图片资源；而且它只在播放时转，
     * 停下来立刻 cancel（不在后台空转烧电）。
     * 系统关掉动画（开发者选项 / 无障碍）时就画成静止的三根条，不硬转。
     */
    private static final class Bars extends View {
        private static final int N = 3;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float phase;
        private ValueAnimator anim;
        private boolean active;

        Bars(Context c) {
            super(c);
            p.setStyle(Paint.Style.FILL);
            p.setColor(C_VOICE_INK_ON);
        }

        void setActive(boolean on) {
            if (active == on) {
                return;
            }
            active = on;
            if (on) {
                start();
            } else {
                stop();
            }
            invalidate();
        }

        private void start() {
            if (!motionOk()) {
                return;   // 动画被系统关掉：保持一帧静止的条形，至少还看得出"在放"
            }
            stop();
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(900);
            a.setRepeatCount(ValueAnimator.INFINITE);
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    Object v = va.getAnimatedValue();
                    if (v instanceof Float) {
                        phase = (Float) v;
                        invalidate();
                    }
                }
            });
            anim = a;
            a.start();
        }

        private void stop() {
            ValueAnimator a = anim;
            anim = null;
            if (a != null) {
                a.cancel();
            }
            phase = 0f;
        }

        private static boolean motionOk() {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    return ValueAnimator.areAnimatorsEnabled();
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();   // 气泡被裁掉/页面切走：动画必须停，不能留在那边空转
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float bw = Math.max(1.5f, w / (float) (N * 2 - 1));
            float gap = bw;
            for (int i = 0; i < N; i++) {
                float k = active
                        ? 0.35f + 0.65f * Math.abs((float) Math.sin((phase + i * 0.28f) * Math.PI * 2))
                        : 0.45f;
                float bh = h * k;
                float l = i * (bw + gap);
                float top = (h - bh) / 2f;
                float r = bw / 2f;
                canvas.drawRoundRect(l, top, l + bw, top + bh, r, r, p);
            }
        }
    }

    /**
     * 输入栏的底：两层半透明黑 + 1dp 描边。
     *
     * 为什么是两层：题面要的是"深色 alpha 0.55"。0.55 单独一层时，对着白墙的底是
     * #8C8C8C，白字 4.75:1 刚够、提示文字怎么调都是 3~4:1；再叠一层 0.30 的黑之后
     * 底压到 #505050，白字 8.06:1、提示 5.44:1，两档都稳。对着暗处只会更深，不影响。
     */
    private Drawable inputBack(boolean focused) {
        GradientDrawable body = new GradientDrawable();
        body.setShape(GradientDrawable.RECTANGLE);
        body.setCornerRadius(dp(R_SURF));
        body.setColor(C_INPUT_BAR);
        body.setStroke(dp(1), focused ? C_INPUT_STROKE_ON : C_INPUT_STROKE);

        GradientDrawable inner = new GradientDrawable();
        inner.setShape(GradientDrawable.RECTANGLE);
        inner.setCornerRadius(dp(R_SURF));
        inner.setColor(C_INPUT_INNER);

        return new LayerDrawable(new Drawable[]{inner, body});
    }

    /**
     * 液态玻璃气泡底。
     *
     * 两层 LayerDrawable，她和我完全同一套（只换主体颜色）：
     *   内层 —— 同样圆角的黑，压住透出来的画面（两边都是 0.06）
     *   外层 —— 半透明主体（她白 0.70 / 我蓝 0.62）+ 1dp 白 0.22 描边
     *
     * 上一版气泡是"透着背后的模糊快照"才有的液态感；模糊删掉之后，
     * 气泡背后就是真实画面本身 —— 浓度必须提上来，否则白墙场景下文字没处落脚。
     */
    private Drawable glassBubble() {
        GradientDrawable inner = new GradientDrawable();
        inner.setShape(GradientDrawable.RECTANGLE);
        inner.setCornerRadius(dp(R_GLASS_BUBBLE));
        inner.setColor(C_BUBBLE_INNER);

        GradientDrawable body = new GradientDrawable();
        body.setShape(GradientDrawable.RECTANGLE);
        body.setCornerRadius(dp(R_GLASS_BUBBLE));
        body.setColor(C_BUBBLE_BG);
        body.setStroke(dp(1), C_GLASS_STROKE);

        return new LayerDrawable(new Drawable[]{inner, body});
    }

    private void addBubble(String text, boolean mine) {
        if (bubbleBox == null || text == null) {
            return;
        }
        String t = text.trim();
        if (t.length() == 0) {
            return;
        }
        // 两边都是深字（题面第 4 条）：白玻璃上白字根本读不了
        TextView tv = UiKit.text(this, t, T_BODY, C_BUBBLE_TEXT, false);
        tv.setMaxLines(3);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setLineSpacing(dp(4), 1f);
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
        tv.setBackground(glassBubble());
        tv.setMaxWidth(bubbleMaxW());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        lp.gravity = mine ? Gravity.END : Gravity.START;
        stickToBottom = true;   // 自己发的：一定带回底部（不然看不见自己刚说的话）
        bubbleBox.addView(tv, lp);
        trimBubbles();

        tv.setAlpha(0f);
        tv.setTranslationY(dp(8));
        tv.animate().alpha(1f).translationY(0f).setDuration(190).start();
        scrollToBottom();
    }

    /** 气泡区空/非空 → 切换空状态提示（空着的时候要告诉人下一步做什么）。 */
    private void syncEmptyHint() {
        if (bubbleBox == null || emptyHint == null) {
            return;
        }
        boolean empty = bubbleBox.getChildCount() == 0;
        bubbleBox.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyHint.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    /** 气泡区留最近 BUBBLE_MAX 条：再多就往上滚，最旧的丢掉。 */
    private void trimBubbles() {
        if (bubbleBox == null) {
            return;
        }
        while (bubbleBox.getChildCount() > BUBBLE_MAX) {
            View first = bubbleBox.getChildAt(0);
            if (first == playingBubble) {
                playingBubble = null;   // 正在放的那条被裁掉了：引用不能留着
            }
            if (first == ttsReqBubble) {
                ttsReqBubble = null;
            }
            bubbleBox.removeViewAt(0);
        }
        syncEmptyHint();
    }

    /** 新消息滚到底：气泡区可滚动之后，不滚就会停在上一条。 */
    private void scrollToBottom() {
        if (bubbleScroll == null || bubbleScroll.getVisibility() != View.VISIBLE) {
            return;   // 收起态不滚屏（题面：只做轻提示，不展开不滚屏）
        }
        bubbleScroll.post(new Runnable() {
            @Override
            public void run() {
                bubbleScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
