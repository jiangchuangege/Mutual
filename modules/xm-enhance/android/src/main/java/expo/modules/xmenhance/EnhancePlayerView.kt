package expo.modules.xmenhance

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import androidx.media3.common.MediaItem
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import expo.modules.kotlin.AppContext
import expo.modules.kotlin.viewevent.EventDispatcher
import expo.modules.kotlin.views.ExpoView

/**
 * 画质增强播放视图（媒体3 + GPU 后处理）。
 *
 * 为什么不用 expo-video：它不暴露 surface，任何 GPU 后处理都挂不上去。
 * 这个视图自己持有 ExoPlayer + PlayerView，用 `setVideoEffects` 在 GPU 上跑滤镜，
 * 全程不解码两次、不额外下载 —— 就是把已经解出来的帧在 GPU 上过一遍。
 *
 * 档位（[level]）：
 *   0 = 原画（不加任何效果）
 *   1 = 增强：对比度 + 饱和度 + 亮度微调（稳定的内置 GPU 着色器）
 *   2 = 增强 + 锐化去块（CAS 着色器，见 M1c）
 */
class EnhancePlayerView(context: Context, appContext: AppContext) : ExpoView(context, appContext) {
  private val handler = Handler(Looper.getMainLooper())
  private var player: ExoPlayer? = null
  private var level = 0
  private var currentUri: String? = null
  /** AUTO_DEGRADE：连续缓冲计数（卡太久就自动降档） */
  private var bufferTicks = 0
  /** DEFER_EFFECTS：首帧渲染出来之前不挂滤镜，挂早了会让画面定格 */
  private var renderedOnce = false

  /** 播放进度（毫秒）上报，JS 侧据此做"镜头同步" */
  private val onProgress by EventDispatcher()

  /** 播放状态变化（正在播 / 暂停 / 缓冲） */
  private val onPlaybackState by EventDispatcher()

  /** 视频画面层：必须用 TextureView —— GPU 后处理(setVideoEffects)输出不到 SurfaceView */
  private val textureView = TextureView(context)
  private val container = AspectRatioFrameLayout(context)

  init {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    container.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    container.addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    startTicker()
  }

  fun setUri(uri: String?) {
    if (uri == null || uri == currentUri) return
    currentUri = uri
    ensurePlayer()
    player?.setMediaItem(MediaItem.fromUri(Uri.parse(uri)))
    player?.prepare()
    // 滤镜等首帧出来再挂（见 DEFER_EFFECTS）

  }

  fun setEnhanceLevel(next: Int) {
    val clamped = next.coerceIn(0, 2)
    if (clamped == level) return
    level = clamped
    /*
     * REBUILD_ON_LEVEL：直接改 effect 列表在部分机型上会让视频管线停在上一帧
     * （表现为"切档之后画面不动"）。这里干脆重建播放器再喂同一个地址，最稳。
     */
    try {
      val uri = currentUri
      player?.release()
      player = null
      
      currentUri = null
      renderedOnce = false
      if (uri != null) setUri(uri)
    } catch (err: Throwable) {
      applyEffects()
    }
  }

  fun play() {
    ensurePlayer()
    player?.play()
  }

  fun pause() {
    player?.pause()
  }

  fun seekTo(positionMs: Double) {
    player?.seekTo(positionMs.toLong().coerceAtLeast(0))
  }

  fun setRate(rate: Float) {
    player?.setPlaybackSpeed(if (rate <= 0f) 1f else rate)
  }

  fun positionMs(): Double = player?.currentPosition?.toDouble() ?: 0.0

  fun durationMs(): Double = player?.duration?.toDouble() ?: 0.0
    .let { if (it < 0) 0.0 else it }

  /**
   * 把所有滤镜挂到 ExoPlayer 上。level 越高，GPU 上过的 pass 越多。
   * 这里全部是 Media3 官方 effect，稳定、可预期；CAS 锐化着色器在 M1c 追加。
   */
  private fun applyEffects() {
    val exo = player ?: return
    if (!renderedOnce) return
    val effects: List<androidx.media3.common.Effect> = when (level) {
      0 -> emptyList()
      1 -> listOf(
        SharpenEffect(0.12f),
        HslAdjustment.Builder().adjustSaturation(3f).build(),
      )
      else -> listOf(
        /*
         * SIZE_KEEP（真凶修正）：
         * 之前这里放了 LanczosResample 把画面重采样到 1920x1080 —— **改变了输出帧尺寸**。
         * Media3 的规则是：一旦效果链改变了画面尺寸，必须再补一个 Presentation 把
         * 输出重新映射到 surface；否则合成器拿到的帧尺寸和 surface 对不上，
         * 表现就是"有声音、画面定住不动"（用户实测）。
         *
         * 现在这档只做同尺寸的处理（锐化 + 对比度 + 饱和度），帧尺寸不变、管线最稳。
         * 超分（改尺寸）以后单独做，并且必须配 Presentation，不能像之前那样只挂 Resample。
         */
        SharpenEffect(0.20f),
        Contrast(0.08f),
        HslAdjustment.Builder().adjustSaturation(6f).build(),
      )
    }
    try {
      exo.setVideoEffects(effects)
    } catch (err: Throwable) {
      // 个别机型/解码器不支持后处理：安静降级为原画，不要让播放挂掉
      try {
        exo.setVideoEffects(emptyList())
      } catch (err2: Throwable) {
        /* 忽略 */
      }
    }
  }

  private fun ensurePlayer() {
    if (player != null) return
    /*
     * 采集站只有 300~480kbps 且抖动大：把起播门槛和前向缓冲都调大，
     * 用多等一两秒换连续播放（用户反馈"自己看也老卡"）。
     */
    val loadControl = DefaultLoadControl.Builder()
      .setBufferDurationsMs(15_000, 60_000, 6_000, 4_000)
      .build()
    val exo = ExoPlayer.Builder(context).setLoadControl(loadControl).build()
    player = exo
    exo.setVideoTextureView(textureView)
    exo.addListener(object : androidx.media3.common.Player.Listener {
      override fun onPlaybackStateChanged(state: Int) {
        onPlaybackState(mapOf("state" to state, "playing" to exo.isPlaying))
      }

      /*
       * DEFER_EFFECTS：首帧渲染成功之后再挂 GPU 滤镜。
       * 实测在"全屏 Modal 新建视图"这个场景下，prepare 阶段就挂滤镜会让输出帧
       * 与 surface 对不上 → 黑屏/错位/定格；等真正渲染出第一帧再挂就稳。
       */
      override fun onRenderedFirstFrame() {
        renderedOnce = true
        applyEffects()
      }
    })
  }

  private fun startTicker() {
    handler.postDelayed(object : Runnable {
      override fun run() {
        val exo = player
        if (exo != null) {
          /* AUTO_DEGRADE：一直缓冲就降一档（2→1→0），画质让位给流畅 */
          if (exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING && exo.playWhenReady) {
            bufferTicks += 1
            if (bufferTicks >= 6 && level > 0) {
              bufferTicks = 0
              setEnhanceLevel(level - 1)
              onPlaybackState(mapOf("state" to exo.playbackState, "playing" to exo.isPlaying, "degraded" to level))
            }
          } else if (exo.isPlaying) {
            bufferTicks = 0
          }
          onProgress(
            mapOf(
              "positionMs" to exo.currentPosition.toDouble(),
              "durationMs" to (if (exo.duration > 0) exo.duration else 0).toDouble(),
              "playing" to exo.isPlaying,
              "buffering" to (exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING),
            ),
          )
        }
        handler.postDelayed(this, 500)
      }
    }, 500)
  }

  override fun onDetachedFromWindow() {
    handler.removeCallbacksAndMessages(null)
    player?.release()
    player = null
    
    super.onDetachedFromWindow()
  }
}
