package org.siloserver.silo.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import org.siloserver.silo.model.section.SectionItem

/**
 * Shared "ambient backdrop accent" published by the focused hero on Home and
 * consumed by [TvRootHeroBackdrop].
 *
 * On TV Lite builds, [rememberAmbientBackdropTintState] returns a lightweight
 * state without launching per-focus software bitmap decodes or pixel averaging.
 */
@Stable
class AmbientBackdropTintState internal constructor(
    initialAccent: Color? = null,
) {
    private val _accent = mutableStateOf(initialAccent)
    val accent: Color? get() = _accent.value

    private val _currentItem = mutableStateOf<SectionItem?>(null)
    val currentItem: SectionItem? get() = _currentItem.value

    internal val pendingItem: MutableState<SectionItem?> = mutableStateOf(null)

    /** The EFFECTIVE backdrop URL the tint tracks. */
    internal val pendingUrl: MutableState<String?> = mutableStateOf(null)

    /**
     * Publish the focused [item] plus the EFFECTIVE backdrop [url].
     */
    fun set(item: SectionItem?, url: String? = null) {
        _currentItem.value = item
        pendingItem.value = item
        pendingUrl.value = url ?: item?.let { it.backdropUrl ?: it.posterUrl }
    }

    internal fun acceptAccent(url: String?, accent: Color?) {
        if (pendingUrl.value == url) {
            _accent.value = accent
        }
    }

    companion object {
        val Empty: AmbientBackdropTintState = AmbientBackdropTintState()
    }
}

/**
 * Composition-scope publisher for the ambient backdrop tint. Default value is
 * [AmbientBackdropTintState.Empty] so consumers don't crash outside Home.
 */
val LocalAmbientBackdropTint = compositionLocalOf { AmbientBackdropTintState.Empty }

/**
 * Creates a lightweight remembered [AmbientBackdropTintState] without running
 * software bitmap decodes or per-pixel accent extraction on focus changes.
 */
@Composable
fun rememberAmbientBackdropTintState(): AmbientBackdropTintState = remember {
    AmbientBackdropTintState()
}
