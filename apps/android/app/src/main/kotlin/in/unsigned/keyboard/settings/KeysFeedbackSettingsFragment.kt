package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.LONG_PRESS_DELAY_STEP_MS
import `in`.unsigned.keyboard.PREF_DIGIT_HINTS
import `in`.unsigned.keyboard.PREF_GESTURE_DELETE
import `in`.unsigned.keyboard.PREF_KEY_PREVIEW
import `in`.unsigned.keyboard.PREF_LONG_PRESS_DELAY
import `in`.unsigned.keyboard.PREF_PASTE_UNDO
import `in`.unsigned.keyboard.PREF_SOUND_VOLUME
import `in`.unsigned.keyboard.PREF_SPACE_CURSOR
import `in`.unsigned.keyboard.PREF_VIBRATION_MS
import `in`.unsigned.keyboard.R

/** Keys & feedback screen matching design-reference.html Screen 5 ("Keys & feedback"). */
class KeysFeedbackSettingsFragment : Fragment(), RefreshableSettings {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        scrollView = scroll
        rootContent = content
        render()
        return scroll
    }

    override fun onResume() {
        super.onResume()
        render()
        scrollView?.let { scroll ->
            rootContent?.let { content -> scrollToSearchTag(scroll, content, arguments?.getString("search_key")) }
        }
    }

    override fun refresh() {
        if (isAdded) render()
    }

    private fun render() {
        val context = context ?: return
        val content = rootContent ?: return
        val palette = SettingsPalette.of(context)

        val vib = prefs.getBoolean("vibration", true)
        val vibMs = prefs.getInt(PREF_VIBRATION_MS, 0).coerceIn(0, 100)
        val snd = prefs.getBoolean("sound", true)
        val vol = prefs.getInt(PREF_SOUND_VOLUME, 0).coerceIn(0, 100)
        val popup = prefs.getBoolean(PREF_KEY_PREVIEW, true)
        val longDigits = prefs.getBoolean(PREF_DIGIT_HINTS, true)
        val delaySteps = prefs.getInt(PREF_LONG_PRESS_DELAY, 6).coerceIn(2, 20)
        val delGesture = prefs.getBoolean(PREF_GESTURE_DELETE, true)
        val cursorSlide = prefs.getBoolean(PREF_SPACE_CURSOR, true)
        val pasteUndo = prefs.getBoolean(PREF_PASTE_UNDO, false)
        val keepOsk = prefs.getBoolean("show_soft_keyboard_hardware", false)

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_keys),
                getString(R.string.keys_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // FEEDBACK
        content.addSettingsSection(
            palette,
            title = getString(R.string.keys_section_feedback),
            footer = getString(R.string.keys_feedback_footer),
        ) {
            toggleRow(
                label = getString(R.string.keys_vibrate),
                checked = vib,
                tagKey = "vibration",
            ) { next ->
                prefs.edit().putBoolean("vibration", next).apply()
                render()
            }
            sliderRow(
                label = getString(R.string.keys_vibrate_strength),
                min = 0,
                max = 100,
                step = 5,
                value = vibMs,
                format = { if (it == 0) getString(R.string.keys_system) else getString(R.string.settings_milliseconds, it) },
                dimmed = !vib,
                tagKey = PREF_VIBRATION_MS,
            ) { next -> prefs.edit().putInt(PREF_VIBRATION_MS, next).apply() }
            toggleRow(
                label = getString(R.string.keys_sound),
                checked = snd,
                tagKey = "sound",
            ) { next ->
                prefs.edit().putBoolean("sound", next).apply()
                render()
            }
            sliderRow(
                label = getString(R.string.keys_sound_volume),
                min = 0,
                max = 100,
                step = 10,
                value = vol,
                format = { if (it == 0) getString(R.string.keys_system) else getString(R.string.settings_percent, it) },
                dimmed = !snd,
                tagKey = PREF_SOUND_VOLUME,
            ) { next -> prefs.edit().putInt(PREF_SOUND_VOLUME, next).apply() }
        }

        // KEYS
        content.addSettingsSection(palette, title = getString(R.string.settings_keys)) {
            toggleRow(
                label = getString(R.string.keys_popup),
                desc = getString(R.string.settings_key_preview_summary),
                checked = popup,
                tagKey = PREF_KEY_PREVIEW,
            ) { next -> prefs.edit().putBoolean(PREF_KEY_PREVIEW, next).apply() }
            toggleRow(
                label = getString(R.string.settings_digit_hints),
                desc = getString(R.string.keys_long_digits_desc),
                checked = longDigits,
                tagKey = PREF_DIGIT_HINTS,
            ) { next -> prefs.edit().putBoolean(PREF_DIGIT_HINTS, next).apply() }
            sliderRow(
                label = getString(R.string.keys_long_press_delay),
                min = 100,
                max = 1000,
                step = LONG_PRESS_DELAY_STEP_MS,
                value = delaySteps * LONG_PRESS_DELAY_STEP_MS,
                format = { getString(R.string.settings_milliseconds, it) },
                tagKey = PREF_LONG_PRESS_DELAY,
            ) { nextMs ->
                prefs.edit().putInt(PREF_LONG_PRESS_DELAY, (nextMs / LONG_PRESS_DELAY_STEP_MS).coerceIn(2, 20)).apply()
            }
        }

        // GESTURES
        content.addSettingsSection(palette, title = getString(R.string.keys_section_gestures)) {
            toggleRow(
                label = getString(R.string.keys_gesture_delete),
                desc = getString(R.string.keys_gesture_delete_desc),
                checked = delGesture,
                tagKey = PREF_GESTURE_DELETE,
            ) { next -> prefs.edit().putBoolean(PREF_GESTURE_DELETE, next).apply() }
            toggleRow(
                label = getString(R.string.keys_space_cursor),
                desc = getString(R.string.keys_space_cursor_desc),
                checked = cursorSlide,
                tagKey = PREF_SPACE_CURSOR,
            ) { next -> prefs.edit().putBoolean(PREF_SPACE_CURSOR, next).apply() }
            toggleRow(
                label = getString(R.string.keys_paste_undo),
                desc = getString(R.string.keys_paste_undo_desc),
                checked = pasteUndo,
                tagKey = PREF_PASTE_UNDO,
            ) { next -> prefs.edit().putBoolean(PREF_PASTE_UNDO, next).apply() }
        }

        // PHYSICAL KEYBOARD
        content.addSettingsSection(
            palette,
            title = getString(R.string.hardware_title),
            footer = getString(R.string.keys_physical_footer),
        ) {
            toggleRow(
                label = getString(R.string.keys_keep_osk),
                desc = getString(R.string.keys_keep_osk_desc),
                checked = keepOsk,
                tagKey = "show_soft_keyboard_hardware",
            ) { next -> prefs.edit().putBoolean("show_soft_keyboard_hardware", next).apply() }
            kvRow(getString(R.string.hardware_language), getString(R.string.keys_shortcut_shift_space), tagKey = "hardware_shortcuts")
            kvRow(getString(R.string.keys_shortcut_next_style_android), getString(R.string.keys_shortcut_language_key))
            kvRow(getString(R.string.keys_shortcut_picker), getString(R.string.keys_shortcut_shift_language))
            kvRow(getString(R.string.keys_shortcut_emoji), getString(R.string.keys_shortcut_symbol_key))
            kvRow(getString(R.string.keys_shortcut_suggestion), getString(R.string.keys_shortcut_arrows_enter))
        }
    }
}
