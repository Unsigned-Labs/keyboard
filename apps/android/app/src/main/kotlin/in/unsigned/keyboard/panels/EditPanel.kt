package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import `in`.unsigned.keyboard.R

/** Text editing commands the panel sends; the service turns them into editor operations. */
enum class EditCommand { LEFT, RIGHT, UP, DOWN, HOME, END, SELECT_ALL, CUT, COPY, PASTE, DELETE, UNDO, REDO, SELECTION_ACTIONS }

/** Gboard-style text editing panel: arrows around a Select toggle, clipboard actions on the right. */
@SuppressLint("ViewConstructor")
internal class EditPanel(context: Context, private val ui: PanelUi, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        /** [selecting]: arrows, Home and End extend the selection. */
        fun onEdit(command: EditCommand, selecting: Boolean)
        fun onPanelClose()
    }

    private var selecting = false
    private val select = ui.text(context.getString(R.string.edit_select), 14f) { setSelecting(!selecting) }

    init {
        orientation = VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        val grid = GridLayout(context).apply {
            columnCount = 4
            rowCount = 4
        }
        fun cell(view: View, row: Int, column: Int) {
            grid.addView(view, GridLayout.LayoutParams(
                GridLayout.spec(row, 1, 1f), GridLayout.spec(column, 1, 1f)
            ).apply {
                width = 0
                height = 0
                setMargins(ui.dp(3f), ui.dp(3f), ui.dp(3f), ui.dp(3f))
            })
        }
        fun command(icon: Int, label: Int, command: EditCommand, repeat: Boolean = false) =
            ui.icon(icon, context.getString(label)) { send(command) }.apply {
                background = ui.pressable(10, ui.colors.keyNormal)
                if (repeat) ui.repeating(this) { send(command) }
            }
        fun word(label: Int, command: EditCommand) =
            ui.text(context.getString(label), 14f) { send(command) }.apply { background = ui.pressable(10, ui.colors.keyFunctional) }

        cell(command(R.drawable.ic_kb_undo, R.string.edit_undo, EditCommand.UNDO), 0, 0)
        cell(command(R.drawable.ic_kb_arrow_up, R.string.edit_up, EditCommand.UP, repeat = true), 0, 1)
        cell(command(R.drawable.ic_kb_redo, R.string.edit_redo, EditCommand.REDO), 0, 2)
        cell(word(R.string.edit_select_all, EditCommand.SELECT_ALL), 0, 3)
        cell(command(R.drawable.ic_kb_arrow_left, R.string.edit_left, EditCommand.LEFT, repeat = true), 1, 0)
        cell(select.apply { background = ui.pressable(10, ui.colors.keyNormal, ui.colors.keyFunctionalPressed) }, 1, 1)
        cell(command(R.drawable.ic_kb_arrow_right, R.string.edit_right, EditCommand.RIGHT, repeat = true), 1, 2)
        cell(word(R.string.edit_copy, EditCommand.COPY), 1, 3)
        cell(command(R.drawable.ic_kb_line_start, R.string.edit_home, EditCommand.HOME), 2, 0)
        cell(command(R.drawable.ic_kb_arrow_down, R.string.edit_down, EditCommand.DOWN, repeat = true), 2, 1)
        cell(command(R.drawable.ic_kb_line_end, R.string.edit_end, EditCommand.END), 2, 2)
        cell(word(R.string.edit_cut, EditCommand.CUT), 2, 3)
        cell(ui.text(context.getString(R.string.panel_letters), 14f) { listener.onPanelClose() }.apply {
            contentDescription = context.getString(R.string.panel_back_to_keys)
            background = ui.pressable(10, ui.colors.keyFunctional)
        }, 3, 0)
        cell(command(R.drawable.ic_kb_backspace, R.string.key_delete, EditCommand.DELETE, repeat = true), 3, 1)
        cell(word(R.string.edit_selection_actions, EditCommand.SELECTION_ACTIONS), 3, 2)
        cell(word(R.string.edit_paste, EditCommand.PASTE), 3, 3)
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(ui.dp(4f), ui.dp(4f), ui.dp(4f), ui.dp(4f))
        })
    }

    private fun send(command: EditCommand) {
        listener.onEdit(command, selecting)
        if (command in RESETS_SELECTION) setSelecting(false)
    }

    fun setSelecting(on: Boolean) {
        selecting = on
        select.isSelected = on
        select.contentDescription = context.getString(if (on) R.string.edit_select_on else R.string.edit_select)
    }

    companion object {
        private val RESETS_SELECTION = setOf(EditCommand.CUT, EditCommand.COPY, EditCommand.PASTE, EditCommand.DELETE, EditCommand.SELECT_ALL)
    }
}
