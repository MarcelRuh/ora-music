package app.oramusic.ui

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Farbstimmung aus dem Cover. Reine Rechnung ohne Android (Unit-Tests). */
object CoverColors {
    const val SAMPLE_PX = 48
    private const val HUES = 24
    private const val MIN_CHROMA = 0.15f

    /** Kräftigste Farbe des Bildes; null, wenn es fast nur aus Grau, Schwarz oder Weiß besteht. */
    fun pick(pixels: IntArray): Color? {
        val weight = FloatArray(HUES)
        val sums = Array(HUES) { FloatArray(3) }
        for (p in pixels) {
            if (p ushr 24 < 128) continue
            val r = (p shr 16 and 255) / 255f
            val g = (p shr 8 and 255) / 255f
            val b = (p and 255) / 255f
            val max = maxOf(r, g, b)
            val chroma = max - minOf(r, g, b)
            if (chroma < MIN_CHROMA) continue
            val hue = when (max) { // 0..6
                r -> ((g - b) / chroma).mod(6f)
                g -> (b - r) / chroma + 2f
                else -> (r - g) / chroma + 4f
            }
            val i = (hue / 6f * HUES).toInt() % HUES
            weight[i] += chroma
            sums[i][0] += r * chroma
            sums[i][1] += g * chroma
            sums[i][2] += b * chroma
        }
        val best = weight.indices.maxBy { weight[it] }
        val total = weight[best]
        if (total <= pixels.size * 0.01f) return null
        return Color((sums[best][0] / total).coerceIn(0f, 1f), (sums[best][1] / total).coerceIn(0f, 1f), (sums[best][2] / total).coerceIn(0f, 1f))
    }

    /** Dunkelt [color] so weit ab, dass Schrift in jeder der Farben [texts] darauf lesbar bleibt (WCAG AA). */
    fun behind(color: Color, texts: List<Color>, contrast: Float = 4.6f): Color {
        val limit = (texts.minOf { it.luminance() } + 0.05f) / contrast - 0.05f
        if (color.luminance() <= limit) return color
        var low = 0f
        var high = 1f
        repeat(12) {
            val mid = (low + high) / 2
            if (color.scaled(mid).luminance() <= limit) low = mid else high = mid
        }
        return color.scaled(low)
    }

    private fun Color.scaled(f: Float) = Color(red * f, green * f, blue * f)
}

/** Hintergrundton passend zum Cover, weich überblendet. Erst beim Zeichnen lesen, dann setzt sich nichts neu zusammen. */
@Composable
fun rememberCoverTint(vm: MainViewModel, url: String?): State<Color> {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var tint by remember { mutableStateOf(scheme.primaryContainer) }
    LaunchedEffect(vm, url) {
        val texts = listOf(scheme.onSurface, scheme.onSurfaceVariant, scheme.primary, scheme.tertiary, scheme.error)
        tint = url?.let { coverColor(context, vm.imageLoader, it) }?.let { CoverColors.behind(it, texts) } ?: scheme.primaryContainer
    }
    return animateColorAsState(tint, tween(600), label = "Coverfarbe")
}

private suspend fun coverColor(context: Context, loader: ImageLoader, url: String): Color? {
    val request = ImageRequest.Builder(context).data(url).size(CoverColors.SAMPLE_PX).allowHardware(false).build()
    val bitmap = ((loader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return null
    return withContext(Dispatchers.Default) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        CoverColors.pick(pixels)
    }
}
