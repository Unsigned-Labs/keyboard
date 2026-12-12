package `in`.unsigned.keyboard.settings

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.theme.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private data class ThemeDraft(
    val draftId: String,
    val name: String,
    val license: String,
    val attribution: String,
    val rightsAccepted: Boolean,
    val brightness: Int,
    val cropX: Int,
    val cropY: Int,
    val zoom: Int,
    val border: Int,
    val colors: Map<String, String>,
)

/**
 * Explicit owner for editor bitmaps.
 * [sourceBitmap] is accessed exclusively on the single-threaded background executor.
 * [previewBitmap] is accessed exclusively on the main thread.
 */
private class ThemeBitmapOwner {
    private var sourceBitmap: Bitmap? = null
    private var previewBitmap: Bitmap? = null

    fun setSourceOnWorker(next: Bitmap?) {
        val old = sourceBitmap
        sourceBitmap = next
        if (old != null && old !== next && !old.isRecycled) old.recycle()
    }

    fun cropSourceOnWorker(cropX: Int, cropY: Int, zoom: Int): Bitmap? {
        val input = sourceBitmap?.takeIf { !it.isRecycled } ?: return null
        val aspect = 16f / 9f
        val baseW = minOf(input.width.toFloat(), input.height * aspect)
        val w = (baseW * 100 / zoom).toInt().coerceAtLeast(1)
        val h = (w / aspect).toInt().coerceIn(1, input.height)
        val x = ((input.width - w) * cropX / 100).coerceIn(0, (input.width - w).coerceAtLeast(0))
        val y = ((input.height - h) * cropY / 100).coerceIn(0, (input.height - h).coerceAtLeast(0))
        return Bitmap.createBitmap(input, x, y, w, h).let { crop ->
            val resized = Bitmap.createScaledBitmap(crop, 1280, 720, true)
            if (crop !== input && crop !== resized) crop.recycle()
            if (resized === input) resized.copy(Bitmap.Config.ARGB_8888, false) else resized
        }
    }

    fun releaseSourceOnWorker() {
        setSourceOnWorker(null)
    }

    fun swapPreviewOnMain(next: Bitmap?, target: ImageView?) {
        val old = previewBitmap
        previewBitmap = next
        target?.setImageBitmap(next)
        if (old != null && old !== next && !old.isRecycled) old.recycle()
    }

    fun releasePreviewOnMain(target: ImageView?) {
        target?.setImageDrawable(null)
        val old = previewBitmap
        previewBitmap = null
        if (old != null && !old.isRecycled) old.recycle()
    }
}

/** Creates a new standard pack from an installed theme, never modifies bundled data. */
class ThemeEditorFragment : Fragment() {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val previewGeneration = AtomicInteger(0)
    private val bitmaps = ThemeBitmapOwner()

    private lateinit var source: ThemeData
    private var draft = ThemeDraft(
        draftId = UUID.randomUUID().toString(),
        name = "",
        license = "MIT",
        attribution = "",
        rightsAccepted = false,
        brightness = 100,
        cropX = 50,
        cropY = 50,
        zoom = 100,
        border = 0,
        colors = emptyMap(),
    )

    private var previewView: ImageView? = null
    private var emptyPreviewLabel: TextView? = null
    private var saveButton: TextView? = null
    private var isSaving = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("draft", draft.draftId)
        outState.putString("name", draft.name)
        outState.putString("license", draft.license)
        outState.putString("attribution", draft.attribution)
        outState.putBoolean("rights", draft.rightsAccepted)
        outState.putInt("brightness", draft.brightness)
        outState.putInt("cropX", draft.cropX)
        outState.putInt("cropY", draft.cropY)
        outState.putInt("zoom", draft.zoom)
        outState.putInt("border", draft.border)
        for ((key, value) in draft.colors) outState.putString("color:$key", value)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val appContext = requireContext().applicationContext
        val draftFile = File(appContext.cacheDir, "theme-draft-${draft.draftId}.png")
        ioExecutor.execute {
            runCatching {
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        require(out.size() + n <= 8 * 1024 * 1024)
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: error("Unable to open image")
                val decoded = decodeThemeImage(bytes)
                bitmaps.setSourceOnWorker(decoded)
                draftFile.outputStream().use { decoded.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.onSuccess {
                mainHandler.post { if (isAdded && view != null) schedulePreviewUpdate() }
            }.onFailure { err ->
                mainHandler.post { if (isAdded) showError(err) }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        source = PackRepository.themeData(context, arguments?.getString("base"), AppTheme.isDark(context))

        val restoredDraftId = state?.getString("draft")
            ?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }
            ?: UUID.randomUUID().toString()
        val initialColors = linkedMapOf<String, String>()
        for ((token, color) in source.colors) {
            initialColors[token] = state?.getString("color:$token") ?: "%08X".format(color)
        }
        draft = ThemeDraft(
            draftId = restoredDraftId,
            name = state?.getString("name").orEmpty(),
            license = state?.getString("license") ?: "MIT",
            attribution = state?.getString("attribution").orEmpty(),
            rightsAccepted = state?.getBoolean("rights") ?: false,
            brightness = state?.getInt("brightness") ?: (source.brightness * 100).toInt(),
            cropX = state?.getInt("cropX") ?: 50,
            cropY = state?.getInt("cropY") ?: 50,
            zoom = state?.getInt("zoom") ?: 100,
            border = state?.getInt("border") ?: source.border.toInt(),
            colors = initialColors,
        )

        val (scroll, content) = createSettingsScrollPage(context, palette)
        content.addView(
            createBackHeader(context, palette, getString(R.string.theme_create)) {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            },
        )

        // Section 1: Theme metadata & license rights
        content.addSettingsSection(palette, title = getString(R.string.theme_editor_section_details), topMarginDp = 20) {
            inputRow(
                label = getString(R.string.theme_name),
                value = draft.name,
            ) { draft = draft.copy(name = it) }
            inputRow(
                label = getString(R.string.theme_license),
                value = draft.license,
            ) { draft = draft.copy(license = it) }
            inputRow(
                label = getString(R.string.theme_attribution),
                value = draft.attribution,
            ) { draft = draft.copy(attribution = it) }
            toggleRow(
                label = getString(R.string.theme_rights),
                checked = draft.rightsAccepted,
            ) { draft = draft.copy(rightsAccepted = it) }
        }

        // Section 2: Background preview, image actions, crop/brightness/border sliders
        content.addSettingsSection(palette, title = getString(R.string.theme_editor_section_background)) {
            val previewFrame = FrameLayout(context).apply {
                background = roundedDrawable(
                    fill = palette.surfaceSubtle,
                    radiusPx = context.dpF(12f),
                    strokeColor = palette.border,
                    strokeWidthPx = context.dp(1),
                )
                clipToOutline = true
                val img = ImageView(context).apply {
                    contentDescription = getString(R.string.theme_crop_preview)
                    scaleType = ImageView.ScaleType.FIT_XY
                }.also { previewView = it }
                val placeholder = TextView(context).apply {
                    text = getString(R.string.theme_editor_no_image)
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = SettingsTypography.body(context)
                    gravity = Gravity.CENTER
                }.also { emptyPreviewLabel = it }
                addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(placeholder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            val imageButtons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    createSecondaryButton(context, palette, getString(R.string.theme_choose_image)) {
                        pickImage.launch(arrayOf("image/png", "image/jpeg"))
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = context.dp(8)
                    },
                )
                addView(
                    createSecondaryButton(context, palette, getString(R.string.theme_remove_image)) {
                        val appContext = requireContext().applicationContext
                        val draftFile = File(appContext.cacheDir, "theme-draft-${draft.draftId}.png")
                        previewGeneration.incrementAndGet()
                        bitmaps.releasePreviewOnMain(previewView)
                        emptyPreviewLabel?.visibility = View.VISIBLE
                        ioExecutor.execute {
                            bitmaps.releaseSourceOnWorker()
                            draftFile.delete()
                        }
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            val previewBlock = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(14))
                addView(previewFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(180)))
                addView(imageButtons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(12)
                })
            }
            customRow(previewBlock)
            sliderRow(
                label = getString(R.string.theme_crop_x),
                min = 0,
                max = 100,
                value = draft.cropX,
                format = { getString(R.string.settings_percent, it) },
            ) { v ->
                draft = draft.copy(cropX = v)
                schedulePreviewUpdate()
            }
            sliderRow(
                label = getString(R.string.theme_crop_y),
                min = 0,
                max = 100,
                value = draft.cropY,
                format = { getString(R.string.settings_percent, it) },
            ) { v ->
                draft = draft.copy(cropY = v)
                schedulePreviewUpdate()
            }
            sliderRow(
                label = getString(R.string.theme_crop_zoom),
                min = 100,
                max = 300,
                value = draft.zoom,
                format = { getString(R.string.settings_percent, it) },
            ) { v ->
                draft = draft.copy(zoom = v)
                schedulePreviewUpdate()
            }
            sliderRow(
                label = getString(R.string.theme_brightness),
                min = 0,
                max = 100,
                value = draft.brightness,
                format = { getString(R.string.settings_percent, it) },
            ) { v ->
                draft = draft.copy(brightness = v)
                applyBrightnessFilter()
            }
            sliderRow(
                label = getString(R.string.theme_border),
                min = 0,
                max = 8,
                value = draft.border,
                format = { getString(R.string.theme_editor_px, it) },
            ) { v ->
                draft = draft.copy(border = v)
            }
        }

        // Section 3: Color tokens
        content.addSettingsSection(palette, title = getString(R.string.theme_editor_section_colors)) {
            for ((token, initialHex) in draft.colors) {
                val swatch = View(context).apply {
                    background = swatchDrawable(context, palette, initialHex)
                }
                inputRow(
                    label = token,
                    value = initialHex,
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                    maxLength = 8,
                    monospace = true,
                    leadingSwatch = swatch,
                ) { hex ->
                    val updated = draft.colors.toMutableMap().apply { put(token, hex) }
                    draft = draft.copy(colors = updated)
                    swatch.background = swatchDrawable(context, palette, hex)
                }
            }
        }

        // Primary Save CTA
        val saveCta = createPrimaryButton(context, palette, getString(R.string.theme_save)) {
            saveThemePack()
        }.also { saveButton = it }
        content.addView(
            saveCta,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(context.dp(16), context.dp(24), context.dp(16), 0)
            },
        )

        loadInitialImageAsync(context.applicationContext, state?.getString("draft") != null)
        applyBrightnessFilter()
        return scroll
    }

    private fun swatchDrawable(context: android.content.Context, palette: SettingsPalette, hex: String) =
        roundedDrawable(
            fill = if (hex.matches(Regex("[0-9a-fA-F]{8}"))) hex.toLong(16).toInt() else palette.surfaceSubtle,
            radiusPx = context.dpF(8f),
            strokeColor = palette.borderStrong,
            strokeWidthPx = context.dp(1),
        )

    private fun loadInitialImageAsync(appContext: android.content.Context, hasSavedDraft: Boolean) {
        val draftFile = File(appContext.cacheDir, "theme-draft-${draft.draftId}.png")
        val sourceBytes = source.image
        ioExecutor.execute {
            val bytes = when {
                hasSavedDraft && draftFile.isFile && draftFile.length() <= 8 * 1024 * 1024 ->
                    runCatching { draftFile.readBytes() }.getOrNull()
                sourceBytes != null -> sourceBytes
                else -> null
            }
            val decoded = bytes?.let { runCatching { decodeThemeImage(it) }.getOrNull() }
            bitmaps.setSourceOnWorker(decoded)
            mainHandler.post { if (isAdded && view != null) schedulePreviewUpdate() }
        }
    }

    private fun applyBrightnessFilter() {
        val level = draft.brightness * 255 / 100
        previewView?.colorFilter = PorterDuffColorFilter(Color.argb(255, level, level, level), PorterDuff.Mode.MULTIPLY)
    }

    private fun schedulePreviewUpdate() {
        val gen = previewGeneration.incrementAndGet()
        val snapCropX = draft.cropX
        val snapCropY = draft.cropY
        val snapZoom = draft.zoom
        applyBrightnessFilter()
        ioExecutor.execute {
            if (previewGeneration.get() != gen) return@execute
            val cropped = runCatching { bitmaps.cropSourceOnWorker(snapCropX, snapCropY, snapZoom) }.getOrNull()
            mainHandler.post {
                if (!isAdded || view == null || previewGeneration.get() != gen) {
                    if (cropped != null && !cropped.isRecycled) cropped.recycle()
                    return@post
                }
                bitmaps.swapPreviewOnMain(cropped, previewView)
                emptyPreviewLabel?.visibility = if (cropped == null) View.VISIBLE else View.GONE
                applyBrightnessFilter()
            }
        }
    }

    private fun saveThemePack() {
        if (isSaving) return
        val snapshot = draft
        val validatedColors = runCatching {
            require(snapshot.rightsAccepted) { getString(R.string.theme_rights) }
            snapshot.colors.mapValues { (_, hex) ->
                require(hex.matches(Regex("[0-9a-fA-F]{8}"))) { getString(R.string.theme_hex_error) }
                hex.toLong(16).toInt()
            }
        }.getOrElse { err ->
            showError(err)
            return
        }

        isSaving = true
        saveButton?.apply {
            isEnabled = false
            alpha = 0.5f
            text = getString(R.string.theme_editor_saving)
        }
        val appContext = requireContext().applicationContext
        val isDark = source.dark
        ioExecutor.execute {
            val result = runCatching {
                val bitmap = bitmaps.cropSourceOnWorker(snapshot.cropX, snapshot.cropY, snapshot.zoom)
                val png = bitmap?.let { b ->
                    try {
                        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                    } finally {
                        if (!b.isRecycled) b.recycle()
                    }
                }
                val id = "org.user.theme.t${UUID.randomUUID().toString().replace("-", "")}"
                val bytes = ThemePack.create(
                    id,
                    snapshot.name,
                    isDark,
                    validatedColors,
                    snapshot.border,
                    png,
                    snapshot.brightness / 100.0,
                    snapshot.license,
                    snapshot.attribution,
                )
                val plan = PackRepository.planImport(appContext, bytes)
                PackInstalls.install(appContext, plan, confirmed = false).getOrThrow()
                id
            }
            mainHandler.post {
                isSaving = false
                if (!isAdded) return@post
                saveButton?.apply {
                    isEnabled = true
                    alpha = 1f
                    text = getString(R.string.theme_save)
                }
                result.onSuccess { id ->
                    PreferenceManager.getDefaultSharedPreferences(requireContext())
                        .edit()
                        .putString("keyboard_theme", id)
                        .apply()
                    Toast.makeText(requireContext(), R.string.theme_saved, Toast.LENGTH_SHORT).show()
                    parentFragmentManager.popBackStack()
                }.onFailure { err ->
                    showError(err)
                }
            }
        }
    }

    private fun showError(e: Throwable) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.theme_error)
            .setMessage(e.message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onDestroyView() {
        previewGeneration.incrementAndGet()
        bitmaps.releasePreviewOnMain(previewView)
        previewView = null
        emptyPreviewLabel = null
        saveButton = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        val appContext = context?.applicationContext
        val shouldDeleteDraft = activity?.isChangingConfigurations != true
        val draftIdToDelete = draft.draftId
        ioExecutor.execute {
            bitmaps.releaseSourceOnWorker()
            if (shouldDeleteDraft && appContext != null) {
                File(appContext.cacheDir, "theme-draft-$draftIdToDelete.png").delete()
            }
        }
        ioExecutor.shutdown()
        super.onDestroy()
    }
}
