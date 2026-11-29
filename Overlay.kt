package com.mcvoice.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.ImageView
import kotlin.math.abs

/**
 * Micrófono flotante encima de Minecraft (abajo a la derecha).
 * Toque = silenciar / activar. Arrastrar = moverlo.
 */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: ImageView? = null
    private var iconOn: Drawable? = null
    private var iconOff: Drawable? = null
    private var showingMuted: Boolean? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    // Gravedad abajo/derecha: x e y son la distancia a esos bordes (sirve en vertical y horizontal)
    private val lp = WindowManager.LayoutParams(
        dp(42),
        dp(50),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.END
        x = dp(16)
        y = dp(24)
    }

    private fun load(b64: String): Drawable? = try {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        BitmapDrawable(ctx.resources, bmp).also { it.isFilterBitmap = false }  // píxeles nítidos
    } catch (e: Exception) {
        null
    }

    fun show() {
        if (view != null) return
        iconOn = load(OverlayIcons.MIC_ON)
        iconOff = load(OverlayIcons.MIC_OFF)
        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        iv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY
                    ox = lp.x; oy = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt()
                    val dy = (e.rawY - sy).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    if (moved) {
                        // los offsets cuentan desde el borde derecho/inferior: se restan
                        lp.x = (ox - dx).coerceAtLeast(0)
                        lp.y = (oy - dy).coerceAtLeast(0)
                        try { view?.let { wm.updateViewLayout(it, lp) } } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        VoiceEngine.muted = !VoiceEngine.muted
                        refresh()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(iv, lp)
        } catch (e: Exception) {
            return
        }
        view = iv
        showingMuted = null
        refresh()
    }

    /** Cambia entre el micrófono normal y el tachado según el estado de silencio. */
    fun refresh() {
        val iv = view ?: return
        val muted = VoiceEngine.muted
        if (showingMuted == muted) return
        showingMuted = muted
        iv.setImageDrawable(if (muted) iconOff else iconOn)
    }

    fun hide() {
        view?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        view = null
        showingMuted = null
    }
}
