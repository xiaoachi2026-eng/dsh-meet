package com.dsh.chijian;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 把 {@link SheetGrabber} 选出来的帧拼成一张图（3×3 宫格 / 3 张纵排），编码成 JPEG。
 *
 * <h3>用灰度，不用彩色（这是个取舍，理由写在这里）</h3>
 * 取帧走的是 NV21 的 Y 平面，天然只有亮度。要做彩色得：
 * 1. 在相机线程把 YUV→RGB 转一遍（640×480 每帧约 30 万像素的转换），或者
 * 2. 每帧再拷一份 UV 平面、留到拼图时再转。
 * 前者拖帧率，后者把内存翻一倍（8 秒 22 张，UV 再多 3MB），而她要的是"看清发生了什么"，
 * 颜色不是信息主体。所以选<b>灰度</b>：亮度直接当 RGB 三通道，
 * 和面板背景（也是 Y 平面）视觉统一，成本最低。真机上如果觉得"少了颜色少了点意思"，
 * 再把 Big 帧改成 NV21 全帧即可，这里的接口不用动。
 *
 * <h3>两种版式</h3>
 * <ul>
 *   <li>{@link SheetGrabber#SHEET_9}：3×3，1080 宽级的总图，每格 380×285（内容 376×281），
 *       格间 4px 深色 —— 画面在动、信息多的时候用；</li>
 *   <li>{@link SheetGrabber#COLUMN_3}：3 张纵排，每格 640×480 <b>不放大</b>，
 *       总图 640×1440 —— 时间跨度长（>3 秒）时用，宁可少看几张，也别糊。</li>
 * </ul>
 */
final class SheetComposer {

    /** 宫格背景（格间缝隙也是这个色）。 */
    private static final int C_GAP = 0xFF0B0F14;
    /** 时间戳底：半透明黑。 */
    private static final int C_TS_BG = 0x99000000;
    /** 时间戳字：白。 */
    private static final int C_TS_FG = 0xFFFFFFFF;
    /** 时间戳字号：题面 12px。 */
    private static final float TS_SIZE = 12f;

    private SheetComposer() {
    }

    /**
     * @return JPEG 字节；拿不到（帧为空 / 编码失败）返回 null，上层据此退 detail。
     */
    static byte[] compose(List<SheetGrabber.Frame> frames, int layout) {
        if (frames == null || frames.isEmpty()) {
            return null;
        }
        boolean column = layout == SheetGrabber.COLUMN_3;
        int cols = column ? 1 : 3;
        int rows = 3;
        int cellW = column ? 640 : 380;
        int cellH = column ? 480 : 285;
        int gap = column ? 0 : 4;

        int gridW = cols * cellW;
        int gridH = rows * cellH;
        int slots = cols * rows;

        Bitmap grid = null;
        try {
            grid = Bitmap.createBitmap(gridW, gridH, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return null;
        }
        Canvas c = new Canvas(grid);
        c.drawColor(C_GAP);

        Paint blit = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint tsBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        tsBg.setColor(C_TS_BG);
        tsBg.setStyle(Paint.Style.FILL);
        Paint tsFg = new Paint(Paint.ANTI_ALIAS_FLAG);
        tsFg.setColor(C_TS_FG);
        tsFg.setTextSize(TS_SIZE);
        tsFg.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));

        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
        Rect srcRect = new Rect();
        RectF dstRect = new RectF();
        RectF bgRect = new RectF();

        int count = Math.min(slots, frames.size());
        for (int i = 0; i < count; i++) {
            SheetGrabber.Frame f = frames.get(i);
            int col = i % cols;
            int row = i / cols;
            int x = col * cellW;
            int y = row * cellH;
            // 内容区：宫格给右下留出 4px 缝隙；纵排整格用满（题面：不放大）
            int cw = cellW - gap;
            int ch = cellH - gap;

            Bitmap bmp = toGrayBitmap(f);
            if (bmp != null) {
                srcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
                dstRect.set(x, y, x + cw, y + ch);
                c.drawBitmap(bmp, srcRect, dstRect, blit);
                bmp.recycle();
            }

            // 时间戳：右下角，半透明黑底 + 12px 等宽白字
            String ts = fmt.format(new Date(f.tsMs));
            float tw = tsFg.measureText(ts);
            float th = TS_SIZE;
            float pad = 3f;
            float bx = x + cw - tw - pad * 2f - 3f;
            float by = y + ch - th - pad * 2f - 3f;
            bgRect.set(bx, by, bx + tw + pad * 2f, by + th + pad * 2f);
            c.drawRoundRect(bgRect, 2f, 2f, tsBg);
            c.drawText(ts, bx + pad, by + pad + th - 2f, tsFg);
        }

        int quality = column ? 80 : 75;
        byte[] out = encode(grid, quality, column);
        grid.recycle();
        return out;
    }

    /** 灰度数组 → ARGB Bitmap（亮度当 RGB 三通道）。用完由调用方 recycle。 */
    private static Bitmap toGrayBitmap(SheetGrabber.Frame f) {
        if (f == null || f.y == null || f.w <= 0 || f.h <= 0) {
            return null;
        }
        int n = f.w * f.h;
        if (f.y.length < n) {
            return null;
        }
        int[] px = new int[n];
        for (int i = 0; i < n; i++) {
            int v = f.y[i] & 0xFF;
            px[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(px, f.w, f.h, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            bmp = null;
        }
        return bmp;
    }

    /**
     * 编码 + 控体积。
     * SHEET_9 目标 100–150KB（上限放到 165KB）、COLUMN_3 目标 150–220KB（上限 240KB）；
     * 超了就按 5 递减质量，最低 55 —— 再低画面就出方块了。
     */
    private static byte[] encode(Bitmap bmp, int quality, boolean column) {
        int max = column ? 240 * 1024 : 165 * 1024;
        int q = quality;
        byte[] best = null;
        while (true) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                    Math.max(32768, bmp.getWidth() * bmp.getHeight() / 4));
            boolean ok;
            try {
                ok = bmp.compress(Bitmap.CompressFormat.JPEG, q, bos);
            } catch (Throwable t) {
                ok = false;
            }
            if (!ok) {
                return best;
            }
            best = bos.toByteArray();
            if (best.length <= max || q <= 55) {
                break;
            }
            q -= 5;
        }
        MeetLog.i("sheet", (column ? "column 640x1440" : "sheet 1140x855")
                + " q" + q + " " + (best.length / 1024) + "KB");
        return best;
    }
}
