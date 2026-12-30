package dev.vexa.vpn.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

@Stable
class GlassChromeBackdrops(val wall: LayerBackdrop, val page: LayerBackdrop, val combined: Backdrop)

@Composable
fun rememberGlassChrome(): GlassChromeBackdrops {
    val wall = rememberLayerBackdrop()
    val page = rememberLayerBackdrop()
    val combined = rememberCombinedBackdrop(wall, page)
    return remember(wall, page, combined) { GlassChromeBackdrops(wall, page, combined) }
}

@Composable
fun GlassWallpaperLayer(backdrop: LayerBackdrop, modifier: Modifier = Modifier) {
    val c = Glass.colors
    Box(
        modifier
            .fillMaxSize()
            .layerBackdrop(backdrop)
            .drawBehind { drawGlassWallpaper(c.wallpaper, c.dark) },
    )
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun GlassTopEdge(backdrop: Backdrop, modifier: Modifier = Modifier) {
    val c = Glass.colors
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    if (top <= 0.dp) return
    // Minimal UI: flat page-colour band, no backdrop blur / fade gradient.
    Box(
        modifier
            .fillMaxWidth()
            .height(top)
            .drawBehind { drawRect(GlassPalette.wallpaperTop(c.wallpaper, c.dark)) },
    )
}
