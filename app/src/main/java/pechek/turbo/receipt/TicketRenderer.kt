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
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.receiptrenderer.PrintSpec
import pechek.turbo.receiptrenderer.ReceiptRenderer
import pechek.turbo.storage.BitmapCodec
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
    if (layout.enabled) logo(layout.logoSettings, when (layout.logo) {
        TicketLogo.SPACE -> R.drawable.ticket_space
        TicketLogo.PENNY -> R.drawable.ticket_penny
        TicketLogo.ROKKOLI -> R.drawable.ticket_rokkoli
    })
    val baseHeight = spec.marginTop + spec.marginBottom + strips.values.sumOf { it.before + it.image.height + it.after }
    if (layout.enabled && layout.showFortune && !fortune.isNullOrBlank()) {
        val gap = profile.dots(layout.fortuneGapMm)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = profile.dots(layout.textMm).toFloat()
        }
        fun wrap() = StaticLayout.Builder.obtain(fortune, 0, fortune.length, paint, photo.width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(true).build()
        var text = wrap()
        // Very narrow custom profiles may need smaller type to keep the full prediction on one ticket.
        while (baseHeight + gap + text.height > MAX_TICKET_ROWS && paint.textSize > 8f) {
            paint.textSize = (paint.textSize * .85f).coerceAtLeast(8f)
            text = wrap()
        }
        require(baseHeight + gap + text.height <= MAX_TICKET_ROWS)
        strips[ReceiptPart.FORTUNE] = Strip(monochrome(photo.width, text.height, text::draw), before = gap)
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
