package com.treadpod.app.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.treadpod.app.MainActivity
import com.treadpod.app.run.Format
import com.treadpod.app.run.TreadPodColors
import com.treadpod.domain.run.RunSessionCoordinator
import com.treadpod.domain.run.RunSessionState
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs

/**
 * Small draggable bubble drawn over other apps (e.g. YouTube) while a run is
 * active, showing live HR, elapsed moving time and speed. Requires the
 * "Display over other apps" permission, which the user grants manually in
 * system settings; [show] silently does nothing without it.
 *
 * All calls happen on the main thread (from `RunService`'s main scope).
 * Programmatic views instead of Compose: overlay windows would need a
 * LifecycleOwner/ViewTreeOwner dance for two text views.
 */
class HrBubbleOverlay(private val context: Context) {

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var hrText: TextView? = null
    private var subText: TextView? = null

    val isShown: Boolean get() = root != null

    fun show() {
        if (root != null || !Settings.canDrawOverlays(context)) return
        val density = context.resources.displayMetrics.density
        fun dp(value: Float) = (value * density).toInt()

        val hr = TextView(context).apply {
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val sub = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20f).toFloat()
                setColor(Color.argb(200, 0, 0, 0))
            }
            minimumWidth = dp(92f)
        }
        bubble.addView(hr)
        bubble.addView(sub)

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16f)
            y = dp(96f)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = layoutParams.x
                    startY = layoutParams.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > dp(8f) || abs(dy) > dp(8f)) moved = true
                    if (moved) {
                        layoutParams.x = startX + dx.toInt()
                        layoutParams.y = startY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(bubble, layoutParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) openApp()
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(bubble, layoutParams)
        } catch (_: Exception) {
            return // permission revoked or bad token; stay hidden
        }
        root = bubble
        params = layoutParams
        hrText = hr
        subText = sub
    }

    fun update(state: RunSessionState) {
        val hr = hrText ?: return
        val bpm = state.latestHrBpm
        hr.text = if (bpm != null) "$bpm bpm" else "-- bpm"
        hr.setTextColor(
            if (bpm != null) {
                TreadPodColors.hrZoneColor(
                    RunSessionCoordinator.zoneIndexFor(bpm, state.maxHeartRateBpm)
                ).toArgb()
            } else {
                Color.WHITE
            }
        )
        subText?.text = "${Format.duration(state.movingSeconds)} · ${Format.speedKph(state.speedKph)} km/h"
    }

    fun hide() {
        val view = root ?: return
        runCatching { windowManager.removeView(view) }
        root = null
        params = null
        hrText = null
        subText = null
    }

    /** PendingIntent (not a direct startActivity): exempt from background-activity-launch limits on API 34+. */
    private fun openApp() {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            2,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { pending.send() }
    }
}
