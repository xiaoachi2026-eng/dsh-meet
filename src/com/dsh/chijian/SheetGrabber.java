package com.dsh.chijian;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 从预览流里抓一段，挑出能看的帧。不接 UI、不上传、不碰相机。
 *
 * <h3>为什么要有这个类</h3>
 * 她要"看动的东西"时，单张照片只能说明"某一瞬间长什么样"。这里在 1.5–8 秒里抽帧、
 * 给每帧打分，挑出 9 张（或 3 张）拼成一张图 —— 她一次就能看到一段过程。
 *
 * <h3>两层帧、两种开销</h3>
 * <ul>
 *   <li><b>160×120 灰度</b>：每帧都有，只用来算分（变化量 + 清晰度），19KB/帧，算完即弃；</li>
 *   <li><b>640×480 灰度</b>：只为"每第 3 帧"保留，拼图要用（307KB/帧，8 秒约 22 张 ≈ 6.7MB）。</li>
 * </ul>
 * 也就是说：分数每帧都算，像素每 3 帧才留一份 —— 内存下限由 640 图决定，不与帧率线性相关。
 *
 * <h3>线程</h3>
 * {@link #start} / {@link #stop} 在调用方线程（UI），{@link #feed} 在相机预览回调线程。
 * {@link Listener#onDone} 就在 {@code feed} 的那个线程上回来，**调用方自己切线程**。
 */
final class SheetGrabber {

    /** 选帧结果。frame.y 是 640×480 灰度（自左到右、自上而下的行优先）。 */
    static final class Frame {
        final byte[] y;
        final int w;
        final int h;
        final long tsMs;
        final int diff;
        final long sharp;

        Frame(byte[] y, int w, int h, long tsMs, int diff, long sharp) {
            this.y = y;
            this.w = w;
            this.h = h;
            this.tsMs = tsMs;
            this.diff = diff;
            this.sharp = sharp;
        }
    }

    interface Listener {
        /**
         * @param frames 选出来的帧（按时间升序），可能为空
         * @param layout {@link #SHEET_9} 或 {@link #COLUMN_3}
         */
        void onDone(List<Frame> frames, int layout);
    }

    /** 9 宫格（3×3）。 */
    static final int SHEET_9 = 9;
    /** 3 张纵排。 */
    static final int COLUMN_3 = 3;

    static final int SMALL_W = 160;
    static final int SMALL_H = 120;
    static final int BIG_W = 640;
    static final int BIG_H = 480;

    /** 抽帧间隔：120ms ≈ 8fps。 */
    static final long INTERVAL_MS = 120;
    /** 最短 1.5 秒。 */
    static final long MIN_MS = 1500;
    /** 最长 8 秒。 */
    static final long MAX_MS = 8000;
    /** 连续这么久没变化就提前收工。 */
    static final long STILL_MS = 1000;
    /** "没变化"的门限（0..255 的平均绝对差）。 */
    static final int STILL_DIFF = 2;
    /** 场景突变的门限（题面：45/255）。 */
    static final int JUMP_DIFF = 45;
    /** 清晰度低于全体中位数的这个比例 → 淘汰。 */
    static final float SHARP_CUT = 0.60f;
    /** 大图保留下标：每第 3 帧一份。 */
    static final int BIG_EVERY = 3;
    /** 变换更长的采集就换纵排 3 张（题面：> 3000ms → COLUMN_3）。 */
    static final long LAYOUT_SPLIT_MS = 3000;
    /** 池的上限：8 秒 / 360ms ≈ 22，留余量。超过就不再保留新的大图（保住内存）。 */
    static final int MAX_BIG = 26;

    private final Object lock = new Object();

    // ---- 帧池（常驻，避免每次 capture 都分配 7MB）
    private byte[][] pool;
    private int poolUsed;

    // ---- 采集状态
    private boolean running;
    private Listener listener;
    private int maxMs = (int) MAX_MS;
    private long startAt;
    private long firstTs;
    private long lastTs;
    private long lastMoveAt;
    private int frameIndex;          // 本次采集收到的帧数（用于"每第 3 帧"）
    private byte[] prevSmall;        // 上一帧的 160×120（算 diff 用），复用
    private int scoreCount;
    private final int[] diffs = new int[MAX_BIG * 3 + 4];
    private final long[] sharps = new long[MAX_BIG * 3 + 4];
    private final List<Frame> kept = new ArrayList<Frame>();

    /**
     * 开始抓一段。
     *
     * @param maxMs  最长时长（上限仍受 {@link #MAX_MS} 约束）
     * @param l      结束回调（在 feed 的线程上回来）
     */
    void start(int maxMs, Listener l) {
        synchronized (lock) {
            resetLocked();
            this.maxMs = (int) Math.max(MIN_MS, Math.min(MAX_MS, (long) maxMs));
            listener = l;
            running = true;
            startAt = android.os.SystemClock.elapsedRealtime();
            firstTs = 0;
            lastTs = 0;
            lastMoveAt = 0;
            frameIndex = 0;
            scoreCount = 0;
            poolUsed = 0;
            kept.clear();
            if (pool == null) {
                pool = new byte[MAX_BIG][];
            }
        }
        MeetLog.i("sheet", "start maxMs=" + this.maxMs);
    }

    /**
     * 停止采集（不回调）。
     *
     * 注意<b>不清帧池</b>：调用方可能正拿着上一轮选好的帧在后台拼图，
     * 这里把池回收掉，那边读到的就是下一轮的数据（拼出来是花的）。
     * 池只在 {@link #start} 里清 —— 而 start 之前调用方会先确认上一轮拼图已经结束。
     */
    void stop() {
        synchronized (lock) {
            running = false;
            listener = null;
        }
    }

    /** 开新一轮前清空（这是唯一安全的重置点）。 */
    private void resetLocked() {
        running = false;
        listener = null;
        prevSmall = null;
        kept.clear();
        poolUsed = 0;
        scoreCount = 0;
    }

    boolean isRunning() {
        return running;
    }

    /** 已收帧数（上层用来判断"挂上了但一帧都没给"）。 */
    int frameCount() {
        return scoreCount;
    }

    /**
     * 喂一帧进来（相机线程）。
     *
     * @param small   160×120 灰度（必填）
     * @param big     640×480 灰度；只有"每第 3 帧"才有，没有就传 null
     * @param tsMs    帧时间（System.currentTimeMillis，拼图时间戳用）
     */
    void feed(byte[] small, byte[] big, long tsMs) {
        Listener l = null;
        List<Frame> out = null;
        int layout = SHEET_9;
        synchronized (lock) {
            if (!running) {
                return;
            }
            if (small == null || small.length < SMALL_W * SMALL_H) {
                return;
            }
            frameIndex++;
            if (firstTs == 0) {
                firstTs = tsMs;
            }
            lastTs = tsMs;

            int diff = 0;
            if (prevSmall != null) {
                diff = avgAbsDiff(prevSmall, small, SMALL_W, SMALL_H);
            }
            long sharp = laplacianVariance(small, SMALL_W, SMALL_H);

            if (prevSmall == null) {
                prevSmall = new byte[SMALL_W * SMALL_H];
            }
            System.arraycopy(small, 0, prevSmall, 0, SMALL_W * SMALL_H);

            if (scoreCount < diffs.length) {
                diffs[scoreCount] = diff;
                sharps[scoreCount] = sharp;
                scoreCount++;
            }

            // "连续 1 秒没变化"从最后一次明显变化算起
            if (frameIndex == 1 || diff >= STILL_DIFF) {
                lastMoveAt = tsMs;
            }

            // 每第 3 帧留一份 640×480（拼图要用）
            if (big != null && big.length >= BIG_W * BIG_H && frameIndex % BIG_EVERY == 0
                    && poolUsed < MAX_BIG) {
                byte[] dst = acquireBig();
                if (dst != null) {
                    System.arraycopy(big, 0, dst, 0, BIG_W * BIG_H);
                    kept.add(new Frame(dst, BIG_W, BIG_H, tsMs, diff, sharp));
                }
            }

            // ---- 结束判定
            long elapsedFrame = lastTs - firstTs;
            boolean hard = elapsedFrame >= maxMs;
            boolean still = elapsedFrame >= MIN_MS && lastMoveAt > 0
                    && lastTs - lastMoveAt >= STILL_MS;
            boolean full = kept.size() >= MAX_BIG;
            if (hard || still || full) {
                layout = elapsedFrame > LAYOUT_SPLIT_MS ? COLUMN_3 : SHEET_9;
                out = select(layout);
                l = listener;
                running = false;
                listener = null;
                MeetLog.i("sheet", "stop after " + elapsedFrame + "ms, frames=" + scoreCount
                        + ", kept=" + kept.size() + ", layout=" + layout
                        + (still ? " (still)" : hard ? " (max)" : " (pool)"));
            }
        }
        if (out != null && l != null) {
            l.onDone(out, layout);
        }
    }

    // ------------------------------------------------------------ 池

    private byte[] acquireBig() {
        if (poolUsed >= pool.length) {
            return null;
        }
        byte[] b = pool[poolUsed];
        if (b == null || b.length != BIG_W * BIG_H) {
            b = new byte[BIG_W * BIG_H];
            pool[poolUsed] = b;
        }
        poolUsed++;
        return b;
    }

    // ------------------------------------------------------------ 打分

    /** 两帧的平均绝对差（0..255）。 */
    private static int avgAbsDiff(byte[] a, byte[] b, int w, int h) {
        int n = w * h;
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        }
        return (int) (sum / n);
    }

    /**
     * 拉普拉斯梯度方差：清晰画面边缘多、方差大；虚焦/糊掉的方差明显偏小。
     * 4 邻域算子，结果不看绝对量级，只在同一段里互相比较。
     */
    private static long laplacianVariance(byte[] g, int w, int h) {
        long sum = 0;
        long sumSq = 0;
        int n = 0;
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            for (int x = 1; x < w - 1; x++) {
                int i = row + x;
                int v = 4 * (g[i] & 0xFF)
                        - (g[i - 1] & 0xFF) - (g[i + 1] & 0xFF)
                        - (g[i - w] & 0xFF) - (g[i + w] & 0xFF);
                sum += v;
                sumSq += (long) v * v;
                n++;
            }
        }
        if (n == 0) {
            return 0;
        }
        long mean = sum / n;
        long var = sumSq / n - mean * mean;
        return Math.max(0, var);
    }

    // ------------------------------------------------------------ 选帧

    /**
     * 从保留帧里挑。
     *
     * 规则（题面）：
     *  1. 模糊帧淘汰 —— 清晰度低于"全体帧（含没留图的）"中位数的 60%；
     *  2. 变化量 > 45 的算"场景突变"，优先入选（轻量切点检测）；
     *  3. 剩下的名额按时间均匀分布填；
     *  4. SHEET_9 要 9 张不够 4 张就没意义 → 返回空的（上层退 detail）；
     *     COLUMN_3 要 3 张，首/中/尾各取一张最清晰的。
     */
    private List<Frame> select(int layout) {
        List<Frame> out = new ArrayList<Frame>();
        if (kept.isEmpty()) {
            return out;
        }
        long median = medianSharp();
        long cut = (long) (median * SHARP_CUT);

        // 先按时间排好（采集顺序本来就是，但保险）
        List<Frame> sorted = new ArrayList<Frame>(kept);

        if (layout == COLUMN_3) {
            // 三等分，每段取清晰度最高的一张
            for (int seg = 0; seg < 3; seg++) {
                int from = sorted.size() * seg / 3;
                int to = sorted.size() * (seg + 1) / 3;
                Frame best = null;
                for (int i = from; i < to; i++) {
                    Frame f = sorted.get(i);
                    if (best == null || f.sharp > best.sharp) {
                        best = f;
                    }
                }
                if (best != null) {
                    out.add(best);
                }
            }
            // 段里一张都没有（保留帧太少）→ 退回"取最清晰的三张"
            if (out.isEmpty()) {
                out.addAll(topSharp(sorted, 3));
            }
            sortByTime(out);
            subset(out, 3);
            return out;
        }

        // ---- SHEET_9
        List<Frame> ok = new ArrayList<Frame>();
        for (Frame f : sorted) {
            if (f.sharp >= cut) {
                ok.add(f);
            }
        }
        if (ok.size() < 4) {
            // 全糊了/太少：别硬拼，交给上层走单张
            return new ArrayList<Frame>();
        }

        // 1) 突变帧优先：按 diff 从大到小，且与已选帧至少隔 150ms
        List<Frame> jumps = new ArrayList<Frame>();
        for (Frame f : ok) {
            if (f.diff > JUMP_DIFF) {
                jumps.add(f);
            }
        }
        sortByDiffDesc(jumps);
        int jumpQuota = Math.min(6, Math.max(2, ok.size() / 3));
        for (Frame f : jumps) {
            if (out.size() >= jumpQuota) {
                break;
            }
            if (farEnough(out, f, 150)) {
                out.add(f);
            }
        }

        // 2) 余下的名额按时间均匀分布填
        int need = 9 - out.size();
        if (need > 0) {
            long t0 = ok.get(0).tsMs;
            long t1 = ok.get(ok.size() - 1).tsMs;
            long span = Math.max(1, t1 - t0);
            for (int slot = 0; slot < need; slot++) {
                long target = t0 + span * (slot + 1) / (need + 1);
                Frame best = null;
                long bestDist = Long.MAX_VALUE;
                for (Frame f : ok) {
                    if (contains(out, f) || !farEnough(out, f, 120)) {
                        continue;
                    }
                    long d = Math.abs(f.tsMs - target);
                    // 时间距离为主，清晰度做微调（越清晰越优先）
                    long score = d * 1000 - Math.min(999, f.sharp / 4);
                    if (best == null || score < bestDist) {
                        bestDist = score;
                        best = f;
                    }
                }
                if (best != null) {
                    out.add(best);
                }
            }
        }

        // 3) 还差就用剩下的最清晰的补齐
        if (out.size() < 9) {
            for (Frame f : topSharp(ok, 9)) {
                if (out.size() >= 9) {
                    break;
                }
                if (!contains(out, f)) {
                    out.add(f);
                }
            }
        }
        sortByTime(out);
        subset(out, 9);
        return out;
    }

    private long medianSharp() {
        int n = Math.min(scoreCount, sharps.length);
        if (n <= 0) {
            return 0;
        }
        long[] copy = new long[n];
        System.arraycopy(sharps, 0, copy, 0, n);
        Arrays.sort(copy);
        return copy[n / 2];
    }

    private static void sortByTime(List<Frame> list) {
        // 采集顺序即时间顺序；用插入排序避免依赖 Collection.sort 的比较器开销
        for (int i = 1; i < list.size(); i++) {
            Frame key = list.get(i);
            int j = i - 1;
            while (j >= 0 && list.get(j).tsMs > key.tsMs) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, key);
        }
    }

    private static void sortByDiffDesc(List<Frame> list) {
        for (int i = 1; i < list.size(); i++) {
            Frame key = list.get(i);
            int j = i - 1;
            while (j >= 0 && list.get(j).diff < key.diff) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, key);
        }
    }

    private static List<Frame> topSharp(List<Frame> src, int k) {
        List<Frame> copy = new ArrayList<Frame>(src);
        List<Frame> out = new ArrayList<Frame>();
        while (out.size() < k && !copy.isEmpty()) {
            Frame best = null;
            for (Frame f : copy) {
                if (best == null || f.sharp > best.sharp) {
                    best = f;
                }
            }
            if (best == null) {
                break;
            }
            out.add(best);
            copy.remove(best);
        }
        return out;
    }

    private static boolean contains(List<Frame> list, Frame f) {
        for (Frame x : list) {
            if (x == f) {
                return true;
            }
        }
        return false;
    }

    private static boolean farEnough(List<Frame> list, Frame f, long ms) {
        for (Frame x : list) {
            if (Math.abs(x.tsMs - f.tsMs) < ms) {
                return false;
            }
        }
        return true;
    }

    private static void subset(List<Frame> list, int n) {
        while (list.size() > n) {
            list.remove(list.size() - 1);
        }
    }
}
