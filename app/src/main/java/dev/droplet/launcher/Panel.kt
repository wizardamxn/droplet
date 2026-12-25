package dev.droplet.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** A page of blocks that opens over the home screen, with a line for writing replies. */
@SuppressLint("ViewConstructor")
class Panel(private val activity: Activity, side: Side) : Overlay(activity, side) {

    private val view = PageView(activity, 20f, 12f)
    private val bar = LinearLayout(activity)
    private val field = EditText(activity)
    private val send = TextView(activity)
    private var answer: (String) -> Unit = {}

    val page: Page get() = view.page

    /** Turns a place on the page into a place on the screen, in dp. */
    fun spot(x: Float, y: Float) = view.spot(x, y)

    init {
        val column = LinearLayout(activity)
        column.orientation = LinearLayout.VERTICAL
        column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.visibility = View.GONE
        bar.setPadding(px(16), px(8), px(16), px(10))
        field.textSize = 16f
        field.maxLines = 4
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        field.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        field.minimumHeight = px(50)
        field.setPadding(px(20), px(12), px(20), px(12))
        send.text = "Send"
        send.textSize = 15f
        send.gravity = Gravity.CENTER
        send.minimumHeight = px(50)
        send.setPadding(px(20), 0, px(20), 0)
        send.setOnClickListener {
            val words = field.text.toString().trim()
            if (words.isNotEmpty()) {
                val to = answer
                stopReply()
                to(words)
            }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(send, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = px(8) })
        column.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        page.closesUpwards = side == Side.TOP
        page.closesDownwards = side != Side.TOP
    }

    override fun leaves(x: Float, y: Float, dx: Float, dy: Float) = page.leaves(dx, dy)

    fun style(art: GlassArt, fonts: Fonts) {
        val color = art.textColor
        field.setTextColor(color)
        field.setHintTextColor(GlassArt.alpha(color, 0.75f))
        field.typeface = fonts.weight(400)
        field.background = pill(Color.argb(56, 255, 255, 255))
        send.setTextColor(art.inkColor)
        send.typeface = fonts.weight(600)
        send.background = pill(Color.argb(235, 255, 255, 255))
    }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = 25 * unit
        setColor(color)
    }

    fun open() = reveal()

    /** Asks for a reply. The words go to [onSend] when Send is tapped. */
    fun reply(to: String, onSend: (String) -> Unit) {
        answer = onSend
        field.hint = "Reply to $to"
        field.setText("")
        bar.visibility = View.VISIBLE
        field.requestFocus()
        field.post { keyboard().showSoftInput(field, 0) }
    }

    /** Puts the reply line away. True if it was open. */
    fun stopReply(): Boolean {
        if (bar.visibility != View.VISIBLE) return false
        keyboard().hideSoftInputFromWindow(windowToken, 0)
        field.clearFocus()
        bar.visibility = View.GONE
        return true
    }

    override fun closing() {
        stopReply()
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private fun px(dp: Int) = (dp * unit).toInt()
}
