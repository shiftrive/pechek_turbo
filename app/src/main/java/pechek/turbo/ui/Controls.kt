package pechek.turbo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

enum class Symbol { BACK, CLOSE, CAMERA, PRINT, RETAKE, RETRY }

@Composable
fun PechekSymbol(symbol: Symbol, modifier: Modifier = Modifier, color: Color = Paper) {
    Canvas(modifier.size(24.dp)) {
        val u = size.width / 24f
        val stroke = Stroke(width = 1.6f * u, cap = StrokeCap.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color,
            Offset(x1*u,y1*u), Offset(x2*u,y2*u), 1.6f*u, StrokeCap.Round)
        fun box(x: Float, y: Float, w: Float, h: Float) = drawRoundRect(color,
            Offset(x*u,y*u), Size(w*u,h*u), CornerRadius(1.5f*u), style = stroke)
        when (symbol) {
            Symbol.BACK -> { line(19f,12f,5f,12f); line(5f,12f,11f,6f); line(5f,12f,11f,18f) }
            Symbol.CLOSE -> { line(6f,6f,18f,18f); line(18f,6f,6f,18f) }
            Symbol.CAMERA -> {
                box(3f,7f,18f,13f); box(8f,4f,8f,3f)
                drawCircle(color, 4f*u, Offset(12f*u,13f*u), style = stroke)
            }
            Symbol.PRINT -> {
                box(4f, 8f, 16f, 9f)
                line(7f, 8f, 7f, 3f); line(7f, 3f, 17f, 3f); line(17f, 3f, 17f, 8f)
                box(7f, 14f, 10f, 7f)
                drawCircle(color, u, Offset(17f*u, 11f*u))
            }
            Symbol.RETAKE, Symbol.RETRY -> {
                drawArc(color, 212f, 285f, false, Offset(4f*u,4f*u), Size(16f*u,16f*u), style = stroke)
                line(4f, 5f, 4f, 11f); line(4f, 11f, 10f, 11f)
                if (symbol == Symbol.RETAKE) drawCircle(color, 2f*u, Offset(12f*u,12f*u), style = stroke)
            }
        }
    }
}
