package org.siloserver.silo.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import org.siloserver.silo.common.cards.LocalEpisodeSpoilerPrefs
import org.siloserver.silo.common.ui.components.ThumbhashImage
import org.siloserver.silo.model.section.SectionItem

/**
 * Lightweight page-level Skyline backdrop for Android TV: solid app background
 * with instant corner-anchored artwork (capped at 720px decode) faded into the
 * background by two simple linear gradient scrims, or a framed cover (capped at
 * 480px decode) without heavy shaders, dither bitmaps, glow blur, or shadows.
 *
 * Driven by whichever row card holds focus — pass that item's marquee
 * [content]; when null the page renders flat on the app background.
 */
@Composable
fun TvRootHeroBackdrop(
    content: TvMarqueeContent?,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") emptyWashColor: Color? = null,
    @Suppress("UNUSED_PARAMETER") animateTransition: Boolean = true,
) {
    val background = MaterialTheme.colorScheme.background

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(background),
    ) {
        val url = content?.heroBackdropUrl
        val coverAspect = content?.coverAspect
        if (url != null) {
            if (coverAspect == null) {
                CornerAnchoredArt(
                    url = url,
                    thumbhash = content.heroBackdropThumbhash,
                    background = background,
                )
            } else {
                FramedCover(
                    url = url,
                    thumbhash = content.heroBackdropThumbhash,
                    aspect = coverAspect,
                )
            }
        }
    }
}

/**
 * A cover standing in for a missing backdrop, drawn whole and sharp at a size
 * its artwork can carry (tvOS `coverImage`): top-right, between the top menu
 * and the rows.
 */
@Composable
private fun FramedCover(url: String, thumbhash: String?, aspect: Float) {
    val shape = RoundedCornerShape(CoverCornerRadius)
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
        ThumbhashImage(
            url = url,
            thumbhash = thumbhash,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            decodeSizePx = FramedCoverDecodeSizePx,
            crossfadeMillis = 0,
            modifier = Modifier
                .padding(top = CoverTopInset, end = CoverTrailingInset)
                .size(width = TvHeroCoverHeight * aspect, height = TvHeroCoverHeight)
                .clip(shape),
        )
    }
}

/**
 * Crisp art block pinned to the top-end corner, faded toward the leading edge
 * and bottom into [background] using two lightweight linear gradient scrims.
 */
@Composable
private fun CornerAnchoredArt(
    url: String?,
    thumbhash: String?,
    background: Color,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val horizontalScrim = remember(background, isRtl) {
        if (isRtl) {
            Brush.horizontalGradient(
                0.0f to Color.Transparent,
                (1f - ArtOpaqueFromX) to Color.Transparent,
                1.0f to background,
            )
        } else {
            Brush.horizontalGradient(
                0.0f to background,
                ArtOpaqueFromX to Color.Transparent,
                1.0f to Color.Transparent,
            )
        }
    }
    val verticalScrim = remember(background) {
        Brush.verticalGradient(
            0.0f to Color.Transparent,
            ArtFadesFromY to Color.Transparent,
            1.0f to background,
        )
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopEnd,
    ) {
        val artWidth = maxWidth * ArtWidthFraction
        val artHeight = maxHeight * ArtHeightFraction

        Box(modifier = Modifier.size(artWidth, artHeight)) {
            ThumbhashImage(
                url = url,
                thumbhash = thumbhash,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                transparent = true,
                decodeSizePx = HeroBackdropDecodeSizePx,
                crossfadeMillis = 0,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(horizontalScrim),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(verticalScrim),
            )
        }
    }
}

/**
 * Backward-compatible entry point for surfaces that still drive the backdrop
 * from a raw [SectionItem] (the library Browse landing, Sweep 3). Adapts the
 * item into the Skyline [TvMarqueeContent] payload and renders the corner-
 * anchored treatment.
 */
@Composable
fun TvRootHeroBackdrop(
    item: SectionItem?,
    modifier: Modifier = Modifier,
) {
    val spoilers = LocalEpisodeSpoilerPrefs.current
    // Keyed on the whole item: a watch-state change re-decides spoiler hiding.
    val content = remember(item, spoilers) {
        item?.let { TvMarqueeContent.from(it, rowTitle = "", spoilers = spoilers) }
    }
    TvRootHeroBackdrop(content = content, modifier = modifier)
}

private const val ArtWidthFraction = 0.64f
private const val ArtHeightFraction = 0.70f
private const val HeroBackdropDecodeSizePx = 720
private const val FramedCoverDecodeSizePx = 480

/**
 * A framed cover's height and insets: tvOS's 380 / 170 / 150 pt on the
 * 960 × 540 dp canvas, between the top menu and the row band.
 */
internal val TvHeroCoverHeight = 190.dp
private val CoverTopInset = 85.dp
private val CoverTrailingInset = 75.dp
private val CoverCornerRadius = 7.dp

/** The art turns fully opaque this far across its box from the leading edge. */
private const val ArtOpaqueFromX = 0.68f

/** The art starts fading out this far down its box. */
private const val ArtFadesFromY = 0.58f
