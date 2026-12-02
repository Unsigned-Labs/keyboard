package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.theme.*
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Creates a new standard pack from an installed theme, never modifies bundled data. */
class ThemeEditorFragment : Fragment() {
    private var image: android.graphics.Bitmap? = null
    private var brightness = 100
    private var cropX = 50
    private var cropY = 50
    private var zoom = 100
    private var border = 0
    private lateinit var preview: ImageView
    private var previewBitmap: android.graphics.Bitmap? = null
    private lateinit var source: ThemeData
    private val fields = linkedMapOf<String, EditText>()
    private lateinit var nameField: EditText
    private lateinit var licenseField: EditText
    private lateinit var attributionField: EditText
    private lateinit var rightsField: CheckBox
    private var draftId = UUID.randomUUID().toString()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("draft", draftId)
        outState.putString("name", nameField.text.toString())
        outState.putString("license", licenseField.text.toString())
        outState.putString("attribution", attributionField.text.toString())
        outState.putBoolean("rights", rightsField.isChecked)
        outState.putInt("brightness", brightness);outState.putInt("cropX", cropX);outState.putInt("cropY", cropY)
        outState.putInt("zoom", zoom);outState.putInt("border", border)
        for ((key, field) in fields) outState.putString("color:$key", field.text.toString())
        val file = java.io.File(requireContext().cacheDir, "theme-draft-$draftId.png")
        if (image != null) file.outputStream().use { image!!.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        else file.delete()
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val bytes = requireContext().contentResolver.openInputStream(uri)!!.use { stream ->
                val out = ByteArrayOutputStream();val buffer = ByteArray(8192)
                while (true) { val n = stream.read(buffer); if (n < 0) break; require(out.size() + n <= 8 * 1024 * 1024); out.write(buffer, 0, n) }
                out.toByteArray()
            }
            image?.recycle();image = decodeThemeImage(bytes);updatePreview()
        }.onFailure { error(it) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        source = PackRepository.themeData(context, arguments?.getString("base"), AppTheme.isDark(context))
        image = source.image?.let { runCatching { decodeThemeImage(it) }.getOrNull() }
        brightness = state?.getInt("brightness") ?: (source.brightness * 100).toInt()
        border = state?.getInt("border") ?: source.border.toInt()
        cropX = state?.getInt("cropX") ?: 50;cropY = state?.getInt("cropY") ?: 50;zoom = state?.getInt("zoom") ?: 100
        state?.getString("draft")?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }?.let { id ->
            draftId = id
            val file = java.io.File(context.cacheDir, "theme-draft-$id.png")
            if (file.isFile && file.length() <= 8 * 1024 * 1024) {
                image?.recycle();image = runCatching { decodeThemeImage(file.readBytes()) }.getOrNull()
            }
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt();setPadding(p, p, p, p)
        }
        fun text(label: Int, initial: String): EditText {
            list.addView(TextView(context).apply { setText(label) })
            return EditText(context).apply { setSingleLine();setText(initial);contentDescription = getString(label);list.addView(this) }
        }
        val name = text(R.string.theme_name, state?.getString("name").orEmpty()).also { nameField = it }
        val license = text(R.string.theme_license, state?.getString("license") ?: "MIT").also { licenseField = it }
        val attribution = text(R.string.theme_attribution, state?.getString("attribution").orEmpty()).also { attributionField = it }
        val rights = CheckBox(context).apply { setText(R.string.theme_rights);isChecked = state?.getBoolean("rights") ?: false;list.addView(this) }.also { rightsField = it }
        preview = ImageView(context).apply { contentDescription = getString(R.string.theme_crop_preview);scaleType = ImageView.ScaleType.FIT_XY }
        list.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (180 * resources.displayMetrics.density).toInt()))
        list.addView(Button(context).apply { setText(R.string.theme_choose_image);setOnClickListener { pickImage.launch(arrayOf("image/png", "image/jpeg")) } })
        list.addView(Button(context).apply { setText(R.string.theme_remove_image);setOnClickListener { image?.recycle();image = null;updatePreview() } })
        fun slider(label: Int, min: Int, max: Int, initial: Int, changed: (Int) -> Unit) {
            val title = TextView(context)
            fun show(value: Int) { title.text = getString(R.string.theme_slider_value, getString(label), value) }
            show(initial);list.addView(title)
            list.addView(SeekBar(context).apply {
                this.max = max - min;progress = initial - min;contentDescription = getString(label)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { val v = progress + min;show(v);changed(v);updatePreview() }
                })
            })
        }
        slider(R.string.theme_crop_x, 0, 100, cropX) { cropX = it }
        slider(R.string.theme_crop_y, 0, 100, cropY) { cropY = it }
        slider(R.string.theme_crop_zoom, 100, 300, zoom) { zoom = it }
        slider(R.string.theme_brightness, 0, 100, brightness) { brightness = it }
        slider(R.string.theme_border, 0, 8, border) { border = it }
        for ((token, color) in source.colors) {
            list.addView(TextView(context).apply { text = token })
            fields[token] = EditText(context).apply {
                setSingleLine();setText(state?.getString("color:$token") ?: "%08X".format(color));contentDescription = token
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                filters = arrayOf(android.text.InputFilter.LengthFilter(8));list.addView(this)
            }
        }
        list.addView(Button(context).apply {
            setText(R.string.theme_save)
            setOnClickListener {
                runCatching {
                    require(rights.isChecked) { getString(R.string.theme_rights) }
                    val colors = fields.mapValues { (_, field) ->
                        require(field.text.toString().matches(Regex("[0-9a-fA-F]{8}"))) { getString(R.string.theme_hex_error) }
                        field.text.toString().toLong(16).toInt()
                    }
                    val bitmap = cropped()
                    val png = bitmap?.let { b -> ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
                    bitmap?.recycle()
                    val id = "org.user.theme.t${UUID.randomUUID().toString().replace("-", "") }"
                    val bytes = ThemePack.create(id, name.text.toString(), source.dark, colors, border, png, brightness / 100.0, license.text.toString(), attribution.text.toString())
                    val plan = PackRepository.planImport(context, bytes)
                    PackRepository.install(context, plan).getOrThrow()
                    PreferenceManager.getDefaultSharedPreferences(context).edit().putString("keyboard_theme", id).apply()
                    Toast.makeText(context, R.string.theme_saved, Toast.LENGTH_SHORT).show()
                    parentFragmentManager.popBackStack()
                }.onFailure { error(it) }
            }
        })
        updatePreview()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        content.addView(
            createBackHeader(context, palette, getString(R.string.theme_create)) {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            },
        )
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return scroll
    }

    override fun onDestroy() {
        if (activity?.isChangingConfigurations != true) java.io.File(requireContext().cacheDir, "theme-draft-$draftId.png").delete()
        super.onDestroy()
    }

    private fun cropped(): android.graphics.Bitmap? {
        val input = image ?: return null
        val aspect = 16f / 9f
        val baseW = minOf(input.width.toFloat(), input.height * aspect)
        val w = (baseW * 100 / zoom).toInt().coerceAtLeast(1)
        val h = (w / aspect).toInt().coerceIn(1, input.height)
        val x = (input.width - w) * cropX / 100
        val y = (input.height - h) * cropY / 100
        return android.graphics.Bitmap.createBitmap(input, x, y, w, h).let { crop ->
            val resized = android.graphics.Bitmap.createScaledBitmap(crop, 1280, 720, true)
            if (crop !== input && crop !== resized) crop.recycle()
            if (resized === input) resized.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else resized
        }
    }

    private fun updatePreview() {
        if (!::preview.isInitialized) return
        val old = previewBitmap
        previewBitmap = cropped()
        preview.setImageBitmap(previewBitmap)
        old?.recycle()
        preview.colorFilter = android.graphics.PorterDuffColorFilter(android.graphics.Color.argb(255, brightness * 255 / 100, brightness * 255 / 100, brightness * 255 / 100), android.graphics.PorterDuff.Mode.MULTIPLY)
    }
    private fun error(e: Throwable) { MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.theme_error).setMessage(e.message).setPositiveButton(android.R.string.ok, null).show() }
    override fun onDestroyView() { preview.setImageDrawable(null);previewBitmap?.recycle();previewBitmap = null;image?.recycle();image = null;fields.clear();super.onDestroyView() }
}
