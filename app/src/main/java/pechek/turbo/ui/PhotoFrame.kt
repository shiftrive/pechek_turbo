package pechek.turbo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import pechek.turbo.receiptrenderer.PrintSpec

@Composable
internal fun PhotoFrame(spec: PrintSpec, showPaper: Boolean, content: @Composable () -> Unit) {
    val width = spec.printWidth + if (showPaper) spec.marginLeft + spec.marginRight else 0
    val height = spec.printHeight + if (showPaper) spec.marginTop + spec.marginBottom else 0
    val background = MaterialTheme.colorScheme.background
    BoxWithConstraints(Modifier.fillMaxSize().background(if (background == Ink) Color.Black else background),
        contentAlignment = Alignment.Center) {
        val scale = minOf(maxWidth / width, maxHeight / height)
        Box(Modifier.requiredSize(scale * width, scale * height).background(if (showPaper) Color.White else Color.Black)) {
            val left = if (showPaper) spec.marginLeft else 0
            val top = if (showPaper) spec.marginTop else 0
            Box(Modifier.offset(x = scale * left, y = scale * top)
                .requiredSize(scale * spec.printWidth, scale * spec.printHeight).clipToBounds()) {
                content()
            }
        }
    }
}
