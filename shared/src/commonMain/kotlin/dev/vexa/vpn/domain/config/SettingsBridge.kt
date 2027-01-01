package dev.vexa.vpn.domain.config

import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.RoutingMode
import dev.vexa.vpn.domain.model.VpnBypassLan

fun AppSettings.toBuildOptions(
    geoAssetsAvailable: Boolean = false,

    geoCodes: GeoCodes? = null,

    ruleOutbounds: Map<String, ServerConfig> = emptyMap(),

    ruleGroups: Map<String, RuleGroup> = emptyMap(),

    carrier: Boolean = false,

    resolvedServerHosts: Map<String, List<String>> = emptyMap(),

    networkType: String? = null,

    /** Wi-Fi/hotspot addresses LAN sharing may bind; empty keeps
     *  sharing closed even when it is switched on. */
    lanListenAddresses: List<String> = emptyList(),
): XrayJsonBuilder.BuildOptions = XrayJsonBuilder.BuildOptions(
    singBox = singBoxTuning(),
    logLevel = logLevel.value,
    domainStrategy = domainStrategy.value,
    sniffing = sniffingEnabled,
    carrier = carrier,
    routeOnly = routeOnly,
    bypassLan = routingMode == RoutingMode.BypassLan || routingMode == RoutingMode.BypassLanAndIran,
    bypassIran = routingMode == RoutingMode.BypassIran || routingMode == RoutingMode.BypassLanAndIran,
    blockAds = blockAds,
    geoAssetsAvailable = geoAssetsAvailable,
    geoCodes = geoCodes,
    customProxyRules = customProxyRules.toRuleList(),
    customDirectRules = customDirectRules.toRuleList(),
    customBlockRules = customBlockRules.toRuleList(),

    rulesets = RoutingMigration.effectiveRulesets(this),
    networkType = networkType,
    ruleOutbounds = ruleOutbounds,
    ruleGroups = ruleGroups,
    ruleGroupTuning = autoSelectTuning(),
    // Sanitized: garbage / cleartext DoH values from the settings
    // fields (or a restored backup) fall back to known-good DoH
    // instead of reaching the generated config verbatim.
    remoteDns = DnsMtuValidation.sanitizeRemoteDns(remoteDns, "https://cloudflare-dns.com/dns-query"),
    directDns = DnsMtuValidation.sanitizeRemoteDns(directDns, "https://dns.google/dns-query"),
    muxEnabled = muxEnabled,
    muxConcurrency = muxConcurrency,
    fragmentEnabled = fragmentEnabled,
    fragmentPackets = fragmentPackets.value,
    fragmentLength = fragmentLength,
    fragmentInterval = fragmentInterval,
    fragmentMaxSplit = fragmentMaxSplit,
    lan = lanShare(lanListenAddresses),
    appendHttpProxy = appendHttpProxy,
    dnsHosts = dnsHosts,
    preferIpv6 = preferIpv6,
    muxXudpConcurrency = muxXudpConcurrency,
    muxXudpQuic = muxXudpQuic.value,
    localDns = localDnsEnabled,
    fakeDns = localDnsEnabled && fakeDnsEnabled,
    outboundDomainResolve = outboundDomainResolve.value,
    resolvedServerHosts = resolvedServerHosts,
    useSystemCa = useSystemCa,
    ipv6Enabled = enableIpv6,
)

val AppSettings.effectiveLanSocksPort: Int get() = LocalPorts.lanSocksPort(socksPort)

val AppSettings.effectiveLocalProxyPort: Int
    get() = LocalPorts.localProxyPort(localProxyPort).takeIf { it != effectiveLanSocksPort && it + 1 != effectiveLanSocksPort }
        ?: LocalPorts.XRAY_SOCKS

fun AppSettings.engineRemoteDns(): String =
    remoteDnsPrimary.trim()
        .takeIf { remoteDnsMode == "custom" && it.isNotEmpty() }
        ?.let { DnsMtuValidation.sanitizeRemoteDns(it, XrayJsonBuilder.ENGINE_REMOTE_DNS) }
        ?: XrayJsonBuilder.ENGINE_REMOTE_DNS

fun AppSettings.lanShare(
    listenAddresses: List<String> = emptyList(),
): XrayJsonBuilder.LanShare? =
    if (!proxySharing) null
    else XrayJsonBuilder.LanShare(
        port = effectiveLanSocksPort,
        username = socksUsername.trim(),
        password = socksPassword,
        udp = socksEnableUdp,
        auth = lanShareAuth,
        http = appendHttpProxy,
        listenAddresses = listenAddresses.filter { LanShareInterfaces.isBindable(it) }.distinct(),
    )

private fun String.toRuleList(): List<String> =
    split('\n', ',')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }

fun AppSettings.autoSelectTuning(): AutoSelectTuning = AutoSelectTuning(
    probeUrl = delayTestUrl,
    activeIntervalSec = autoSelectCheckSeconds,
    sweepIntervalMin = autoSelectSweepMinutes,
    switchMarginPercent = autoSelectSwitchMargin,
    retry = autoSelectRetry,
    excludedCountries = autoSelectExcludedCountries.toSet(),
)

fun AppSettings.singBoxTuning(): SingBoxTuning = SingBoxTuning(
    muxEnabled = singBoxMuxEnabled,
    muxProtocol = singBoxMuxProtocol.value,
    muxMaxConnections = singBoxMuxMaxConnections,
    muxPadding = singBoxMuxPadding,
    brutalEnabled = singBoxBrutalEnabled,
    brutalUpMbps = singBoxBrutalUpMbps,
    brutalDownMbps = singBoxBrutalDownMbps,
    tlsFragment = singBoxTlsFragment,
    tlsRecordFragment = singBoxTlsRecordFragment,
    utlsFingerprint = singBoxUtlsFingerprint,
    udpOverTcp = singBoxUdpOverTcp,
)

fun AppSettings.singBoxDeviceOptions(): SingBoxConfigs.DeviceOptions = SingBoxConfigs.DeviceOptions(
    stack = singBoxTunStack.value,
    strictRoute = singBoxStrictRoute,
    // Clamped: a restored/imported MTU outside the TUN range made
    // the sing-box TUN fail to come up at all.
    mtu = DnsMtuValidation.clampTunMtu(vpnMtu),
    storeCache = singBoxStoreCache,
    ntpServer = singBoxNtpServer.trim().takeIf { singBoxNtpEnabled } ?: "",
)
