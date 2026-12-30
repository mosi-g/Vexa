package dev.vexa.vpn.core.store

import dev.vexa.vpn.platform.DohLogic

/**
 * Core-download view of the shared DoH logic ([DohLogic] in shared
 * commonMain, where subscription/account config fetches use it
 * too). Kept as a delegate so the downloader and its tests keep
 * their existing names.
 */
object DohDownloadLogic {

    val PROVIDERS: List<DohLogic.Provider> get() = DohLogic.PROVIDERS

    fun isAllowedDownloadHost(host: String): Boolean =
        DohLogic.isAllowedDownloadHost(host)

    fun orderProviders(lastGood: String?): List<DohLogic.Provider> =
        DohLogic.orderProviders(lastGood)

    fun dohQueryPath(provider: DohLogic.Provider, host: String): String =
        DohLogic.dohQueryPath(provider, host)

    fun parseDohAnswers(json: String): List<String> =
        DohLogic.parseDohAnswers(json)

    fun isPlausiblePublicIpv4(ip: String): Boolean =
        DohLogic.isPlausiblePublicIpv4(ip)
}
