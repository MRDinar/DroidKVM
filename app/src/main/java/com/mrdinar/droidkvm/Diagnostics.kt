package com.mrdinar.droidkvm

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.system.Os
import android.system.OsConstants
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.util.concurrent.TimeUnit

enum class CheckState { PASS, WARN, FAIL }

data class CheckItem(
    val title: String,
    val detail: String,
    val state: CheckState,
)

data class Diagnostics(
    val model: String,
    val kernel: String,
    val architecture: String,
    val cores: Int,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val rootAvailable: Boolean,
    val shizukuInstalled: Boolean,
    val shizukuAvailable: Boolean,
    val kvmApiVersion: Int?,
    val kvmOpenError: String?,
    val phantomProcessLimit: String,
    val phantomProcessReadable: Boolean,
) {
    val nativeKvmReady: Boolean
        get() = architecture.contains("aarch64", ignoreCase = true) && kvmApiVersion == KVM_API_VERSION

    val checks: List<CheckItem>
        get() {
            val enoughRam = totalRamBytes >= MIN_RECOMMENDED_RAM
            val arm64 = architecture.contains("aarch64", ignoreCase = true)
            val privilegeState = when {
                rootAvailable -> CheckState.PASS
                shizukuAvailable -> CheckState.PASS
                shizukuInstalled -> CheckState.WARN
                else -> CheckState.WARN
            }
            val kvmState = when {
                !arm64 -> CheckState.FAIL
                nativeKvmReady -> CheckState.PASS
                kvmApiVersion != null -> CheckState.FAIL
                else -> CheckState.WARN
            }
            val phantomState = when {
                !phantomProcessReadable -> CheckState.WARN
                phantomProcessLimit == "2147483647" -> CheckState.PASS
                phantomProcessLimit == "null" || phantomProcessLimit.isBlank() -> CheckState.WARN
                else -> CheckState.WARN
            }
            return listOf(
                CheckItem(
                    "SoC & memory",
                    "${if (arm64) "64-bit ARM" else architecture}; $cores cores; " +
                        "${formatBytes(totalRamBytes)} total, ${formatBytes(availableRamBytes)} available" +
                        if (enoughRam) "" else " — below the recommended 6 GiB",
                    when {
                        !arm64 -> CheckState.FAIL
                        !enoughRam -> CheckState.WARN
                        else -> CheckState.PASS
                    },
                ),
                CheckItem(
                    "Root / Shizuku",
                    buildString {
                        append(if (rootAvailable) "Root available" else "Root unavailable")
                        append(" · ")
                        append(
                            when {
                                shizukuAvailable -> "Shizuku authorized"
                                shizukuInstalled -> "Shizuku installed, not authorized/connected"
                                else -> "Shizuku provider not installed"
                            },
                        )
                    },
                    privilegeState,
                ),
                CheckItem(
                    "/dev/kvm & Hypervisor",
                    when {
                        nativeKvmReady -> "/dev/kvm opened; KVM API $kvmApiVersion"
                        kvmApiVersion != null -> "/dev/kvm opened; unexpected KVM API $kvmApiVersion"
                        else -> kvmOpenError ?: "/dev/kvm is missing or not accessible"
                    },
                    kvmState,
                ),
                CheckItem(
                    "Android process limit",
                    if (phantomProcessReadable) {
                        "max_phantom_processes = $phantomProcessLimit"
                    } else {
                        "Unable to read max_phantom_processes"
                    },
                    phantomState,
                ),
            )
        }

    fun compatibilityReport(): String = """
        DroidKVM compatibility report
        Device: $model
        Kernel: $kernel
        Architecture: $architecture ($cores cores)
        RAM: ${formatBytes(totalRamBytes)} total / ${formatBytes(availableRamBytes)} available
        Root: ${if (rootAvailable) "available" else "unavailable"}
        Shizuku: ${if (shizukuAvailable) "authorized" else if (shizukuInstalled) "installed, not authorized" else "not installed"}
        /dev/kvm: ${if (kvmApiVersion != null) "accessible (API $kvmApiVersion)" else kvmOpenError ?: "unavailable"}
        Native KVM profile: ${if (nativeKvmReady) "ready" else "not ready"}
        max_phantom_processes: ${if (phantomProcessReadable) phantomProcessLimit else "unavailable"}
    """.trimIndent()

    companion object {
        const val KVM_API_VERSION = 12
        const val MIN_RECOMMENDED_RAM = 6L * 1024 * 1024 * 1024
    }
}

object DiagnosticRunner {
    suspend fun run(context: Context): Diagnostics {
        val memory = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        val architecture = System.getProperty("os.arch") ?: "unknown"
        val cores = Runtime.getRuntime().availableProcessors()
        val root = commandOutput(listOf("su", "-c", "id"), timeoutMillis = 10_000)
            .let { it.exitCode == 0 && it.output.contains("uid=0") }
        val shizukuInstalled = try {
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        val shizukuAvailable = try {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: RuntimeException) {
            false
        }
        val kvm = checkKvm()
        val limit = readPhantomProcessLimit(root, shizukuAvailable)

        return Diagnostics(
            model = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim(),
            kernel = System.getProperty("os.version") ?: "unknown",
            architecture = architecture,
            cores = cores,
            totalRamBytes = memory.totalMem,
            availableRamBytes = memory.availMem,
            rootAvailable = root,
            shizukuInstalled = shizukuInstalled,
            shizukuAvailable = shizukuAvailable,
            kvmApiVersion = kvm.first,
            kvmOpenError = kvm.second,
            phantomProcessLimit = limit.first,
            phantomProcessReadable = limit.second,
        )
    }

    fun runPrivilegedCommand(command: String, diagnostics: Diagnostics): CommandResult {
        return when {
            diagnostics.rootAvailable -> commandOutput(listOf("su", "-c", command), timeoutMillis = 15_000)
            diagnostics.shizukuAvailable -> runShizuku(command)
            else -> CommandResult(-1, "Root or authorized Shizuku is required")
        }
    }

    private fun readPhantomProcessLimit(root: Boolean, shizuku: Boolean): Pair<String, Boolean> {
        val command = "device_config get activity_manager max_phantom_processes"
        val result = when {
            root -> commandOutput(listOf("su", "-c", command), timeoutMillis = 2_000)
            shizuku -> runShizuku(command)
            else -> commandOutput(listOf("sh", "-c", command), timeoutMillis = 2_000)
        }
        val value = result.output.trim()
        return value to (result.exitCode == 0 && value.isNotEmpty())
    }

    private fun checkKvm(): Pair<Int?, String?> {
        val fd = try {
            Os.open("/dev/kvm", OsConstants.O_RDWR, 0)
        } catch (e: Exception) {
            return null to (e.message ?: "Cannot open /dev/kvm")
        }
        return try {
            val version = Os.ioctlInt(fd, 0xAE00, 0)
            version to if (version == Diagnostics.KVM_API_VERSION) null else "KVM API version $version (expected 12)"
        } catch (e: Exception) {
            null to (e.message ?: "KVM_GET_API_VERSION failed")
        } finally {
            Os.close(fd)
        }
    }

    private fun runShizuku(command: String): CommandResult {
        return try {
            val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
            process.inputStream.bufferedReader().use { reader -> reader.readText() }.let { output ->
                val error = process.errorStream.bufferedReader().use { reader -> reader.readText() }
                val exitCode = process.waitFor()
                CommandResult(exitCode, listOf(output, error).filter { it.isNotBlank() }.joinToString("\n").trim())
            }
        } catch (e: Exception) {
            CommandResult(-1, e.message ?: "Shizuku command failed")
        }
    }

    private fun commandOutput(command: List<String>, timeoutMillis: Long): CommandResult {
        return try {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val completed = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
            if (!completed) {
                process.destroyForcibly()
                return CommandResult(-1, "Command timed out")
            }
            CommandResult(process.exitValue(), process.inputStream.bufferedReader().use { reader -> reader.readText() }.trim())
        } catch (e: Exception) {
            CommandResult(-1, e.message ?: "Command could not be started")
        }
    }
}

data class CommandResult(val exitCode: Int, val output: String) {
    val succeeded: Boolean get() = exitCode == 0
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val gib = bytes.toDouble() / (1024.0 * 1024 * 1024)
    return if (gib >= 1) String.format("%.1f GiB", gib)
    else String.format("%.0f MiB", bytes.toDouble() / (1024 * 1024))
}
