package expo.modules.xmenhance

import androidx.media3.effect.ConvolutionFunction1D
import androidx.media3.effect.SeparableConvolution

/**
 * CAS 式锐化（Media3 官方 `SeparableConvolution`，GPU 上跑，不改分辨率）。
 *
 * 为什么用这个而不是自己写 GLSL：
 *   `SeparableConvolution` 就是 Media3 提供的"一维卷积核"效果 —— 只要给出核函数，
 *   它负责纹理池、EGL、着色器编译。比自己实现 `BaseGlShaderProgram` 稳得多，
 *   而且 1.9.1 的 API 已经用 javap 核对过（domainStart/domainEnd/value）。
 *
 * 核（3 tap，标准 USM/CAS 形式）：
 *   [-a, 1+2a, -a]   a≈0.12 轻锐化 / 0.20 强锐化
 * 效果：边缘和线条变利、压缩块被压回去；真人剧会显得"干净"，二次元线条更硬。
 */
private class SharpenKernel(private val amount: Float) : ConvolutionFunction1D {
  override fun domainStart(): Float = -1f
  override fun domainEnd(): Float = 2f

  override fun value(x: Float): Float {
    val tap = Math.round(x).toInt()
    return when (tap) {
      -1 -> -amount
      0 -> 1f + 2f * amount
      1 -> -amount
      else -> 0f
    }
  }
}

/**
 * 可调节强度的锐化效果。
 * @param amount 0.05 很轻 / 0.12 标准 / 0.20 强（越强越容易出"油边"，也会更耗 GPU）
 */
class SharpenEffect(private val amount: Float) : SeparableConvolution(1f, 1f) {
  override fun getConvolution(presentationTimeUs: Long): ConvolutionFunction1D =
    SharpenKernel(amount)
}
