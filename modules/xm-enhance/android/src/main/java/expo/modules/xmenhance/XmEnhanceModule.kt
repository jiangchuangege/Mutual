package expo.modules.xmenhance

import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/**
 * 画质增强（探测/开关）。
 *
 * 真正的画面处理在 [EnhanceProfile] + 自研播放视图里做（Media3 + GPU effect）。
 * 这里先暴露能力探测和参数，让 JS 侧知道当前设备支持到哪一档。
 */
class XmEnhanceModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("XmEnhance")

    /**
     * 画质增强播放视图：JS 侧用 requireNativeView('XmEnhance','EnhancePlayerView') 渲染。
     * 属性：uri / enhanceLevel，事件：onProgress / onPlaybackState，方法：play / pause / seekTo / setRate。
     */
    View(EnhancePlayerView::class) {
      Prop("uri") { view: EnhancePlayerView, uri: String? -> view.setUri(uri) }
      Prop("enhanceLevel") { view: EnhancePlayerView, level: Int? -> view.setEnhanceLevel(level ?: 0) }
      Events("onProgress", "onPlaybackState")

      AsyncFunction("playNow") { view: EnhancePlayerView -> view.play() }
      AsyncFunction("pauseNow") { view: EnhancePlayerView -> view.pause() }
      AsyncFunction("seekToMs") { view: EnhancePlayerView, ms: Double -> view.seekTo(ms) }
      AsyncFunction("setPlaybackRate") { view: EnhancePlayerView, rate: Float -> view.setRate(rate) }
      AsyncFunction("currentPositionMs") { view: EnhancePlayerView -> view.positionMs() }
      AsyncFunction("currentDurationMs") { view: EnhancePlayerView -> view.durationMs() }
    }

    /** 这个设备是否支持 Media3 的 GPU 后处理（Android 都支持，保留给将来做机型白名单） */
    Function("isSupported") {
      android.os.Build.VERSION.SDK_INT >= 24
    }

    /** 推荐档位：0 关 / 1 锐化去块（CAS） / 2 锐化+超分（Anime4K） */
    Function("recommendLevel") {
      val mem = Runtime.getRuntime().maxMemory() / (1024 * 1024)
      when {
        mem >= 512 -> 2
        mem >= 256 -> 1
        else -> 0
      }
    }

    /** 当前设备的 GPU 渲染器名（给诊断页看，也方便按机型降级） */
    Function("gpuName") {
      try {
        val clazz = Class.forName("android.opengl.GLES20")
        val method = clazz.getMethod("glGetString", Int::class.javaPrimitiveType)
        String((method.invoke(null, 0x1F01) as ByteArray? ?: ByteArray(0)))
      } catch (err: Throwable) {
        ""
      }
    }
  }
}
