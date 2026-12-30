package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// Native OpenGL ES 2.0 cyberpunk glitch handoff transition renderer,
// inspired by Cyberpunk Error page (MIT License: Copyright (c) 2026 ltrademark,
// https://codepen.io/ltrademark/pen/xpgprZ).
//
// 100% offline: replaces external video/CSS/WebView with procedural GLSL static noise,
// 22px dot-grid, neon #afd33d overlay glow, horizontal glitch slice tearing,
// shake/skew distortion, badge blink animation, and cached offscreen Canvas typography.

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class GlassCyberOverlay(private val vertices: FloatBuffer) {

    private val program: Int = GlassBlurPyramid.buildProgram(CYBER_FRAG)
    private val aPos: Int = GLES20.glGetAttribLocation(program, "pos")
    private val uText: Int = GLES20.glGetUniformLocation(program, "uText")
    private val uTime: Int = GLES20.glGetUniformLocation(program, "uTime")
    private val uAlpha: Int = GLES20.glGetUniformLocation(program, "uAlpha")
    private val uScreen: Int = GLES20.glGetUniformLocation(program, "uScreen")

    private val textTextures = LinkedHashMap<String, Int>()

    fun draw(bufferSize: Int, timeSec: Float, alpha: Float, screenW: Int, screenH: Int) {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val tex = getOrCreateTextTexture(safeW, safeH)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, bufferSize, bufferSize)
        GLES20.glUseProgram(program)

        vertices.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vertices)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uText, 0)
        GLES20.glUniform1f(uTime, timeSec)
        GLES20.glUniform1f(uAlpha, alpha.coerceIn(0f, 1f))
        GLES20.glUniform2f(uScreen, safeW.toFloat(), safeH.toFloat())

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun close() {
        if (textTextures.isNotEmpty()) {
            val ids = textTextures.values.toIntArray()
            GLES20.glDeleteTextures(ids.size, ids, 0)
            textTextures.clear()
        }
        GLES20.glDeleteProgram(program)
    }

    private fun getOrCreateTextTexture(screenW: Int, screenH: Int): Int {
        val key = "${screenW}x${screenH}"
        textTextures[key]?.let { return it }

        if (textTextures.size >= MAX_CACHED_TEXTURES) {
            val oldest = textTextures.entries.iterator()
            if (oldest.hasNext()) {
                val id = oldest.next().value
                oldest.remove()
                GLES20.glDeleteTextures(1, intArrayOf(id), 0)
            }
        }

        val scale = (MAX_TEXTURE_SIDE.toFloat() / max(screenW, screenH)).coerceAtMost(1f)
        val texW = (screenW * scale).roundToInt().coerceAtLeast(64)
        val texH = (screenH * scale).roundToInt().coerceAtLeast(64)
        val bitmap = renderTypographyBitmap(texW, texH)
        val texIds = IntArray(1)
        try {
            GLES20.glGenTextures(1, texIds, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        textTextures[key] = texIds[0]
        return texIds[0]
    }

    private fun renderTypographyBitmap(texW: Int, texH: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(texW, texH, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bitmap)
        val base = min(texW, texH).toFloat()
        val cx = texW * 0.5f

        val monoRegular = Typeface.MONOSPACE
        val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

        // 1. Hero title: "SYNC"
        val titleSize = base * 0.25f
        val titleCy = texH * 0.36f
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = monoBold
            textSize = titleSize
            textAlign = Paint.Align.CENTER
            color = NEON_GREEN
        }
        val titleFm = titlePaint.fontMetrics
        val titleBaseline = titleCy - (titleFm.ascent + titleFm.descent) * 0.5f

        val wideGlow = Paint(titlePaint).apply {
            color = Color.argb(110, 0xAF, 0xD3, 0x3D)
            maskFilter = BlurMaskFilter((base * 0.08f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawText(TITLE_TEXT, cx, titleBaseline, wideGlow)

        val tightGlow = Paint(titlePaint).apply {
            color = Color.argb(210, 0xAF, 0xD3, 0x3D)
            maskFilter = BlurMaskFilter((base * 0.018f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawText(TITLE_TEXT, cx, titleBaseline, tightGlow)
        canvas.drawText(TITLE_TEXT, cx, titleBaseline, titlePaint)

        // 2. Subtitle: "DISPLAY HANDOFF"
        val subSize = base * 0.054f
        val subCy = texH * 0.62f
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = monoRegular
            textSize = subSize
            letterSpacing = 0.12f
            textAlign = Paint.Align.CENTER
            color = NEON_GREEN
        }
        val subFm = subPaint.fontMetrics
        val subBaseline = subCy - (subFm.ascent + subFm.descent) * 0.5f
        val subGlow = Paint(subPaint).apply {
            color = Color.argb(180, 0xAF, 0xD3, 0x3D)
            maskFilter = BlurMaskFilter((base * 0.012f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawText(SUBTITLE_TEXT, cx, subBaseline, subGlow)
        canvas.drawText(SUBTITLE_TEXT, cx, subBaseline, subPaint)

        // 3. Badge: "HYPEREXTREME FOLD" with notched cyberpunk bracket border
        val badgeSize = base * 0.042f
        val badgeCy = texH * 0.73f
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = monoBold
            textSize = badgeSize
            letterSpacing = 0.08f
            textAlign = Paint.Align.CENTER
            color = NEON_GREEN
        }
        val measuredBadgeW = badgeTextPaint.measureText(BADGE_TEXT)
        val padX = base * 0.055f
        val padY = base * 0.026f
        val maxBoxW = texW * 0.88f
        val boxW = min(measuredBadgeW + padX * 2f, maxBoxW)
        val bounds = Rect()
        badgeTextPaint.getTextBounds(BADGE_TEXT, 0, BADGE_TEXT.length, bounds)
        val boxH = bounds.height() + padY * 2f
        val rect = RectF(cx - boxW * 0.5f, badgeCy - boxH * 0.5f, cx + boxW * 0.5f, badgeCy + boxH * 0.5f)
        val strokeW = max(2f, base * 0.0055f)

        val borderGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW * 1.4f
            color = Color.argb(170, 0xAF, 0xD3, 0x3D)
            maskFilter = BlurMaskFilter((base * 0.012f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRect(rect, borderGlow)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = NEON_GREEN
        }
        canvas.drawRect(rect, borderPaint)

        // Punch out centered top/bottom notches mimicking CSS `a:before` / `a:after`
        val clearPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val notchW = boxW * 0.72f
        val notchH = strokeW * 2.4f
        canvas.drawRect(cx - notchW * 0.5f, rect.top - notchH * 0.5f, cx + notchW * 0.5f, rect.top + notchH * 0.5f, clearPaint)
        canvas.drawRect(cx - notchW * 0.5f, rect.bottom - notchH * 0.5f, cx + notchW * 0.5f, rect.bottom + notchH * 0.5f, clearPaint)

        val badgeFm = badgeTextPaint.fontMetrics
        val badgeBaseline = badgeCy - (badgeFm.ascent + badgeFm.descent) * 0.5f
        val badgeGlow = Paint(badgeTextPaint).apply {
            color = Color.argb(175, 0xAF, 0xD3, 0x3D)
            maskFilter = BlurMaskFilter((base * 0.010f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawText(BADGE_TEXT, cx, badgeBaseline, badgeGlow)
        canvas.drawText(BADGE_TEXT, cx, badgeBaseline, badgeTextPaint)

        return bitmap
    }

    companion object {
        private const val MAX_TEXTURE_SIDE = 1024
        private const val MAX_CACHED_TEXTURES = 4
        private const val TITLE_TEXT = "SYNC"
        private const val SUBTITLE_TEXT = "DISPLAY HANDOFF"
        private const val BADGE_TEXT = "HYPEREXTREME FOLD"
        private val NEON_GREEN = Color.rgb(0xAF, 0xD3, 0x3D)

        private const val CYBER_FRAG =
            "precision highp float;" +
                "uniform sampler2D uText;" +
                "uniform float uTime,uAlpha;" +
                "uniform vec2 uScreen;" +
                "varying vec2 uv;" +
                "float hash21(vec2 p){" +
                "p=fract(p*vec2(123.34,456.21));" +
                "p+=dot(p,p+45.32);" +
                "return fract(p.x*p.y);}" +
                "float overlayCh(float b,float s){" +
                "return b<.5?2.*b*s:1.-2.*(1.-b)*(1.-s);}" +
                "vec3 overlayBlend(vec3 b,vec3 s){" +
                "return vec3(overlayCh(b.r,s.r),overlayCh(b.g,s.g),overlayCh(b.b,s.b));}" +
                "void main(){" +
                "vec3 bgCol=vec3(.067,.067,.106);" +
                "vec3 neon=vec3(.686,.827,.239);" +
                "vec3 glitchRed=vec3(1.,.404,.471);" +
                "vec3 glitchBlue=vec3(.067,.133,1.);" +
                "float tStep=floor(uTime*30.);" +
                "vec2 px=uv*uScreen;" +
                "float grain=hash21(floor(px/3.)+tStep*7.13);" +
                "float scanBand=hash21(vec2(floor(uv.y*76.),tStep*1.71));" +
                "float staticTear=step(.93,scanBand)*(.25+.45*grain);" +
                "float scanLine=.92+.08*sin(px.y*1.25+uTime*18.);" +
                "float luma=mix(.06,.24,grain*grain)+staticTear*.38;" +
                "vec3 baseNoise=mix(bgCol,vec3(luma),.68)*scanLine;" +
                "vec3 col=mix(baseNoise,overlayBlend(baseNoise,neon),.65);" +
                "float bgTearX=step(.96,hash21(vec2(floor(uv.y*40.),tStep*3.17)))*.012;" +
                "col+=neon*bgTearX*6.;" +
                "vec2 cell=mod(px,22.);" +
                "float dotGrid=step(20.5,cell.x)*step(20.5,cell.y);" +
                "col=mix(col,vec3(1.),dotGrid*.20);" +
                "vec2 tuv=uv;" +
                "float titleMask=1.-smoothstep(.50,.56,uv.y);" +
                "float badgeMask=smoothstep(.66,.70,uv.y);" +
                "float shakeP=fract(uTime/.60);" +
                "float jx=(hash21(vec2(tStep,1.3))-.5)*.007;" +
                "float jy=(hash21(vec2(tStep,4.7))-.5)*.005;" +
                "float skewOn=step(.40,shakeP)*(1.-step(.50,shakeP));" +
                "float blurOn=step(.32,shakeP)*(1.-step(.40,shakeP));" +
                "vec2 titleUv=tuv+vec2(jx,jy);" +
                "if(skewOn>.5){" +
                "titleUv.x=(titleUv.x-.5)/.96+.5;" +
                "titleUv.y+=(titleUv.x-.5)*(-.14);}" +
                "float s1=fract(uTime/.50+.283);" +
                "float s1Act=step(.08,s1)*(1.-step(.22,s1));" +
                "float s1Y=mix(.20,.48,hash21(vec2(floor(uTime/.50),9.2)));" +
                "float s1Band=s1Act*step(abs(uv.y-s1Y),.016);" +
                "float s2=fract(uTime/.665+.585);" +
                "float s2Act=step(.10,s2)*(1.-step(.26,s2));" +
                "float s2Y=mix(.18,.50,hash21(vec2(floor(uTime/.665),3.4)));" +
                "float s2Band=s2Act*step(abs(uv.y-s2Y),.024);" +
                "float sliceShift=(s1Band*(hash21(vec2(tStep,2.1))-.5)*.09" +
                "+s2Band*(hash21(vec2(tStep,5.8))-.5)*.12)*titleMask;" +
                "titleUv.x+=sliceShift;" +
                "vec2 sampleUv=mix(tuv,titleUv,titleMask);" +
                "vec4 tx=texture2D(uText,clamp(sampleUv,0.,1.));" +
                "if(blurOn>.5&&titleMask>.5){" +
                "tx=tx*.4+texture2D(uText,clamp(sampleUv+vec2(.006,0.),0.,1.))*.3" +
                "+texture2D(uText,clamp(sampleUv-vec2(.006,0.),0.,1.))*.3;}" +
                "float ca=(.0022+.006*(s1Band+s2Band))*titleMask;" +
                "float rA=texture2D(uText,clamp(sampleUv+vec2(ca,0.),0.,1.)).a;" +
                "float bA=texture2D(uText,clamp(sampleUv-vec2(ca,0.),0.,1.)).a;" +
                "vec3 txCol=tx.rgb;" +
                "float pulse=1.+.45*(s1Band+s2Band)*titleMask;" +
                "float attnP=fract(uTime/3.);" +
                "float attnDip=smoothstep(.28,.30,attnP)*(1.-smoothstep(.35,.38,attnP));" +
                "float attn=mix(1.,.40,attnDip*badgeMask);" +
                "col+=glitchRed*rA*.24*(1.-tx.a)*step(.001,ca);" +
                "col+=glitchBlue*bA*.20*(1.-tx.a)*step(.001,ca);" +
                "float aOut=clamp(tx.a*attn*pulse,0.,1.);" +
                "col=mix(col,txCol*pulse,aOut);" +
                "float alpha=uAlpha>=.999?1.:clamp(uAlpha,0.,1.);" +
                "gl_FragColor=vec4(col*alpha,alpha);}"
    }
}
