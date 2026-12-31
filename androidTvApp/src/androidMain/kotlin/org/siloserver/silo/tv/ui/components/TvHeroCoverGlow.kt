package org.siloserver.silo.tv.ui.components

import androidx.compose.ui.Modifier

/**
 * Zero-cost no-op on TV Lite builds: skips the software bitmap decode and
 * multi-pass CPU Gaussian blur behind framed hero covers.
 */
internal fun Modifier.coverGlow(
    @Suppress("UNUSED_PARAMETER") url: String,
    @Suppress("UNUSED_PARAMETER") aspect: Float,
): Modifier = this
