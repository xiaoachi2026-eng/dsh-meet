package com.dsh.chijian;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;

import java.io.ByteArrayOutputStream;

/**
 * 麦克风录音：16 kHz / 单声道 / 16 bit PCM，录完自己拼 44 字节 WAV 头。
 *
 * 服务端只认 WAV（AudioRecord 拿到的是裸 PCM，没有头就解不出来），
 * 所以这里必须把 RIFF 头补齐，不能直接把 PCM 丢出去。
 *
 * 三条约束：
 *  1. 单次最长 30 秒 —— 到点自己停，回调 onMaxReached，由界面按"松开"处理
 *  2. 所有异常都在内部吞掉，start() 用返回值报告失败，绝不抛到界面
 *  3. 结果只交付一次 —— stop() 拿到 WAV 后清空，防止自动停和手指松开重复上传
 */
public class AudioRecorder {

    public static final int SAMPLE_RATE = 16000;
    public static final int MAX_MS = 30000;

    /** 30 秒 × 16000 Hz × 2 字节 = 960000 字节的裸 PCM 上限。 */
    private static final int MAX_PCM_BYTES = SAMPLE_RATE * 2 * (MAX_MS / 1000);

    /** 每次读 100 ms，读得快、停得也快（松手到停止的延迟 ≈ 一次读的时间）。 */
    private static final int CHUNK_SAMPLES = SAMPLE_RATE / 10;

    /** 到 30 秒被自动停了。主线程回调，参数是完整 WAV。 */
    public interface Listener {
        void onMaxReached(byte[] wav);
    }

    private final Handler ui;
    private final Listener listener;
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream(MAX_PCM_BYTES);

    private AudioRecord record;
    private Thread worker;
    private volatile boolean stopFlag;
    private boolean finished;
    private byte[] result;
    private long startedAt;

    public AudioRecorder(Handler ui, Listener listener) {
        this.ui = ui;
        this.listener = listener;
    }

    /** 开始录音。失败（没麦克风、被别的 App 占着、参数不支持）返回 false，不抛异常。 */
    public boolean start() {
        if (record != null || worker != null) {
            return false;
        }
        pcm.reset();
        result = null;
        finished = false;
        stopFlag = false;

        AudioRecord r = null;
        try {
            int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) {
                return false;
            }
            // 给两倍余量：缓冲区太小会在低端机上出现 read 欠载、录出断续的杂音
            int bufBytes = Math.max(min * 2, SAMPLE_RATE);
            r = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                r.release();
                return false;
            }
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                r.release();
                return false;
            }
        } catch (Throwable t) {
            if (r != null) {
                try {
                    r.release();
                } catch (Throwable ignored) {
                }
            }
            return false;
        }

        record = r;
        startedAt = android.os.SystemClock.elapsedRealtime();
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "meet-recorder");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /** 正常结束：请求停止、等读线程收尾、返回 WAV（可能是 null）。只交付一次。 */
    public byte[] stop() {
        stopFlag = true;
        joinWorker();
        byte[] r = result;
        result = null;
        return r;
    }

    /** 丢弃本次录音（上滑取消、切后台、结束见面）。 */
    public void cancel() {
        stopFlag = true;
        joinWorker();
        result = null;
    }

    public boolean isRecording() {
        return record != null || worker != null;
    }

    public long elapsedMs() {
        return startedAt == 0 ? 0 : android.os.SystemClock.elapsedRealtime() - startedAt;
    }

    // ---------------------------------------------------------------- 内部

    private void joinWorker() {
        Thread t = worker;
        worker = null;
        if (t == null) {
            return;
        }
        // 一次读 100 ms，正常半秒内必退；join 只用来保证"停止后不再写 pcm"
        try {
            t.join(1200);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** 读线程：把 PCM 累进 pcm，到 30 秒上限就自己停。 */
    private void loop() {
        AudioRecord r = record;
        if (r == null) {
            return;
        }
        short[] buf = new short[CHUNK_SAMPLES];
        try {
            while (!stopFlag) {
                int n = r.read(buf, 0, buf.length);
                if (n > 0) {
                    byte[] b = new byte[n * 2];
                    for (int i = 0; i < n; i++) {
                        short v = buf[i];
                        b[i * 2] = (byte) (v & 0xFF);
                        b[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
                    }
                    pcm.write(b, 0, b.length);
                    if (pcm.size() >= MAX_PCM_BYTES) {
                        // 到点自动停：不再读，通知界面（界面按"松开"处理）
                        finish(true);
                        return;
                    }
                } else if (n < 0) {
                    // 设备被抢走（来电、别的 App 抢先），当作提前结束
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 读的过程中被 release / 断掉：走正常收尾
        }
        finish(false);
    }

    /** 收尾只做一次：停、释放、拼 WAV、交付。 */
    private void finish(boolean auto) {
        synchronized (this) {
            if (finished) {
                return;
            }
            finished = true;
        }
        AudioRecord r = record;
        record = null;
        if (r != null) {
            try {
                if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    r.stop();
                }
            } catch (Throwable ignored) {
            }
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }

        byte[] wav = null;
        try {
            byte[] raw = pcm.toByteArray();
            pcm.reset();
            if (raw.length > 0) {
                wav = toWav(raw);
            }
        } catch (Throwable ignored) {
            wav = null;
        }

        if (auto) {
            // 自动停的这份结果直接交给界面，stop() 那边就不会再拿到第二份
            final byte[] w = wav;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (listener != null) {
                        listener.onMaxReached(w);
                    }
                }
            });
        } else {
            result = wav;
        }
        // 最后才清句柄：保证 stop() 的 join 覆盖上面这段收尾，
        // 也保证下一次 start() 不会在 result 还没写好时就重置状态
        worker = null;
    }

    /**
     * 拼 44 字节标准 WAV 头（PCM，单声道，16 bit，小端）。
     * 服务端按 WAV 解析，头里任何一个字段写错都会解成噪音或直接报错。
     */
    static byte[] toWav(byte[] pcm) {
        int dataLen = pcm.length;
        int byteRate = SAMPLE_RATE * 1 * 16 / 8;
        byte[] out = new byte[44 + dataLen];

        putAscii(out, 0, "RIFF");
        putIntLe(out, 4, 36 + dataLen);          // 后面所有字节数
        putAscii(out, 8, "WAVE");
        putAscii(out, 12, "fmt ");
        putIntLe(out, 16, 16);                   // fmt 块长度
        putShortLe(out, 20, 1);                  // 1 = PCM 未压缩
        putShortLe(out, 22, 1);                  // 声道数
        putIntLe(out, 24, SAMPLE_RATE);
        putIntLe(out, 28, byteRate);
        putShortLe(out, 32, 2);                  // 块对齐 = 声道数 × 位深/8
        putShortLe(out, 34, 16);                 // 位深
        putAscii(out, 36, "data");
        putIntLe(out, 40, dataLen);

        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    private static void putAscii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) {
            b[off + i] = (byte) s.charAt(i);
        }
    }

    private static void putIntLe(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void putShortLe(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }
}
