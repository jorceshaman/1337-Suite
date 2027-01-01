package com.danielsapps.suite1337.core.studio.portrait

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM 3D depth-to-normal derivation, Lambertian / Blinn-Phong / grazing-rim virtual relighting,
 * and physically scaled optical depth lens bokeh with polygon/anamorphic apertures and highlight bloom.
 */
object DepthRelightAndBokehMath {

    data class LightContribution(
        val diffuse: Float,
        val specular: Float,
        val rim: Float,
        val attenuation: Float
    )

    /**
     * Derives normalized 3D surface normals `(nx, ny, nz)` packed as 3 floats per pixel using a
     * Sobel gradient over [depth] (`0` = far, `1` = near). Flat depth yields `(0, 0, 1)`.
     */
    fun deriveSurfaceNormals(
        depth: FloatArray,
        width: Int,
        height: Int,
        normalStrength: Float = 2.5f
    ): FloatArray {
        val count = width * height
        if (width <= 0 || height <= 0 || depth.size < count) return FloatArray(0)
        val out = FloatArray(count * 3)
        val scale = normalStrength.coerceAtLeast(0.05f)
        for (y in 0 until height) {
            val ym = (y - 1).coerceAtLeast(0)
            val yp = (y + 1).coerceAtMost(height - 1)
            for (x in 0 until width) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(width - 1)
                val tl = depth[ym * width + xm]; val tc = depth[ym * width + x]; val tr = depth[ym * width + xp]
                val ml = depth[y * width + xm];                                  val mr = depth[y * width + xp]
                val bl = depth[yp * width + xm]; val bc = depth[yp * width + x]; val br = depth[yp * width + xp]

                val gx = (tr + 2f * mr + br) - (tl + 2f * ml + bl)
                val gy = (bl + 2f * bc + br) - (tl + 2f * tc + tr)
                val vx = -gx * scale
                val vy = -gy * scale
                val vz = 1.0f
                val invLen = 1f / sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-6f)
                val o = (y * width + x) * 3
                out[o] = vx * invLen
                out[o + 1] = vy * invLen
                out[o + 2] = vz * invLen
            }
        }
        return out
    }

    /**
     * Evaluates inverse-square distance attenuation, Lambertian diffuse, Blinn-Phong specular
     * (`N·H^24`), and grazing-angle subject rim light for a single virtual 3D light source.
     */
    fun evaluateLightContribution(
        px: Float,
        py: Float,
        pz: Float,
        nx: Float,
        ny: Float,
        nz: Float,
        light: VirtualLightSource,
        subjectAlpha: Float = 1.0f
    ): LightContribution {
        val dx = light.x - px
        val dy = light.y - py
        val dz = light.z - pz
        val distSq = dx * dx + dy * dy + dz * dz
        val dist = sqrt(distSq).coerceAtLeast(1e-4f)
        val lx = dx / dist
        val ly = dy / dist
        val lz = dz / dist

        val attenuation = 1f / (1f + light.falloff.coerceAtLeast(0f) * distSq)
        val intensity = light.intensity.coerceAtLeast(0f)

        val ndotl = max(0f, nx * lx + ny * ly + nz * lz)
        val diffuse = ndotl * attenuation * intensity

        // Blinn-Phong half vector between light direction L and camera view V = (0, 0, 1)
        val hxRaw = lx
        val hyRaw = ly
        val hzRaw = lz + 1f
        val hLen = sqrt(hxRaw * hxRaw + hyRaw * hyRaw + hzRaw * hzRaw).coerceAtLeast(1e-5f)
        val ndoth = max(0f, (nx * hxRaw + ny * hyRaw + nz * hzRaw) / hLen)
        val specular = ndoth.pow(24f) * attenuation * light.specularStrength.coerceAtLeast(0f) * intensity

        // Grazing Fresnel-style rim light concentrated around silhouette edges pointing toward the light
        val fresnel = (1f - max(0f, nz)).pow(2f)
        val planarAlign = max(0f, nx * lx + ny * ly + 0.15f)
        val rim = fresnel * planarAlign * light.rimWeight.coerceAtLeast(0f) *
            attenuation * intensity * subjectAlpha.coerceIn(0f, 1f)

        return LightContribution(
            diffuse = diffuse,
            specular = specular,
            rim = rim,
            attenuation = attenuation
        )
    }

    /**
     * Applies multi-light 3D virtual relighting in linear RGB space with soft highlight roll-off
     * and background dimming weighted by `(1 - subjectMask)`.
     */
    fun apply3DRelighting(
        pixels: IntArray,
        width: Int,
        height: Int,
        depth: FloatArray,
        normals: FloatArray,
        subjectMask: FloatArray?,
        lights: List<VirtualLightSource>,
        ambientFill: Float = 0.55f,
        backgroundDim: Float = 0.0f
    ): IntArray {
        val count = width * height
        if (count <= 0 || pixels.size < count) return pixels.copyOf()
        if (lights.isEmpty() && ambientFill >= 0.999f && backgroundDim <= 0.001f) {
            return pixels.copyOf()
        }
        val out = IntArray(count)
        val wDenom = max(1, width - 1).toFloat()
        val hDenom = max(1, height - 1).toFloat()
        val hasNormals = normals.size >= count * 3
        val hasDepth = depth.size >= count
        val hasMask = subjectMask != null && subjectMask.size >= count

        val lR = FloatArray(lights.size)
        val lG = FloatArray(lights.size)
        val lB = FloatArray(lights.size)
        for (i in lights.indices) {
            val c = lights[i].colorArgb
            lR[i] = srgbToLinear(((c ushr 16) and 0xFF) / 255f)
            lG[i] = srgbToLinear(((c ushr 8) and 0xFF) / 255f)
            lB[i] = srgbToLinear((c and 0xFF) / 255f)
        }
        val safeAmbient = ambientFill.coerceIn(0.05f, 1.5f)
        val safeBgDim = backgroundDim.coerceIn(0f, 0.95f)

        for (y in 0 until height) {
            val py = y / hDenom
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val px = x / wDenom
                val argb = pixels[idx]
                val a = argb and 0xFF000000.toInt()
                val sr = srgbToLinear(((argb ushr 16) and 0xFF) / 255f)
                val sg = srgbToLinear(((argb ushr 8) and 0xFF) / 255f)
                val sb = srgbToLinear((argb and 0xFF) / 255f)

                val pz = if (hasDepth) depth[idx].coerceIn(0f, 1f) else 0.5f
                val sub = if (hasMask) subjectMask!![idx].coerceIn(0f, 1f) else 1f
                val nx = if (hasNormals) normals[idx * 3] else 0f
                val ny = if (hasNormals) normals[idx * 3 + 1] else 0f
                val nz = if (hasNormals) normals[idx * 3 + 2] else 1f

                // Background dim softly darkens non-subject areas for Contour/Stage/Neon Rim rigs
                val bgFactor = 1f - safeBgDim * (1f - sub)
                var accR = safeAmbient * bgFactor
                var accG = safeAmbient * bgFactor
                var accB = safeAmbient * bgFactor
                var addR = 0f
                var addG = 0f
                var addB = 0f

                for (li in lights.indices) {
                    val contrib = evaluateLightContribution(px, py, pz, nx, ny, nz, lights[li], sub)
                    val diffScale = contrib.diffuse * (0.35f + 0.65f * bgFactor)
                    accR += diffScale * lR[li]
                    accG += diffScale * lG[li]
                    accB += diffScale * lB[li]
                    val specRim = contrib.specular + contrib.rim
                    addR += specRim * lR[li]
                    addG += specRim * lG[li]
                    addB += specRim * lB[li]
                }

                val outR = linearToSrgb(softRollOff(sr * accR + addR * 0.65f))
                val outG = linearToSrgb(softRollOff(sg * accG + addG * 0.65f))
                val outB = linearToSrgb(softRollOff(sb * accB + addB * 0.65f))
                out[idx] = a or (toByte(outR) shl 16) or (toByte(outG) shl 8) or toByte(outB)
            }
        }
        return out
    }

    /**
     * Physically scaled circle-of-confusion radius in pixels. Returns `0f` at the focus plane and
     * scales inversely with aperture `fStop` (`f/1.4` yields shallowest DoF, `f/16` deepest).
     */
    fun computeCircleOfConfusionPx(
        pixelDepth: Float,
        focusDepth: Float,
        fStop: Float,
        maxRadiusPx: Float
    ): Float {
        if (maxRadiusPx <= 0f) return 0f
        val safeStop = fStop.coerceIn(1.4f, 16f)
        val depthDelta = abs(pixelDepth.coerceIn(0f, 1f) - focusDepth.coerceIn(0f, 1f))
        val apertureScale = 1.4f / safeStop
        return (depthDelta * apertureScale * 2.2f * maxRadiusPx).coerceIn(0f, maxRadiusPx)
    }

    /**
     * Builds normalized `(dx, dy)` aperture kernel sample offsets inside `[-1..1]` matching
     * Circular, Hexagonal (6-blade), Octagonal (8-blade), or Anamorphic oval iris geometry.
     */
    fun buildApertureKernelOffsets(
        shape: BokehApertureShape,
        ringSamples: Int = 24
    ): Array<Pair<Float, Float>> {
        val points = ArrayList<Pair<Float, Float>>(ringSamples + 16)
        val goldenAngle = 2.39996323f
        val targetCount = ringSamples.coerceIn(8, 64)
        var i = 0
        while (points.size < targetCount && i < targetCount * 4) {
            val frac = (i + 0.5f) / (targetCount * 1.15f)
            val r = sqrt(frac.coerceAtMost(1f))
            val theta = i * goldenAngle
            val ox = r * cos(theta)
            val oy = r * sin(theta)
            val mapped = when (shape) {
                BokehApertureShape.CIRCULAR -> ox to oy
                BokehApertureShape.HEXAGONAL -> clampToPolygon(ox, oy, sides = 6)
                BokehApertureShape.OCTAGONAL -> clampToPolygon(ox, oy, sides = 8)
                BokehApertureShape.ANAMORPHIC -> (ox * 0.55f) to (oy * 1.15f)
            }
            if (mapped != null) points += mapped
            i++
        }
        return points.toTypedArray()
    }

    /**
     * Renders depth-aware optical lens bokeh with hair/foreground-edge bleed rejection and
     * specular highlight bloom on bright out-of-focus background lights.
     */
    fun applyOpticalDepthBokeh(
        pixels: IntArray,
        width: Int,
        height: Int,
        depth: FloatArray,
        subjectMask: FloatArray?,
        params: OpticalBokehParams
    ): IntArray {
        val count = width * height
        if (!params.enabled || count <= 0 || pixels.size < count || depth.size < count) {
            return pixels.copyOf()
        }
        val maxRadiusPx = (min(width, height) * params.maxBlurFraction.coerceIn(0.005f, 0.08f))
            .coerceIn(1f, 36f)
        val kernel = buildApertureKernelOffsets(params.apertureShape, ringSamples = 28)
        val hasMask = subjectMask != null && subjectMask.size >= count
        val out = IntArray(count)
        val bloomGain = params.highlightBloom.coerceIn(0f, 1f) * 3.8f
        val protect = params.hairProtection.coerceIn(0f, 1f)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val cDepth = depth[idx].coerceIn(0f, 1f)
                val sub = if (hasMask) subjectMask!![idx].coerceIn(0f, 1f) else 0f
                val rawCoc = computeCircleOfConfusionPx(cDepth, params.focusDepth, params.fStop, maxRadiusPx)
                val coc = rawCoc * (1f - protect * sub * 0.92f)

                if (coc < 0.65f) {
                    out[idx] = pixels[idx]
                    continue
                }

                val center = pixels[idx]
                val a = center and 0xFF000000.toInt()
                var sumR = ((center ushr 16) and 0xFF).toFloat()
                var sumG = ((center ushr 8) and 0xFF).toFloat()
                var sumB = (center and 0xFF).toFloat()
                var sumW = 1.0f

                for (off in kernel) {
                    val sx = (x + off.first * coc).roundToInt().coerceIn(0, width - 1)
                    val sy = (y + off.second * coc).roundToInt().coerceIn(0, height - 1)
                    val sIdx = sy * width + sx
                    val sDepth = depth[sIdx].coerceIn(0f, 1f)

                    // Reject foreground samples bleeding onto blurred background pixels
                    val depthDiff = sDepth - cDepth
                    var w = if (depthDiff > 0.14f) 0.12f else 1.0f
                    if (hasMask && sub < 0.25f && subjectMask!![sIdx] > 0.72f) {
                        w *= 0.15f
                    }
                    val sp = pixels[sIdx]
                    val sr = ((sp ushr 16) and 0xFF).toFloat()
                    val sg = ((sp ushr 8) and 0xFF).toFloat()
                    val sb = (sp and 0xFF).toFloat()

                    // Specular bokeh highlight bloom on bright out-of-focus dots
                    if (bloomGain > 0.01f) {
                        val luma = (0.2126f * sr + 0.7152f * sg + 0.0722f * sb) / 255f
                        if (luma > 0.72f && sDepth <= params.focusDepth + 0.12f) {
                            val boost = (luma - 0.72f) / 0.28f
                            w *= 1f + bloomGain * boost * boost
                        }
                    }

                    sumR += sr * w
                    sumG += sg * w
                    sumB += sb * w
                    sumW += w
                }
                val invW = 1f / sumW.coerceAtLeast(1e-5f)
                val or = (sumR * invW).roundToInt().coerceIn(0, 255)
                val og = (sumG * invW).roundToInt().coerceIn(0, 255)
                val ob = (sumB * invW).roundToInt().coerceIn(0, 255)
                out[idx] = a or (or shl 16) or (og shl 8) or ob
            }
        }
        return out
    }

    private fun clampToPolygon(ox: Float, oy: Float, sides: Int): Pair<Float, Float> {
        val r = hypot(ox, oy)
        if (r < 1e-5f) return 0f to 0f
        val angle = atan2(oy, ox)
        val sector = (2f * PI.toFloat()) / sides
        val mod = ((angle % sector) + sector) % sector - sector * 0.5f
        val polyScale = cos(PI.toFloat() / sides) / cos(mod).coerceAtLeast(0.25f)
        return (ox * polyScale) to (oy * polyScale)
    }

    private fun hypot(x: Float, y: Float): Float = sqrt(x * x + y * y)

    private fun softRollOff(v: Float): Float {
        if (v <= 0f) return 0f
        if (v <= 1f) return v
        val excess = v - 1f
        return (1f + excess / (1f + 0.85f * excess)).coerceAtMost(1.0f)
    }

    private fun srgbToLinear(c: Float): Float {
        val s = c.coerceIn(0f, 1f)
        return if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun linearToSrgb(c: Float): Float {
        val l = c.coerceIn(0f, 1f)
        return if (l <= 0.0031308f) l * 12.92f else 1.055f * l.pow(1f / 2.4f) - 0.055f
    }

    private fun toByte(v: Float): Int = (v.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
}
