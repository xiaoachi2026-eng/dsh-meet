package com.dsh.chijian;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;

/**
 * 听筒 / 扬声器切换，以及"用完必须还回去"的收尾。
 *
 * ★ 音频模式与流必须配对，这一版就改了这一条：
 *
 *     扬声器：MODE_NORMAL          + STREAM_MUSIC      + setSpeakerphoneOn(true)
 *     听筒：  MODE_IN_COMMUNICATION + STREAM_VOICE_CALL + setSpeakerphoneOn(false)
 *
 * 上一版播放固定走 STREAM_VOICE_CALL，而通道是 MODE_IN_COMMUNICATION —— 听筒那半
 * 其实是对的，但播放器又会在出错时"换 STREAM_MUSIC 再试一次"，于是出现
 * MODE_IN_COMMUNICATION + STREAM_MUSIC 这个组合：部分 ROM 会直接把输出静音
 * （既不报错也不出声），表现就是"文字到了、图标在转、就是没声音"。
 *
 * 现在 mode 和 stream 由同一个开关推导，谁也不会单独跑：
 * 播放前 beginSession() 配 mode，播放器向 streamType() 要流类型，两者天然一致。
 * 播放结束 endSession() → restore() 回 MODE_NORMAL。
 *
 * 收尾同样重要：MODE_IN_COMMUNICATION 一直占着，别的 App 放音乐会没声，
 * 要等重启。任何退出路径（结束见面 / 切后台 / 销毁）都必须 restore()。
 */
public class AudioRouter {

    private static final int IDLE_REVERT_MS = 2000;

    private final AudioManager am;
    private final Handler ui;

    /** 用户选的偏好：true = 扬声器，false = 听筒。默认扬声器——老板是在"展示"东西，不该贴着耳朵听。 */
    private boolean speakerOn = true;

    /** 正在用音频的会话（播放）。true 时不能把通道还回去。 */
    private boolean active;

    private final Runnable idleRevert = new Runnable() {
        @Override
        public void run() {
            if (!active) {
                restore();
            }
        }
    };

    public AudioRouter(Context c, Handler ui) {
        this(c, ui, true);
    }

    public AudioRouter(Context c, Handler ui, boolean speakerByDefault) {
        this.ui = ui;
        this.speakerOn = speakerByDefault;
        AudioManager m = null;
        try {
            m = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        } catch (Throwable ignored) {
        }
        this.am = m;
    }

    public boolean isSpeaker() {
        return speakerOn;
    }

    /** 切换路由。返回 false 表示系统没给 AudioManager（极少数定制 ROM），界面据此提示。 */
    public boolean setSpeaker(boolean on) {
        speakerOn = on;
        ui.removeCallbacks(idleRevert);
        boolean ok = apply();
        if (!active) {
            // 此刻没在放：先让人听到"切了"，随后把通道还回去
            ui.postDelayed(idleRevert, IDLE_REVERT_MS);
        }
        return ok;
    }

    /** 只改偏好、不碰音频通道（设置页里改默认输出时用：此刻没有音频会话）。 */
    public void setSpeakerPreference(boolean on) {
        speakerOn = on;
    }

    /**
     * 当前路由该用的流类型。播放器必须用它，不许自己挑 —— 这是"配对"的另一半。
     */
    public int streamType() {
        return speakerOn ? AudioManager.STREAM_MUSIC : AudioManager.STREAM_VOICE_CALL;
    }

    /** 开始一段需要通道路由的活儿（播放）。可以重复调用，不会叠加。 */
    public void beginSession() {
        active = true;
        ui.removeCallbacks(idleRevert);
        apply();
    }

    /** 结束一段。结束时把通道还回去。 */
    public void endSession() {
        active = false;
        restore();
    }

    /**
     * 无条件收尾：setSpeakerphoneOn(false) + MODE_NORMAL。
     * 退出页面、结束见面、Activity 销毁都必须调到这里。
     */
    public void restore() {
        boolean was = active;
        active = false;
        ui.removeCallbacks(idleRevert);
        if (am == null) {
            return;
        }
        try {
            am.setSpeakerphoneOn(false);
        } catch (Throwable ignored) {
        }
        try {
            am.setMode(AudioManager.MODE_NORMAL);
        } catch (Throwable ignored) {
        }
        if (was) {
            MeetLog.i("audio", "restore → mode=" + mode() + " speakerphone=false");
        }
    }

    /** 当前流的音量（0 = 静音，播放前要查，别让人对着空气等）。 */
    public int volume() {
        if (am == null) {
            return -1;
        }
        try {
            return am.getStreamVolume(streamType());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public int volumeMax() {
        if (am == null) {
            return -1;
        }
        try {
            return am.getStreamMaxVolume(streamType());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** Mode 只能读、不能直接查（没有 getter 之外的开销），用记录下来的实际值。 */
    public int mode() {
        if (am == null) {
            return -1;
        }
        try {
            return am.getMode();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 配 mode + 扬声器开关。和 streamType() 是同一套推导，不存在混搭。 */
    private boolean apply() {
        if (am == null) {
            return false;
        }
        try {
            if (speakerOn) {
                am.setMode(AudioManager.MODE_NORMAL);
                am.setSpeakerphoneOn(true);
            } else {
                am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                am.setSpeakerphoneOn(false);
            }
        } catch (Throwable t) {
            MeetLog.i("audio", "apply failed: " + t);
            return false;
        }
        MeetLog.i("audio", "apply speaker=" + speakerOn
                + " mode=" + mode() + " stream=" + streamType());
        return true;
    }
}
