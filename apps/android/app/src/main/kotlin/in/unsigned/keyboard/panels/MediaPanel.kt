package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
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

/** Emoji and kaomoji panel shown in place of the keys: categories on top, a grid, and a bottom bar. */
@SuppressLint("ViewConstructor")
internal class MediaPanel(context: Context, private val ui: PanelUi, private val listener: Listener) : FrameLayout(context) {
    private val body = LinearLayout(context)
    interface Listener {
        fun onEmoji(emoji: String)
        fun onToneChosen(base: String, variant: String)
        fun onPanelDelete()
        fun onPanelClose()
        fun emojiRecents(): List<String>
        fun preferredTone(base: String): String?
        fun emojiLanguage(): String
        fun onKaomoji(text: String)
        fun onSearchEmoji(initialFilter: MediaSearchFilter = MediaSearchFilter.ALL)
        fun onWordStyles()
    }

    private val tabs = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val grid = RecyclerView(context)
    private val layoutManager = GridLayoutManager(context, 8)
    private val adapter = CellAdapter()
    private val empty = ui.text(context.getString(R.string.emoji_recent_empty), 14f).apply { visibility = GONE }
    private var categories: List<EmojiCategory> = emptyList()
    private var selected = RECENT
    private var kaomojiMode = false
    private var kaomoji: List<Pair<String, List<String>>> = emptyList()
    private lateinit var emojiButton: View
    private lateinit var kaomojiButton: View
    private lateinit var wordStyleButton: View
    private var tonePopup: (() -> Unit)? = null

    init {
        body.orientation = LinearLayout.VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        body.addView(tabs, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(40f)))
        grid.layoutManager = layoutManager
        grid.adapter = adapter
        grid.itemAnimator = null
        body.addView(FrameLayout(context).apply {
            addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(bottomBar(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44f)))
    }

    private fun bottomBar() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(ui.text(context.getString(R.string.panel_letters), 14f) { listener.onPanelClose() }.apply {
            contentDescription = context.getString(R.string.panel_back_to_keys)
        }, LinearLayout.LayoutParams(ui.dp(64f), LayoutParams.MATCH_PARENT))
        emojiButton = ui.icon(R.drawable.ic_kb_emoji, context.getString(R.string.panel_emoji)) { showEmoji() }
        addView(emojiButton, LinearLayout.LayoutParams(ui.dp(52f), LayoutParams.MATCH_PARENT))
        kaomojiButton = ui.text(":-)", 15f) { showKaomoji() }.apply {
            contentDescription = context.getString(R.string.panel_kaomoji)
        }
        addView(kaomojiButton, LinearLayout.LayoutParams(ui.dp(52f), LayoutParams.MATCH_PARENT))
        wordStyleButton = ui.text("Aa", 15f) { listener.onWordStyles() }.apply {
            contentDescription = context.getString(R.string.panel_wordstyles)
        }
        addView(wordStyleButton, LinearLayout.LayoutParams(ui.dp(52f), LayoutParams.MATCH_PARENT))
        addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        addView(ui.icon(R.drawable.ic_kb_backspace, context.getString(R.string.key_delete)) {}.also {
            ui.repeating(it) { listener.onPanelDelete() }
        }, LinearLayout.LayoutParams(ui.dp(64f), LayoutParams.MATCH_PARENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateSpans(w)
    }

    private fun updateSpans(w: Int = width) {
        if (w == 0) return
        layoutManager.spanCount = if (kaomojiMode) (w / ui.dp(110f)).coerceIn(2, 6) else (w / ui.dp(44f)).coerceIn(6, 12)
    }

    private fun setMode(kaomoji: Boolean) {
        kaomojiMode = kaomoji
        emojiButton.isSelected = !kaomoji
        kaomojiButton.isSelected = kaomoji
        updateSpans()
    }

    /** Opens on recent emoji when there are any, like other keyboards. */
    fun showEmoji() {
        setMode(false)
        categories = EmojiCatalog.categories(listener.emojiLanguage())
        buildTabs()
        select(if (listener.emojiRecents().isNotEmpty()) RECENT else categories.firstOrNull()?.id ?: RECENT)
    }

    fun showKaomoji() {
        dismissPopups()
        setMode(true)
        if (kaomoji.isEmpty()) kaomoji = KaomojiCatalog.load()
        tabs.removeAllViews()
        tabs.addView(
            ui.icon(R.drawable.ic_kb_search, context.getString(R.string.emoji_search)) {
                listener.onSearchEmoji(MediaSearchFilter.KAOMOJI)
            }.apply { tag = SEARCH },
            LinearLayout.LayoutParams(ui.dp(40f), LayoutParams.MATCH_PARENT),
        )
        val scroller = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((id, _) in kaomoji) {
            strip.addView(ui.text(context.getString(kaomojiLabel(id)), 12f) { select(id) }.apply {
                tag = id
                maxLines = 1
                setPadding(ui.dp(10f), 0, ui.dp(10f), 0)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        scroller.addView(strip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        tabs.addView(scroller, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        kaomoji.firstOrNull()?.let { select(it.first) }
    }

    private fun buildTabs() {
        tabs.removeAllViews()
        val tab = { id: String, view: View ->
            view.tag = id
            tabs.addView(view, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        tab(SEARCH, ui.icon(R.drawable.ic_kb_search, context.getString(R.string.emoji_search)) { listener.onSearchEmoji(MediaSearchFilter.ALL) })
        tab(RECENT, ui.icon(R.drawable.ic_kb_recent, context.getString(R.string.emoji_recent)) { select(RECENT) })
        for (category in categories) {
            val glyph = GROUP_GLYPHS[category.id] ?: category.items.firstOrNull()?.emoji ?: continue
            tab(category.id, ui.text(glyph, 18f) { select(category.id) }.apply {
                contentDescription = context.getString(groupLabel(category.id))
            })
        }
    }

    private fun select(id: String) {
        selected = id
        fun markSelected(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child is ViewGroup && child.tag == null) markSelected(child)
                else child.isSelected = child.tag == id
            }
        }
        markSelected(tabs)
        val items = if (kaomojiMode) {
            kaomoji.firstOrNull { it.first == id }?.second.orEmpty().map { EmojiItem(it, it, emptyList()) }
        } else if (id == RECENT) {
            listener.emojiRecents().map { emoji -> EmojiCatalog.item(emoji, listener.emojiLanguage())?.copy(emoji = emoji) ?: EmojiItem(emoji, emoji, emptyList()) }
        } else categories.firstOrNull { it.id == id }?.items.orEmpty()
        adapter.items = items
        adapter.notifyDataSetChanged()
        grid.scrollToPosition(0)
        empty.visibility = if (items.isEmpty()) VISIBLE else GONE
    }

    fun dismissPopups() {
        tonePopup?.invoke()
        tonePopup = null
    }

    override fun onDetachedFromWindow() {
        dismissPopups()
        super.onDetachedFromWindow()
    }

    private fun showTones(anchor: View, item: EmojiItem) {
        dismissPopups()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rounded(ui.colors.keyNormal, 12)
            elevation = ui.dp(6f).toFloat()
        }
        for (variant in listOf(item.emoji) + item.tones) {
            row.addView(ui.text(variant, 26f) {
                dismissPopups()
                listener.onToneChosen(item.emoji, variant)
                listener.onEmoji(variant)
                if (selected != RECENT) adapter.notifyDataSetChanged()
            }.apply { contentDescription = toneLabel(item, variant) }, LinearLayout.LayoutParams(ui.dp(48f), ui.dp(52f)))
        }
        tonePopup = ui.overlay(this, anchor, row)
    }

    private fun toneLabel(item: EmojiItem, variant: String): String {
        val index = item.tones.indexOf(variant)
        return if (index < 0) item.name else context.getString(R.string.emoji_tone_label, item.name, context.getString(TONE_LABELS[index]))
    }

    private inner class CellAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<EmojiItem> = emptyList()

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (kaomojiMode) 16f else 26f)
                setTextColor(ui.colors.textPrimary)
                background = ui.pressable(8)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48f))
            }
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            if (kaomojiMode) {
                (holder.itemView as TextView).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    text = item.emoji
                    contentDescription = item.emoji
                    setOnLongClickListener(null)
                    isLongClickable = false
                    setOnClickListener {
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        listener.onKaomoji(item.emoji)
                    }
                }
                return
            }
            (holder.itemView as TextView).setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            val shown = if (selected == RECENT) item.emoji else listener.preferredTone(item.emoji) ?: item.emoji
            (holder.itemView as TextView).apply {
                text = shown
                contentDescription = toneLabel(item, shown)
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    listener.onEmoji(shown)
                }
                if (item.tones.isEmpty() || selected == RECENT) {
                    setOnLongClickListener(null)
                    isLongClickable = false
                } else setOnLongClickListener {
                    showTones(it, item)
                    true
                }
            }
        }
    }

    companion object {
        const val RECENT = "recent"
        private const val SEARCH = "search"
        private val GROUP_GLYPHS = mapOf(
            "smileys_emotion" to "😀", "people_body" to "👋", "animals_nature" to "🐻", "food_drink" to "🍔", "travel_places" to "🚗",
            "activities" to "⚽", "objects" to "💡", "symbols" to "🔣", "flags" to "🏁"
        )
        private val TONE_LABELS = listOf(
            R.string.emoji_tone_1, R.string.emoji_tone_2, R.string.emoji_tone_3, R.string.emoji_tone_4, R.string.emoji_tone_5
        )

        fun kaomojiLabel(id: String) = when (id) {
            "classic" -> R.string.kaomoji_classic
            "happy" -> R.string.kaomoji_happy
            "love" -> R.string.kaomoji_love
            "hug" -> R.string.kaomoji_hug
            "sad" -> R.string.kaomoji_sad
            "angry" -> R.string.kaomoji_angry
            "surprise" -> R.string.kaomoji_surprise
            "playful" -> R.string.kaomoji_playful
            "animals" -> R.string.kaomoji_animals
            "greeting" -> R.string.kaomoji_greeting
            else -> R.string.panel_kaomoji
        }

        fun groupLabel(id: String) = when (id) {
            "smileys_emotion" -> R.string.emoji_group_smileys
            "people_body" -> R.string.emoji_group_people
            "animals_nature" -> R.string.emoji_group_nature
            "food_drink" -> R.string.emoji_group_food
            "travel_places" -> R.string.emoji_group_travel
            "activities" -> R.string.emoji_group_activities
            "objects" -> R.string.emoji_group_objects
            "symbols" -> R.string.emoji_group_symbols
            "flags" -> R.string.emoji_group_flags
            else -> R.string.panel_emoji
        }
    }
}
