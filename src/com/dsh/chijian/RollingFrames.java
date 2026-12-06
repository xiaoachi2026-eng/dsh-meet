package com.dsh.chijian;

import java.util.ArrayList;
import java.util.List;

/**
 * 最近 6 秒的预览帧环形缓冲。
 *
 * <p>为什么要有它：她要看「刚才那一下」时，若从收到请求那一刻才开始抓帧，
 * 前 6 秒已经过去了——抓到的全是"之后的反应"。这里在 App 挂着（见面页、相机在预览）
 * 时把最近 6 秒压在内存里，她要的时候先喂给 {@link SheetGrabber}，
 * 等于把「刚才」也装进这一张图。
 *
 * <p>边界（她 2026-12-05 定的）：<b>只在 App 挂着时留，切后台 / 结束见面立刻清空。</b>
 * 这和"不留历史原图"是同一条原则——缓冲只活在这一次见面里。
 *
 * <p>内存：{@link #CAP} 帧 × (307KB + 19KB) ≈ 3.9MB，只在见面页占着。
 */
final class RollingFrames {

    /** 窗口长度：6 秒。 */
    static final int WINDOW_MS = 6000;
    /** 与 {@link SheetGrabber} 一致的固定尺寸。 */
    static final int SMALL_W = 160;
    static final int SMALL_H = 120;
    static final int BIG_W = 640;
    static final int BIG_H = 480;
    /** 0.5 秒一帧。再密就只是内存变大，拼图用不到那么细。 */
    static final long STEP_MS = 500;
    /** 6 秒 ÷ 0.5 秒 = 12 帧。 */
    static final int CAP = (int) (WINDOW_MS / STEP_MS);

    /** 一帧（只读视图；相机线程不会改动已入队的槽位）。 */
    static final class Frame {
        final byte[] small;
        final byte[] big;
        final long ts;

        Frame(byte[] small, byte[] big, long ts) {
            this.small = small;
            this.big = big;
            this.ts = ts;
        }
    }

    /** 槽位预分配，push 时只做拷贝 —— 不在拍照路径上制造垃圾。 */
    private final byte[][] smalls = new byte[CAP][];
    private final byte[][] bigs = new byte[CAP][];
    private final long[] stamps = new long[CAP];

    private int next;
    private int count;

    /** 相机线程调用；调用方保证 ts 单调递增。 */
    void push(byte[] small, byte[] big, long tsMs) {
        if (small == null || small.length < SMALL_W * SMALL_H) {
            return;
        }
        if (big == null || big.length < BIG_W * BIG_H) {
            return;
        }
        int i = next;
        if (smalls[i] == null || smalls[i].length != SMALL_W * SMALL_H) {
            smalls[i] = new byte[SMALL_W * SMALL_H];
        }
        if (bigs[i] == null || bigs[i].length != BIG_W * BIG_H) {
            bigs[i] = new byte[BIG_W * BIG_H];
        }
        System.arraycopy(small, 0, smalls[i], 0, SMALL_W * SMALL_H);
        System.arraycopy(big, 0, bigs[i], 0, BIG_W * BIG_H);
        stamps[i] = tsMs;
        next = (i + 1) % CAP;
        if (count < CAP) {
            count++;
        }
    }

    /**
     * 按时间顺序（旧 → 新）取出窗口内的帧。
     *
     * <p>返回的是浅视图：数组内容在下次 push 覆写该槽位之前都有效，
     * 调用方（SheetGrabber.feed）会立刻拷走，所以没问题。
     */
    List<Frame> snapshot() {
        List<Frame> out = new ArrayList<>(count);
        for (int k = 0; k < count; k++) {
            int i = (next - count + k + CAP * 2) % CAP;
            if (smalls[i] == null || bigs[i] == null) {
                continue;
            }
            out.add(new Frame(smalls[i], bigs[i], stamps[i]));
        }
        return out;
    }

    /** 切后台 / 结束见面时调用。 */
    void clear() {
        for (int i = 0; i < CAP; i++) {
            smalls[i] = null;
            bigs[i] = null;
            stamps[i] = 0;
        }
        next = 0;
        count = 0;
    }

    int size() {
        return count;
    }
}
