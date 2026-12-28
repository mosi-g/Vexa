@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.cluvex.zedsecure.domain.config

import dev.cluvex.zedsecure.crypto.AtRestSecret
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Ikev2Profile(

    val server: String = "",

    val remoteId: String = "",

    val localId: String = "",

    val authType: Ikev2Auth = Ikev2Auth.EAP_MSCHAPV2,

    val username: String = "",

    val password: String = "",

    val psk: String = "",

    val caCertPem: String = "",

    val userCertAlias: String = "",

    val ikeProposal: String = "",

    val espProposal: String = "",

    val mtu: Int = 1280,

    val engine: Ikev2Engine = Ikev2Engine.SYSTEM,

    val userCertPem: String = "",

    val userKeyPem: String = "",
) {
    val onSingBox: Boolean get() = engine == Ikev2Engine.SING_BOX

    val effectiveRemoteId: String get() = remoteId.ifBlank { server }

    val effectiveAuth: Ikev2Auth
        get() = if (authType == Ikev2Auth.EAP_TLS) Ikev2Auth.CERTIFICATE else authType

    val isValid: Boolean
        get() = server.isNotBlank() && when (effectiveAuth) {
            Ikev2Auth.EAP_MSCHAPV2 -> username.isNotBlank() && password.isNotBlank()
            Ikev2Auth.CERTIFICATE ->
                if (onSingBox) userCertPem.isNotBlank() && userKeyPem.isNotBlank() else userCertAlias.isNotBlank()
            Ikev2Auth.EAP_TLS -> false
            Ikev2Auth.PSK -> psk.isNotBlank()
        }

    fun plainPassword(): String = openSecret(password)

    fun plainPsk(): String = openSecret(psk)

    fun plainUserKey(): String = openSecret(userKeyPem)

    /** Copy with legacy-sealed fields rewritten in device-bound form. */
    fun migratedSecrets(): Ikev2Profile = copy(
        password = AtRestSecret.migrated(password),
        psk = AtRestSecret.migrated(psk),
        userKeyPem = AtRestSecret.migrated(userKeyPem),
    )

    /** Copy with device-bound fields rewritten portable for export/share. */
    fun portableSecrets(): Ikev2Profile = copy(
        password = AtRestSecret.portable(password),
        psk = AtRestSecret.portable(psk),
        userKeyPem = AtRestSecret.portable(userKeyPem),
    )

    companion object {
        /** Legacy portable prefix; current seals use [AtRestSecret.PREFIX]. */
        const val SEALED_PREFIX = AtRestSecret.LEGACY_PREFIX

        fun sealPassword(plain: String): String = sealSecret(plain)

        fun sealPsk(plain: String): String = sealSecret(plain)

        fun sealUserKey(plain: String): String = sealSecret(plain)

        /**
         * Seal/open a secret for app-private storage (account session
         * tokens for Windscribe/Proton refresh), the same mechanism
         * profile passwords use. Sealing is device-bound where the
         * platform offers a held key (Android Keystore); see
         * [AtRestSecret] for the stored forms and legacy migration.
         * [openSecret] returns "" for a sealed value it cannot read,
         * and the input unchanged when it was never sealed.
         */
        fun sealSecret(plain: String): String = AtRestSecret.seal(plain)

        fun openSecret(stored: String): String = AtRestSecret.open(stored)
    }
}

@Serializable
enum class Ikev2Engine {
    @SerialName("system")
    SYSTEM,

    @SerialName("sing_box")
    SING_BOX,
}

@Serializable
enum class Ikev2Auth {
    @SerialName("eap_mschapv2")
    EAP_MSCHAPV2,

    @SerialName("certificate")
    CERTIFICATE,

    @SerialName("eap_tls")
    EAP_TLS,

    @SerialName("psk")
    PSK,
}
