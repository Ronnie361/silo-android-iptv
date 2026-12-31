package org.siloserver.silo.tv.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.CardScale
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow

/**
 * Signature focus grammar for non-Card focusables (rail items, chips, pills,
 * action rows): instant crisp focused border outline without spring scale or
 * shadow elevation overhead.
 *
 * Every focusable surface in the TV UI uses either this modifier or
 * [siloCardDefaults] (for Cards) — pick the right one for the surface
 * type, not both.
 */
fun Modifier.siloFocus(
    interactionSource: MutableInteractionSource,
    shape: Shape = RoundedCornerShape(6.dp),
    @Suppress("UNUSED_PARAMETER") focusedScale: Float = 1.06f,
    borderColor: Color = AccentLavender,
    borderWidth: androidx.compose.ui.unit.Dp = 2.dp,
): Modifier = composed {
    val focused by interactionSource.collectIsFocusedAsState()
    if (focused) {
        this.border(
            border = BorderStroke(
                width = borderWidth,
                color = borderColor,
            ),
            shape = shape,
        )
    } else {
        this
    }
}

/**
 * The white outline that marks a focused card, and the Series row's current
 * episode. Mirrors tvOS `TVCardOutline` and `TVCardOutlineButtonStyle`.
 */
object CardOutline {
    val width = 2.dp
    val color = Color.White.copy(alpha = 0.70f)
    /** A small lift; tvOS uses the same 5% on every card. */
    const val FocusedScale = 1.05f
    /** The focused card's drop shadow, in place of a light glow. */
    val shadowColor = Color.Black.copy(alpha = 0.45f)
    val shadowElevation = 12.dp
}

/** Disabled focus zoom on TV Lite builds so cards stay snappy with zero scale animation. */
@Composable
fun cardFocusedScale(
    @Suppress("UNUSED_PARAMETER") focusedScale: Float = CardOutline.FocusedScale,
): Float = 1f

/**
 * Signature Card focus behavior for TV Material3 [androidx.tv.material3.Card]s
 * (the poster/episode/cast cards): crisp [CardOutline] white outline with no
 * zoom animation or drop shadow glow for snappy low-end TV performance.
 *
 * Usage:
 * ```
 * val defaults = siloCardDefaults(cardShape)
 * Card(
 *     scale = defaults.scale,
 *     border = defaults.border,
 *     glow = defaults.glow,
 *     …
 * )
 * ```
 */
@OptIn(ExperimentalTvMaterial3Api::class)
data class SiloCardFocus(
    val scale: CardScale,
    val border: androidx.tv.material3.CardBorder,
    val glow: androidx.tv.material3.CardGlow,
    /** [scale]'s focused value, which CardScale keeps internal; at rest and pressed it is 1. */
    val focusedScale: Float = 1f,
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun siloCardDefaults(
    shape: Shape,
    focusedScale: Float = CardOutline.FocusedScale,
    /** Outlines the card at rest too, such as the item being viewed in its row. */
    outlined: Boolean = false,
): SiloCardFocus {
    val scale = cardFocusedScale(focusedScale)
    val outline = Border(
        border = BorderStroke(CardOutline.width, CardOutline.color),
        shape = shape,
    )
    return SiloCardFocus(
        scale = CardDefaults.scale(focusedScale = scale),
        focusedScale = scale,
        border = if (outlined) {
            CardDefaults.border(border = outline, focusedBorder = outline)
        } else {
            CardDefaults.border(focusedBorder = outline)
        },
        glow = CardDefaults.glow(focusedGlow = Glow.None),
    )
}
