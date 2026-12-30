package dev.vexa.vpn.ui.cores

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.cores_missing_body
import dev.vexa.vpn.shared.resources.cores_missing_title
import dev.vexa.vpn.shared.resources.cores_open
import dev.vexa.vpn.ui.glass.Glass
import dev.vexa.vpn.ui.glass.GlassType
import org.jetbrains.compose.resources.stringResource

/**
 * Home/connect warning shown when the active profile's core is not
 * installed. Message only: the fail-closed gate that blocks traffic
 * lives with the store, not here. Renders nothing when no store is
 * provided or nothing is missing.
 */
@Composable
fun MissingCoreBanner(
    modifier: Modifier = Modifier,
    onOpenCores: (() -> Unit)? = null,
    store: CoreStoreUi? = LocalCoreStoreUi.current,
) {
    val missing by (store?.missingActiveCore?.collectAsState()
        ?: return)
    val core = missing ?: return
    val c = Glass.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.cell)
            .border(1.dp, c.red, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(Res.string.cores_missing_title), style = GlassType.headline(), color = c.red)
        Text(
            stringResource(Res.string.cores_missing_body, core.name),
            style = GlassType.subhead(),
            color = c.label2,
        )
        if (onOpenCores != null) {
            Button(onClick = onOpenCores, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(Res.string.cores_open))
            }
        }
    }
}
