package dev.vexa.vpn.domain.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

object SettingsBackup {
    private const val MARK = "vexaModularSettings"

    /** Legacy settings-backup mark; old backups stay readable. */
    private const val LEGACY_MARK = "zedsecureSettings"
    private const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        prettyPrint = true
    }

    fun export(settings: AppSettings): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put(MARK, VERSION)
            // Device-bound AI keys and proxy passwords are
            // written portable-sealed (see AppBackup.export);
            // read() opens them on restore.
            put(
                "settings",
                json.encodeToJsonElement(
                    AppSettings.serializer(),
                    settings.portableProxySecrets(),
                ),
            )
        },
    )

    fun read(text: String): AppSettings? = runCatching {
        val root = json.parseToJsonElement(text).jsonObject
        val body = root["settings"]
            ?.takeIf { root.containsKey(MARK) || root.containsKey(LEGACY_MARK) }
            ?: return null
        json.decodeFromJsonElement(AppSettings.serializer(), body)
            .let { it.openedProxySecrets() }
    }.getOrNull()
}
