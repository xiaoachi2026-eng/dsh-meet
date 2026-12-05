package com.dsh.chijian;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

/**
 * 「推给她」按钮：一个圆形按钮里两种动作。
 *
 * <pre>
 *   单击（&lt;420ms 抬手）  → 推一张高清（takePicture → 长边 1280 / q80）
 *   长按（≥420ms 不松手） → 推一段（连拍 1.5–8 秒 → 拼图）
 * </pre>
 *
 * 为什么自己处理触摸而不是 setOnClickListener + setOnLongClickListener：
 * 系统的长按单击共存要自己兜时序（长按触发之后 UP 还会再来一次 click），
 * 这里一个 Handler + 一个 longFired 就把两条路分干净了：
 *   DOWN 起 420ms 计时；计时到 → 长按（并吃掉后面的 UP）
 *   UP 时计时还没到 → 单击
 *   MOVE 超过 touched slop → 判定为"这不是按按钮"，两条都不触发
 *
 * 视觉上和麦克风（深色实心）区分开：它是蓝色实心 + 眼睛 —— "让她看一眼"，
 * 不是"说话"。推的过程中外圈转一条弧（{@link Ring}），并忽略一切触摸。
 */
public class PushButton extends FrameLayout {

    /** 两个动作的回调，都在主线程。 */
    public interface Listener {
        void onTap();

        void onLongPress();
    }

    /** 长按判定阈值：比系统的 500ms 稍短 —— 这个按钮的长按是"明确想拍一段"，不用等那么久。 */
    private static final long LONG_PRESS_MS = 420;
    /**
     * 蓝色实心（不透明）：白图标 6.06:1 —— 纯白墙最坏情况也过 AA。
     *
     * 为什么不沿用发送键那个 #2F6FE0：那个是"主操作"，这个必须能一眼认出来是另一件事；
     * 加深一档既保住对比度，又和右端的发送键（有字时才亮）不撞色。
     * 加 alpha 会掉到 3.98:1（白墙），所以这里用实色。
     */
    private static final int C_PUSH_DISC = 0xFF1F5BD0;

    private final UiKit.Glyph glyph;
    private final Ring ring;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int slop;

    private Listener listener;
    private boolean busy;
    private boolean down;
    private boolean longFired;
    private float downY;

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (!down || busy) {
                return;
            }
            longFired = true;
            // 长按已经成立：先把按下的缩回弹回去 —— 之后整个按钮进入"忙"，
            // 忙的时候不要再处理 UP（那一下的收尾会被 busy 分支挡掉），
            // 所以缩放在这里必须自己复位，否则按钮会一直小一圈。
            glyph.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
            // 给一下触感（拿不到也不影响功能）
            try {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {
            }
            Listener l = listener;
            if (l != null) {
                l.onLongPress();
            }
        }
    };

    public PushButton(Context c) {
        super(c);
        setClickable(true);
        setFocusable(true);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();

        glyph = new UiKit.Glyph(c, UiKit.Glyph.EYE);
        glyph.setStyle(C_PUSH_DISC, 0xFFFFFFFF);
        glyph.setPressFeedback(false);   // 按压反馈由这一层统一做（整块一起缩），别叠两层
        glyph.setClickable(false);
        glyph.setFocusable(false);
        addView(glyph, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        ring = new Ring(c);
        ring.setVisibility(GONE);
        addView(ring, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void setPushListener(Listener l) {
        listener = l;
        setContentDescription("推给她：点一下推一张，按住推一段");
    }

    /**
     * 推的过程中：外圈转起来、图标淡下去、不再接触摸。
     * 不 disable 视图本身（disable 会把整个按钮变灰，看起来像"坏了"）。
     */
    public void setBusy(boolean on) {
        if (busy == on) {
            return;
        }
        busy = on;
        glyph.animate().alpha(on ? 0.55f : 1f).setDuration(140).start();
        glyph.setScaleX(1f);
        glyph.setScaleY(1f);
        ring.setActive(on);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (busy) {
            return true;   // 吃掉：不要传给下面的相机预览
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true;
                longFired = false;
                downY = e.getY();
                glyph.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).start();
                ui.removeCallbacks(longPress);
                ui.postDelayed(longPress, LONG_PRESS_MS);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (down && Math.abs(e.getY() - downY) > slop) {
                    // 手指滑走了：取消长按，也不再算单击
                    down = false;
                    longFired = true;
                    ui.removeCallbacks(longPress);
                    glyph.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
                }
                return true;
            case MotionEvent.ACTION_UP:
                ui.removeCallbacks(longPress);
                glyph.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
                boolean tapped = down && !longFired;
                down = false;
                if (tapped) {
                    performClick();   // 无障碍：TalkBack 双击也走这条路
                    Listener l = listener;
                    if (l != null) {
                        l.onTap();
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(longPress);
                down = false;
                glyph.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        ui.removeCallbacks(longPress);
        ring.setActive(false);   // 页面切走：别留一个空转的动画
        super.onDetachedFromWindow();
    }

    /**
     * 转圈的那条弧。自己画：零图片资源，且只在推的时候转（setActive(false) 立刻停）。
     * 系统关掉动画时（开发者选项 / 无障碍）不转，但弧还在 —— 至少看得出"在忙"。
     */
    private static final class Ring extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private ValueAnimator anim;
        private float phase;
        private boolean active;

        Ring(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(UiKit.dp(c, 2));
            p.setColor(0xFFFFFFFF);
        }

        void setActive(boolean on) {
            if (active == on) {
                return;
            }
            active = on;
            setVisibility(on ? VISIBLE : GONE);
            if (on) {
                start();
            } else {
                stop();
            }
            invalidate();
        }

        private void start() {
            if (!animatorsOk()) {
                return;
            }
            stop();
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(800);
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

        private static boolean animatorsOk() {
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
            stop();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float inset = UiKit.dp(getContext(), 3);
            oval.set(inset, inset, w - inset, h - inset);
            // 起点固定、长度 100°：转起来一小段在跑，像"正在上传"，不是"进度 0%"
            canvas.drawArc(oval, -90f + phase * 360f, 100f, false, p);
        }
    }
}
