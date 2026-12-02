package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `in`.unsigned.keyboard.R

/** Clipboard history panel: tap pastes, long-press pins or deletes, Clear all keeps pins. */
@SuppressLint("ViewConstructor")
internal class ClipboardPanel(context: Context, private val ui: PanelUi, private val listener: Listener) : FrameLayout(context) {
    private val body = LinearLayout(context)
    interface Listener {
        fun onPasteClip(text: String)
        fun onPanelDelete()
        fun onPanelClose()
        fun onSearchClipboard()
        fun clipboardHistoryOn(): Boolean
        fun onTurnOnClipboardHistory()
        fun clipStore(): ClipboardStore
    }

    private val grid = RecyclerView(context)
    private val adapter = ClipAdapter()
    private val message = ui.text("", 14f)
    private val turnOn = ui.text(context.getString(R.string.clipboard_turn_on), 14f) { listener.onTurnOnClipboardHistory(); refresh() }
    private val clearAll = ui.text(context.getString(R.string.clipboard_clear_all), 13f) {
        listener.clipStore().edit("clear")
        refresh()
    }
    private var menu: (() -> Unit)? = null

    init {
        body.orientation = LinearLayout.VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        body.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(R.drawable.ic_kb_search, context.getString(R.string.clipboard_search)) { listener.onSearchClipboard() },
                LinearLayout.LayoutParams(ui.dp(52f), LayoutParams.MATCH_PARENT))
            addView(ui.text(context.getString(R.string.panel_clipboard), 15f).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START },
                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(clearAll, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(40f)))
        grid.layoutManager = GridLayoutManager(context, 2)
        grid.adapter = adapter
        grid.itemAnimator = null
        body.addView(FrameLayout(context).apply {
            addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(message)
                addView(turnOn)
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(context.getString(R.string.panel_letters), 14f) { listener.onPanelClose() }.apply {
                contentDescription = context.getString(R.string.panel_back_to_keys)
            }, LinearLayout.LayoutParams(ui.dp(64f), LayoutParams.MATCH_PARENT))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(ui.icon(R.drawable.ic_kb_backspace, context.getString(R.string.key_delete)) {}.also {
                ui.repeating(it) { listener.onPanelDelete() }
            }, LinearLayout.LayoutParams(ui.dp(64f), LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44f)))
    }

    fun refresh() {
        dismissPopups()
        val on = listener.clipboardHistoryOn()
        val clips = if (on) runCatching { listener.clipStore().clips() }.getOrDefault(emptyList()) else emptyList()
        adapter.items = clips
        adapter.notifyDataSetChanged()
        clearAll.visibility = if (clips.any { !it.pinned }) VISIBLE else INVISIBLE
        message.setText(if (on) R.string.clipboard_empty else R.string.clipboard_off)
        message.visibility = if (clips.isEmpty()) VISIBLE else GONE
        turnOn.visibility = if (!on) VISIBLE else GONE
    }

    fun dismissPopups() {
        menu?.invoke()
        menu = null
    }

    override fun onDetachedFromWindow() {
        dismissPopups()
        super.onDetachedFromWindow()
    }

    private fun showMenu(anchor: View, clip: StoredClip) {
        dismissPopups()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rounded(ui.colors.keyNormal, 12)
            elevation = ui.dp(6f).toFloat()
        }
        row.addView(ui.text(context.getString(if (clip.pinned) R.string.clipboard_unpin else R.string.clipboard_pin), 14f) {
            dismissPopups()
            listener.clipStore().edit(if (clip.pinned) "unpin" else "pin", clip.text)
            refresh()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44f)))
        row.addView(ui.text(context.getString(R.string.clipboard_delete), 14f) {
            dismissPopups()
            listener.clipStore().edit("remove", clip.text)
            refresh()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(44f)))
        menu = ui.overlay(this, anchor, row)
    }

    private inner class ClipAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<StoredClip> = emptyList()

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = TextView(parent.context).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ui.colors.textPrimary)
                background = ui.pressable(10, ui.colors.keyNormal)
                setPadding(ui.dp(10f), ui.dp(8f), ui.dp(10f), ui.dp(8f))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(68f)).apply {
                    setMargins(ui.dp(4f), ui.dp(4f), ui.dp(4f), ui.dp(4f))
                }
            }
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val clip = items[position]
            (holder.itemView as TextView).apply {
                text = if (clip.pinned) "📌 ${clip.text}" else clip.text
                contentDescription = context.getString(if (clip.pinned) R.string.clipboard_item_pinned else R.string.clipboard_item, clip.text)
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    listener.onPasteClip(clip.text)
                }
                setOnLongClickListener {
                    showMenu(it, clip)
                    true
                }
            }
        }
    }
}
