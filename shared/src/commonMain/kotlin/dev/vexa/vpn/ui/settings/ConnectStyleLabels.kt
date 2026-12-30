package dev.vexa.vpn.ui.settings

import dev.vexa.vpn.domain.model.ConnectButtonStyle
import dev.vexa.vpn.shared.resources.Res
import dev.vexa.vpn.shared.resources.connect_style_bar
import dev.vexa.vpn.shared.resources.connect_style_hero
import dev.vexa.vpn.shared.resources.connect_style_icon
import dev.vexa.vpn.shared.resources.connect_style_pill
import dev.vexa.vpn.shared.resources.connect_style_ring
import dev.vexa.vpn.shared.resources.connect_style_switch
import org.jetbrains.compose.resources.StringResource

fun ConnectButtonStyle.labelRes(): StringResource = when (this) {
    ConnectButtonStyle.Pill -> Res.string.connect_style_pill
    ConnectButtonStyle.Hero -> Res.string.connect_style_hero
    ConnectButtonStyle.Ring -> Res.string.connect_style_ring
    ConnectButtonStyle.Bar -> Res.string.connect_style_bar
    ConnectButtonStyle.Icon -> Res.string.connect_style_icon
    ConnectButtonStyle.Switch -> Res.string.connect_style_switch
}
