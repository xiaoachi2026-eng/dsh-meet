package com.dsh.chijian;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.view.TextureView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Camera1（android.hardware.Camera）封装：open / switch / release / takeJpeg。
 *
 * 只做四件事：
 *  1. 用后置摄像头的 16:9 预览铺满竖屏（TextureView 居中裁剪，不拉伸变形）
 *  2. 拍照后按 sensor 安装角把 JPEG 转正，并缩到长边 1280 / q80（她只需要看一眼）
 *  3. 相机没就绪时不抛异常，回上一张缓存或 null
 *  4. 全程 try/catch，任何 ROM 怪癖都不让它崩掉 Activity
 *
 * 预览为什么是 TextureView：聊天气泡要一块"背后相机的模糊快照"，而 SurfaceView 是独立
 * 图层、getBitmap 拿不到内容。Camera1 的 setPreviewTexture 原生支持 SurfaceTexture，
 * 代价是预览走 UI 线程合成（多一次 GPU 拷贝）——对 30fps 的取景框完全可以接受。
 */
public class CameraController {

    /** 拍完回调，主线程，可能为 null（相机没开好且没有缓存）。 */
    public interface JpegCallback {
        void onJpeg(byte[] jpeg);
    }

    /** 相机开/关状态，用来决定要不要显示「相机不可用」兜底提示。 */
    public interface StateListener {
        void onCameraState(boolean opened);
    }

    /**
     * 预览帧的亮度旁路（只看 Y 平面，不转颜色、不拍照）。
     *
     * 回调线程就是相机的预览回调线程 —— **不是 UI 线程**。所以实现里只能做
     * "抽样 + 少量整数运算"，拿到的 byte[] 只在本回调期间有效（回去就把 buffer
     * 还给相机了），要用就得当场拷走。
     */
    public interface YTap {
        /**
         * @param y       整帧 NV21（Y 在前 width*height 字节），只读，别存引用
         * @param width   预览宽（横向，sensor 方向）
         * @param height  预览高
         * @param rotationDeg 显示旋转角（0/90/180/270），跟 setDisplayOrientation 一致
         * @param tsMs    帧到达时刻（System.currentTimeMillis）
         */
        void onY(byte[] y, int width, int height, int rotationDeg, long tsMs);
    }

    private static final int TARGET_PICTURE_PIXELS = 1280 * 960;

    // ---- 上传规格：长边 1280 / 质量 80 / 不超过 200KB
    //
    // 原来是把相机吐出来的 1080p 原图（200-400KB）直接 base64 上去。她只需要"看一眼"，
    // 多出来的像素全花在流量和她的等待上。1280 长边 + q80 的实测量级是 110-190KB。
    private static final int UP_MAX_EDGE = 1280;
    private static final int UP_QUALITY = 80;
    private static final int UP_MAX_BYTES = 200 * 1024;
    /** 质量一路降到这还没进 200KB，就再缩一次尺寸（很少走到）。 */
    private static final int UP_MIN_QUALITY = 56;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Camera camera;
    private int cameraId = -1;
    private int facing = Camera.CameraInfo.CAMERA_FACING_BACK;

    private SurfaceTexture texture;
    private boolean surfaceReady;
    private boolean previewing;
    private boolean capturing;
    /** TextureView 上一次的尺寸：尺寸变了要重挂预览，但第一次那下和重复回调可以跳过。 */
    private int texW = -1;
    private int texH = -1;

    private byte[] lastJpeg;

    // ---- 预览取帧旁路（模糊背景 / 宫格共用）
    //
    // 为什么用带 buffer 的版本：不带 buffer 的 setPreviewCallback 每帧 new 一个
    // byte[]（720p 是 1.3MB），30fps 就是每秒 40MB 垃圾，GC 会把预览拖到卡。
    private YTap yTap;
    private boolean tapAttached;
    /** 取帧这条路本身出过异常（buffer 尺寸不对 / ROM 不给 Y 平面）：永久关掉，走深色底兜底。 */
    private boolean tapBroken;
    private byte[] tapBuf1;
    private byte[] tapBuf2;
    /** 当前预览尺寸（sensor 方向，横向）。取帧抽样要靠它算 stride 和比例。 */
    private int previewW;
    private int previewH;
    private float previewAspect = 9f / 16f;   // 竖屏显示时的 宽/高
    /** 预览面的旋转角（交给 setDisplayOrientation，前置已做镜像补偿）。 */
    private int rotationDegrees;
    /** 取帧 / 推给她的图用的旋转角：前置和后置都直接是 sensor orientation，**不做镜像补偿**。 */
    private int frameDegrees;
    private boolean opened;
    private StateListener stateListener;

    /** 手电筒开着没有。切镜头 / 释放 / 重开一律复位成 false 并真的关灯。 */
    private boolean torchOn;
    /** 曝光补偿档位（以 getExposureCompensationStep 为单位）。 */
    private int evIndex;
    /** 变焦 0..1（0 = 1x，1 = 最大）。档位胶囊按 0 / 1/3 / 1 映射成 1x / 2x / 4x。 */
    private float zoomLevel;

    public void setStateListener(StateListener l) {
        this.stateListener = l;
    }

    private void notifyState() {
        StateListener l = stateListener;
        if (l != null) {
            l.onCameraState(opened);
        }
    }

    /** 万一某个 ROM 的 takePicture 不回调，3 秒后自己解锁，别让后面所有拍照都卡住。 */
    private final Runnable captureWatchdog = new Runnable() {
        @Override
        public void run() {
            capturing = false;
        }
    };

    // ------------------------------------------------------------ 视图

    /**
     * 铺满屏幕、按预览比例居中裁剪的 TextureView。
     *
     * 用 TextureView 不用 SurfaceView：SurfaceView 是窗口上的一个独立图层，
     * TextureView.getBitmap() 对它是拿不到内容的（只会得到全黑），
     * 而底部浮层要一块"背后相机的模糊快照"当背景 —— 必须能读到像素。
     */
    public static class Preview extends TextureView implements TextureView.SurfaceTextureListener {

        private final CameraController owner;

        public Preview(Context c, CameraController owner) {
            super(c);
            this.owner = owner;
            setSurfaceTextureListener(this);
            setKeepScreenOn(false);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
            owner.onTextureReady(st);
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
            owner.onTextureSizeChanged(st, w, h);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            owner.onTextureGone();
            // 返回 true：这块 SurfaceTexture 交给我们复用/释放，TextureView 不再自己持有
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) {
            // 每帧都会来，这里什么都不用做
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int h = MeasureSpec.getSize(heightSpec);
            float a = owner.getPreviewAspect();
            if (a <= 0f || w <= 0 || h <= 0) {
                setMeasuredDimension(w, h);
                return;
            }
            // 按比例放大到刚好盖住屏幕，多出来的部分被父容器裁掉
            int vw = w;
            int vh = Math.round(w / a);
            if (vh < h) {
                vh = h;
                vw = Math.round(h * a);
            }
            setMeasuredDimension(vw, vh);
        }
    }

    public Preview createPreview(Context c) {
        return new Preview(c, this);
    }

    // ------------------------------------------------------------ 生命周期

    /** 打开（或重新打开）当前朝向的摄像头。成功返回 true。 */
    public boolean open() {
        release();
        int id = findCameraId(facing);
        if (id < 0) {
            opened = false;
            notifyState();
            return false;
        }
        Camera c = null;
        try {
            c = Camera.open(id);
            Camera.Parameters p = c.getParameters();
            if (p == null) {
                throw new IllegalStateException("no parameters");
            }
            Camera.Size previewSize = choosePreviewSize(p);
            Camera.Size pictureSize = choosePictureSize(p);
            if (previewSize != null) {
                p.setPreviewSize(previewSize.width, previewSize.height);
                previewAspect = (float) previewSize.height / (float) previewSize.width;
                previewW = previewSize.width;
                previewH = previewSize.height;
            }
            if (pictureSize != null) {
                p.setPictureSize(pictureSize.width, pictureSize.height);
            }
            p.setPictureFormat(ImageFormat.JPEG);
            try {
                p.setJpegQuality(88);
            } catch (Throwable ignored) {
            }
            applyFocusMode(p);
            // 重开/切镜头后手电筒一律关掉：不能因为上次开着就一直亮
            torchOn = false;
            applyFlashOff(p);
            applyEv(p);
            applyZoom(p);

            try {
                c.setParameters(p);
            } catch (Throwable rejected) {
                // 有些 ROM 会拒掉某个参数组合：退回最小改动再试一次
                Camera.Parameters q = c.getParameters();
                if (q == null) {
                    throw rejected;
                }
                q.setPictureFormat(ImageFormat.JPEG);
                if (previewSize != null) {
                    q.setPreviewSize(previewSize.width, previewSize.height);
                }
                c.setParameters(q);
            }

            rotationDegrees = displayOrientation(id);
            frameDegrees = frameOrientation(id);
            c.setDisplayOrientation(rotationDegrees);
            MeetLog.i("cam", "facing=" + facing + " rotationDegrees(预览)=" + rotationDegrees
                    + " frameDegrees(推图)=" + frameDegrees + " preview=" + previewW + "x" + previewH);

            camera = c;
            cameraId = id;
            opened = true;
            // 每次重开都再试一次取帧：切镜头后预览尺寸可能变了，上次的失败未必还是失败
            tapBroken = false;

            if (surfaceReady && texture != null) {
                try {
                    c.setPreviewTexture(texture);
                    c.startPreview();
                    previewing = true;
                    attachTap();
                } catch (Throwable t) {
                    previewing = false;
                }
            }
            requestPreviewLayout();
            notifyState();
            return true;
        } catch (Throwable t) {
            opened = false;
            previewing = false;
            camera = null;
            cameraId = -1;
            if (c != null) {
                try {
                    c.release();
                } catch (Throwable ignored) {
                }
            }
            notifyState();
            return false;
        }
    }

    /** 前台恢复时调用：surface 还在但相机被释放过就重开。 */
    public void ensureOpen() {
        if (!surfaceReady) {
            return;
        }
        if (camera == null || !previewing) {
            open();
        }
    }

    /** 切前后摄像头，成功返回 true。 */
    public boolean switchCamera() {
        try {
            if (Camera.getNumberOfCameras() < 2) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        facing = (facing == Camera.CameraInfo.CAMERA_FACING_BACK)
                ? Camera.CameraInfo.CAMERA_FACING_FRONT
                : Camera.CameraInfo.CAMERA_FACING_BACK;
        // 换镜头后变焦回 1x（规格要求），手电筒在 open() 里统一关掉
        zoomLevel = 0f;
        return open();
    }

    public void release() {
        capturing = false;
        previewing = false;
        ui.removeCallbacks(captureWatchdog);
        // 先把灯关掉再放手：release 之后就没机会关，闪光灯会一直亮到重启
        torchOffQuietly();
        Camera c = camera;
        camera = null;
        if (c == null) {
            return;
        }
        detachTap();
        try {
            c.setPreviewCallbackWithBuffer(null);
        } catch (Throwable ignored) {
        }
        try {
            c.setPreviewCallback(null);
        } catch (Throwable ignored) {
        }
        try {
            c.stopPreview();
        } catch (Throwable ignored) {
        }
        try {
            c.release();
        } catch (Throwable ignored) {
        }
    }

    /** App 退出时用，连拍照线程一起收掉。 */
    public void shutdown() {
        release();
        surfaceReady = false;
        texture = null;
        worker.shutdown();
    }

    public boolean isReady() {
        return camera != null && previewing;
    }

    public boolean isOpened() {
        return opened;
    }

    public boolean hasMultipleCameras() {
        try {
            return Camera.getNumberOfCameras() >= 2;
        } catch (Throwable t) {
            return false;
        }
    }

    public float getPreviewAspect() {
        return previewAspect;
    }

    public byte[] getLastJpeg() {
        return lastJpeg;
    }

    // ------------------------------------------------------------ 手电筒

    /** 当前镜头支持常亮补光（前置一律没有）。 */
    public boolean hasTorch() {
        Camera c = camera;
        if (c == null) {
            return false;
        }
        if (facing != Camera.CameraInfo.CAMERA_FACING_BACK) {
            return false;
        }
        try {
            Camera.Parameters p = c.getParameters();
            List<String> modes = p.getSupportedFlashModes();
            return modes != null && modes.contains(Camera.Parameters.FLASH_MODE_TORCH);
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean isTorchOn() {
        return torchOn;
    }

    /** 开/关手电筒。不支持就返回 false，界面据此提示。 */
    public boolean setTorch(boolean on) {
        Camera c = camera;
        if (c == null) {
            torchOn = false;
            return false;
        }
        if (on && !hasTorch()) {
            torchOn = false;
            return false;
        }
        try {
            Camera.Parameters p = c.getParameters();
            p.setFlashMode(on ? Camera.Parameters.FLASH_MODE_TORCH
                    : Camera.Parameters.FLASH_MODE_OFF);
            c.setParameters(p);
            torchOn = on;
            return true;
        } catch (Throwable t) {
            torchOn = false;
            return false;
        }
    }

    /** 无条件关灯（切镜头、结束见面、释放时用）。失败也不抛。 */
    public void torchOffQuietly() {
        torchOn = false;
        Camera c = camera;
        if (c == null) {
            return;
        }
        try {
            Camera.Parameters p = c.getParameters();
            String mode = p.getFlashMode();
            if (mode != null && !Camera.Parameters.FLASH_MODE_OFF.equals(mode)) {
                p.setFlashMode(Camera.Parameters.FLASH_MODE_OFF);
                c.setParameters(p);
            }
        } catch (Throwable ignored) {
        }
    }

    private void applyFlashOff(Camera.Parameters p) {
        try {
            List<String> modes = p.getSupportedFlashModes();
            if (modes != null && modes.contains(Camera.Parameters.FLASH_MODE_OFF)) {
                p.setFlashMode(Camera.Parameters.FLASH_MODE_OFF);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 曝光补偿

    public boolean supportsEv() {
        Camera c = camera;
        if (c == null) {
            return false;
        }
        try {
            Camera.Parameters p = c.getParameters();
            return p.getMaxExposureCompensation() > p.getMinExposureCompensation();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前曝光档位（可能是负数）。 */
    public int getEvIndex() {
        return evIndex;
    }

    /** 曝光档位对应的真实档数（evIndex × step）。 */
    public float getEvValue() {
        Camera c = camera;
        if (c == null) {
            return 0f;
        }
        try {
            return evIndex * c.getParameters().getExposureCompensationStep();
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** 加/减一档。返回 false 表示当前镜头不支持或已经到头。 */
    public boolean stepEv(int delta) {
        Camera c = camera;
        if (c == null) {
            return false;
        }
        try {
            Camera.Parameters p = c.getParameters();
            int step = delta;
            int next = evIndex + step;
            if (next > p.getMaxExposureCompensation()) {
                next = p.getMaxExposureCompensation();
            }
            if (next < p.getMinExposureCompensation()) {
                next = p.getMinExposureCompensation();
            }
            if (next == evIndex) {
                return false;
            }
            p.setExposureCompensation(next);
            c.setParameters(p);
            evIndex = next;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void applyEv(Camera.Parameters p) {
        try {
            if (p.getMaxExposureCompensation() <= p.getMinExposureCompensation()) {
                evIndex = 0;
                return;
            }
            if (evIndex > p.getMaxExposureCompensation()) {
                evIndex = p.getMaxExposureCompensation();
            }
            if (evIndex < p.getMinExposureCompensation()) {
                evIndex = p.getMinExposureCompensation();
            }
            p.setExposureCompensation(evIndex);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 变焦

    public boolean supportsZoom() {
        Camera c = camera;
        if (c == null) {
            return false;
        }
        try {
            return c.getParameters().isZoomSupported();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 0..1。界面上的 1x / 2x / 4x 就是 0 / 1/3 / 1。 */
    public float getZoomLevel() {
        return zoomLevel;
    }

    /** 显示用倍数：1x..4x。 */
    public float getZoomFactor() {
        return 1f + 3f * zoomLevel;
    }

    /** 设变焦档（0..1）。整数档没变就不下发，省得每帧都 setParameters。 */
    public void setZoomLevel(float level) {
        float v = level;
        if (v < 0f) {
            v = 0f;
        }
        if (v > 1f) {
            v = 1f;
        }
        zoomLevel = v;
        Camera c = camera;
        if (c == null) {
            return;
        }
        try {
            Camera.Parameters p = c.getParameters();
            if (!p.isZoomSupported()) {
                zoomLevel = 0f;
                return;
            }
            int max = p.getMaxZoom();
            int target = Math.round(v * max);
            int cur = 0;
            try {
                cur = p.getZoom();
            } catch (Throwable ignored) {
            }
            if (target == cur) {
                return;
            }
            p.setZoom(target);
            c.setParameters(p);
        } catch (Throwable ignored) {
        }
    }

    /** 切镜头后变焦回到 1x（前置的变焦和预览比例不是一回事，留着会错位）。 */
    public void resetZoom() {
        zoomLevel = 0f;
        Camera c = camera;
        if (c == null) {
            return;
        }
        try {
            Camera.Parameters p = c.getParameters();
            if (p.isZoomSupported() && p.getZoom() != 0) {
                p.setZoom(0);
                c.setParameters(p);
            }
        } catch (Throwable ignored) {
        }
    }

    private void applyZoom(Camera.Parameters p) {
        try {
            if (!p.isZoomSupported()) {
                zoomLevel = 0f;
                return;
            }
            int max = p.getMaxZoom();
            p.setZoom(Math.round(zoomLevel * max));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 点按对焦

    /**
     * 点按对焦。nx / ny 是落点在预览里的归一化坐标（0..1，左上为原点）。
     * 支持测光区域的机器会顺带把测光点挪到落点，不支持的就只做一次 autoFocus()。
     */
    public void focusAt(float nx, float ny) {
        Camera c = camera;
        if (c == null) {
            return;
        }
        try {
            Camera.Parameters p = c.getParameters();
            List<String> modes = p.getSupportedFocusModes();
            boolean hasAuto = modes != null && modes.contains(Camera.Parameters.FOCUS_MODE_AUTO);
            boolean hasContinuous = modes != null
                    && modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);

            if (hasAuto) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            } else if (hasContinuous) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }

            int maxAreas = 0;
            try {
                maxAreas = p.getMaxNumMeteringAreas();
            } catch (Throwable ignored) {
            }
            if (maxAreas > 0) {
                // Camera.Area 的坐标系是 -1000..1000，原点在左上
                int cx = Math.round(nx * 2000f - 1000f);
                int cy = Math.round(ny * 2000f - 1000f);
                int half = 180;
                int l = clamp(cx - half, -1000, 1000);
                int t = clamp(cy - half, -1000, 1000);
                int r = clamp(cx + half, -1000, 1000);
                int b = clamp(cy + half, -1000, 1000);
                List<Camera.Area> areas = new java.util.ArrayList<Camera.Area>();
                areas.add(new Camera.Area(new android.graphics.Rect(l, t, r, b), 1000));
                p.setMeteringAreas(areas);
            }
            c.setParameters(p);
            if (hasAuto) {
                c.autoFocus(null);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int clamp(int v, int lo, int hi) {
        if (v < lo) {
            return lo;
        }
        if (v > hi) {
            return hi;
        }
        return v;
    }

    // ------------------------------------------------------------ 预览取帧旁路

    /**
     * 挂上/摘下亮度旁路。传 null 就是彻底停（面板收起时一定要停，
     * 否则相机每帧都要跨一次 JNI，白耗电）。
     */
    public void setYTap(YTap tap) {
        if (tap == null) {
            yTap = null;
            detachTap();
            return;
        }
        yTap = tap;
        // 路以前坏过就不再试：反复挂一个坏掉的回调只会让预览一直抖
        if (tapBroken) {
            return;
        }
        attachTap();
    }

    private void attachTap() {
        if (yTap == null || tapAttached || tapBroken) {
            return;
        }
        Camera c = camera;
        if (c == null || !previewing || previewW <= 0 || previewH <= 0) {
            return;
        }
        try {
            // NV21 的 Y 平面是 width*height，UV 再占一半。
            // 多给 16KB 余量：有些 ROM 的行 stride 会按 16/32 对齐（stride > width），
            // buffer 卡得刚刚好会被它写越界，或者干脆不回调。
            long need = (long) previewW * previewH * 3L / 2L;
            int size = (int) Math.min(64L * 1024 * 1024, need) + 16384;
            byte[] b1 = new byte[size];
            byte[] b2 = new byte[size];
            tapBuf1 = b1;
            tapBuf2 = b2;
            c.addCallbackBuffer(b1);
            c.addCallbackBuffer(b2);
            c.setPreviewCallbackWithBuffer(previewCb);
            tapAttached = true;
            MeetLog.i("frame", "预览取帧已挂上 " + previewW + "x" + previewH + " buf=" + size);
        } catch (Throwable t) {
            tapAttached = false;
            tapBroken = true;
            MeetLog.i("frame", "挂预览取帧失败（宫格这条路不可用，单张不受影响）：" + t);
        }
    }

    private void detachTap() {
        tapAttached = false;
        Camera c = camera;
        if (c == null) {
            return;
        }
        try {
            c.setPreviewCallbackWithBuffer(null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 预览帧回调（相机线程）。
     *
     * 三件事必须守住：
     *  1. buffer 一定要还（addCallbackBuffer），不还就再也收不到下一帧；
     *  2. 任何异常都在这里吃掉 —— 取帧是旁路，绝不能影响预览/拍照；
     *  3. 归一化好的尺寸（previewW/H）和真实 stride 的差异交给上层推断。
     */
    private final Camera.PreviewCallback previewCb = new Camera.PreviewCallback() {
        @Override
        public void onPreviewFrame(byte[] data, Camera cam) {
            try {
                YTap t = yTap;
                if (!tapBroken && t != null && data != null && data.length > 0) {
                    // 注意是 frameDegrees，不是 rotationDegrees：前置这两个值差 180（见 frameOrientation）
                    t.onY(data, previewW, previewH, frameDegrees, System.currentTimeMillis());
                }
            } catch (Throwable err) {
                tapBroken = true;
                MeetLog.i("frame", "预览取帧异常，停掉旁路：" + err);
            } finally {
                if (cam != null && data != null) {
                    try {
                        cam.addCallbackBuffer(data);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    };

    // ------------------------------------------------------------ 预览面回调（TextureView）

    void onTextureReady(SurfaceTexture st) {
        surfaceReady = true;
        texture = st;
        texW = -1;
        texH = -1;
        if (camera == null) {
            open();
            return;
        }
        startPreviewOn(st);
    }

    /**
     * 预览面尺寸变了（键盘弹起把预览压矮、切前后台、进分屏）：
     * Camera1 不会自己跟着改，必须 stopPreview → setPreviewTexture → startPreview，
     * 否则画面会停在老尺寸上被拉伸。
     */
    void onTextureSizeChanged(SurfaceTexture st, int w, int h) {
        texture = st;
        if (w == texW && h == texH) {
            return;
        }
        texW = w;
        texH = h;
        if (camera == null || capturing) {
            return;   // 拍照中重启预览会把这一张弄丢
        }
        try {
            camera.stopPreview();
        } catch (Throwable ignored) {
        }
        startPreviewOn(st);
    }

    private void startPreviewOn(SurfaceTexture st) {
        Camera c = camera;
        if (c == null || st == null) {
            previewing = false;
            return;
        }
        try {
            c.setPreviewTexture(st);
            c.startPreview();
            previewing = true;
            attachTap();
        } catch (Throwable t) {
            previewing = false;
        }
    }

    void onTextureGone() {
        surfaceReady = false;
        texture = null;
        texW = -1;
        texH = -1;
        release();
    }

    // ------------------------------------------------------------ 拍照

    /**
     * 拍一张 JPEG。回调总在主线程：
     *  - 成功：真实照片
     *  - 相机不可用：上一张缓存，或 null
     */
    public void takeJpeg(final JpegCallback cb) {
        if (camera == null || !previewing || capturing) {
            deliver(cb, lastJpeg);
            return;
        }
        try {
            capturing = true;
            ui.removeCallbacks(captureWatchdog);
            ui.postDelayed(captureWatchdog, 3000);
            camera.takePicture(null, null, new Camera.PictureCallback() {
                @Override
                public void onPictureTaken(byte[] data, Camera cam) {
                    ui.removeCallbacks(captureWatchdog);
                    capturing = false;
                    if (cam != null) {
                        try {
                            cam.startPreview();
                            previewing = true;
                        } catch (Throwable t) {
                            previewing = false;
                        }
                    }
                    if (data == null || data.length == 0) {
                        deliver(cb, lastJpeg);
                        return;
                    }
                    final byte[] raw = data;
                    // 转正 + 压缩放后台，别卡主线程
                    worker.execute(new Runnable() {
                        @Override
                        public void run() {
                            byte[] out = raw;
                            try {
                                out = normalize(raw);
                            } catch (Throwable ignored) {
                                out = raw;
                            }
                            if (out == null || out.length == 0) {
                                out = raw;
                            }
                            lastJpeg = out;
                            deliver(cb, out);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            capturing = false;
            deliver(cb, lastJpeg);
        }
    }

    private void deliver(final JpegCallback cb, final byte[] data) {
        if (cb == null) {
            return;
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                cb.onJpeg(data);
            }
        });
    }

    /**
     * 把 JPEG 旋正到竖屏方向，并一次性缩到"长边 1280 / 质量 80"。
     *
     * 三步只做一次解码、一次 Matrix、一次压缩：
     *  1. 先只读尺寸（inJustDecodeBounds），按长边算 inSampleSize，避免 16MP 整张进内存；
     *  2. 转正 + 等比缩放合成一个 Matrix —— createBitmap 会按矩阵结果重算边界，
     *     所以 90/270 旋转后长宽互换也是对的，不用二次分配；
     *  3. 压到 200KB 以内就停。压不下来才降质量，最后才降一档尺寸。
     *
     * 尺寸/质量的实际结果写进 meet.log，真机上一眼能看出压没压到目标。
     */
    private byte[] normalize(byte[] jpeg) {
        int deg;
        if (facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            // 前置一律不信 EXIF：很多 ROM 给前置写的是"镜像之后"的角度（甚至直接写
            // ORIENTATION_NORMAL 而像素是横的），跟着它转会得到倒置或左右反的图。
            // sensor orientation 才是"原始像素要顺时针转多少才正立"的权威值。
            deg = frameDegrees;
        } else {
            deg = exifRotation(jpeg);
            if (deg == 0) {
                // 很多 ROM 不写 EXIF，或者像素本身就是正的
                deg = frameDegrees;
            }
        }
        deg = ((deg % 360) + 360) % 360;

        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, probe);
        } catch (Throwable ignored) {
        }
        int pw = probe.outWidth;
        int ph = probe.outHeight;
        if (pw <= 0 || ph <= 0) {
            return jpeg;
        }

        // 解码时先砍到 2 倍目标以内：长边 1280 的 2 倍是 2560，够给缩放做采样，
        // 又不会把 16MP 的整张图读进来（那是 64MB）。
        BitmapFactory.Options opt = new BitmapFactory.Options();
        int longEdge = Math.max(pw, ph);
        int sample = 1;
        while (longEdge / (sample * 2) >= UP_MAX_EDGE) {
            sample *= 2;
        }
        opt.inSampleSize = sample;

        Bitmap src;
        try {
            src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opt);
        } catch (Throwable t) {
            src = null;
        }
        if (src == null) {
            return jpeg;
        }

        Bitmap out = null;
        try {
            int sw = src.getWidth();
            int sh = src.getHeight();
            float scale = Math.min(1f, (float) UP_MAX_EDGE / (float) Math.max(sw, sh));
            Matrix m = new Matrix();
            m.postRotate(deg);          // 先转正
            m.postScale(scale, scale);  // 再缩到长边 1280（只缩不放）
            out = Bitmap.createBitmap(src, 0, 0, sw, sh, m, true);
        } catch (Throwable t) {
            out = null;
        }
        if (out == null) {
            src.recycle();
            return jpeg;
        }
        if (out != src) {
            src.recycle();
        }

        byte[] result = compressToTarget(out);
        int ow = out.getWidth();
        int oh = out.getHeight();
        out.recycle();
        if (result == null || result.length == 0) {
            return jpeg;
        }
        MeetLog.i("jpeg", pw + "x" + ph + " → " + ow + "x" + oh
                + " rot" + deg + (facing == Camera.CameraInfo.CAMERA_FACING_FRONT ? "(前置)" : "(后置)")
                + " q" + UP_QUALITY + " " + (result.length / 1024) + "KB");
        return result;
    }

    /** 按目标体积压缩：先 q80，超了按 8 递减，到 56 还超就接受（再压会糊）。 */
    private byte[] compressToTarget(Bitmap bmp) {
        int quality = UP_QUALITY;
        byte[] best = null;
        while (true) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                    Math.max(16384, bmp.getWidth() * bmp.getHeight() / 8));
            boolean ok;
            try {
                ok = bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
            } catch (Throwable t) {
                ok = false;
            }
            if (!ok) {
                return best;
            }
            best = bos.toByteArray();
            if (best.length <= UP_MAX_BYTES || quality <= UP_MIN_QUALITY) {
                return best;
            }
            quality -= 8;
        }
    }

    private int exifRotation(byte[] jpeg) {
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpeg));
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (o == ExifInterface.ORIENTATION_ROTATE_90) {
                return 90;
            }
            if (o == ExifInterface.ORIENTATION_ROTATE_180) {
                return 180;
            }
            if (o == ExifInterface.ORIENTATION_ROTATE_270) {
                return 270;
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 参数选择

    private Camera.Size choosePreviewSize(Camera.Parameters p) {
        List<Camera.Size> list = null;
        try {
            list = p.getSupportedPreviewSizes();
        } catch (Throwable ignored) {
        }
        if (list == null || list.isEmpty()) {
            return safe(p.getPreviewSize());
        }
        Camera.Size best = null;
        double bestScore = Double.MAX_VALUE;
        for (Camera.Size s : list) {
            if (s == null || s.width <= 0 || s.height <= 0) {
                continue;
            }
            double ar = (double) s.width / (double) s.height;
            double score = Math.abs(ar - 16.0 / 9.0) * 4.0
                    + Math.abs(s.width - 1280) / 1280.0;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best != null ? best : safe(list.get(0));
    }

    private Camera.Size choosePictureSize(Camera.Parameters p) {
        List<Camera.Size> list = null;
        try {
            list = p.getSupportedPictureSizes();
        } catch (Throwable ignored) {
        }
        if (list == null || list.isEmpty()) {
            return safe(p.getPictureSize());
        }
        Camera.Size best = null;
        double bestScore = Double.MAX_VALUE;
        for (Camera.Size s : list) {
            if (s == null || s.width <= 0 || s.height <= 0) {
                continue;
            }
            long pixels = (long) s.width * s.height;
            // 太大的照片 base64 后上传慢、内存也吃紧，压在 3MP 以内
            if (pixels > 3000000L) {
                continue;
            }
            double ar = (double) s.width / (double) s.height;
            double score = Math.abs(ar - 4.0 / 3.0) * 3.0
                    + Math.abs(pixels - TARGET_PICTURE_PIXELS) / (double) TARGET_PICTURE_PIXELS;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best != null ? best : safe(list.get(0));
    }

    private Camera.Size safe(Camera.Size s) {
        if (s == null) {
            return null;
        }
        return s;
    }

    private void applyFocusMode(Camera.Parameters p) {
        try {
            List<String> modes = p.getSupportedFocusModes();
            if (modes == null) {
                return;
            }
            if (modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            } else if (modes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 预览显示角 = 照片转正角，两边一致才不会「看到的和拍到的差 90°」。 */
    private int displayOrientation(int id) {
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(id, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
                return (360 - info.orientation) % 360;
            }
            return info.orientation % 360;
        } catch (Throwable t) {
            return 90;
        }
    }

    /**
     * 取帧 / 推给她的图用的旋转角。
     *
     * <h3>为什么不能直接复用 {@link #displayOrientation}</h3>
     * 那是「预览面」的角度，它必须对<b>镜像</b>做补偿：前置摄像头预览显示的是
     * 镜像画面（自拍习惯），而镜像会把"旋转方向"翻过来，所以框架要求
     * {@code (360 - orientation)}。同一个值拿去转原始 Y 平面就正好差 180° ——
     * 这就是「鼻子朝上」那一版的成因（前置 270 的机器上转成了 90）。
     *
     * <h3>取帧/推图要的是"真实视角"</h3>
     * 她不镜像、也绝不倒。把原始帧按 sensor orientation 顺时针转一次，
     * 得到的就是"正立 + 未镜像"的画面（等价于 camera2 的
     * {@code rotation = sensorOrientation - deviceRotation}，帧不套镜像）。
     * 本 App 竖屏锁定，deviceRotation 恒为 0，所以这里不需要减它。
     *
     * <h3>如果将来要做自拍镜像（前置 = 预览那种效果）</h3>
     * 必须<b>先旋转、再在显示坐标里水平翻转</b>（{@code postScale(-1,1)} 作用在转完的图上）。
     * 反过来（先翻转原始帧再旋转）不会得到同一个画面，而是"上下颠倒"：
     * 因为 sensor 的 x 轴在竖屏里是竖直方向，横向镜像转 90° 之后变成了上下翻转。
     */
    private int frameOrientation(int id) {
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(id, info);
            return ((info.orientation % 360) + 360) % 360;
        } catch (Throwable t) {
            // 拿不到 CameraInfo：按"竖屏手机的常见布局"给一个安全值
            return facing == Camera.CameraInfo.CAMERA_FACING_FRONT ? 270 : 90;
        }
    }

    /** 当前镜头的取帧角度（日志 / 自检用）。 */
    public int frameRotation() {
        return frameDegrees;
    }

    /** 当前是不是前置（方向问题排查用）。 */
    public boolean isFront() {
        return facing == Camera.CameraInfo.CAMERA_FACING_FRONT;
    }

    private int findCameraId(int wantFacing) {
        try {
            int count = Camera.getNumberOfCameras();
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < count; i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == wantFacing) {
                    return i;
                }
            }
            return count > 0 ? 0 : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private void requestPreviewLayout() {
        try {
            Preview p = currentPreview;
            if (p != null) {
                p.requestLayout();
            }
        } catch (Throwable ignored) {
        }
    }

    private Preview currentPreview;

    public void bindPreview(Preview p) {
        this.currentPreview = p;
    }
}
