package dev.vexa.vpn.core.store

import android.content.Context
import java.io.File

/**
 * How downloaded cores run:
 *  - EXEC cores are PIE executables in filesDir, which is mounted
 *    noexec for direct execve on modern Android. They run through
 *    the system linker: `/system/bin/linker64 <path> <args…>` on
 *    arm64, `/system/bin/linker <path> <args…>` on armeabi-v7a.
 *  - JNI cores load with System.load from the store, under
 *    [CoreStore]'s crash marker / quarantine.
 *  - LD_LIBRARY_PATH points at the item directory so a core finds
 *    sibling libraries shipped in the same item (e.g. Lantern's
 *    libc++_shared.so, Tor's transports).
 *  - argv contract: bionic strips the leading linker argument in
 *    __libc_init, so a core only sees [<path>, <args...>] if its
 *    entry point goes through libc. Every EXEC core is therefore
 *    built that way (C/Rust natively, Go with CGO + external
 *    linking in tools/build-cores.sh); a pure-Go core would see
 *    [linker64, <path>, <args...>] and take its own path as the
 *    first argument -- sing-box's `unknown command "...so"` death.
 */
object CoreLauncher {

    const val LINKER64 = "/system/bin/linker64"
    const val LINKER32 = "/system/bin/linker"

    /** System linker matching this device's core ABI. */
    fun linker(): String =
        if (CoreStore.deviceAbi() ==
            dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARMV7
        ) LINKER32 else LINKER64

    /** argv for an EXEC core binary. Pure, for tests. */
    fun command(binary: File, args: List<String>): List<String> =
        listOf(linker(), binary.absolutePath) + args

    /**
     * ProcessBuilder for a store EXEC core. Throws
     * [CoreStoreLogic.CoreNotInstalledException] when the core is not
     * installed — callers turn that into the "core not installed"
     * error and fail closed.
     */
    fun builder(
        context: Context,
        id: String,
        args: List<String>,
        workDir: File? = null,
        environment: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        CoreStore.ensure(context)
        val binary = CoreStore.requireEntry(id)
        return builderFor(binary, args, workDir, environment)
    }

    fun builderFor(
        binary: File,
        args: List<String>,
        workDir: File? = null,
        environment: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        val builder = ProcessBuilder(command(binary, args)).redirectErrorStream(true)
        if (workDir != null) builder.directory(workDir.apply { mkdirs() })
        builder.environment().putAll(environment)
        // After putAll, so a caller-supplied LD_LIBRARY_PATH cannot
        // drop the item directory and hide sibling libraries
        // (libc++_shared.so) from linker64.
        val parent = binary.parentFile?.absolutePath
        if (parent != null) {
            val existing = builder.environment()["LD_LIBRARY_PATH"]
            builder.environment()["LD_LIBRARY_PATH"] = when {
                existing.isNullOrBlank() -> parent
                existing.split(':').contains(parent) -> existing
                else -> "$parent:$existing"
            }
        }
        return builder
    }

    /**
     * Rewrites a ProcessBuilder whose argv[0] is a core binary path
     * (shared-code process helpers build plain argv) to run through
     * linker64, and prepends the binary's directory to
     * LD_LIBRARY_PATH so sibling libraries (Aether's and Lantern's
     * libc++_shared.so) are found even when an LD_LIBRARY_PATH was
     * inherited from the app process or set by the caller.
     */
    fun start(builder: ProcessBuilder): Process {
        val argv = builder.command()
        if (argv.isNotEmpty() && argv[0] != LINKER64 && argv[0] != LINKER32) {
            val binary = File(argv[0])
            builder.command(command(binary, argv.drop(1)))
            val parent = binary.parentFile?.absolutePath
            if (parent != null) {
                val existing = builder.environment()["LD_LIBRARY_PATH"]
                builder.environment()["LD_LIBRARY_PATH"] = when {
                    existing.isNullOrBlank() -> parent
                    existing.split(':').contains(parent) -> existing
                    else -> "$parent:$existing"
                }
            }
        }
        return builder.start()
    }

    /** Loads a JNI core from the store (crash-marker protected). */
    fun loadJni(context: Context, id: String): File {
        CoreStore.ensure(context)
        return CoreStore.loadJni(id)
    }

    /** Entry file or null; the fail-closed gate for controllers. */
    fun entryOrNull(context: Context, id: String): File? {
        CoreStore.ensure(context)
        return CoreStore.entryFile(id)
    }

    fun isInstalled(context: Context, id: String): Boolean =
        entryOrNull(context, id) != null

    /** Human-readable gate error for a missing/quarantined core. */
    fun notInstalledMessage(context: Context, id: String): String {
        CoreStore.ensure(context)
        val core = CoreStore.installed(id)
        return if (core != null && core.quarantined) {
            "core quarantined after a crash: $id ${core.version} " +
                "(update or reinstall it from the Cores section)"
        } else {
            "core not installed: $id (download it from the Cores section)"
        }
    }
}
