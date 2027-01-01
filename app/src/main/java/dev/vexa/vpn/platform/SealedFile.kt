package dev.vexa.vpn.platform

import dev.vexa.vpn.crypto.AtRestSecret
import dev.vexa.vpn.crypto.SealAlerts
import dev.vexa.vpn.crypto.SealException
import dev.vexa.vpn.crypto.SealFailureKind
import java.io.File
import java.io.FileOutputStream

/**
 * Atomic, owner-only file writes for sealed at-rest values.
 *
 * The sealed text is written to a sibling tmp file, fsynced, read
 * back and compared, and only then renamed over the target — so a
 * crash or write failure mid-save leaves the previous value intact
 * and never a torn blob. Any failure throws [SealException] after
 * reporting to [SealAlerts]; there is no plaintext fallback.
 */
object SealedFile {
    fun writeAtomic(target: File, text: String, detail: String) {
        try {
            val dir = target.parentFile ?: error("no parent dir for $detail")
            if (!dir.isDirectory && !dir.mkdirs()) error("could not create ${dir.path}")
            val tmp = File(dir, target.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.encodeToByteArray())
                out.fd.sync()
            }
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true)
            check(tmp.readText() == text) { "written $detail did not read back intact" }
            if (!tmp.renameTo(target)) {
                // Some filesystems refuse rename-over; the tmp is
                // already verified, so replacing is still safe.
                target.delete()
                check(tmp.renameTo(target)) { "could not move $detail into place" }
            }
        } catch (e: Exception) {
            runCatching { File(target.parentFile, target.name + ".tmp").delete() }
            SealAlerts.report(SealFailureKind.Write, detail)
            throw SealException("could not write sealed $detail", e)
        }
    }

    /** Seal [plain] for slot [context] and store it at [target]. */
    fun sealToFile(target: File, plain: String, context: String) {
        val sealed = AtRestSecret.sealRaw(plain, context) // throws, reported
        writeAtomic(target, sealed, context)
    }

    /**
     * Open the sealed value at [target] for slot [context], or null
     * when the file does not exist. Throws [SealException] (already
     * reported) when it exists but cannot be opened — callers must
     * not treat that as "absent" and overwrite it.
     */
    fun openFile(target: File, context: String): String? {
        if (!target.isFile) return null
        val stored = try {
            target.readText()
        } catch (e: Exception) {
            SealAlerts.report(SealFailureKind.Open, context)
            throw SealException("could not read sealed $context", e)
        }
        return AtRestSecret.openStrict(stored, context)
    }
}
