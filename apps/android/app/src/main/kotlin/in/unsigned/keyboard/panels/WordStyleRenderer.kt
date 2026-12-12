package `in`.unsigned.keyboard.panels

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import `in`.unsigned.keyboard.theme.KeyboardColorScheme
import java.io.File
import java.io.FileOutputStream

/**
 * Renders styled text offline onto a crisp PNG bitmap using Android's Canvas + StaticLayout
 * (preserving native HarfBuzz shaping for Assamese, Bengali, Hindi, and Latin scripts).
 */
internal object WordStyleRenderer {
    private const val CARD_MAX_WIDTH = 640
    private const val CARD_MIN_WIDTH = 240
    private const val CARD_MIN_HEIGHT = 144
    private const val CARD_MAX_HEIGHT = 512
    private const val HORIZONTAL_PADDING = 44
    private const val VERTICAL_PADDING = 36
    private const val MAX_CACHED_FILES = 8
    private const val CACHE_SUBDIR = "wordstyles"

    fun renderBitmap(
        rawText: String,
        preset: WordStylePreset,
        colors: KeyboardColorScheme,
        previewScale: Float = 1f,
    ): Bitmap? {
        val text = WordStylePolicy.normalizeText(rawText)
        if (text.isEmpty()) return null

        val scale = previewScale.coerceIn(0.25f, 1f)
        val maxContentW = ((CARD_MAX_WIDTH - HORIZONTAL_PADDING * 2) * scale).toInt().coerceAtLeast(80)
        val padH = (HORIZONTAL_PADDING * scale).toInt().coerceAtLeast(10)
        val padV = (VERTICAL_PADDING * scale).toInt().coerceAtLeast(10)
        val minW = (CARD_MIN_WIDTH * scale).toInt()
        val minH = (CARD_MIN_HEIGHT * scale).toInt()
        val maxH = (CARD_MAX_HEIGHT * scale).toInt()

        val bgColor = if (preset.useThemeColors) colors.keyAction else preset.backgroundColor
        val fgColor = if (preset.useThemeColors) colors.textOnAction else preset.foregroundColor
        val borderColor = if (preset.useThemeColors) colors.border else preset.borderColor
        val accentColor = if (preset.useThemeColors) colors.textOnAction else preset.accentColor

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = fgColor
            textSize = WordStylePolicy.textSizePx(text.length) * scale
            typeface = typefaceFor(preset)
            if (preset == WordStylePreset.STAMP) letterSpacing = 0.08f
            if (preset == WordStylePreset.OUTLINE) {
                style = Paint.Style.STROKE
                strokeWidth = (3.5f * scale).coerceAtLeast(1.2f)
            }
        }

        val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, maxContentW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.15f)
            .setIncludePad(true)
            .build()

        var measuredLineW = 0f
        for (i in 0 until layout.lineCount) {
            measuredLineW = maxOf(measuredLineW, layout.getLineWidth(i))
        }
        val width = (measuredLineW.toInt() + padH * 2).coerceIn(minW, (CARD_MAX_WIDTH * scale).toInt())
        val height = (layout.height + padV * 2).coerceIn(minH, maxH)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawCard(canvas, width.toFloat(), height.toFloat(), scale, preset, bgColor, borderColor, accentColor)

        val textLeft = (width - layout.width) / 2f
        val textTop = ((height - layout.height) / 2f).coerceAtLeast(padV * 0.5f)
        canvas.save()
        canvas.translate(textLeft, textTop)
        layout.draw(canvas)
        canvas.restore()

        return bitmap
    }

    /** Writes a full-resolution PNG to `cacheDir/wordstyles/` and prunes old cached files. */
    fun renderToPngFile(
        context: Context,
        rawText: String,
        preset: WordStylePreset,
        colors: KeyboardColorScheme,
    ): File? {
        val bitmap = renderBitmap(rawText, preset, colors, previewScale = 1f) ?: return null
        return try {
            val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
            pruneCache(dir)
            val file = File(dir, "ws_${preset.id}_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
            }
            file
        } finally {
            bitmap.recycle()
        }
    }

    /** Removes every cached WordStyle PNG (e.g. when closing incognito/private sessions). */
    fun clearCache(context: Context) {
        File(context.cacheDir, CACHE_SUBDIR).listFiles()?.forEach { it.delete() }
    }

    private fun pruneCache(dir: File) {
        val existing = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        existing.drop(MAX_CACHED_FILES - 1).forEach { it.delete() }
    }

    private fun typefaceFor(preset: WordStylePreset): Typeface = when (preset) {
        WordStylePreset.EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        WordStylePreset.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        WordStylePreset.STAMP, WordStylePreset.OUTLINE, WordStylePreset.INK,
        WordStylePreset.PAPER, WordStylePreset.BANNER, WordStylePreset.THEME ->
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private fun drawCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        scale: Float,
        preset: WordStylePreset,
        bgColor: Int,
        borderColor: Int,
        accentColor: Int,
    ) {
        val corner = when (preset) {
            WordStylePreset.STAMP, WordStylePreset.MONO -> 8f * scale
            WordStylePreset.EDITORIAL -> 12f * scale
            else -> 24f * scale
        }
        val inset = 2f * scale
        val rect = RectF(inset, inset, w - inset, h - inset)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = bgColor
        }
        canvas.drawRoundRect(rect, corner, corner, fillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = borderColor
            strokeWidth = (if (preset == WordStylePreset.PAPER || preset == WordStylePreset.STAMP) 4f else 2f) * scale
        }
        canvas.drawRoundRect(rect, corner, corner, strokePaint)

        when (preset) {
            WordStylePreset.STAMP -> {
                val innerInset = 12f * scale
                val inner = RectF(innerInset, innerInset, w - innerInset, h - innerInset)
                strokePaint.strokeWidth = 2f * scale
                canvas.drawRoundRect(inner, corner * 0.5f, corner * 0.5f, strokePaint)
            }
            WordStylePreset.EDITORIAL -> {
                val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentColor
                    strokeWidth = 2f * scale
                }
                val ruleMargin = 28f * scale
                canvas.drawLine(ruleMargin, 18f * scale, w - ruleMargin, 18f * scale, rulePaint)
                canvas.drawLine(ruleMargin, h - 18f * scale, w - ruleMargin, h - 18f * scale, rulePaint)
            }
            WordStylePreset.BANNER -> {
                val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentColor
                    strokeWidth = 3f * scale
                }
                val tick = 22f * scale
                val m = 14f * scale
                canvas.drawLine(m, m, m + tick, m, accentPaint)
                canvas.drawLine(m, m, m, m + tick, accentPaint)
                canvas.drawLine(w - m, h - m, w - m - tick, h - m, accentPaint)
                canvas.drawLine(w - m, h - m, w - m, h - m - tick, accentPaint)
            }
            WordStylePreset.MONO -> {
                val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = borderColor
                    alpha = 90
                    strokeWidth = 1f * scale
                }
                val step = 24f * scale
                var y = step
                while (y < h - inset) {
                    canvas.drawLine(inset, y, w - inset, y, gridPaint)
                    y += step
                }
            }
            else -> Unit
        }
    }
}
