package org.siloserver.silo.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Per-screen Aurora backdrop variant configuration. Kept for API compatibility
 * across first-run and profile screens.
 */
data class TvAuroraVariant(
    val rotationDegrees: Float,
    val centerY: Float,
    val intensity: Float,
    val ribbonIntensity: Float = 1f,
) {
    companion object {
        val Welcome = TvAuroraVariant(-12f, 0.24f, 0.92f)
        val Server = TvAuroraVariant(-9f, 0.32f, 0.62f)
        val SignIn = TvAuroraVariant(-14f, 0.22f, 0.90f)
        val Profile = TvAuroraVariant(-10f, 0.27f, 0.66f, ribbonIntensity = 0f)
    }
}

enum class TvAuroraScrim { Left, Soft, None }

private val NightTop = Color(0xFF1C1329)
private val NightBottom = Color(0xFF070509)

private val NightGradient = Brush.verticalGradient(listOf(NightTop, NightBottom))
private val LeftScrimBrush = Brush.horizontalGradient(
    0.0f to NightBottom.copy(alpha = 0.85f),
    0.72f to Color.Transparent,
)
private val SoftScrimColor = NightBottom.copy(alpha = 0.30f)

/**
 * Lightweight Aurora backdrop for low-powered Android TV boxes: a single
 * 2-stop vertical gradient plus an optional lightweight scrim, with no additive
 * radial glows, starfield circles, radial vignette, or tiled noise bitmap.
 */
@Composable
fun TvAuroraBackdrop(
    @Suppress("UNUSED_PARAMETER") variant: TvAuroraVariant = TvAuroraVariant.SignIn,
    scrim: TvAuroraScrim = TvAuroraScrim.Soft,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize().background(NightGradient)) {
        when (scrim) {
            TvAuroraScrim.Soft -> Box(
                Modifier.matchParentSize().background(SoftScrimColor),
            )
            TvAuroraScrim.Left -> Box(
                Modifier.matchParentSize().background(LeftScrimBrush),
            )
            TvAuroraScrim.None -> Unit
        }
    }
}
