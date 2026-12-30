package dev.vexa.vpn.data.config

import dev.vexa.vpn.domain.config.Subscription
import dev.vexa.vpn.domain.config.VpnProfile
import dev.vexa.vpn.domain.model.AppSettings
import dev.vexa.vpn.domain.model.openedProxySecrets
import dev.vexa.vpn.domain.model.portableProxySecrets
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

object AppBackup {
    private const val MARK = "vexaModularBackup"

    /** Legacy backup mark; old backups are still readable on import. */
    private const val LEGACY_MARK = "zedsecureBackup"
    private const val VERSION = 1

    class Contents(
        val settings: AppSettings?,
        val subscriptions: List<Subscription>,
        val profiles: List<VpnProfile>,
        val activeId: String?,
    )

    @Serializable
    private class Payload(
        @SerialName(MARK) val version: Int = 0,
        val settings: JsonElement? = null,
        val subscriptions: List<Subscription> = emptyList(),
        val profiles: List<VpnProfile> = emptyList(),
        val activeId: String? = null,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val settingsJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    fun export(
        settings: AppSettings,
        subscriptions: List<Subscription>,
        profiles: List<VpnProfile>,
        activeId: String?,
    ): String = buildString {
        // A backup file leaves this device, so device-bound at-rest
        // secrets (AI keys, IKEv2 fields) are
        // written in the portable legacy form; otherwise they could
        // never be opened after a restore on another device or a
        // reinstall. read() binds them to the restoring device.
        val portableSettings = settings.portableProxySecrets()
        val portableProfiles = profiles.map { it.portableSecrets() }
        append("{\"").append(MARK).append("\":").append(VERSION)
        append(",\"settings\":").append(settingsJson.encodeToString(AppSettings.serializer(), portableSettings))
        append(",\"subscriptions\":").append(json.encodeToString(ListSerializer(Subscription.serializer()), subscriptions))
        append(",\"profiles\":").append(json.encodeToString(ListSerializer(VpnProfile.serializer()), portableProfiles))
        if (activeId != null) append(",\"activeId\":").append(json.encodeToString(String.serializer(), activeId))
        append('}')
    }

    fun read(text: String): Contents? {
        if (!text.contains("\"$MARK\"") && !text.contains("\"$LEGACY_MARK\"")) return null
        // Backups from older builds may carry locked-config profiles;
        // that feature was removed, so drop those entries before
        // decoding instead of failing the whole restore.
        val cleaned = dropLockedProfiles(text)
        val normalized = cleaned.replace("\"$LEGACY_MARK\"", "\"$MARK\"")
        val payload = runCatching { json.decodeFromString(Payload.serializer(), normalized) }.getOrNull()
        if (payload != null) {
            if (payload.version <= 0) return null
            return Contents(settingsOf(payload.settings), payload.subscriptions, payload.profiles.map { it.migratedSecrets() }, payload.activeId)
        }
        return runCatching {
            val root = json.parseToJsonElement(normalized).jsonObject
            if (((root[MARK] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0) <= 0) return null
            Contents(
                settings = settingsOf(root["settings"]),
                subscriptions = itemsOf(root["subscriptions"], Subscription.serializer()),
                profiles = itemsOf(root["profiles"], VpnProfile.serializer()).map { it.migratedSecrets() },
                activeId = (root["activeId"] as? JsonPrimitive)?.contentOrNull,
            )
        }.getOrNull()
    }

    private fun dropLockedProfiles(text: String): String {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return text
        val profiles = root["profiles"] as? JsonArray ?: return text
        val kept = profiles.filter { entry ->
            val obj = entry as? JsonObject ?: return@filter true
            val type = ((obj["source"] as? JsonObject)?.get("type") as? JsonPrimitive)
                ?.contentOrNull
            val wasLocked = (obj["isLocked"] as? JsonPrimitive)?.contentOrNull == "true"
            type != "sealed" && !wasLocked
        }
        if (kept.size == profiles.size) return text
        return JsonObject(root + ("profiles" to JsonArray(kept))).toString()
    }

    private fun settingsOf(element: JsonElement?): AppSettings? = element?.let {
        runCatching { settingsJson.decodeFromJsonElement(AppSettings.serializer(), it) }.getOrNull()
            ?.let { settings -> settings.openedProxySecrets() }
    }

    private fun <T> itemsOf(element: JsonElement?, serializer: KSerializer<T>): List<T> =
        (element as? JsonArray).orEmpty().mapNotNull { runCatching { json.decodeFromJsonElement(serializer, it) }.getOrNull() }
}
