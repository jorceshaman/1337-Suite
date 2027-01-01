package com.danielsapps.suite1337.core.camera.pro

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * OpenGL ES 3.0 viewfinder renderer with zero-latency hardware trilinear `GL_TEXTURE_3D`
 * `.cube` LUT monitor overlay. Designed strictly for `GLSurfaceView.RENDERMODE_WHEN_DIRTY`.
 */
class ProCameraViewfinderLutRenderer(
    private val onRequestRender: () -> Unit,
    private val onSurfaceReady: (SurfaceTexture, Surface, Int, Int) -> Unit,
    private val onSurfaceDestroyed: () -> Unit
) : GLSurfaceView.Renderer {

    private val texMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val vertexBuffer: FloatBuffer
    private val texCoordBuffer: FloatBuffer

    private var programId = 0
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var aPositionLoc = -1
    private var aTexCoordLoc = -1
    private var uTexMatrixLoc = -1
    private var uMvpMatrixLoc = -1
    private var uCameraTexLoc = -1
    private var uLutTexLoc = -1
    private var uLutEnabledLoc = -1
    private var uLutIntensityLoc = -1

    private var surfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var sensorRotationDegrees = 90
    private var isFrontFacing = false
    private var previewWidth = 1920
    private var previewHeight = 1080

    @Volatile
    private var pendingLutTable: Lut3dTable? = null
    private val lutDirty = AtomicBoolean(false)
    @Volatile
    private var lutEnabled = false
    @Volatile
    private var lutIntensity = 1.0f
    private val frameAvailable = AtomicBoolean(false)

    init {
        Matrix.setIdentityM(texMatrix, 0)
        Matrix.setIdentityM(mvpMatrix, 0)

        vertexBuffer = ByteBuffer.allocateDirect(QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_VERTICES)
                position(0)
            }

        texCoordBuffer = ByteBuffer.allocateDirect(QUAD_TEX_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_TEX_COORDS)
                position(0)
            }
    }

    fun setLutTable(table: Lut3dTable?, intensity: Float = 1.0f) {
        pendingLutTable = table
        lutIntensity = intensity.coerceIn(0f, 1f)
        lutDirty.set(true)
        onRequestRender()
    }

    fun updatePreviewGeometry(
        sensorOrientation: Int,
        frontFacing: Boolean,
        bufferWidth: Int,
        bufferHeight: Int
    ) {
        sensorRotationDegrees = sensorOrientation
        isFrontFacing = frontFacing
        previewWidth = bufferWidth.coerceAtLeast(1)
        previewHeight = bufferHeight.coerceAtLeast(1)
        updateMvpMatrix()
        onRequestRender()
    }

    fun getCameraSurface(): Surface? = cameraSurface

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        programId = compileProgram(VERTEX_SHADER_ES3, FRAGMENT_SHADER_ES3)
        if (programId == 0) return

        aPositionLoc = GLES30.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES30.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uMvpMatrixLoc = GLES30.glGetUniformLocation(programId, "uMvpMatrix")
        uCameraTexLoc = GLES30.glGetUniformLocation(programId, "uCameraTex")
        uLutTexLoc = GLES30.glGetUniformLocation(programId, "uLutTex")
        uLutEnabledLoc = GLES30.glGetUniformLocation(programId, "uLutEnabled")
        uLutIntensityLoc = GLES30.glGetUniformLocation(programId, "uLutIntensity")

        val texIds = IntArray(2)
        GLES30.glGenTextures(2, texIds, 0)
        oesTextureId = texIds[0]
        lutTextureId = texIds[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // Bind a 2x2x2 identity 3D LUT initially so sampler3D is always complete.
        uploadIdentity3dLut()

        surfaceTexture?.release()
        cameraSurface?.release()
        val st = SurfaceTexture(oesTextureId)
        st.setDefaultBufferSize(previewWidth, previewHeight)
        st.setOnFrameAvailableListener {
            frameAvailable.set(true)
            onRequestRender()
        }
        val surf = Surface(st)
        surfaceTexture = st
        cameraSurface = surf
        lutDirty.set(true)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        updateMvpMatrix()
        val st = surfaceTexture
        val surf = cameraSurface
        if (st != null && surf != null) {
            st.setDefaultBufferSize(previewWidth, previewHeight)
            onSurfaceReady(st, surf, surfaceWidth, surfaceHeight)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val st = surfaceTexture ?: return
        if (programId == 0) return

        if (frameAvailable.compareAndSet(true, false)) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            }
        }

        if (lutDirty.compareAndSet(true, false)) {
            val table = pendingLutTable
            if (table != null) {
                lutEnabled = upload3dLut(table)
            } else {
                lutEnabled = false
                uploadIdentity3dLut()
            }
        }

        GLES30.glUseProgram(programId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(uCameraTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(uLutTexLoc, 1)

        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES30.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniform1i(uLutEnabledLoc, if (lutEnabled && lutIntensity > 0.005f) 1 else 0)
        GLES30.glUniform1f(uLutIntensityLoc, lutIntensity)

        vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(aPositionLoc)
        GLES30.glVertexAttribPointer(aPositionLoc, 2, GLES30.GL_FLOAT, false, 0, vertexBuffer)

        texCoordBuffer.position(0)
        GLES30.glEnableVertexAttribArray(aTexCoordLoc)
        GLES30.glVertexAttribPointer(aTexCoordLoc, 2, GLES30.GL_FLOAT, false, 0, texCoordBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(aPositionLoc)
        GLES30.glDisableVertexAttribArray(aTexCoordLoc)
    }

    /**
     * Releases all OpenGL objects, `SurfaceTexture`, and `Surface`.
     * Call on the GL thread via `GLSurfaceView.queueEvent` or after surface teardown.
     */
    fun releaseGlResources() {
        onSurfaceDestroyed()
        surfaceTexture?.setOnFrameAvailableListener(null)
        runCatching { cameraSurface?.release() }
        runCatching { surfaceTexture?.release() }
        cameraSurface = null
        surfaceTexture = null

        val ids = intArrayOf(oesTextureId, lutTextureId).filter { it != 0 }.toIntArray()
        if (ids.isNotEmpty()) {
            runCatching { GLES30.glDeleteTextures(ids.size, ids, 0) }
        }
        oesTextureId = 0
        lutTextureId = 0
        if (programId != 0) {
            runCatching { GLES30.glDeleteProgram(programId) }
            programId = 0
        }
    }

    private fun updateMvpMatrix() {
        Matrix.setIdentityM(mvpMatrix, 0)
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        val swapped = (sensorRotationDegrees % 180) != 0
        val contentW = if (swapped) previewHeight.toFloat() else previewWidth.toFloat()
        val contentH = if (swapped) previewWidth.toFloat() else previewHeight.toFloat()
        val viewAspect = surfaceWidth.toFloat() / surfaceHeight.toFloat()
        val contentAspect = contentW / contentH

        // Center-fit crop so preview fills the viewfinder cleanly without stretching
        var scaleX = 1f
        var scaleY = 1f
        if (contentAspect > viewAspect) {
            scaleX = contentAspect / viewAspect
        } else {
            scaleY = viewAspect / contentAspect
        }
        if (isFrontFacing) scaleX = -scaleX
        Matrix.scaleM(mvpMatrix, 0, scaleX, scaleY, 1f)
    }

    private fun uploadIdentity3dLut() {
        val buf = ByteBuffer.allocateDirect(2 * 2 * 2 * 4).order(ByteOrder.nativeOrder())
        for (b in 0..1) {
            for (g in 0..1) {
                for (r in 0..1) {
                    buf.put((r * 255).toByte())
                    buf.put((g * 255).toByte())
                    buf.put((b * 255).toByte())
                    buf.put(255.toByte())
                }
            }
        }
        buf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, 2, 2, 2, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
    }

    private fun upload3dLut(table: Lut3dTable): Boolean {
        val n = table.size.coerceIn(2, 65)
        val srcN = table.size
        val data = table.rgbData
        val buf = ByteBuffer.allocateDirect(n * n * n * 4).order(ByteOrder.nativeOrder())
        for (b in 0 until n) {
            val sb = ((b.toFloat() / (n - 1).toFloat()) * (srcN - 1)).roundToInt().coerceIn(0, srcN - 1)
            for (g in 0 until n) {
                val sg = ((g.toFloat() / (n - 1).toFloat()) * (srcN - 1)).roundToInt().coerceIn(0, srcN - 1)
                for (r in 0 until n) {
                    val sr = ((r.toFloat() / (n - 1).toFloat()) * (srcN - 1)).roundToInt().coerceIn(0, srcN - 1)
                    val off = ((sb * srcN + sg) * srcN + sr) * 3
                    buf.put((data[off].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
                    buf.put((data[off + 1].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
                    buf.put((data[off + 2].coerceIn(0f, 1f) * 255f).roundToInt().toByte())
                    buf.put(255.toByte())
                }
            }
        }
        buf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, n, n, n, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
        return true
    }

    private fun compileProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )
        private val QUAD_TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        private const val VERTEX_SHADER_ES3 = """#version 300 es
            in vec4 aPosition;
            in vec4 aTexCoord;
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            out vec2 vTexCoord;
            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER_ES3 = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            precision mediump sampler3D;
            in vec2 vTexCoord;
            uniform samplerExternalOES uCameraTex;
            uniform sampler3D uLutTex;
            uniform int uLutEnabled;
            uniform float uLutIntensity;
            out vec4 fragColor;
            void main() {
                vec4 src = texture(uCameraTex, vTexCoord);
                if (uLutEnabled == 1) {
                    vec3 mapped = texture(uLutTex, clamp(src.rgb, 0.0, 1.0)).rgb;
                    fragColor = vec4(mix(src.rgb, mapped, uLutIntensity), src.a);
                } else {
                    fragColor = src;
                }
            }
        """
    }
}
