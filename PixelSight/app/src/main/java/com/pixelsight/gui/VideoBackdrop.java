package com.pixelsight.gui;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;

/**
 * 视频背景：游戏行业通用启动/背景视频方案——固定比例的一条视频，代码侧 center-crop 适配所有机型：
 * 保持视频原比例放大到铺满容器，溢出部分左右/上下对称裁掉（等价 ExoPlayer RESIZE_MODE_ZOOM /
 * Compose ContentScale.Crop；TextureView 用变换矩阵实现）。静音、循环，垫在全部界面之下。
 * 来源：正式包读 assets/bg.mp4；预览壳优先 assets、否则走 8011 上传目录（换视频不用重装壳）。
 * 播放失败时静默回退：容器原有的渐变底继续显示。
 */
public final class VideoBackdrop {
    private VideoBackdrop() {}

    private static final String ASSET_NAME = "bg.mp4";
    private static final String PREVIEW_URL = "http://127.0.0.1:8011/uploads/bg.mp4";

    public static void install(FrameLayout root, Context ctx) {
        try {
            final TextureView tv = new TextureView(ctx);
            final MediaPlayer[] holder = new MediaPlayer[1];
            tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                    try {
                        MediaPlayer mp = new MediaPlayer();
                        holder[0] = mp;
                        mp.setSurface(new Surface(surface));
                        mp.setLooping(true);
                        mp.setVolume(0f, 0f); // 静音：背景视频不出声、不抢音频焦点
                        setSource(mp);
                        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                            @Override public void onPrepared(MediaPlayer player) {
                                applyCover(tv, player);
                                try { player.start(); } catch (Throwable ignored) {}
                            }
                        });
                        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                            @Override public boolean onError(MediaPlayer player, int what, int extra) {
                                release(holder);
                                return true; // 播放失败：停在渐变兜底，不崩、不重试
                            }
                        });
                        mp.prepareAsync();
                    } catch (Throwable t) {
                        release(holder);
                    }
                }

                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                    MediaPlayer mp = holder[0];
                    if (mp != null) applyCover(tv, mp);
                }

                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                    release(holder);
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
            });
            root.addView(tv, 0, new FrameLayout.LayoutParams(-1, -1));
        } catch (Throwable ignored) {}
    }

    private static void setSource(MediaPlayer mp) throws Exception {
        Context ctx = com.pixelsight.ai.AiEnv.context();
        boolean assetOk = false;
        if (ctx != null) {
            try {
                AssetFileDescriptor fd = ctx.getAssets().openFd(ASSET_NAME);
                mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                fd.close();
                assetOk = true;
            } catch (Throwable ignored) {}
        }
        if (assetOk) return;
        if (com.pixelsight.ai.AiEnv.isFormal()) throw new IllegalStateException("正式包缺少 assets/bg.mp4");
        if (ctx == null) throw new IllegalStateException("无上下文");
        mp.setDataSource(ctx, Uri.parse(PREVIEW_URL));
    }

    /** center-crop：等比放大到铺满视图，溢出对称裁掉（Grafika adjustAspectRatio 的 cover 版）。 */
    private static void applyCover(TextureView tv, MediaPlayer mp) {
        try {
            int vw = mp.getVideoWidth(), vh = mp.getVideoHeight();
            int w = tv.getWidth(), h = tv.getHeight();
            if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
            float scale = Math.max(w / (float) vw, h / (float) vh);
            float newW = vw * scale, newH = vh * scale;
            Matrix m = new Matrix();
            m.setScale(newW / w, newH / h);
            m.postTranslate((w - newW) / 2f, (h - newH) / 2f);
            tv.setTransform(m);
        } catch (Throwable ignored) {}
    }

    private static void release(MediaPlayer[] holder) {
        MediaPlayer mp = holder[0];
        holder[0] = null;
        if (mp == null) return;
        try { mp.stop(); } catch (Throwable ignored) {}
        try { mp.release(); } catch (Throwable ignored) {}
    }
}
