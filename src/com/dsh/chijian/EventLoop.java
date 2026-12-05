package com.dsh.chijian;

import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 长轮询线程。
 *
 * 一轮：GET /events?since=N&wait=10000
 *  - 拿回 now 后立刻用 now 当新的 since 再发一次（下行延迟 < 0.5s）
 *  - 网络错误等 2 秒重试，连续失败 3 次上报「断开」，但仍继续重连
 *
 * 每个实例的 running 是独立的，stop() 之后该实例不会再派发任何事件；
 * 因此切前台时新建实例即可，不会有上一轮的旧事件串进来。
 */
public class EventLoop implements Runnable {

    public static final int CONNECTED = 0;
    public static final int RECONNECTING = 1;
    public static final int DISCONNECTED = 2;

    /** 事件回调都在主线程。 */
    public interface Listener {
        void onEvent(String type, JSONObject event);

        void onConnState(int state);

        /**
         * 服务端回了 409 + code=stale_session：这个会话已经被顶掉了（另一台设备、
         * 或者同一个 App 里更晚的一次 join）。这一轮循环已经自己停了，
         * 上层要做的是**重新 join 拿新 sessionId**，再起一轮。
         */
        void onStale();
    }

    private static final int RETRY_DELAY_MS = 2000;
    private static final int DISCONNECT_AFTER_FAILS = 3;

    private final NetClient net;
    private final Listener listener;
    private final Handler ui;

    private volatile boolean running;
    private Thread thread;
    private long since;
    private int lastState = -1;

    public EventLoop(NetClient net, Listener listener, Handler ui, long since) {
        this.net = net;
        this.listener = listener;
        this.ui = ui;
        this.since = since;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        lastState = -1;
        thread = new Thread(this, "meet-event-loop");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    public boolean isRunning() {
        return running;
    }

    /** 本轮已消费到的事件序号，切后台时留给下一轮接着拉。 */
    public long getSince() {
        return since;
    }

    @Override
    public void run() {
        int fails = 0;
        while (running) {
            JSONObject res;
            try {
                res = net.poll(since, Config.POLL_WAIT_MS);
                fails = 0;
            } catch (NetClient.StaleSessionException stale) {
                if (!running) {
                    break;
                }
                // 迟到的 409：这一轮用的是重新 join 之前的旧 id，而当前 id 已经换新。
                // 那不是"会话没了"，只是这份回包来晚了 —— 下一轮自然会用新 id，继续跑。
                if (!stale.isCurrent(Settings.session())) {
                    MeetLog.i("session", "轮询收到旧会话的迟到 409（sent=" + stale.sentSession + "），忽略");
                    if (!sleep(500)) {
                        break;
                    }
                    continue;
                }
                // 会话被顶掉：不是网络问题，重试多少次都是 409。立刻收手交给上层重新 join。
                running = false;
                MeetLog.i("session", "事件轮询 409 stale_session，交给上层重新 join");
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        listener.onStale();
                    }
                });
                break;
            } catch (Throwable t) {
                if (!running) {
                    break;
                }
                fails++;
                setState(fails >= DISCONNECT_AFTER_FAILS ? DISCONNECTED : RECONNECTING);
                if (!sleep(RETRY_DELAY_MS)) {
                    break;
                }
                continue;
            }
            if (!running) {
                break;
            }
            setState(CONNECTED);
            dispatch(res);
            long now = res.optLong("now", since);
            if (now > since) {
                since = now;
            }
        }
    }

    private void dispatch(JSONObject res) {
        JSONArray arr = res.optJSONArray("events");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            if (!running) {
                return;
            }
            JSONObject ev = arr.optJSONObject(i);
            if (ev == null) {
                continue;
            }
            final JSONObject event = ev;
            final String type = ev.optString("type", "");
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (running) {
                        listener.onEvent(type, event);
                    }
                }
            });
        }
    }

    private void setState(final int state) {
        if (state == lastState) {
            return;
        }
        lastState = state;
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (running) {
                    listener.onConnState(state);
                }
            }
        });
    }

    private boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            return false;
        }
    }
}
