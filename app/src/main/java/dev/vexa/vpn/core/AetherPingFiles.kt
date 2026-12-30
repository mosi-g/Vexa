package dev.vexa.vpn.core

import java.io.File

/**
 * File naming for short-lived Aether ping/fetch carriers.
 *
 * Aether derives its MASQUE identity file from the config file
 * name: config `aether.toml` keeps identity `aether-masque.toml`
 * beside it, config `aether-<port>.toml` looks for
 * `aether-<port>-masque.toml`. The ping carrier copied the live
 * tunnel's saved state (filesDir/aether, identity included)
 * into `cache/aether-ping/` under the original names but ran with
 * config `aether-<port>.toml`, so Aether never found the copied
 * identity and provisioned a brand-new MASQUE identity on every
 * ping (on-phone log, v27). The copy must land under the name
 * Aether expects beside the ping config.
 *
 * The ping carrier only ever writes inside its cache directory;
 * the live tunnel's `filesDir/aether` is read, never written.
 */
object AetherPingFiles {

    /** Identity file name Aether expects beside [configName]. */
    fun identityNameFor(configName: String): String =
        configName.removeSuffix(".toml") + "-masque.toml"

    fun isIdentityName(name: String): Boolean = name.endsWith("-masque.toml")

    fun isPingConfigName(name: String): Boolean =
        name.startsWith("aether-") && name.endsWith(".toml") && !isIdentityName(name)

    /**
     * Prepare [configDir] for a ping carrier on [port]: copy the
     * saved state from [savedDir] in, place the MASQUE identity
     * under the name Aether expects beside `aether-<port>.toml`,
     * and sweep stale ping configs. Returns the config file.
     *
     * Identity source, in order: the live tunnel's saved
     * `aether-masque.toml`; else the newest identity a previous
     * ping carrier provisioned in [configDir] (reused instead of
     * provisioning again); else none — Aether provisions one
     * beside the config and the next ping reuses it.
     */
    fun prepare(configDir: File, savedDir: File, port: Int, nowMs: Long): File {
        configDir.mkdirs()
        val configFile = File(configDir, "aether-$port.toml")
        val identityFile = File(configDir, identityNameFor(configFile.name))
        savedDir.listFiles()?.filter { it.isFile }?.forEach { saved ->
            // The saved identity is copied below under its ping
            // name; copying it under the live name too would just
            // leave a stale duplicate Aether never reads.
            if (saved.name == identityNameFor("aether.toml")) return@forEach
            runCatching { saved.copyTo(File(configDir, saved.name), overwrite = true) }
        }
        File(savedDir, "aether.toml").takeIf { it.isFile }?.let { saved ->
            runCatching { saved.copyTo(configFile, overwrite = true) }
        }
        val savedIdentity = File(savedDir, identityNameFor("aether.toml"))
        val identitySource = when {
            savedIdentity.isFile -> savedIdentity
            else -> configDir.listFiles()
                ?.filter { it.isFile && isIdentityName(it.name) && it != identityFile }
                ?.maxByOrNull { it.lastModified() }
        }
        if (identitySource != null) {
            runCatching {
                identitySource.copyTo(identityFile, overwrite = true)
                identityFile.setReadable(false, false)
                identityFile.setReadable(true, true)
                identityFile.setWritable(false, false)
                identityFile.setWritable(true, true)
            }
        }
        sweepStale(configDir, keep = setOf(configFile.name, identityFile.name), nowMs = nowMs)
        return configFile
    }

    /**
     * Delete ping configs older than an hour and identities older
     * than a week (the newest identity always stays, so a
     * provisioned identity survives for reuse). Files in [keep]
     * and anything not matching the ping naming are untouched, so
     * a concurrently running carrier is not disturbed.
     */
    fun sweepStale(configDir: File, keep: Set<String>, nowMs: Long) {
        val files = configDir.listFiles()?.filter { it.isFile }.orEmpty()
        val newestIdentity = files.filter { isIdentityName(it.name) }
            .maxByOrNull { it.lastModified() }?.name
        files.forEach { file ->
            if (file.name in keep) return@forEach
            val ageMs = nowMs - file.lastModified()
            val stale = when {
                isPingConfigName(file.name) -> ageMs > CONFIG_MAX_AGE_MS
                isIdentityName(file.name) ->
                    file.name != newestIdentity && ageMs > IDENTITY_MAX_AGE_MS
                else -> false
            }
            if (stale) runCatching { file.delete() }
        }
    }

    private const val CONFIG_MAX_AGE_MS = 60L * 60 * 1000
    private const val IDENTITY_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
}
