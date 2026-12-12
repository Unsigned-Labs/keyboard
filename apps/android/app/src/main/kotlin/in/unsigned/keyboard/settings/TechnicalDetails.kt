package `in`.unsigned.keyboard.settings

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.registry.RegistryPack

/** ID, version, size, SHA-256, licence, attribution and needs of each of [packs]. */
internal fun Context.technicalDetailsText(packs: List<RegistryPack>): String = packs.distinctBy { it.id }.joinToString("\n\n") { pack ->
    getString(
        R.string.pack_technical_details,
        pack.name,
        pack.id,
        pack.version,
        OnboardingState.formatSize(pack.size.toLong()),
        pack.hash,
        pack.license,
        pack.attribution,
        pack.dependencies.joinToString(", ").ifEmpty { getString(R.string.registry_none) },
    )
}

/**
 * A "Technical details" link that opens the files behind a choice: what experts and licences
 * need, kept out of the way of everyone else. [packs] is read when it opens.
 */
internal fun createTechnicalDetails(context: Context, palette: SettingsPalette, packs: () -> List<RegistryPack>): LinearLayout {
    val body = TextView(context).apply {
        setTextColor(palette.inkMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = SettingsTypography.mono(context)
        setLineSpacing(0f, 1.25f)
        setTextIsSelectable(true)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = context.dp(6) }
    }
    val chevron = createIconView(context, R.drawable.ic_ui_chevron_right, 14, palette.inkMuted).apply { rotation = 90f }
    val toggle = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(36)
        background = rippleDrawable(palette.ripple, radiusPx = context.dpF(8f))
        isClickable = true
        isFocusable = true
        addView(TextView(context).apply {
            text = context.getString(R.string.pack_technical_details_title)
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.medium(context)
        })
        addView(chevron, LinearLayout.LayoutParams(context.dp(14), context.dp(14)).apply { marginStart = context.dp(4) })
        ViewCompat.setStateDescription(this, context.getString(R.string.packs_files_hidden))
        setOnClickListener {
            val open = body.visibility != View.VISIBLE
            if (open) body.text = context.technicalDetailsText(packs())
            body.visibility = if (open) View.VISIBLE else View.GONE
            chevron.rotation = if (open) -90f else 90f
            ViewCompat.setStateDescription(this, context.getString(if (open) R.string.packs_files_shown else R.string.packs_files_hidden))
        }
    }
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(body)
    }
}
