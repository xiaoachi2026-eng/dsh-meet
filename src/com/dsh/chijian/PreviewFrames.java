package com.dsh.chijian;

/**
 * 预览帧 → 宫格帧（九宫格唯一的取帧旁路）。
 *
 * <h3>这一版删掉了"模糊背景"那条分支</h3>
 * v0.7 之前这里还兼着"给聊天区做模糊底图"：每 8 帧抽一张 68×120 灰度，交给
 * UI 线程合成 Bitmap。那条链路每 250ms 在 UI 线程上走一遍，滑动消息时掉帧；
 * 而且面板一删，它连用途都没有了。现在这里只剩 {@link MotionSink} 一条出口：
 * 采集期间每 120ms 出两张灰度图（160×120 打分、每第 3 帧 640×480 拼图），
 * 采集一结束上层就把相机回调整个摘掉（{@code setYTap(null)}）。
 *
 * <h3>为什么只读 Y 平面</h3>
 * Camera1 吐出来的是 NV21：前 width*height 字节就是亮度，后面才是 UV。
 * 打分要的是"变化量 / 清晰度"，拼图要的是"看清发生了什么" —— 都用不着颜色，
 * 省掉一次 YUV→RGB 的转换，也就不用给每帧分配 RGB 缓冲。
 *
 * <h3>最容易错的地方：行 stride</h3>
 * 帧是按 <b>stride</b> 分行存的，不是按 width。多数机器 stride == width（预览尺寸本身
 * 已按 16 对齐），但确实有 ROM 会把 stride 对齐到 16/32，这时当成 width 读，
 * 画面就会斜着错位（每行差一两个像素，越往下越歪）。
 *
 * 这里的做法：
 *  1. 候选只取 {width, align16(width), align32(width)}，且必须"装得下"（cand*height*3/2 ≤ 帧长）；
 *  2. 用"相邻两行的平均绝对差"给候选打分 —— stride 猜对了画面是连续的，差小；
 *     猜错了行与行错位，差会明显变大；
 *  3. 只有当某个候选比 width 好 15% 以上才换掉 width（保守，避免被强横条纹的画面骗到）。
 *
 * 抽样一律走 {@code sy * stride + sx}，并在每次取像素前做边界判断，
 * 任何越界都会记坏帧；坏帧率超过 20% 就判定这条路不可用，让上层退回单张。
 *
 * <h3>线程</h3>
 * 所有方法都在相机的预览回调线程执行（不是 UI 线程）。交给 Sink 的数组是<b>复用缓冲</b>，
 * 只在本次回调期间有效，Sink 里要么当场算完，要么当场拷走。
 */
final class PreviewFrames implements CameraController.YTap {

    /**
     * 宫格的消费者：一帧两份 —— 160×120 用来打分（每帧都有），
     * 640×480 用来拼图（只有每第 3 帧才有，其余时候 big 为 null）。
     */
    interface MotionSink {
        void onMotion(byte[] small, int sw, int sh, byte[] big, int bw, int bh, long tsMs);
    }

    /** 宫格小图：160×120（4:3），一帧 19KB，只用来打分。 */
    private static final int MOTION_W = 160;
    private static final int MOTION_H = 120;
    /** 宫格大图：640×480（4:3），307KB，只给拼图用；每第 3 帧保留一份。 */
    private static final int MOTION_BIG_W = 640;
    private static final int MOTION_BIG_H = 480;
    private static final int MOTION_BIG_EVERY = 3;
    /** 宫格抽帧间隔：120ms ≈ 8fps。 */
    private static final long MOTION_INTERVAL_MS = 120;

    private volatile boolean motionOn;
    private volatile boolean rollingOn;
    private MotionSink motionSink;
    /** 最近 6 秒的缓冲（只在见面页挂着时收帧）。 */
    private RollingFrames rolling;

    private long lastMotionAt;
    private long lastRollAt;

    /** 宫格小图缓冲：固定 160×120，只分配一次。 */
    private final byte[] motionBuf = new byte[MOTION_W * MOTION_H];
    /** 宫格大图缓冲：固定 640×480，只分配一次（复用，不每帧 new）。 */
    private final byte[] motionBigBuf = new byte[MOTION_BIG_W * MOTION_BIG_H];
    /** 宫格帧序号：决定哪几帧带大图。 */
    private int motionFrames;

    /** 已校准的 stride，-1 = 还没校准；key 变了（切镜头/尺寸变化）要重校。 */
    private int stride = -1;
    private int strideKey = -1;

    private int badPixels;
    private int totalPixels;
    /** 本次采集有没有把 rot 写进日志（只写一次，别刷屏）。 */
    private boolean rotLogged;

    void setMotionSink(MotionSink s) {
        this.motionSink = s;
    }

    /** 6 秒缓冲：只在见面页挂着时开着；她要看"刚才那一下"时先把这些帧喂进拼图。 */
    void setRolling(RollingFrames rf) {
        this.rolling = rf;
    }

    void setRollingOn(boolean on) {
        rollingOn = on;
        if (!on) {
            lastRollAt = 0;
            RollingFrames rf = rolling;
            if (rf != null) {
                rf.clear();
            }
        }
    }

    void setMotionOn(boolean on) {
        motionOn = on;
        if (on) {
            lastMotionAt = 0;
            motionFrames = 0;
            rotLogged = false;
        }
    }

    // ------------------------------------------------------------ 帧入口（相机线程）

    @Override
    public void onY(byte[] y, int width, int height, int rotationDeg, long tsMs) {
        if (y == null || width <= 0 || height <= 0) {
            return;
        }
        MotionSink ms = motionSink;
        RollingFrames rf = rolling;
        boolean mOn = motionOn && ms != null;
        boolean rOn = rollingOn && rf != null;
        if (!mOn && !rOn) {
            return;   // 既不采集也不留缓冲：一帧都不处理，只留一次 JNI
        }
        boolean motionDue = mOn && tsMs - lastMotionAt >= MOTION_INTERVAL_MS;
        boolean rollDue = rOn && tsMs - lastRollAt >= RollingFrames.STEP_MS;
        if (!motionDue && !rollDue) {
            return;   // 抽帧节流：30fps 的流，采集取 8fps、缓冲取 2fps
        }
        if (motionDue) {
            lastMotionAt = tsMs;
        }
        if (rollDue) {
            lastRollAt = tsMs;
        }

        int st = pickStride(y, width, height);
        if (st < 0) {
            MeetLog.i("frame", "Y 平面长度/stride 不对（len=" + y.length
                    + " " + width + "x" + height + "），停掉取帧");
            return;
        }
        if (!rotLogged) {
            rotLogged = true;
            // 方向问题的第一手证据：这次取帧按多少度转的、源帧多大（采集与缓冲共用）
            MeetLog.i("frame", "取帧 rot=" + rotationDeg + " 源 " + width + "x" + height);
        }

        if (!sampleMotion(y, st, width, height, rotationDeg)) {
            MeetLog.i("frame", "宫格抽样越界，停掉取帧");
            return;
        }
        if (motionDue) {
            motionFrames++;
        }
        byte[] big = null;
        if (motionDue && motionFrames % MOTION_BIG_EVERY == 0
                && sampleMotionBig(y, st, width, height, rotationDeg)) {
            big = motionBigBuf;
        }
        if (rollDue) {
            // 缓冲也要大图；采集这帧没取就补取一次，别让 6 秒里有帧没图。
            if (big == null && sampleMotionBig(y, st, width, height, rotationDeg)) {
                big = motionBigBuf;
            }
            if (big != null) {
                rf.push(motionBuf, big, tsMs);
            }
        }
        if (motionDue) {
            ms.onMotion(motionBuf, MOTION_W, MOTION_H,
                    big, big == null ? 0 : MOTION_BIG_W, big == null ? 0 : MOTION_BIG_H, tsMs);
        }
    }

    // ------------------------------------------------------------ 抽样

    /** 宫格：显示方向的正向画面，中部裁 4:3，缩到 160×120。 */
    private boolean sampleMotion(byte[] y, int stride, int pw, int ph, int rot) {
        int[] r = motionRect(pw, ph, rot);
        if (r == null) {
            return false;
        }
        return sampleRect(y, stride, pw, ph, rot, r[0], r[1], r[2], r[3],
                motionBuf, MOTION_W, MOTION_H);
    }

    /** 同一块裁剪区域，缩到 640×480（拼图用，每第 3 帧一次）。 */
    private boolean sampleMotionBig(byte[] y, int stride, int pw, int ph, int rot) {
        int[] r = motionRect(pw, ph, rot);
        if (r == null) {
            return false;
        }
        return sampleRect(y, stride, pw, ph, rot, r[0], r[1], r[2], r[3],
                motionBigBuf, MOTION_BIG_W, MOTION_BIG_H);
    }

    /** 显示坐标系里"中部裁 4:3"的矩形 {x, y, w, h}。 */
    private static int[] motionRect(int pw, int ph, int rot) {
        boolean swap = (rot == 90 || rot == 270);
        int dw = swap ? ph : pw;
        int dh = swap ? pw : ph;
        int rw = dw;
        int rh = dw * 3 / 4;
        if (rh > dh) {
            rh = dh;
            rw = dh * 4 / 3;
        }
        if (rw <= 0 || rh <= 0) {
            return null;
        }
        return new int[]{(dw - rw) / 2, (dh - rh) / 2, rw, rh};
    }

    /**
     * 把"显示坐标"里的一块矩形 (rx,ry,rw,rh) 最近邻抽样到 ow×oh。
     *
     * 显示坐标 = 旋转之后的坐标：rot 90/270 时宽高互换。映射回源坐标：
     *   0   : sx = dx,           sy = dy
     *   90  : sx = dy,           sy = ph - 1 - dx     （顺时针 90°）
     *   180 : sx = pw - 1 - dx,  sy = ph - 1 - dy
     *   270 : sx = pw - 1 - dy,  sy = dx
     *
     * 注意"只旋转、不镜像"：前置摄像头推给她的图必须是真实视角（见 CameraController
     * 里 frameDegrees 的注释），镜像只是预览的事，不进这条链路。
     */
    private boolean sampleRect(byte[] y, int stride, int pw, int ph, int rot,
                               int rx, int ry, int rw, int rh,
                               byte[] dst, int ow, int oh) {
        if (ow <= 0 || oh <= 0 || rw <= 0 || rh <= 0) {
            return false;
        }
        int len = y.length;
        int bad = 0;
        for (int j = 0; j < oh; j++) {
            int dy = ry + (int) ((long) j * rh / oh);
            int row = j * ow;
            for (int i = 0; i < ow; i++) {
                int dx = rx + (int) ((long) i * rw / ow);
                int sx;
                int sy;
                switch (rot) {
                    case 90:
                        sx = dy;
                        sy = ph - 1 - dx;
                        break;
                    case 180:
                        sx = pw - 1 - dx;
                        sy = ph - 1 - dy;
                        break;
                    case 270:
                        sx = pw - 1 - dy;
                        sy = dx;
                        break;
                    default:
                        sx = dx;
                        sy = dy;
                        break;
                }
                int off = sy * stride + sx;
                if (sx < 0 || sx >= pw || sy < 0 || sy >= ph || off < 0 || off >= len) {
                    dst[row + i] = 0;
                    bad++;
                } else {
                    dst[row + i] = y[off];
                }
            }
        }
        badPixels += bad;
        totalPixels += ow * oh;
        return bad * 5 <= ow * oh;   // 超过 20% 越界就认这条路不对
    }

    // ------------------------------------------------------------ stride 校准

    /**
     * 定行 stride。第一次（或尺寸变了）用相邻行差打分挑候选，之后复用结果 ——
     * 每帧都算太浪费，而 stride 在同一个预览尺寸下是固定的。
     */
    private int pickStride(byte[] y, int pw, int ph) {
        int key = pw * 100003 + ph;
        if (stride > 0 && strideKey == key && (long) stride * ph * 3L / 2L <= y.length) {
            return stride;
        }
        int best = pw;
        double bestScore = Double.MAX_VALUE;
        double widthScore = -1;
        int[] cands = new int[]{pw, align(pw, 16), align(pw, 32)};
        for (int cand : cands) {
            if (cand < pw) {
                continue;
            }
            if ((long) cand * ph * 3L / 2L > y.length) {
                continue;   // 装不下：这个候选直接作废
            }
            double sc = rowScore(y, cand, pw, ph);
            if (cand == pw) {
                widthScore = sc;
            }
            if (sc < bestScore) {
                bestScore = sc;
                best = cand;
            }
        }
        if (widthScore < 0) {
            return -1;   // 连 stride=width 都装不下
        }
        // 保守：除非别的候选比 width 好 15% 以上，否则就用 width
        if (best != pw && bestScore * 100 > widthScore * 85) {
            best = pw;
        }
        stride = best;
        strideKey = key;
        if (best != pw) {
            MeetLog.i("frame", "行 stride 按 " + best + " 处理（宽 " + pw + "），"
                    + String.format(java.util.Locale.US, "行差 %.1f vs %.1f", bestScore, widthScore));
        } else {
            MeetLog.i("frame", "行 stride = " + pw + "（与宽一致）");
        }
        return best;
    }

    /** 相邻两行的平均绝对差：stride 猜对了画面连续，差小；猜错了行错位，差大。 */
    private static double rowScore(byte[] y, int stride, int pw, int ph) {
        int rowStep = Math.max(1, ph / 24);
        int colStep = Math.max(1, pw / 32);
        long sum = 0;
        int n = 0;
        for (int r = 1; r < ph; r += rowStep) {
            int cur = r * stride;
            int prev = (r - 1) * stride;
            for (int c = 0; c < pw; c += colStep) {
                int a = y[cur + c] & 0xFF;
                int b = y[prev + c] & 0xFF;
                sum += Math.abs(a - b);
                n++;
            }
        }
        return n == 0 ? Double.MAX_VALUE : (double) sum / n;
    }

    private static int align(int v, int a) {
        return ((v + a - 1) / a) * a;
    }
}
