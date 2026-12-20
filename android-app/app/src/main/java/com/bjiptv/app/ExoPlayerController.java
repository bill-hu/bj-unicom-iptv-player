package com.bjiptv.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.util.ArrayList;

/**
 * 播放内核：Media3/ExoPlayer（唯一内核）。
 * 走标准 MediaCodecVideoRenderer → Surface 路径（芯片硬解，HDR 元数据与隔行场序由系统传递），
 * 实测 10bit HDR 4K 与 1080i 去隔行均正常。
 *
 * 音频软解（可选，用户设置开关）：手机芯片通常无 MP2/MPEG Layer II 硬解器，
 * 开启后把 FFmpeg 音频解码器排在 MediaCodec 前面，只软解音频、视频仍走硬解。
 */
public class ExoPlayerController {
    public interface ErrorListener {
        void onError(String message);
    }

    // 画面比例模式
    public static final int ASPECT_AUTO = 0;   // 自适应：跟随视频自身比例（默认）
    public static final int ASPECT_4_3 = 1;    // 强制 4:3（标清）
    public static final int ASPECT_16_9 = 2;   // 强制 16:9（高清）
    public static final int ASPECT_FILL = 3;   // 拉伸铺满（忽略比例，可能变形）

    private final Context context;
    private final PlayerView playerView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private ErrorListener errorListener;
    private int aspectMode = ASPECT_AUTO;

    public ExoPlayerController(Context context, PlayerView playerView) {
        this.context = context;
        this.playerView = playerView;
        // 不用 ExoPlayer 自带控制条：遥控器选台/返回由 App 自己接管，避免遮挡画面
        playerView.setUseController(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER);
    }

    public void setErrorListener(ErrorListener l) {
        errorListener = l;
    }

    /**
     * 设置画面比例模式。正在播放时立即生效。
     */
    public void setAspectMode(int mode) {
        aspectMode = mode;
        applyAspect(lastVideoW, lastVideoH, lastPixelRatio);
    }

    private int lastVideoW = 0, lastVideoH = 0;
    private float lastPixelRatio = 1f;

    /**
     * 把用户选的比例应用到 PlayerView 内部的 content frame。
     * PlayerView 在视频尺寸变化时会自动按视频自身比例 setAspectRatio，可能覆盖手动设置，
     * 因此在 onVideoSizeChanged 回调里也会调用本方法重新强制应用。
     */
    private void applyAspect(int videoW, int videoH, float pixelRatio) {
        AspectRatioFrameLayout frame = playerView.findViewById(androidx.media3.ui.R.id.exo_content_frame);
        if (frame == null) return;
        switch (aspectMode) {
            case ASPECT_FILL:
                // 拉伸铺满：忽略宽高比，画面填满整个屏幕（可能变形）
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL);
                break;
            case ASPECT_4_3:
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
                frame.setAspectRatio(4f / 3f);
                break;
            case ASPECT_16_9:
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
                frame.setAspectRatio(16f / 9f);
                break;
            case ASPECT_AUTO:
            default:
                // 自适应：恢复视频自身比例（含像素宽高比 SAR）
                frame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
                if (videoW > 0 && videoH > 0) {
                    frame.setAspectRatio((float) videoW / videoH * pixelRatio);
                }
                break;
        }
    }

    /**
     * @param softAudio 是否启用 FFmpeg 音频软解（仅当库可用时生效）
     */
    public void play(String url, boolean softAudio) {
        release();
        try {
            // 小缓冲 + 时间优先：局域网 HTTP 直播，换台首帧快、抗抖动够用
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(800, 2500, 500, 800)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build();

            boolean useFfmpeg = softAudio && FfmpegLibrary.isAvailable();

            ExoPlayer.Builder builder = new ExoPlayer.Builder(context)
                    .setLoadControl(loadControl);
            if (useFfmpeg) {
                // 只把 FFmpeg 挂到音频路径，视频继续用 DefaultRenderersFactory 的 MediaCodec 硬解
                builder.setRenderersFactory(new AudioFfmpegRenderersFactory(context));
            }
            player = builder.build();

            player.addListener(new Player.Listener() {
                @Override
                public void onPlayerError(PlaybackException error) {
                    String msg = error.getMessage();
                    mainHandler.post(() -> {
                        if (errorListener != null) errorListener.onError(msg);
                    });
                }

                @Override
                public void onVideoSizeChanged(androidx.media3.common.VideoSize vs) {
                    lastVideoW = vs.width;
                    lastVideoH = vs.height;
                    lastPixelRatio = vs.pixelWidthHeightRatio;
                    // PlayerView 会先按视频自身比例设置，这里在之后强制应用用户选择的比例
                    mainHandler.post(() -> applyAspect(lastVideoW, lastVideoH, lastPixelRatio));
                }
            });

            playerView.setPlayer(player);
            // 新播放器绑定后立即应用当前比例设置（FILL 等模式不依赖视频尺寸）
            applyAspect(lastVideoW, lastVideoH, lastPixelRatio);

            // 裸 TS over HTTP：ProgressiveMediaSource + 默认 ExtractorsFactory（自动识别 TS / H264 / H265）
            MediaItem item = new MediaItem.Builder().setUri(url).build();
            ProgressiveMediaSource.Factory sourceFactory = new ProgressiveMediaSource.Factory(
                    new DefaultDataSource.Factory(context),
                    new DefaultExtractorsFactory());
            player.setMediaSource(sourceFactory.createMediaSource(item));
            player.prepare();
            player.setPlayWhenReady(true);
        } catch (Throwable e) {
            if (errorListener != null) errorListener.onError(String.valueOf(e.getMessage()));
        }
    }

    /** 兼容旧调用（不启用软解） */
    public void play(String url) {
        play(url, false);
    }

    /**
     * 在标准渲染器基础上，把 FFmpeg 音频解码器放在 MediaCodec 之前：
     * - MP2 等 MediaCodec 不支持的格式 → FFmpeg 软解出声
     * - AAC/MP3 等 MediaCodec 支持的格式 → 仍优先走 MediaCodec（FFmpeg 排在后面兜底）
     * 视频渲染器完全是父类默认的 MediaCodec 硬解，不受影响。
     */
    private static class AudioFfmpegRenderersFactory extends DefaultRenderersFactory {
        AudioFfmpegRenderersFactory(Context context) {
            super(context);
        }

        @Override
        protected void buildAudioRenderers(Context context,
                                           int extensionRendererMode,
                                           MediaCodecSelector mediaCodecSelector,
                                           boolean enableDecoderFallback,
                                           AudioSink audioSink,
                                           Handler eventHandler,
                                           AudioRendererEventListener eventListener,
                                           ArrayList<Renderer> out) {
            // FFmpeg 先入列 → 优先匹配 MP2 等 MediaCodec 解不了的格式
            out.add(new FfmpegAudioRenderer(eventHandler, eventListener, new AudioProcessor[0]));
            super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
                    enableDecoderFallback, audioSink, eventHandler, eventListener, out);
        }
    }

    public void pause() {
        if (player != null) player.setPlayWhenReady(false);
    }

    public void resume() {
        if (player != null) player.setPlayWhenReady(true);
    }

    public boolean isPlaying() {
        return player != null && player.getPlayWhenReady();
    }

    public void release() {
        if (playerView != null) playerView.setPlayer(null);
        if (player != null) {
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }
}
