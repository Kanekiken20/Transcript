package com.livebilingual.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.transcription.WsParsers
import kotlin.math.abs

class FloatingCaptionOverlay(
    private val context: Context,
    private val onTapExpand: () -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: FrameLayout? = null
    private var backgroundDrawable: GradientDrawable? = null
    private var headerLabel: TextView? = null
    private var captionView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var clickThroughLocked: Boolean = false
    private var bgAlphaPercent: Int = 84

    fun isShowing(): Boolean = rootView != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(initialBgAlphaPercent: Int, initialClickThrough: Boolean) {
        if (!Settings.canDrawOverlays(context)) return
        mainHandler.post {
            if (rootView != null) {
                updateAppearance(initialBgAlphaPercent, initialClickThrough)
                return@post
            }
            bgAlphaPercent = initialBgAlphaPercent.coerceIn(55, 100)
            clickThroughLocked = initialClickThrough

            val density = context.resources.displayMetrics.density
            val padH = (16 * density).toInt()
            val padV = (12 * density).toInt()
            val cornerRadius = 16 * density

            val bg = GradientDrawable().apply {
                this.cornerRadius = cornerRadius
                setColor(backgroundColorForAlpha(bgAlphaPercent))
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.argb(46, 255, 255, 255))
            }

            val titleTv = TextView(context).apply {
                text = if (clickThroughLocked) "Live Captions · Locked" else "Live Captions · Tap to expand"
                setTextColor(Color.argb(210, 226, 232, 240))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            val bodyTv = TextView(context).apply {
                setTextColor(Color.WHITE)
                setShadowLayer(4f, 0f, 1.5f, Color.argb(230, 0, 0, 0))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setLineSpacing(2 * density, 1.05f)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.START
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                text = "Listening for English or Egyptian Arabic speech…"
            }

            val stack = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleTv)
                addView(
                    bodyTv,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6 * density).toInt() }
                )
            }

            val container = FrameLayout(context).apply {
                background = bg
                setPadding(padH, padV, padH, padV)
                addView(stack)
            }

            var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            if (clickThroughLocked) {
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }

            val screenWidth = context.resources.displayMetrics.widthPixels
            val boxWidth = (screenWidth * 0.92f).toInt().coerceAtMost((480 * density).toInt())

            val params = WindowManager.LayoutParams(
                boxWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = (120 * density).toInt()
            }

            var startX = 0
            var startY = 0
            var touchStartX = 0f
            var touchStartY = 0f
            var moved = false
            val slopPx = 10 * density

            container.setOnTouchListener { _, event ->
                if (clickThroughLocked) return@setOnTouchListener false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - touchStartX
                        val dy = event.rawY - touchStartY
                        if (abs(dx) > slopPx || abs(dy) > slopPx) moved = true
                        val maxOffsetX = ((screenWidth - boxWidth) / 2).coerceAtLeast((24 * density).toInt())
                        val maxOffsetY = (context.resources.displayMetrics.heightPixels - (120 * density).toInt())
                            .coerceAtLeast((80 * density).toInt())
                        params.x = (startX + dx.toInt()).coerceIn(-maxOffsetX, maxOffsetX)
                        params.y = (startY + dy.toInt()).coerceIn((24 * density).toInt(), maxOffsetY)
                        runCatching { windowManager.updateViewLayout(container, params) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) onTapExpand()
                        true
                    }
                    else -> false
                }
            }

            runCatching {
                windowManager.addView(container, params)
                rootView = container
                backgroundDrawable = bg
                headerLabel = titleTv
                captionView = bodyTv
                layoutParams = params
                onVisibilityChanged(true)
            }
        }
    }

    fun updateCaptionLines(lines: List<String>) {
        mainHandler.post {
            val tv = captionView ?: return@post
            val tailed = WsParsers.tailOverlayLines(lines, maxChars = 160)
            if (tailed.isEmpty()) {
                tv.textDirection = View.TEXT_DIRECTION_LTR
                tv.text = "Listening for English or Egyptian Arabic speech…"
                return@post
            }
            val splitLines = tailed.split("\n")
            val formatted = splitLines.joinToString("\n") { line ->
                BidiHelper.formatForAndroidTextView(line).toString()
            }
            tv.textDirection = if (BidiHelper.isFirstStrongRtl(splitLines.last())) {
                View.TEXT_DIRECTION_RTL
            } else {
                View.TEXT_DIRECTION_FIRST_STRONG
            }
            tv.text = formatted
        }
    }

    fun updateAppearance(newBgAlphaPercent: Int, newClickThrough: Boolean) {
        mainHandler.post {
            val view = rootView ?: return@post
            val params = layoutParams ?: return@post
            bgAlphaPercent = newBgAlphaPercent.coerceIn(55, 100)
            clickThroughLocked = newClickThrough

            backgroundDrawable?.setColor(backgroundColorForAlpha(bgAlphaPercent))
            headerLabel?.text = if (clickThroughLocked) {
                "Live Captions · Locked"
            } else {
                "Live Captions · Tap to expand"
            }

            params.flags = if (clickThroughLocked) {
                params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    fun remove() {
        mainHandler.post {
            rootView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            rootView = null
            backgroundDrawable = null
            headerLabel = null
            captionView = null
            layoutParams = null
            onVisibilityChanged(false)
        }
    }

    private fun backgroundColorForAlpha(percent: Int): Int {
        val alpha = ((percent.coerceIn(55, 100) * 255) / 100).coerceIn(140, 255)
        return Color.argb(alpha, 15, 23, 42)
    }
}
