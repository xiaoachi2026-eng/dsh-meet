package com.dsh.chijian;

import android.media.MediaPlayer;

import java.io.File;

/**
 * 播放她的语音（her_tts 对应的 mp3，已由 NetClient 下到本地缓存）。
 *
 * 这一版改的事：
 *  1. 流类型由外面传（AudioRouter.streamType()），本类不再自己挑。
 *     上一版先试 STREAM_VOICE_CALL、出错再换 STREAM_MUSIC，换的那一刻
 *     mode 还是 MODE_IN_COMMUNICATION —— 正是"被 ROM 静音"的那个组合。
 *     现在一组配对只走到底，要么出声，要么记日志认输。
 *  2. 每个关键节点都写 meet.log：准备/开始/结束/错误码（what/extra）。
 *  3. 静默降级的脾气不变：语音是锦上添花，文字才是主线，任何失败都不弹窗。
 *
 * 其余不变：新的到来先停旧的；播完 / 停止 / 换条都删临时文件；
 * generation 号拦住旧回调，别让上一句的 onFinished 把状态行改回"已连接"。
 */
public class VoicePlayer {

    public interface Listener {
        /** 真正开始出声（prepare 完成之后），主线程。 */
        void onStart();

        /** 这条的真实时长（毫秒，拿不到就是 -1），在 onStart 之前来，主线程。 */
        void onDuration(int ms);

        /** 放完了 / 出错了 / 启动了但失败了，主线程，只会来一次。 */
        void onFinished();
    }

    private MediaPlayer mp;
    private File current;
    private String label = "";
    private Listener listener;
    private int gen;

    public void setListener(Listener l) {
        this.listener = l;
    }

    /**
     * 播一个本地 mp3。
     *
     * @param f      已下载到本地的文件
     * @param stream 必须来自 AudioRouter.streamType()（和当前 mode 配对）
     * @param tag    日志里用来认这条的 url
     */
    public void play(File f, int stream, String tag) {
        stop();
        if (f == null || !f.exists() || f.length() == 0) {
            MeetLog.i("tts", "play: 文件不存在或为空，跳过 url=" + tag);
            Listener l = listener;
            if (l != null) {
                l.onFinished();
            }
            return;
        }
        current = f;
        label = tag == null ? "" : tag;
        start(stream);
    }

    /** 停掉当前这条（不回调 onFinished，调用方自己负责复位状态）。 */
    public void stop() {
        gen++;
        MediaPlayer p = mp;
        mp = null;
        if (p != null) {
            try {
                if (p.isPlaying()) {
                    p.stop();
                }
            } catch (Throwable ignored) {
            }
            releaseQuiet(p);
        }
        deleteCurrent();
    }

    public void release() {
        stop();
        listener = null;
    }

    private void start(final int stream) {
        final int myGen = gen;
        MediaPlayer p = new MediaPlayer();
        mp = p;
        try {
            p.setAudioStreamType(stream);
            try {
                p.setVolume(1f, 1f);
            } catch (Throwable ignored) {
            }
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer m) {
                    if (myGen != gen) {
                        return;
                    }
                    int dur = -1;
                    try {
                        dur = m.getDuration();
                    } catch (Throwable ignored) {
                    }
                    MeetLog.i("tts", "prepared stream=" + stream + " durationMs=" + dur
                            + " url=" + label);
                    Listener l = listener;
                    if (l != null) {
                        // 先报时长再报开始：气泡里的"语音"要能立刻变成 0:06
                        l.onDuration(dur);
                        l.onStart();
                    }
                    try {
                        m.start();
                        MeetLog.i("tts", "start ok");
                    } catch (Throwable t) {
                        // 启动失败：静默降级，状态行由 onFinished 复位
                        MeetLog.i("tts", "start failed: " + t);
                        done(myGen);
                    }
                }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    MeetLog.i("tts", "completion");
                    done(myGen);
                }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    // 返回 true = 已处理，系统不会再抛 OnCompletion；不弹任何提示
                    if (myGen != gen) {
                        return true;
                    }
                    MeetLog.i("tts", "error what=" + what + " extra=" + extra
                            + " stream=" + stream + " url=" + label);
                    releaseQuiet(m);
                    if (mp == m) {
                        mp = null;
                    }
                    // 不换流重试：换流会和当前 mode 配错，宁可静音也别配错。
                    // 真要排障，错误码已经在日志里了。
                    done(myGen);
                    return true;
                }
            });
            p.setDataSource(current.getAbsolutePath());
            p.prepareAsync();
            MeetLog.i("tts", "prepareAsync stream=" + stream + " file=" + current.getName()
                    + " bytes=" + current.length());
        } catch (Throwable t) {
            MeetLog.i("tts", "prepare threw: " + t);
            done(myGen);
        }
    }

    private void done(int myGen) {
        if (myGen != gen) {
            return;   // 已经被新的一条顶掉，别改状态
        }
        gen++;        // 一个 gen 只结算一次（error 之后系统还可能回调 completion）
        MediaPlayer p = mp;
        mp = null;
        if (p != null) {
            try {
                p.reset();
            } catch (Throwable ignored) {
            }
            releaseQuiet(p);
        }
        deleteCurrent();
        Listener l = listener;
        if (l != null) {
            l.onFinished();
        }
    }

    private static void releaseQuiet(MediaPlayer p) {
        try {
            p.release();
        } catch (Throwable ignored) {
        }
    }

    private void deleteCurrent() {
        File f = current;
        current = null;
        label = "";
        if (f != null) {
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }
}
