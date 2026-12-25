package pechek.turbo.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import pechek.turbo.R
import pechek.core.imageprocessing.Raster
import pechek.turbo.printer.PrinterProfile
import pechek.core.receiptrenderer.PrintSpec
import pechek.core.receiptrenderer.ReceiptRenderer
import pechek.core.storage.BitmapCodec
import kotlin.math.roundToInt

internal const val MAX_TICKET_ROWS = 8192

private data class Strip(val image: Raster, val x: Int = 0, val before: Int = 0, val after: Int = 0)

internal fun composeTicket(
    context: Context, photo: Raster, spec: PrintSpec, profile: PrinterProfile,
    layout: ReceiptLayout, fortune: String?, check: () -> Unit,
): Raster {
    if (!layout.enabled && photo.height == spec.printHeight) return ReceiptRenderer.compose(photo, spec, check)
    require(photo.width == spec.printWidth)
    val strips = mutableMapOf(ReceiptPart.PHOTO to Strip(photo))
    fun logo(settings: LogoLayout, resource: Int) {
        check()
        val requestedLeft = profile.dots(settings.leftMm)
        val requestedRight = profile.dots(settings.rightMm)
        // Keep both insets proportional when switching to a narrower head.
        val total = requestedLeft + requestedRight
        val used = total.coerceAtMost(photo.width - 16)
        val left = if (total == 0) 0 else requestedLeft * used / total
        val right = used - left
        val available = photo.width - left - right
        val width = (available * settings.widthPercent / 100).coerceAtLeast(1)
        val x = left + when (settings.align) {
            LogoAlign.LEFT -> 0
            LogoAlign.CENTER -> (available - width) / 2
            LogoAlign.RIGHT -> available - width
        }
        val vector = requireNotNull(context.getDrawable(resource)).mutate()
        val height = (width.toDouble() * vector.intrinsicHeight / vector.intrinsicWidth).roundToInt().coerceAtLeast(1)
        val raster = monochrome(width, height) { canvas ->
            vector.setBounds(0, 0, width, height)
            vector.draw(canvas)
        }
        strips[ReceiptPart.LOGO] = Strip(raster, x, profile.dots(settings.topMm), profile.dots(settings.bottomMm))
    }
    if (layout.enabled && layout.showLogo) logo(layout.logoSettings, when (layout.logo) {
        TicketLogo.SPACE -> R.drawable.ticket_space
        TicketLogo.PENNY -> R.drawable.ticket_penny
        TicketLogo.ROKKOLI -> R.drawable.ticket_rokkoli
    })
    val baseHeight = spec.marginTop + spec.marginBottom + strips.values.sumOf { it.before + it.image.height + it.after }
    if (layout.enabled && layout.showFortune && !fortune.isNullOrBlank()) {
        strips[ReceiptPart.FORTUNE] = predictionStrip(context, fortune, layout, profile, photo.width, MAX_TICKET_ROWS - baseHeight)
    }
    val height = spec.marginTop + spec.marginBottom + strips.values.sumOf { it.before + it.image.height + it.after }
    require(height <= MAX_TICKET_ROWS)
    val width = profile.dotWidth
    val pixels = IntArray(width * height) { Color.WHITE }
    var y = spec.marginTop
    for (part in layout.order) {
        val strip = strips[part] ?: continue
        val image = strip.image
        y += strip.before
        for (row in 0 until image.height) {
            check()
            image.pixels.copyInto(pixels, (y + row) * width + spec.marginLeft + strip.x,
                row * image.width, (row + 1) * image.width)
        }
        y += image.height + strip.after
    }
    return Raster(width, height, pixels)
}

private fun monochrome(width: Int, height: Int, draw: (Canvas) -> Unit): Raster {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    return try {
        bitmap.eraseColor(Color.WHITE)
        draw(Canvas(bitmap))
        BitmapCodec.toRaster(bitmap).also { image ->
            for (i in image.pixels.indices) {
                image.pixels[i] = if (Color.red(image.pixels[i]) < 160) Color.BLACK else Color.WHITE
            }
        }
    } finally { bitmap.recycle() }
}

private fun predictionStrip(
    context: Context, text: String, layout: ReceiptLayout, profile: PrinterProfile, available: Int, maxHeight: Int,
): Strip {
    val style = layout.fortuneStyle
    val before = profile.dots(layout.fortuneGapMm)
    val after = profile.dots(style.bottomMm)
    val requested = profile.dots(style.leftMm) + profile.dots(style.rightMm)
    val used = requested.coerceAtMost(available - minOf(available, 72))
    val left = if (requested == 0) 0 else profile.dots(style.leftMm) * used / requested
    val width = available - used
    val stroke = maxOf(1, profile.dpi / 100)
    val padding = if (style.frame == FortuneFrame.NONE) 0 else minOf(width / 8, profile.dots(1) + stroke)
    val inset = padding + if (style.italic) minOf(width / 12, profile.dots(layout.textMm) / 5) else 0
    val column = width - 2 * inset
    val family = when (style.font) {
        FortuneFont.SANS -> if (style.bold) "sans-serif" else "sans-serif-medium"
        FortuneFont.SERIF -> "serif"
        FortuneFont.MONO -> "monospace"
        FortuneFont.CONDENSED -> "sans-serif-condensed"
        FortuneFont.MONTSERRAT -> null
    }
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = if (family != null) Typeface.create(family, when {
            style.bold && style.italic -> Typeface.BOLD_ITALIC
            style.bold -> Typeface.BOLD
            style.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        })
        else context.resources.getFont(when {
            style.bold && style.italic -> R.font.montserrat_bolditalic
            style.bold -> pechek.core.R.font.montserrat_bold
            style.italic -> R.font.montserrat_italic
            else -> R.font.montserrat_regular
        })
        textSize = minOf(profile.dots(layout.textMm), column * 2 / 3).toFloat()
    }
    val alignment = when (style.align) {
        LogoAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
        LogoAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
        LogoAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
    }
    val message = if (style.uppercase) text.uppercase() else text
    var spacing = profile.dots(style.lineGapMm).toFloat()
    fun wrap() = StaticLayout.Builder.obtain(message, 0, message.length, paint, column)
        .setLineSpacing(spacing, 1f).setAlignment(alignment).setIncludePad(true).build()
    var block = wrap()
    val limit = maxHeight - before - after - 2 * padding
    // A long import at high DPI must fit the printer's row budget without truncation.
    while (block.height > limit && (paint.textSize > 8f || spacing > 0f)) {
        paint.textSize = (paint.textSize * .85f).coerceAtLeast(8f)
        spacing = (spacing * .8f).toInt().toFloat()
        block = wrap()
    }
    require(block.height <= limit)
    val height = block.height + 2 * padding
    val raster = monochrome(width, height) { canvas ->
        if (style.frame != FortuneFrame.NONE) {
            val rule = Paint().apply { color = Color.BLACK }
            val step = if (style.frame == FortuneFrame.DASHES) profile.dots(2) else width
            for (x in 0 until width step step) {
                val end = minOf(width, x + if (style.frame == FortuneFrame.DASHES) step / 2 else step).toFloat()
                canvas.drawRect(x.toFloat(), 0f, end, stroke.toFloat(), rule)
                canvas.drawRect(x.toFloat(), (height - stroke).toFloat(), end, height.toFloat(), rule)
            }
            if (style.frame == FortuneFrame.BOX) {
                canvas.drawRect(0f, 0f, stroke.toFloat(), height.toFloat(), rule)
                canvas.drawRect((width - stroke).toFloat(), 0f, width.toFloat(), height.toFloat(), rule)
            }
        }
        canvas.translate(inset.toFloat(), padding.toFloat())
        block.draw(canvas)
    }
    return Strip(raster, x = left, before = before, after = after)
}
