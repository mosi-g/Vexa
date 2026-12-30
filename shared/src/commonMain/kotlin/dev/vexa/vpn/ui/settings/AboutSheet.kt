@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.vexa.vpn.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vexa.vpn.platform.AppInfo
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.ui.glass.Glass
import dev.vexa.vpn.ui.glass.GlassType
import dev.vexa.vpn.ui.glass.glassCell
import dev.vexa.vpn.ui.platform.LocalPlatform
import org.jetbrains.compose.resources.stringResource

private const val VEXA_URL = "https://github.com/mosi-g/Vexa"
private const val BASE_URL = "https://github.com/CluvexStudio/ZedSecure"

@Composable
internal fun AboutPage(contentPadding: PaddingValues, modifier: Modifier) {
    val platform = LocalPlatform.current
    SettingsPageScaffold(
        title = stringResource(Res.string.settings_about),
        art = SettingsArts.About,
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        AboutHero()
        SettingsGroup {
            SettingsMenuRow(
                title = "Vexa on GitHub",
                subtitle = "github.com/mosi-g/Vexa",
                art = SettingsArts.GitHub,
            ) { platform.openUri(VEXA_URL) }
            SettingsMenuRow(
                title = "Base app: ZedSecure on GitHub",
                subtitle = "github.com/CluvexStudio/ZedSecure",
                art = SettingsArts.GitHub,
            ) { platform.openUri(BASE_URL) }
        }
    }
}

@Composable
private fun AboutHero() {
    val name = stringResource(Res.string.app_name)
    val version = stringResource(Res.string.about_version, AppInfo.versionName)
    GlassHero(name, version)
}

@Composable
private fun GlassHero(name: String, version: String) {
    val c = Glass.colors
    val tile = RoundedCornerShape(26.dp)
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .glassCell(c, RoundedCornerShape(26.dp))
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(96.dp)
                .clip(tile)
                .background(c.fill2),
            contentAlignment = Alignment.Center,
        ) {
            dev.vexa.vpn.ui.glass.GlassVMark(Modifier.size(58.dp))
        }
        Box(Modifier.size(6.dp))
        Text(name, style = GlassType.title2().copy(fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold), color = c.label)
        Text(version, style = GlassType.headline(), color = c.label2)
    }
}

@Composable
private fun AboutFootnote(text: String) {
    val color = Glass.colors.label3
    val style = GlassType.footnote()
    Text(
        text,
        style = style,
        color = color,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
    )
}
