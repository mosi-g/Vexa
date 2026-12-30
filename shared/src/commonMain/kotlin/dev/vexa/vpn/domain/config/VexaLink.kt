package dev.vexa.vpn.domain.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
object VexaLink {
    const val SCHEME = "vexa://"

    /** Legacy share-link scheme; accepted on import, never emitted. */
    const val LEGACY_SCHEME = "zedsecure://"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    @Serializable
    data class Payload(
        @SerialName("v") val version: Int = 1,
        @SerialName("n") val name: String = "",
        @SerialName("s") val source: ProfileSource,
        @SerialName("m") val members: List<String> = emptyList(),
    )

    fun isVexaLink(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.startsWith(SCHEME, ignoreCase = true) ||
            trimmed.startsWith(LEGACY_SCHEME, ignoreCase = true)
    }

    fun build(name: String, source: ProfileSource, members: List<String> = emptyList()): String? {
        // A share link leaves this device: IKEv2 secrets sealed with
        // the device key would be unreadable for the recipient, so
        // they are written in the portable legacy form and re-bound
        // on import (ConfigRepository.addIkev2).
        val portable = if (source is ProfileSource.Ikev2) {
            ProfileSource.Ikev2(source.settings.portableSecrets())
        } else {
            source
        }
        val payload = runCatching {
            json.encodeToString(Payload.serializer(), Payload(name = name, source = portable, members = members))
        }.getOrNull() ?: return null
        return SCHEME + Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode(payload.encodeToByteArray())
    }

    fun parse(uri: String): Payload? {
        val trimmed = uri.trim()
        if (!isVexaLink(trimmed)) return null
        val schemeLength =
            if (trimmed.startsWith(SCHEME, ignoreCase = true)) SCHEME.length
            else LEGACY_SCHEME.length
        val body = trimmed.substring(schemeLength).substringBefore('#').trimEnd('=')
        val text = runCatching {
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                .decode(body)
                .decodeToString()
        }.getOrNull() ?: return null
        return runCatching { json.decodeFromString(Payload.serializer(), text) }.getOrNull()
    }

    fun handles(source: ProfileSource): Boolean = when (source) {
        is ProfileSource.Psiphon,
        is ProfileSource.DnsTunnel,
        is ProfileSource.Tor,
        is ProfileSource.Lantern,
        is ProfileSource.Ssh,
        is ProfileSource.MasterDns,
        is ProfileSource.OpenConnect,
        is ProfileSource.Ikev2,
        is ProfileSource.ProxyChain,
        is ProfileSource.CrossChain,
        -> true

        is ProfileSource.Link,
        is ProfileSource.RawJson,

        is ProfileSource.AutoSelect,

        is ProfileSource.SingBox,
        is ProfileSource.SingBoxConfig,
        is ProfileSource.Aether,
        // Account credentials are never shareable.
        is ProfileSource.Geph,
        is ProfileSource.Firefox,
        -> false
    }
}
