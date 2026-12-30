@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.vexa.vpn.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vexa.vpn.platform.secureRandomToken
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.*
import dev.vexa.vpn.ui.platform.LocalPlatform
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private const val POLICY_URL = "https://github.com/mosi-g/Vexa/blob/HEAD/PRIVACY.md"

@Composable
fun PrivacyPage(
    settings: dev.vexa.vpn.domain.model.AppSettings,
    onUpdate: ((dev.vexa.vpn.domain.model.AppSettings) -> dev.vexa.vpn.domain.model.AppSettings) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier,
) {
    val platform = LocalPlatform.current

    SettingsPageScaffold(
        title = stringResource(Res.string.privacy_title),
        subtitle = stringResource(Res.string.privacy_subtitle),
        contentPadding = contentPadding,
        modifier = modifier,
        art = SettingsArts.Privacy,
    ) {
        Surface(
            shape = MaterialTheme.shapes.largeIncreased,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(
                    painterResource(Res.drawable.ic_policy),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    stringResource(Res.string.privacy_headline),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Every privacy switch that exists in the app, grouped.
        // Each writes the same AppSettings field as its dedicated
        // page (see PrivacyToggles), so the two never disagree.
        Text(
            stringResource(Res.string.privacy_group_protection),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.kill_switch),
                summary = stringResource(Res.string.kill_switch_sum),
                checked = settings.killSwitch,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.killSwitch(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.screenshot_block_title),
                summary = stringResource(Res.string.screenshot_block_sum),
                checked = settings.blockScreenshots,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.blockScreenshots(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.screenshot_block_whole_app_title),
                summary = stringResource(Res.string.screenshot_block_whole_app_sum),
                checked = settings.blockScreenshotsWholeApp,
                enabled = settings.blockScreenshots,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.blockScreenshotsWholeApp(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.glass_proxy_auth_title),
                summary = stringResource(Res.string.glass_proxy_auth_sum),
                checked = settings.localProxyAuth,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.localProxyAuth(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_proxy_sharing_enabled),
                summary = stringResource(Res.string.summary_pref_proxy_sharing_enabled),
                checked = settings.proxySharing,
                onCheckedChange = { v ->
                    onUpdate { PrivacyToggles.proxySharing(it, v) { secureRandomToken(PrivacyToggles.LAN_PASSWORD_LENGTH) } }
                },
            )
            if (settings.proxySharing) LanShareWarning()
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_lan_auth),
                summary = stringResource(Res.string.summary_pref_lan_auth),
                checked = settings.lanShareAuth,
                enabled = settings.proxySharing,
                onCheckedChange = { v ->
                    onUpdate { PrivacyToggles.lanShareAuth(it, v) { secureRandomToken(PrivacyToggles.LAN_PASSWORD_LENGTH) } }
                },
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(Res.string.privacy_group_network),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_ipv6_enabled),
                summary = stringResource(Res.string.summary_pref_ipv6_enabled),
                checked = settings.enableIpv6,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.enableIpv6(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_local_dns_enabled),
                summary = stringResource(Res.string.summary_pref_local_dns_enabled),
                checked = settings.localDnsEnabled,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.localDns(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_singbox_strict_route),
                summary = stringResource(Res.string.summary_singbox_strict_route),
                checked = settings.singBoxStrictRoute,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.strictRoute(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.glass_net_change_title),
                summary = stringResource(Res.string.glass_net_change_sum),
                checked = settings.reconnectOnNetworkChange,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.reconnectOnNetworkChange(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.routing_block_ads),
                summary = stringResource(Res.string.routing_block_ads_desc),
                checked = settings.blockAds,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.blockAds(it, v) } },
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(Res.string.privacy_group_tracking),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            SettingsSwitchRow(
                title = stringResource(Res.string.auto_geolocation_title),
                summary = stringResource(Res.string.auto_geolocation_sum),
                checked = settings.autoGeolocation,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.autoGeolocation(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.glass_detect_location_title),
                summary = stringResource(Res.string.glass_detect_location_sum),
                checked = settings.detectServerLocation,
                enabled = settings.autoGeolocation,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.detectServerLocation(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_auto_update_subs),
                summary = stringResource(Res.string.settings_auto_update_subs_sub),
                checked = settings.autoUpdateSubscriptions,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.autoUpdateSubscriptions(it, v) } },
            )
            SettingsSwitchRow(
                title = stringResource(Res.string.title_pref_is_booted),
                summary = stringResource(Res.string.summary_pref_is_booted),
                checked = settings.autoConnectOnBoot,
                onCheckedChange = { v -> onUpdate { PrivacyToggles.autoConnectOnBoot(it, v) } },
            )
        }

        val integrity = platform.integrityWarning
        if (integrity != dev.vexa.vpn.ui.platform.IntegrityWarning.None) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = MaterialTheme.shapes.largeIncreased,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(Res.string.integrity_warning_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (integrity == dev.vexa.vpn.ui.platform.IntegrityWarning.Rooted ||
                        integrity == dev.vexa.vpn.ui.platform.IntegrityWarning.RootedAndSignatureMismatch
                    ) {
                        Text(
                            stringResource(Res.string.integrity_rooted_body),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (integrity == dev.vexa.vpn.ui.platform.IntegrityWarning.SignatureMismatch ||
                        integrity == dev.vexa.vpn.ui.platform.IntegrityWarning.RootedAndSignatureMismatch
                    ) {
                        Text(
                            stringResource(Res.string.integrity_signature_body),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Section(
                stringResource(Res.string.privacy_client_title),
                stringResource(Res.string.privacy_client_body),
            )
            Section(
                stringResource(Res.string.privacy_device_title),
                stringResource(Res.string.privacy_device_body),
            )
            Section(
                stringResource(Res.string.privacy_nocollect_title),
                stringResource(Res.string.privacy_nocollect_body),
            )
            Section(
                stringResource(Res.string.privacy_third_title),
                stringResource(Res.string.privacy_third_body),
            )
            Section(
                stringResource(Res.string.privacy_perm_title),
                stringResource(Res.string.privacy_perm_body),
            )
            Section(
                stringResource(Res.string.privacy_deviceid_title),
                stringResource(Res.string.privacy_deviceid_body),
            )
            Section(
                stringResource(Res.string.privacy_limits_title),
                stringResource(Res.string.privacy_limits_body),
            )
        }

        Spacer(Modifier.height(14.dp))

        Surface(
            shape = MaterialTheme.shapes.largeIncreased,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clickable { platform.openUri(POLICY_URL) },
        ) {
            Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(Res.drawable.ic_description), contentDescription = null)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(Res.string.privacy_read_full),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(Res.string.privacy_read_full_sub),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Icon(painterResource(Res.drawable.ic_chevron_right), contentDescription = null)
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Section(title: String, body: String) {
    Surface(
        shape = MaterialTheme.shapes.largeIncreased,
        color = dev.vexa.vpn.ui.glass.glassSurface(MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
