package dev.vexa.vpn.domain.config

/**
 * Server-side SOCKS5 username/password negotiation for the
 * in-process bridges (Firefox, SSH, the Tor authenticated proxy).
 * These listeners are internal hops: they always demand the
 * session's [InternalSocketAuth] token (or a probe's fresh one),
 * never no-auth, whatever the user-facing proxy toggle says.
 * Pure logic here; the stream plumbing is the JVM helper of the
 * same name in `dev.vexa.vpn.core`.
 */
object Socks5ServerAuth {
    const val METHOD_NO_AUTH = 0x00
    const val METHOD_USER_PASS = 0x02
    const val METHOD_NONE_ACCEPTABLE = 0xFF

    /**
     * The method to select from the client's offered [methods].
     * Only username/password is ever acceptable; a client that
     * does not offer it is refused, never downgraded to no-auth.
     */
    fun selectMethod(methods: ByteArray): Int =
        if (methods.any { it.toInt() and 0xFF == METHOD_USER_PASS }) {
            METHOD_USER_PASS
        } else {
            METHOD_NONE_ACCEPTABLE
        }

    /** Exact credential check, compared without early exit. */
    fun verify(
        user: String,
        pass: String,
        expected: LocalProxyAuth.Credentials,
    ): Boolean = constantTimeEquals(user, expected.user) &&
        constantTimeEquals(pass, expected.pass)

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val left = a.encodeToByteArray()
        val right = b.encodeToByteArray()
        var diff = left.size xor right.size
        val length = maxOf(left.size, right.size)
        for (i in 0 until length) {
            val l = if (i < left.size) left[i].toInt() else 0
            val r = if (i < right.size) right[i].toInt() else 0
            diff = diff or (l xor r)
        }
        return diff == 0
    }
}
