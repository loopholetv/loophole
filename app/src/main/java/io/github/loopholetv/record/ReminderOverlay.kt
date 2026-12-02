package io.github.loopholetv.record

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import io.github.loopholetv.MainActivity
import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelRef
import io.github.loopholetv.i18n.ResourcesTexts
import io.github.loopholetv.i18n.Texts
import io.github.loopholetv.ui.theme.OverlayColors
import java.time.ZoneId

private const val TAG_WATCH = "watch"
private const val TAG_DISMISS = "dismiss"

/** Whether Loophole may draw over other apps. */
fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

/** The intent that brings Loophole to the front on [ref]; an open Loophole receives it as a new intent. */
fun playChannelIntent(context: Context, ref: ChannelRef): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra(EXTRA_PLAY_CHANNEL, playChannelExtra(ref))

private const val BUTTON_TEXT_SP = 14f

/**
 * The reminder as a small window over whatever app is in front: plain views (it must not need a Compose
 * host), focusable so the remote reaches its two buttons. [onAnswer] reports Watch (true) or Dismiss and Back
 * (false). Adding the window can fail (permission withdrawn, no display): [show] then throws, and the caller
 * falls back to the notification. [textScale] is the app's text size factor, read as each reminder shows.
 * [localized] gives the context the views are built with, in the app's chosen language, read as each
 * reminder shows.
 */
class ReminderOverlay(
    context: Context,
    private val onAnswer: (id: Long, watch: Boolean) -> Unit,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val textScale: () -> Float = { 1f },
    private val localized: (Context) -> Context = { it },
) : ReminderSurface {
    private val context = context.applicationContext
    private val windows = this.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var current: Pair<Long, View>? = null

    override fun show(p: ReminderPrompt) {
        current?.let { remove(it.second) }
        current = null
        val view = build(p)
        windows.addView(view, params())
        current = p.id to view
        view.findViewWithTag<View>(TAG_WATCH)?.requestFocus()
    }

    override fun dismiss(id: Long) {
        val (shownId, view) = current ?: return
        if (shownId != id) return
        current = null
        remove(view)
    }

    private fun remove(view: View) {
        // Already gone (the window was lost) is fine.
        runCatching { windows.removeViewImmediate(view) }
    }

    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        },
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = dp(32)
        y = dp(32)
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    internal fun build(p: ReminderPrompt): View {
        val ctx = localized(context)
        val t = ResourcesTexts(ctx.resources)
        val (headline, detail) = reminderText(t, p, zone())
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // The language the card is built in, not whatever the process default is.
            layoutDirection = if (ctx.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }
            setPadding(dp(24), dp(20), dp(24), dp(20))
            background = GradientDrawable().apply {
                setColor(OverlayColors.surfaceRaised.toArgb())
                cornerRadius = dp(12).toFloat()
            }
            minimumWidth = dp(420)
        }
        val scale = textScale()
        card.addView(text(ctx, headline, 20f * scale, OverlayColors.onBackground.toArgb()))
        card.addView(text(ctx, detail, 16f * scale, OverlayColors.muted.toArgb()))
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        // Back, on whichever button has focus, dismisses like the in-app card.
        val back = View.OnKeyListener { _, code, event ->
            val isBack = code == KeyEvent.KEYCODE_BACK
            if (isBack && event.action == KeyEvent.ACTION_UP) onAnswer(p.id, false)
            isBack
        }
        buttons.addView(button(ctx, t.get(R.string.common_watch_action), TAG_WATCH, scale, back) { onAnswer(p.id, true) })
        buttons.addView(button(ctx, t.get(R.string.reminder_dismiss_action), TAG_DISMISS, scale, back) { onAnswer(p.id, false) })
        card.addView(buttons)
        return card
    }

    private fun text(ctx: Context, s: String, sp: Float, color: Int) = TextView(ctx).apply {
        text = s
        textSize = sp
        setTextColor(color)
        maxLines = 2
    }

    private fun button(ctx: Context, label: String, viewTag: String, scale: Float, keys: View.OnKeyListener, onClick: () -> Unit) = Button(ctx).apply {
        text = label
        textSize = BUTTON_TEXT_SP * scale
        tag = viewTag
        isAllCaps = false
        setOnClickListener { onClick() }
        setOnKeyListener(keys)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(12) }
    }
}

/** The reminder as a notification on the Reminders channel; tapping it opens Loophole on the channel. */
class ReminderNotification(
    context: Context,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** The texts of the app's chosen language, read as each reminder shows. */
    private val texts: () -> Texts = { ResourcesTexts(context.applicationContext.resources) },
    /** The context the channels are named with, in the same language. */
    private val localized: () -> Context = { context.applicationContext },
) : ReminderSurface {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override fun show(p: ReminderPrompt) {
        Notifications.ensureChannels(localized())
        val (headline, detail) = reminderText(texts(), p, zone())
        val builder = NotificationCompat.Builder(context, Notifications.REMINDERS)
            .setSmallIcon(R.drawable.loophole_mark)
            .setContentTitle(headline)
            .setContentText(detail)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(POPUP_TIMEOUT_MS)
        p.ref?.let { ref ->
            builder.setContentIntent(
                PendingIntent.getActivity(
                    context, p.id.toInt(), playChannelIntent(context, ref),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }
        manager.notify(TAG, p.id.toInt(), builder.build())
    }

    override fun dismiss(id: Long) = manager.cancel(TAG, id.toInt())

    private companion object {
        const val TAG = "reminder"
    }
}
