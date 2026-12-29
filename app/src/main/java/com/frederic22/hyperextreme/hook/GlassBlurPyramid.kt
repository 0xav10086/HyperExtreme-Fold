package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 7-level real-time GPU Gaussian blur pyramid and glass projection GLSL shader,
// adapted from GlassProjection / TabFold (`LiveBlurPyramid.java` & `LiveMirrorWindowProbe.java`)
// (MIT License: Copyright (c) 2026 spideytznn and GlassProjection contributors;
//  Copyright (c) 2026 6ZLeo and TabFold contributors).

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.max

internal class GlassBlurPyramid(size: Int, private val vertices: FloatBuffer) {
    private val levels = IntArray(LEVELS)
    private val scratch = IntArray(LEVELS)
    private val sizes = IntArray(LEVELS)
    private val framebuffer: Int
    private val copy: Int
    private val copy2d: Int
    private val blur: Int
    private val copyPos: Int
    private val copy2dPos: Int
    private val blurPos: Int
    private val copySource: Int
    private val copy2dSource: Int
    private val copyScale: Int
    private val copyExtent: Int
    private val copyAxis: Int
    private val copyTexel: Int
    private val copyMatrix: Int
    private val blurSource: Int
    private val blurStep: Int
    private var boundProgram = 0
    private var renderPos = 0
    private var renderSize = 0
    private var renderScale = 0
    private val renderLevels = IntArray(LEVELS)
    private var verified = false

    init {
        copy = buildProgram(COPY_FRAG)
        copy2d = buildProgram(COPY_2D_FRAG)
        blur = buildProgram(BLUR_FRAG)
        copyPos = GLES20.glGetAttribLocation(copy, "pos")
        copy2dPos = GLES20.glGetAttribLocation(copy2d, "pos")
        blurPos = GLES20.glGetAttribLocation(blur, "pos")
        copySource = GLES20.glGetUniformLocation(copy, "source")
        copy2dSource = GLES20.glGetUniformLocation(copy2d, "source")
        copyScale = GLES20.glGetUniformLocation(copy, "contentScale")
        copyExtent = GLES20.glGetUniformLocation(copy, "screenExtent")
        copyAxis = GLES20.glGetUniformLocation(copy, "horizontalAxis")
        copyTexel = GLES20.glGetUniformLocation(copy, "sourceTexel")
        copyMatrix = GLES20.glGetUniformLocation(copy, "tex")
        blurSource = GLES20.glGetUniformLocation(blur, "source")
        blurStep = GLES20.glGetUniformLocation(blur, "stepSize")

        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        framebuffer = f[0]
        GLES20.glGenTextures(LEVELS, levels, 0)
        GLES20.glGenTextures(LEVELS - 1, scratch, 1)
        for (i in 0 until LEVELS) {
            sizes[i] = max(1, (size + (1 shl i) - 1) shr i)
            allocate(levels[i], sizes[i])
            if (i > 0) allocate(scratch[i], sizes[i])
        }
    }

    private fun allocate(texture: Int, size: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, size, size, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
        )
    }

    private fun target(texture: Int, size: Int, program: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, texture, 0,
        )
        if (!verified && GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw IllegalStateException("GlassBlurPyramid framebuffer incomplete")
        }
        GLES20.glViewport(0, 0, size, size)
        GLES20.glUseProgram(program)
        val pos = when (program) {
            copy -> copyPos
            copy2d -> copy2dPos
            else -> blurPos
        }
        vertices.position(0)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, vertices)
    }

    fun level0Size(): Int = sizes[0]

    fun createSnapshotTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        allocate(tex[0], sizes[0])
        return tex[0]
    }

    fun copyLevel0To(dstTex: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        target(dstTex, sizes[0], copy2d)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, levels[0])
        GLES20.glUniform1i(copy2dSource, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun updateFromLevel0Tex(srcTex: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        target(levels[0], sizes[0], copy2d)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
        GLES20.glUniform1i(copy2dSource, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        rebuildBlurLevels()
    }

    fun uploadLevel0Bitmap(bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, levels[0])
        if (bitmap.width == sizes[0] && bitmap.height == sizes[0]) {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        } else {
            val scaled = Bitmap.createScaledBitmap(bitmap, sizes[0], sizes[0], true)
            try {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, scaled)
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        }
        rebuildBlurLevels()
    }

    fun readLevel0Pixels(outBuffer: ByteBuffer): Boolean {
        val needed = sizes[0] * sizes[0] * 4
        if (outBuffer.capacity() < needed) return false
        outBuffer.clear()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, levels[0], 0,
        )
        GLES20.glViewport(0, 0, sizes[0], sizes[0])
        GLES20.glReadPixels(
            0, 0, sizes[0], sizes[0],
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, outBuffer,
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        outBuffer.position(0)
        return GLES20.glGetError() == GLES20.GL_NO_ERROR
    }

    private fun rebuildBlurLevels() {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        for (i in 1 until LEVELS) {
            target(scratch[i], sizes[i], blur)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, levels[i - 1])
            GLES20.glUniform1i(blurSource, 0)
            GLES20.glUniform2f(blurStep, 1f / sizes[i], 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            target(levels[i], sizes[i], blur)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, scratch[i])
            GLES20.glUniform2f(blurStep, 0f, 1f / sizes[i])
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        verified = true
    }

    fun update(externalTex: Int, matrix: FloatArray, screenWidth: Int, screenHeight: Int, turn: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE7)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTex)
        target(levels[0], sizes[0], copy)
        GLES20.glUniform1i(copySource, 7)
        GLES20.glUniform1f(copyScale, CONTENT_SCALE)
        val longest = max(screenWidth, screenHeight).toFloat().coerceAtLeast(1f)
        GLES20.glUniform2f(copyExtent, screenWidth / longest, screenHeight / longest)
        GLES20.glUniform1f(copyAxis, (turn % 2).toFloat())
        GLES20.glUniform1f(copyTexel, 1f / sizes[0])
        GLES20.glUniformMatrix4fv(copyMatrix, 1, false, matrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        rebuildBlurLevels()
    }

    fun bind(program: Int, width: Int, height: Int) {
        if (boundProgram != program) {
            boundProgram = program
            renderPos = GLES20.glGetAttribLocation(program, "pos")
            renderSize = GLES20.glGetUniformLocation(program, "bufferSize")
            renderScale = GLES20.glGetUniformLocation(program, "contentScale")
            for (i in 0 until LEVELS) {
                renderLevels[i] = GLES20.glGetUniformLocation(program, "level$i")
            }
        }
        GLES20.glUseProgram(program)
        GLES20.glViewport(0, 0, width, height)
        vertices.position(0)
        GLES20.glEnableVertexAttribArray(renderPos)
        GLES20.glVertexAttribPointer(renderPos, 2, GLES20.GL_FLOAT, false, 0, vertices)
        for (i in 0 until LEVELS) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, levels[i])
            GLES20.glUniform1i(renderLevels[i], i)
        }
        GLES20.glUniform1f(renderSize, sizes[0].toFloat())
        GLES20.glUniform1f(renderScale, CONTENT_SCALE)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    fun close() {
        GLES20.glDeleteTextures(LEVELS, levels, 0)
        GLES20.glDeleteTextures(LEVELS, scratch, 0)
        GLES20.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        GLES20.glDeleteProgram(copy)
        GLES20.glDeleteProgram(copy2d)
        GLES20.glDeleteProgram(blur)
    }

    companion object {
        const val LEVELS = 7
        const val CONTENT_SCALE = 0.88f

        const val VERT =
            "attribute vec2 pos; varying vec2 uv; " +
                "void main(){ gl_Position=vec4(pos,0.,1.); uv=vec2((pos.x+1.)*.5,(1.-pos.y)*.5); }"

        private const val COPY_FRAG =
            "#extension GL_OES_EGL_image_external : require\n" +
                "precision highp float;" +
                "uniform samplerExternalOES source;uniform mat4 tex;" +
                "uniform float contentScale,sourceTexel,horizontalAxis;uniform vec2 screenExtent;" +
                "varying vec2 uv;" +
                "void main(){" +
                "vec2 p=(uv-(1.-contentScale)*.5)/contentScale;" +
                "vec2 lo=(1.-screenExtent)*.5+sourceTexel;vec2 hi=1.-lo;" +
                "if(horizontalAxis<.5)p.x=clamp(p.x,lo.x,hi.x);else p.y=clamp(p.y,lo.y,hi.y);" +
                "if(p.x<0.||p.y<0.||p.x>1.||p.y>1.){gl_FragColor=vec4(0.,0.,0.,1.);return;}" +
                "gl_FragColor=texture2D(source,(tex*vec4(p.x,1.-p.y,0.,1.)).xy);}"

        private const val COPY_2D_FRAG =
            "precision highp float;uniform sampler2D source;varying vec2 uv;" +
                "void main(){gl_FragColor=texture2D(source,vec2(uv.x,1.-uv.y));}"

        /**
         * Secondary-display projection shader:
         * - Maps source content centered without stretching or mirroring;
         * - When aspect ratios differ (e.g. inner 1916×2160 mirrored to outer 1080×2520 or vice versa),
         *   fills uncovered wings with soft blurred edge wings (`edgeBlur`) and smooth feathering.
         */
        const val SECONDARY_FRAG =
            "precision highp float;" +
                "uniform sampler2D level0,level1,level2,level3,level4,level5,level6;" +
                "uniform float contentScale,edgeBlur,screenDarkness;" +
                "uniform vec2 srcScreen,dstScreen;" +
                "varying vec2 uv;" +
                "vec3 sampleLvl(vec2 p,float l){" +
                "vec3 c;if(l<.5)c=texture2D(level0,p).rgb;else if(l<1.5)c=texture2D(level1,p).rgb;" +
                "else if(l<2.5)c=texture2D(level2,p).rgb;else if(l<3.5)c=texture2D(level3,p).rgb;" +
                "else if(l<4.5)c=texture2D(level4,p).rgb;else if(l<5.5)c=texture2D(level5,p).rgb;" +
                "else c=texture2D(level6,p).rgb;return c;}" +
                "vec2 toPyramid(vec2 p){vec2 ext=srcScreen/max(srcScreen.x,srcScreen.y);" +
                "vec2 q=(1.-ext)*.5+clamp(p,0.,1.)*ext;q=(1.-contentScale)*.5+q*contentScale;" +
                "q.y=1.-q.y;return q;}" +
                "void main(){" +
                "if(screenDarkness>.999){gl_FragColor=vec4(0.,0.,0.,1.);return;}" +
                "float srcAspect=srcScreen.x/max(srcScreen.y,1.);" +
                "float dstAspect=dstScreen.x/max(dstScreen.y,1.);" +
                "vec2 mapped=uv;" +
                "float inside=1.;" +
                "if(dstAspect>srcAspect){" +
                "  float w=srcAspect/dstAspect;" +
                "  mapped.x=(uv.x-.5)/w+.5;" +
                "  float edge=min(mapped.x,1.-mapped.x);" +
                "  inside=smoothstep(-.02,.015,edge);" +
                "}else if(dstAspect<srcAspect){" +
                "  float h=dstAspect/srcAspect;" +
                "  mapped.y=(uv.y-.5)/h+.5;" +
                "  float edge=min(mapped.y,1.-mapped.y);" +
                "  inside=smoothstep(-.02,.015,edge);" +
                "}" +
                "vec3 crisp=sampleLvl(toPyramid(mapped),clamp(edgeBlur*.25,0.,2.));" +
                "vec2 cover=uv;" +
                "if(dstAspect>srcAspect){float s=srcAspect/dstAspect;cover.y=(uv.y-.5)*s+.5;}" +
                "else{float s=dstAspect/srcAspect;cover.x=(uv.x-.5)*s+.5;}" +
                "vec3 wing=sampleLvl(toPyramid(cover),clamp(max(edgeBlur,4.5),0.,6.))*.78;" +
                "vec3 outC=mix(wing,crisp,inside)*(1.-screenDarkness);" +
                "gl_FragColor=vec4(outC,1.);}"

        private const val BLUR_FRAG =
            "precision highp float;uniform sampler2D source;uniform vec2 stepSize;varying vec2 uv;" +
                "vec3 read(vec2 p){return pow(texture2D(source,p).rgb,vec3(2.2));}" +
                "void main(){vec2 p=vec2(uv.x,1.-uv.y);vec3 c=read(p)*.227027027;" +
                "c+=(read(p+stepSize*1.384615385)+read(p-stepSize*1.384615385))*.316216216;" +
                "c+=(read(p+stepSize*3.230769231)+read(p-stepSize*3.230769231))*.070270270;" +
                "gl_FragColor=vec4(pow(max(c,vec3(0.)),vec3(1./2.2)),1.);}"

        const val FOLD_FRAG =
            "precision highp float;" +
                "uniform sampler2D level0,level1,level2,level3,level4,level5,level6;" +
                "uniform float bufferSize,contentScale,canvasSize;" +
                "uniform float tilt,crop,inner,turn,opacity,blurStrength,spillFraction,hingeDistanceFraction,screenDarkness,screenFadeActive;" +
                "uniform vec2 screen;varying vec2 uv;" +
                "vec2 canonical(vec2 p){if(turn<.5)return p;if(turn<1.5)return vec2(1.-p.y,p.x);if(turn<2.5)return vec2(1.-p.x,1.-p.y);return vec2(p.y,1.-p.x);}" +
                "vec2 toScreen(vec2 p){if(turn<.5)return p;if(turn<1.5)return vec2(p.y,1.-p.x);if(turn<2.5)return vec2(1.-p.x,1.-p.y);return vec2(1.-p.y,p.x);}" +
                "vec3 layer(vec2 p,float l){vec3 c;if(l<.5)c=texture2D(level0,p).rgb;else if(l<1.5)c=texture2D(level1,p).rgb;else if(l<2.5)c=texture2D(level2,p).rgb;else if(l<3.5)c=texture2D(level3,p).rgb;else if(l<4.5)c=texture2D(level4,p).rgb;else if(l<5.5)c=texture2D(level5,p).rgb;else c=texture2D(level6,p).rgb;return pow(c,vec3(2.2));}" +
                "vec3 at(vec2 p,float sigma){p=toScreen(p);vec2 extent=screen/max(screen.x,screen.y);p=(1.-extent)*.5+p*extent;p=(1.-contentScale)*.5+p*contentScale;p.y=1.-p.y;float variance=sigma*sigma;float l=clamp(.5*log2(1.+3.*variance/2.854),0.,6.);float lo=floor(l);float a=2.854*(pow(4.,lo)-1.)/3.;float b=2.854*(pow(4.,min(lo+1.,6.))-1.)/3.;float f=clamp((variance-a)/max(b-a,.0001),0.,1.);return pow(mix(layer(p,lo),layer(p,min(lo+1.,6.)),f),vec3(1./2.2));}" +
                "vec4 composite(vec3 color,float alpha,vec2 u){if(screenFadeActive>.5)return vec4(mix(at(u,0.),color,alpha)*(1.-screenDarkness),1.);return vec4(color*alpha,alpha);}" +
                "void main(){" +
                "if(screenDarkness>.999){gl_FragColor=vec4(0.,0.,0.,1.);return;}" +
                "vec2 p=canvasSize>0.?uv*canvasSize/screen:uv;" +
                "if(p.x>1.||p.y>1.){gl_FragColor=vec4(0.);return;}" +
                "vec2 u=canonical(p);" +
                "if(opacity<.001){gl_FragColor=composite(vec3(0.),0.,u);return;}" +
                "float W=inner>.5?.146:.073;" +
                "float x=(u.x-(inner>.5?.5:0.))*W;" +
                "float y=(u.y-.5)*.16;" +
                "float spill=inner>.5?.073*spillFraction*sin(tilt):0.;" +
                "if(inner>.5&&x>=0.&&(spill<=.000001||x>=spill)){gl_FragColor=composite(vec3(0.),0.,u);return;}" +
                "float coverage=inner>.5&&x>0.?1.-smoothstep(0.,max(spill,.000001),x):1.;" +
                "if(tilt==0.&&crop==0.){gl_FragColor=composite(at(u,0.),opacity*coverage,u);return;}" +
                "float paperX=inner>.5?min(x,0.):x;" +
                "vec3 P=vec3(paperX*cos(tilt),y,abs(paperX)*sin(tilt));" +
                "vec3 D=normalize(P-vec3(inner>.5?0.:.0365,0.,.6));" +
                "float t=-P.z/min(D.z,-.0001);" +
                "vec3 Q=P+t*D;" +
                "vec2 paperQ=vec2(Q.x/W+(inner>.5?.5:0.),Q.y/.16+.5);" +
                "float a=clamp(abs(x)/.073,0.,1.);" +
                "vec2 q=inner>.5&&x>=0.?u:vec2((inner>.5?.5:0.)+x*(1.-crop*a)/W,u.y);" +
                "float blurGap=t;" +
                "if(inner>.5){float d=max(spill-x,0.)/(1.+spill/.073);vec3 B=vec3(-d*cos(tilt),y,d*sin(tilt));blurGap=length(B-vec3(0.,0.,.6))*B.z/(.6-B.z);}" +
                "else{float d=.073*hingeDistanceFraction+abs(x)*(1.-hingeDistanceFraction);vec3 B=vec3(d*cos(tilt),y,d*sin(tilt));blurGap=length(B-vec3(.0365,0.,.6))*B.z/(.6-B.z);}" +
                "float s=min(.03,max(blurGap,0.)*(inner>.5?.55:.75));" +
                "vec2 canonicalSize=mod(turn,2.)<.5?screen:screen.yx;" +
                "float sigma=s*canonicalSize.x/max(screen.x,screen.y)*bufferSize*contentScale*blurStrength;" +
                "vec2 pixelScale=canonicalSize/max(screen.x,screen.y)*bufferSize*contentScale;" +
                "float edgeY=min(paperQ.y,1.-paperQ.y)*pixelScale.y;" +
                "float sideDistance=min(u.x,1.-u.x)*pixelScale.x;" +
                "float leafPixels=.073/W*pixelScale.x;" +
                "float radius=leafPixels*.055*sin(tilt);" +
                "float cornerX=max(radius-sideDistance,0.);" +
                "float cornerInset=radius-sqrt(max(radius*radius-cornerX*cornerX,0.));" +
                "float boundary=cornerInset-edgeY;" +
                "float band=max(leafPixels*.18,1.);" +
                "float inward=max(-boundary,0.)/band;" +
                "float influence=exp(-.5*inward*inward);" +
                "float edgeSigma=leafPixels*.025*sin(tilt)*blurStrength*coverage;" +
                "sigma*=1.4;" +
                "float baseVariance=sigma*sigma;float edgeVariance=edgeSigma*edgeSigma;" +
                "float paperSigma=min(62.,sqrt(baseVariance+edgeVariance));" +
                "sigma=min(62.,sqrt(baseVariance+edgeVariance*influence*influence));" +
                "vec3 c=at(q,sigma);" +
                "float feather=max(paperSigma*3.2,.5);" +
                "float paper=mix(1.,smoothstep(-feather,feather,-boundary),coverage);" +
                "c*=paper;" +
                "float alpha=opacity*coverage;" +
                "gl_FragColor=composite(c,alpha,u);}"

        fun compileShader(type: Int, code: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, code)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val msg = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                throw IllegalStateException("Shader compile failed: $msg")
            }
            return s
        }

        fun buildProgram(fragment: String): Int {
            val p = GLES20.glCreateProgram()
            val v = compileShader(GLES20.GL_VERTEX_SHADER, VERT)
            val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment)
            GLES20.glAttachShader(p, v)
            GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
            GLES20.glDeleteShader(v)
            GLES20.glDeleteShader(f)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                val msg = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                throw IllegalStateException("Program link failed: $msg")
            }
            return p
        }
    }
}
