package com.dsh.chijian;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

/**
 * 纯代码建界面用的小工具：dp、圆角/圆形背景、文本、矢量小图标。
 *
 * 全项目不引用 R.*（构建顺序是 javac 先于 aapt2 link，R.java 还没生成），
 * 所以颜色、圆角、图标全部在这里用代码画。
 */
public final class UiKit {

    private UiKit() {
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    /** 实心圆角矩形。 */
    public static GradientDrawable solid(float radiusPx, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** 带描边的圆角矩形。 */
    public static GradientDrawable stroke(float radiusPx, int fill, int strokeColor, int strokeWidthPx) {
        GradientDrawable d = solid(radiusPx, fill);
        d.setStroke(strokeWidthPx, strokeColor);
        return d;
    }

    /** 顶部到底部的线性渐变（页面背景）。 */
    public static GradientDrawable vertical(int[] colors) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, colors);
        d.setShape(GradientDrawable.RECTANGLE);
        return d;
    }

    /**
     * 胶囊：圆角自动收到高度的半径。
     *
     * 之前各处写 dp(16) / dp(24) 假装是"胶囊"，高度一变就不再是正半圆；
     * 给个足够大的值让 GradientDrawable 自己收到 min(宽,高)/2。
     */
    public static GradientDrawable pill(int color) {
        GradientDrawable d = solid(1000f, color);
        return d;
    }

    /** 圆形。 */
    public static GradientDrawable oval(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    /** 圆角矩形 + 水波纹按压反馈。 */
    public static Drawable rippled(Context c, float radiusPx, int color, int rippleColor) {
        Drawable content = solid(radiusPx, color);
        Drawable mask = solid(radiusPx, Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    /** 圆 + 水波纹按压反馈。 */
    public static Drawable rippledCircle(Context c, int color, int rippleColor) {
        Drawable content = oval(color);
        Drawable mask = oval(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    /**
     * 带热区外扩的 TextView。
     *
     * 胶囊类按钮视觉高度只有 32dp（顶部条 56dp 高，撑不到 48dp 的圆），
     * 但可点区域必须 ≥48dp。getHitRect 只影响触摸分发、不参与测量，
     * 所以视觉尺寸和布局节奏都不动。
     */
    public static class Tap extends TextView {
        private int slop = 0;

        public Tap(Context c) {
            super(c);
        }

        public void setHitSlop(int px) {
            this.slop = px;
        }

        @Override
        public void getHitRect(android.graphics.Rect outRect) {
            super.getHitRect(outRect);
            if (slop > 0) {
                outRect.inset(-slop, -slop);
            }
        }
    }

    public static Tap text(Context c, String s, float sp, int color, boolean medium) {
        Tap tv = new Tap(c);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setIncludeFontPadding(false);
        if (medium) {
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return tv;
    }

    /** 连接状态点。 */
    public static View dot(Context c, int color, float sizeDp) {
        View v = new View(c);
        int s = dp(c, sizeDp);
        v.setBackground(oval(color));
        v.setLayoutParams(new android.widget.FrameLayout.LayoutParams(s, s));
        return v;
    }

    /**
     * 矢量小图标（Canvas 手绘，不依赖任何资源、不依赖字体）。
     *
     * 所有图形都在 24×24 的视口里用描边路径画（线宽 2.04 = 边长的 8.5%，圆头圆角），
     * 再按按钮尺寸等比缩放到中间的 60% —— 40dp 按钮里就是 24dp 的图标。
     *
     * 图形都对着 QQ / 微信里同一个动作的既有认知来，不自创：
     *  相机+环形箭头 = 翻转摄像头、✕ = 关闭、喇叭+两道波 = 外放、
     *  耳朵 = 听筒、纸飞机 = 发送、麦克风 = 按住说话、闪电 = 手电筒、齿轮 = 设置。
     */
    public static class Glyph extends View {

        /** 切前后摄像头：相机机身 + 环形箭头（参照微信视频通话的「翻转」）。 */
        public static final int CAMERA_FLIP = 1;
        /** 结束：✕ */
        public static final int CLOSE = 2;
        /** 发送：纸飞机 */
        public static final int SEND = 3;
        /** 完成：勾 */
        public static final int CHECK = 4;
        /** 按住说话：麦克风 */
        public static final int MIC = 5;
        /** 外放：喇叭 + 两道波纹 */
        public static final int SPEAKER = 6;
        /** 听筒：耳朵（禁止用喇叭打斜线，会被当成静音） */
        public static final int EARPIECE = 7;
        /** 手电筒：闪电 */
        public static final int FLASH = 8;
        /** 设置：齿轮 */
        public static final int GEAR = 9;
        /** 返回：左尖括号 */
        public static final int BACK = 10;
        /** 密码显隐：眼睛（带斜线 = 已隐藏） */
        public static final int EYE = 11;

        /** 24 单位视口 */
        private static final float UNIT = 24f;
        /** 线宽 = 边长的 8.5% */
        private static final float STROKE = UNIT * 0.085f;
        /** 图标占按钮的 60%，四周留白 */
        private static final float FILL_RATIO = 0.60f;

        private int glyph;
        private int tint = Color.WHITE;
        private int discColor = 0;
        private boolean pressFeedback = true;
        private boolean filled;   // 闪电开着时画实心
        private int hitSlop = 0;  // 触摸热区外扩（px）

        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        public Glyph(Context c, int glyph) {
            super(c);
            this.glyph = glyph;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            setClickable(true);
            setFocusable(true);
        }

        /** 圆底 + 图标色。discColor=0 时只画图标。 */
        public void setStyle(int discColor, int tint) {
            this.discColor = discColor;
            this.tint = tint;
            invalidate();
        }

        /** 换图案（扬声器 ⇄ 听筒 同一个按钮两种画法）。 */
        public void setGlyph(int glyph) {
            if (this.glyph != glyph) {
                this.glyph = glyph;
                invalidate();
            }
        }

        /** 实心/描边两种状态（手电筒开着 = 实心）。 */
        public void setFilled(boolean filled) {
            if (this.filled != filled) {
                this.filled = filled;
                invalidate();
            }
        }

        /**
         * 关掉自带的"按下变淡"反馈。
         * 按住说话要自己控制颜色和缩放，系统的 alpha 反馈会和它打架。
         */
        public void setPressFeedback(boolean on) {
            this.pressFeedback = on;
        }

        /**
         * 扩大可点热区，但不改变视觉尺寸和布局。
         *
         * 图标按钮视觉上是 40dp（顶部条里 52→56dp 高，放不下 48dp 的圆），
         * 热区必须 ≥48dp。用 getHitRect 外扩——它只在触摸分发时生效，
         * 不参与测量，所以视觉节奏不动。相邻按钮间距 8dp 时向外各扩 4dp，
         * 正好拼成 48dp 且互不重叠。
         */
        public void setHitSlop(int px) {
            this.hitSlop = px;
        }

        @Override
        public void getHitRect(android.graphics.Rect outRect) {
            super.getHitRect(outRect);
            if (hitSlop > 0) {
                outRect.inset(-hitSlop, -hitSlop);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float s = Math.min(w, h);
            float cx = w / 2f;
            float cy = h / 2f;

            if (discColor != 0) {
                fill.setColor(discColor);
                canvas.drawCircle(cx, cy, s / 2f, fill);
            }

            final float k = s * FILL_RATIO / UNIT;
            canvas.save();
            canvas.translate(cx - UNIT * k / 2f, cy - UNIT * k / 2f);
            canvas.scale(k, k);

            stroke.setColor(tint);
            stroke.setStrokeWidth(STROKE);
            fill.setColor(tint);
            drawGlyph(canvas);

            canvas.restore();
        }

        private void drawGlyph(Canvas canvas) {
            path.reset();
            if (glyph == CAMERA_FLIP) {
                // 机身（含取景凸起）
                rect.set(2.4f, 7.8f, 21.6f, 20.8f);
                path.addRoundRect(rect, 3.0f, 3.0f, Path.Direction.CW);
                path.moveTo(7.6f, 8.0f);
                path.lineTo(9.0f, 5.2f);
                path.lineTo(14.6f, 5.2f);
                path.lineTo(16.0f, 8.0f);
                canvas.drawPath(path, stroke);

                // 环形箭头绕镜头：留出右上缺口，末端实心箭头朝顺时针方向。
                // 弧线加粗到 1.28x、箭头拉到 4.8 单位 —— 72px 下原来那枚 3.4 单位的
                // 箭头会糊成一个点，看不出是"翻转"。
                rect.set(7.4f, 9.6f, 16.6f, 18.8f);
                stroke.setStrokeWidth(STROKE * 1.28f);
                canvas.drawArc(rect, 62f, 246f, false, stroke);
                arrowHead(canvas, 16.30f, 11.30f, 0.44f, 0.90f, 4.8f);
                stroke.setStrokeWidth(STROKE);

            } else if (glyph == CLOSE) {
                path.moveTo(7.4f, 7.4f);
                path.lineTo(16.6f, 16.6f);
                path.moveTo(16.6f, 7.4f);
                path.lineTo(7.4f, 16.6f);
                canvas.drawPath(path, stroke);

            } else if (glyph == SEND) {
                // 纸飞机：斜向上，带一道折痕
                canvas.save();
                canvas.rotate(-16f, 12f, 12f);
                path.moveTo(3.4f, 5.6f);
                path.lineTo(20.8f, 12f);
                path.lineTo(3.4f, 18.4f);
                path.lineTo(8.6f, 12f);
                path.close();
                canvas.drawPath(path, stroke);
                path.reset();
                path.moveTo(8.6f, 12f);
                path.lineTo(20.8f, 12f);
                canvas.drawPath(path, stroke);
                canvas.restore();

            } else if (glyph == CHECK) {
                path.moveTo(6.4f, 12.3f);
                path.lineTo(10.2f, 15.9f);
                path.lineTo(17.6f, 7.6f);
                canvas.drawPath(path, stroke);

            } else if (glyph == MIC) {
                // 话筒头（胶囊）：原来 5 单位宽 / 8.6 高，太矮胖，72px 下像个人形。
                // 收窄到 4.4、拉长到 10，再配下面更开的支架弧，才立得住"麦克风"。
                rect.set(9.8f, 3.8f, 14.2f, 13.8f);
                canvas.drawRoundRect(rect, 2.2f, 2.2f, stroke);
                // 支架弧（下半圆）
                rect.set(7.6f, 8.6f, 16.4f, 17.4f);
                canvas.drawArc(rect, 0f, 180f, false, stroke);
                // 立柱 + 底座
                path.moveTo(12f, 17.4f);
                path.lineTo(12f, 20.2f);
                path.moveTo(9.2f, 20.2f);
                path.lineTo(14.8f, 20.2f);
                canvas.drawPath(path, stroke);

            } else if (glyph == SPEAKER) {
                drawSpeakerBody(canvas);
                rect.set(7.6f, 8.8f, 14.0f, 15.2f);
                canvas.drawArc(rect, -50f, 100f, false, stroke);
                rect.set(5.0f, 6.2f, 16.6f, 17.8f);
                canvas.drawArc(rect, -50f, 100f, false, stroke);

            } else if (glyph == EARPIECE) {
                drawEar(canvas);

            } else if (glyph == FLASH) {
                path.moveTo(13.6f, 3.2f);
                path.lineTo(6.8f, 13.8f);
                path.lineTo(11.4f, 13.8f);
                path.lineTo(10.2f, 20.8f);
                path.lineTo(17.2f, 10.2f);
                path.lineTo(12.6f, 10.2f);
                path.close();
                if (filled) {
                    canvas.drawPath(path, fill);
                } else {
                    canvas.drawPath(path, stroke);
                }

            } else if (glyph == GEAR) {
                // 齿圈 + 八颗齿 + 内孔
                float r = 5.4f;
                rect.set(12f - r, 12f - r, 12f + r, 12f + r);
                canvas.drawArc(rect, 0f, 360f, false, stroke);
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45);
                    float dx = (float) Math.cos(a);
                    float dy = (float) Math.sin(a);
                    path.moveTo(12f + dx * 5.2f, 12f + dy * 5.2f);
                    path.lineTo(12f + dx * 7.3f, 12f + dy * 7.3f);
                }
                canvas.drawPath(path, stroke);
                float ri = 2.3f;
                rect.set(12f - ri, 12f - ri, 12f + ri, 12f + ri);
                canvas.drawArc(rect, 0f, 360f, false, stroke);

            } else if (glyph == BACK) {
                path.moveTo(14.6f, 5.8f);
                path.lineTo(8.4f, 12f);
                path.lineTo(14.6f, 18.2f);
                canvas.drawPath(path, stroke);

            } else if (glyph == EYE) {
                path.moveTo(3.4f, 12f);
                path.cubicTo(7.0f, 7.2f, 17.0f, 7.2f, 20.6f, 12f);
                path.cubicTo(17.0f, 16.8f, 7.0f, 16.8f, 3.4f, 12f);
                path.close();
                canvas.drawPath(path, stroke);
                // 瞳孔：隐藏态（filled）不画 —— 瞳孔 + 眼睑 + 斜线三条线在 72px 下
                // 会糊成一团，删掉瞳孔后"眼睛被划掉"才看得清
                if (!filled) {
                    rect.set(9.9f, 9.9f, 14.1f, 14.1f);
                    canvas.drawArc(rect, 0f, 360f, false, stroke);
                }
                if (filled) {
                    // 已隐藏：一道更长的斜线，走出眼形之外才看得出是"划掉"
                    stroke.setStrokeWidth(STROKE * 1.2f);
                    path.reset();
                    path.moveTo(4.0f, 20.0f);
                    path.lineTo(20.0f, 4.0f);
                    canvas.drawPath(path, stroke);
                    stroke.setStrokeWidth(STROKE);
                }
            }
        }

        /** 喇叭锥体：后腔 + 向右张开的锥面。 */
        private void drawSpeakerBody(Canvas canvas) {
            path.reset();
            path.moveTo(3.2f, 9.8f);
            path.lineTo(6.8f, 9.8f);
            path.lineTo(10.8f, 5.4f);
            path.lineTo(10.8f, 18.6f);
            path.lineTo(6.8f, 14.2f);
            path.lineTo(3.2f, 14.2f);
            path.close();
            canvas.drawPath(path, stroke);
        }

        /**
         * 耳朵。听筒态的专属图形，一眼就不是"静音"。
         *
         * 这一版的关键改动：外轮廓**收口在耳道口**（右下那道缺口），底部有明确的
         * 耳垂鼓包，内弧改成与外壁平行的耳甲腔、不再横插到中间。
         * 之前那版内弧横穿中线，72px 下整个图形读起来是个「?」。
         */
        private void drawEar(Canvas canvas) {
            // 耳朵是这个视口里曲线最密的图形，同线宽下视觉上会比别的图标淡一档，
            // 单独加粗 12% 把视觉重量拉回来
            stroke.setStrokeWidth(STROKE * 1.12f);
            // 外轮廓：耳道口 → 耳垂 → 沿左侧上行 → 过顶 → 右侧下行 → 收回耳道口
            path.reset();
            path.moveTo(15.6f, 13.4f);
            path.cubicTo(15.9f, 16.0f, 14.6f, 18.4f, 12.9f, 19.4f);
            path.cubicTo(10.2f, 20.6f, 7.4f, 17.6f, 7.2f, 13.2f);
            path.cubicTo(7.0f, 8.2f, 10.0f, 4.4f, 13.9f, 4.5f);
            path.cubicTo(17.3f, 4.6f, 18.9f, 7.2f, 18.2f, 10.0f);
            path.cubicTo(17.7f, 12.2f, 15.7f, 12.9f, 15.6f, 13.4f);
            canvas.drawPath(path, stroke);

            // 内耳甲：与外壁平行的短弧（不是横穿中线的那道）
            path.reset();
            path.moveTo(12.2f, 8.4f);
            path.cubicTo(10.4f, 9.0f, 9.6f, 11.2f, 10.6f, 12.9f);
            path.cubicTo(11.2f, 13.8f, 12.0f, 13.9f, 12.2f, 14.6f);
            canvas.drawPath(path, stroke);
            stroke.setStrokeWidth(STROKE);
        }

        /**
         * 在 (x,y) 处朝 (dx,dy) 方向画一个实心箭头。
         * 描边画出来的 V 形在 24 单位视口里会和弧线糊成一团，实心三角才看得见。
         */
        private void arrowHead(Canvas canvas, float x, float y, float dx, float dy, float len) {
            double d = Math.sqrt(dx * dx + dy * dy);
            if (d <= 0.0001) {
                return;
            }
            float ux = (float) (dx / d);
            float uy = (float) (dy / d);
            float bx = x - ux * len;
            float by = y - uy * len;
            float half = len * 0.52f;
            float px = -uy * half;
            float py = ux * half;
            path.reset();
            path.moveTo(x, y);
            path.lineTo(bx + px, by + py);
            path.lineTo(bx - px, by - py);
            path.close();
            canvas.drawPath(path, fill);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!pressFeedback) {
                return super.onTouchEvent(e);
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    setAlpha(0.55f);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_OUTSIDE:
                    animate().alpha(1f).setDuration(120).start();
                    break;
                default:
                    break;
            }
            return super.onTouchEvent(e);
        }
    }
}
