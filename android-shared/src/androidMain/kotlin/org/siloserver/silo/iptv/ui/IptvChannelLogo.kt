package org.siloserver.silo.iptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade

/**
 * Memory-safe, downsampled channel logo tile for scrolling lists and EPG rows.
 *
 * Explicitly constrains Coil decode dimensions to [decodeSizePx], enables
 * RGB_565 for opaque logos, and disables crossfade animations so 2000x2000
 * provider PNGs never cause GC stalls or frame drops on 32-bit Android TV
 * boxes or phones.
 */
@Composable
fun IptvChannelLogoTile(
    channelKey: String,
    channelName: String,
    logoUrl: String?,
    showLogo: Boolean,
    tileSize: Dp,
    cornerRadius: Dp,
    decodeSizePx: Int = 72,
    fallbackFontSize: TextUnit = 9.sp,
    modifier: Modifier = Modifier,
) {
    val tint = remember(channelKey) { IptvDesignTokens.channelTint(channelKey) }
    val monogram = remember(channelName) { channelName.take(3).uppercase() }

    Box(
        modifier = modifier
            .size(tileSize)
            .clip(RoundedCornerShape(cornerRadius))
            .background(tint),
        contentAlignment = Alignment.Center,
    ) {
        if (showLogo && !logoUrl.isNullOrBlank()) {
            val context = LocalContext.current
            val request = remember(logoUrl, decodeSizePx) {
                ImageRequest.Builder(context)
                    .data(logoUrl)
                    .size(decodeSizePx, decodeSizePx)
                    .allowRgb565(true)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(tileSize - 4.dp)
                    .padding(1.dp),
            )
        } else {
            BasicText(
                text = monogram,
                style = TextStyle(
                    color = Color.White,
                    fontSize = fallbackFontSize,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
    }
}
