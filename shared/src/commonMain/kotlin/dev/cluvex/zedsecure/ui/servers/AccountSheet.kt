@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.cluvex.zedsecure.ui.servers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.cluvex.zedsecure.ui.platform.appVerticalScroll
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Shared scaffold for the account sheets (Geph / Amnezia),
 * mirroring WhiteDnsSheet: the Glass modal sheet. [title] is
 * drawn by the scaffold.
 */
@Composable
internal fun AccountSheet(
    title: StringResource,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val gc = dev.cluvex.zedsecure.ui.glass.Glass.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            SheetValue.Hidden,
            setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp),
        containerColor = gc.sheet,
        scrimColor = gc.dim,
        // No border/rim modifier here: ModalBottomSheet's modifier
        // spans the whole window (scrim included), so a rim border
        // draws a stray line across the screen instead of around
        // the sheet.
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 8.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 5.dp)
                    .clip(dev.cluvex.zedsecure.ui.glass.GlassShapes.capsule)
                    .background(
                        Brush.horizontalGradient(listOf(gc.neonTeal, gc.neonViolet)),
                    ),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .appVerticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            dev.cluvex.zedsecure.ui.platform.SecureWindow()
            Text(
                stringResource(title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = gc.label,
            )
            content()
        }
    }
}
