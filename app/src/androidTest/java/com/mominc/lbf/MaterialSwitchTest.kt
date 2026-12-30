package com.mominc.lbf

import android.app.Activity
import android.app.Instrumentation
import android.opengl.EGL14.*
import android.opengl.GLES20.*
import android.os.Bundle
import java.nio.ByteBuffer

/** Standalone instrumentation. No Activity, camera, media, device files, network or accounts. */
class MaterialSwitchTest : Instrumentation() {
  override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

  override fun onStart() {
    val result = runCatching { repeat(2) { contextCycle() } }
    val ok = result.isSuccess
    finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
      putString("result",if (ok) "Two contexts, 100 switches, no leaked GL objects" else result.exceptionOrNull().toString())
    })
  }

  private fun contextCycle() {
    val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    check(eglInitialize(display,null,0,null,0))
    try {
      val config = arrayOfNulls<android.opengl.EGLConfig>(1)
      val attrs = intArrayOf(EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE)
      check(eglChooseConfig(display,attrs,0,config,0,1,IntArray(1),0))
      val ctx = eglCreateContext(display,config[0],EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE),0)
      check(ctx != EGL_NO_CONTEXT)
      val surface = eglCreatePbufferSurface(display,config[0],intArrayOf(EGL_WIDTH,64,EGL_HEIGHT,96,EGL_NONE),0)
      try {
        check(eglMakeCurrent(display,surface,surface,ctx))
        exercise()
      } finally {
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        eglDestroySurface(display,surface); eglDestroyContext(display,ctx)
      }
    } finally { eglTerminate(display) }
  }

  private fun exercise() {
    val assets = targetContext.assets
    fun text(path: String) = assets.open(path).bufferedReader().use { it.readText() }
    val choices = MaterialRegistry.parse(text("shaders/material/materials.json")).selectable(false)
    check(choices.size == 22 && choices.all { it.status == "ship" })
    val input = ByteBuffer.allocateDirect(64*96*4)
    for (y in 0 until 96) for (x in 0 until 64) {
      input.put((32+x*3).toByte()).put((64+y).toByte()).put(91).put(112)
    }
    input.rewind()
    val source = IntArray(1)
    glGenTextures(1,source,0); glBindTexture(GL_TEXTURE_2D,source[0])
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
    glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,64,96,0,GL_RGBA,GL_UNSIGNED_BYTE,input)
    val fb = IntArray(1)
    glGenFramebuffers(1,fb,0)
    fun pixels(tex: Int): ByteArray {
      val buf = ByteBuffer.allocateDirect(64*96*4)
      glBindFramebuffer(GL_FRAMEBUFFER,fb[0])
      glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex,0)
      check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
      glReadPixels(0,0,64,96,GL_RGBA,GL_UNSIGNED_BYTE,buf)
      glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,0,0)
      glBindFramebuffer(GL_FRAMEBUFFER,0)
      check(glGetError() == GL_NO_ERROR)
      val data = ByteArray(buf.capacity())
      buf.rewind(); buf.get(data)
      check(data.indices.any { it % 4 != 3 && data[it] != 0.toByte() })
      return data
    }
    fun retire(r: MaterialRenderer?) {
      if (r == null) return
      val (programs,targets,textures) = r.objectIds()
      glUseProgram(0)
      r.unload()
      check(programs.none { glIsProgram(it) } && targets.none { glIsFramebuffer(it) } && textures.none { glIsTexture(it) })
    }
    val original = pixels(source[0])
    var active: MaterialRenderer? = null
    try {
      repeat(50) { i ->
        val choice = choices[i % choices.size]
        if (choice.isOriginal) {
          retire(active); active = null
          check(original.contentEquals(pixels(source[0])))
        } else {
          val next = MaterialRenderer(assets)
          val files = MaterialFiles.read(choice,::text)
          next.load(files)
          val first = pixels(next.render(source[0],64,96,.31f))
          retire(active); active = next
          if (i == 1) {
            val broken = MaterialRenderer(assets)
            val fail = files.copy(
              material = choice.copy(passes=listOf(choice.passes.first(),MaterialPass("invalid",1f))),
              fragments = listOf(files.fragments.first(),ShaderText("invalid","invalid")))
            check(runCatching { broken.load(fail) }.isFailure)
            check(broken.objectIds().first.isEmpty())
          }
          check(first.contentEquals(pixels(next.render(source[0],64,96,.31f))))
          val programs = next.objectIds().first
          for (size in listOf(.25f,1f,4f)) pixels(next.render(source[0],64,96,.31f,.73f,size=size))
          check(next.objectIds().first == programs)
          if (choice.surface != null && next.surfaceAvailable()) {
            val meta = FrameMeta(1L,1,64,96,92f,92f,32f,48f,
              FloatArray(16) { if (it%5 == 0) 1f else 0f },floatArrayOf(0f,1f,0f),true,true,0f)
            val detail = SurfaceMath.fromMeta(meta,source[0],64,96,1f)
            pixels(next.render(source[0],64,96,.31f,surf=detail))
          }
        }
      }
    } finally {
      retire(active)
      glDeleteFramebuffers(1,fb,0); glDeleteTextures(1,source,0)
    }
  }
}
