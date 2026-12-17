package com.absinthe.libchecker.view.app

import android.graphics.BlendMode
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

internal const val PROGRESSIVE_BLUR_RADIUS_DP = 10f
internal const val PROGRESSIVE_CURVE = 2.4f
internal const val PROGRESSIVE_SURFACE_TINT_ALPHA = 0.3f

/** Draws a progressive blur over the backdrop, keeping the sharp source inside the effect stack
 * so the result is self-contained and opaque. For a scroll viewport the edge also blends into the
 * dialog surface.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class ProgressiveBlurEffect(radius: Float) {
  private val layers = floatArrayOf(1f, 0.4f, 0.13f).map { fraction ->
    RenderEffect.createBlurEffect(radius * fraction, radius * fraction, Shader.TileMode.CLAMP)
  }
  private val maskShaders = Array(MASK_COUNT) { RuntimeShader(LEVEL_MASK) }
  private val bands = FloatArray(4)
  private var cached: RenderEffect? = null
  private var cachedSurfaceBlend = false

  fun create(
    start: Float,
    end: Float,
    otherStart: Float = start,
    otherEnd: Float = end,
    blendIntoSurface: Boolean = false
  ): RenderEffect {
    cached?.let {
      if (bands[0] == start && bands[1] == end && bands[2] == otherStart && bands[3] == otherEnd &&
        cachedSurfaceBlend == blendIntoSurface
      ) {
        return it
      }
    }
    bands[0] = start
    bands[1] = end
    bands[2] = otherStart
    bands[3] = otherEnd
    cachedSurfaceBlend = blendIntoSurface
    maskShaders.forEachIndexed { index, shader ->
      shader.setFloatUniform("bands", start, end, otherStart, otherEnd)
      shader.setFloatUniform("surfaceBlend", if (blendIntoSurface) 1f else 0f)
      shader.setFloatUniform("level", (index + 1).toFloat())
    }

    fun mask(level: Int): RenderEffect = RenderEffect.createRuntimeShaderEffect(maskShaders[level - 1], "child")

    // Partition the alpha-over cascade into complementary weights and composite the sharp
    // source with the blurred levels so the output is opaque and self-contained.
    var stack = mask(MASK_COUNT)
    for (i in layers.indices.reversed()) {
      val layer = RenderEffect.createChainEffect(mask(i + 1), layers[i])
      stack = RenderEffect.createBlendModeEffect(stack, layer, BlendMode.PLUS)
    }
    return stack.also { cached = it }
  }
}

private const val MASK_COUNT = 4

private const val LEVEL_MASK = """
uniform shader child;
uniform float4 bands;
uniform float level;
uniform float surfaceBlend;

half4 main(float2 p) {
  float t = clamp(min((p.y - bands.x) / (bands.y - bands.x),
                      (p.y - bands.z) / (bands.w - bands.z)), 0.0, 1.0);
  float ramp = pow(smoothstep(0.0, 1.0, t), $PROGRESSIVE_CURVE);
  float weight = smoothstep(0.0, 1.0, level - 3.0 * ramp)
      - smoothstep(0.0, 1.0, level - 1.0 - 3.0 * ramp);
  if (surfaceBlend > 0.0) {
    weight *= (1.0 - $PROGRESSIVE_SURFACE_TINT_ALPHA * (1.0 - ramp)) * smoothstep(0.0, 0.40, t);
  }
  half4 color = child.eval(p);
  if (surfaceBlend <= 0.0 && color.a > 0.0039) {
    color = half4(color.rgb / color.a, 1.0);
  }
  return color * half(weight);
}
"""
