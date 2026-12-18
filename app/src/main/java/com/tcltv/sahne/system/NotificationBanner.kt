package com.tcltv.sahne.system

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.tcltv.sahne.R

/**
 * A card in the top corner over whatever is playing. It takes neither focus nor touches, so the app underneath keeps
 * playing and keeps the remote. Main thread only.
 */
internal class NotificationBanner(private val context: Context) {

    private val windows = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val hideLater = Runnable { hide() }
    private var shown: View? = null
    private var title: TextView? = null
    private var text: TextView? = null

    fun show(message: PhoneNotifications.Message) {
        val view = shown ?: create() ?: return
        title?.apply {
            visibility = if (message.title == null) View.GONE else View.VISIBLE
            setText(message.title)
        }
        text?.setText(message.text)
        handler.removeCallbacks(hideLater)
        handler.postDelayed(hideLater, if (message.urgent) URGENT_MS else SHOW_MS)
        view.contentDescription = listOfNotNull(message.title, message.text).joinToString(". ")
    }

    fun hide() {
        handler.removeCallbacks(hideLater)
        shown?.let { view ->
            try {
                windows.removeView(view)
            } catch (e: IllegalArgumentException) {
                // Already gone with the window manager.
            }
        }
        shown = null
        title = null
        text = null
    }

    private fun create(): View? {
        val inter = ResourcesCompat.getFont(context, R.font.inter)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(CARD)
                setStroke(dp(1), EDGE)
            }
            elevation = dp(8).toFloat()
        }
        card.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_bell)
                setColorFilter(ACCENT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(14) },
        )
        val lines = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        title = TextView(context).apply {
            typeface = inter
            setTextColor(TITLE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(MAX_WIDTH_DP)
        }
        text = TextView(context).apply {
            typeface = inter
            setTextColor(BODY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(MAX_WIDTH_DP)
        }
        lines.addView(title)
        lines.addView(text)
        card.addView(lines)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(32)
            y = dp(28)
            windowAnimations = android.R.style.Animation_Toast
        }
        return try {
            windows.addView(card, params)
            shown = card
            card
        } catch (e: RuntimeException) {
            // The overlay permission can be taken back at any time.
            title = null
            text = null
            null
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    private companion object {
        const val SHOW_MS = 6_000L
        const val URGENT_MS = 12_000L
        const val MAX_WIDTH_DP = 380
        const val CARD = 0xF01A1A22.toInt()
        const val EDGE = 0x1AFFFFFF
        const val TITLE = 0xFFFFFFFF.toInt()
        const val BODY = 0xCCFFFFFF.toInt()
        const val ACCENT = 0xFFF7C04A.toInt()
    }
}
