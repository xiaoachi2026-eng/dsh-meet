package com.dsh.chijian;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 落盘日志：getExternalFilesDir(null)/meet.log，只留最近 200 行。
 *
 * 这个 App 没有 adb，也没有崩溃收集。"语音只有文字没声音"这种事，
 * 唯一能拿到现场证据的地方就是这台手机上的一个文件 —— 所以每次播放都写：
 * url、下载了多少字节、开始/结束、MediaPlayer 错误码、当时的 AudioManager mode
 * 和流类型、以及那条流的音量。
 *
 * 写法刻意很土：追加 → 太多行就整体重写成最后 200 行。日志量级是"一次见面几十行"，
 * 不做环形缓冲、不加内存状态，进程被杀也不会把文件写坏。
 *
 * 失败全部吞掉：日志是辅助，绝不能因为它让播放路径抛异常。
 */
public final class MeetLog {

    private static final int MAX_LINES = 200;
    private static final String NAME = "meet.log";

    private static File file;

    private MeetLog() {
    }

    /** Activity.onCreate 调一次。拿不到外部目录就静默关掉，不影响任何功能。 */
    public static void init(Context c) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) {
                // 没有外部目录（极少见）：退到内部缓存，至少别丢证据
                dir = c.getFilesDir();
            }
            file = new File(dir, NAME);
        } catch (Throwable ignored) {
            file = null;
        }
    }

    public static void i(String tag, String msg) {
        write(tag, msg);
    }

    /** 日志文件的绝对路径，设置页/交接文档里要告诉老板去哪儿看。 */
    public static String path() {
        return file == null ? "" : file.getAbsolutePath();
    }

    private static synchronized void write(String tag, String msg) {
        if (file == null) {
            return;
        }
        String ts;
        try {
            ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        } catch (Throwable t) {
            ts = "?";
        }
        String line = ts + " [" + tag + "] " + (msg == null ? "" : msg);
        try {
            FileOutputStream fos = new FileOutputStream(file, true);
            OutputStreamWriter w = null;
            try {
                w = new OutputStreamWriter(fos, "UTF-8");
                w.write(line);
                w.write("\n");
                w.flush();
            } finally {
                if (w != null) {
                    w.close();
                } else {
                    fos.close();
                }
            }
        } catch (Throwable ignored) {
            return;
        }
        trim();
    }

    /** 行数超了就重写成最后 MAX_LINES 行。日志本身很小，整读整写最不容易出错。 */
    private static void trim() {
        List<String> lines = new ArrayList<>();
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(file), "UTF-8"));
            try {
                String l;
                while ((l = r.readLine()) != null) {
                    lines.add(l);
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
            return;
        }
        if (lines.size() <= MAX_LINES) {
            return;
        }
        try {
            FileOutputStream fos = new FileOutputStream(file, false);
            OutputStreamWriter w = null;
            try {
                w = new OutputStreamWriter(fos, "UTF-8");
                for (int i = lines.size() - MAX_LINES; i < lines.size(); i++) {
                    w.write(lines.get(i));
                    w.write("\n");
                }
                w.flush();
            } finally {
                if (w != null) {
                    w.close();
                } else {
                    fos.close();
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
