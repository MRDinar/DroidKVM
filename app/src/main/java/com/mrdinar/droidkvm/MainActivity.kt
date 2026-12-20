package com.mrdinar.droidkvm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private val Emerald = Color(0xFF42D99A)
private val Background = Color(0xFF0B1211)
private val SurfaceColor = Color(0xFF15221F)
private val Muted = Color(0xFF9BAAA5)

class MainActivity : ComponentActivity() {
    private var diagnostics by mutableStateOf<Diagnostics?>(null)
    private var selectedEngine by mutableStateOf<File?>(null)
    private var selectedDisk by mutableStateOf<File?>(null)
    private var selectedFirmware by mutableStateOf<File?>(null)
    private var selectedProfile by mutableStateOf(VmProfile.FALLBACK)
    private var console by mutableStateOf("DroidKVM ready. Run the compatibility check before launching a VM.")
    private var busy by mutableStateOf(false)
    private var statusMessage by mutableStateOf<String?>(null)
    private var vmProcess: Process? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scope = rememberCoroutineScope()
            val enginePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) importSelected(uri, "engine", "qemu-system-aarch64")
            }
            val diskPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) importSelected(uri, "disk", null)
            }
            val firmwarePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) importSelected(uri, "firmware", "QEMU_EFI.fd")
            }
            DroidKvmTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Header()
                        CompatibilityCard(
                            diagnostics = diagnostics,
                            busy = busy,
                            onRunCheck = {
                                busy = true
                                statusMessage = null
                                scope.launch {
                                    try {
                                        val result = withContext(Dispatchers.IO) {
                                            DiagnosticRunner.run(this@MainActivity)
                                        }
                                        diagnostics = result
                                        selectedProfile = recommendProfile(result)
                                        appendConsole("Compatibility check complete.")
                                    } catch (e: Exception) {
                                        statusMessage = "Compatibility check failed: ${e.message ?: "unknown error"}"
                                        appendConsole(statusMessage!!)
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            onCopyReport = { copyReport() },
                            onUnlockKvm = { runUnlockKvm() },
                            onFixEnvironment = { fixEnvironment() },
                            onRequestShizuku = { requestShizukuPermission() },
                        )
                        ProfileCard(
                            diagnostics = diagnostics,
                            selected = selectedProfile,
                            onSelect = { selectedProfile = it },
                        )
                        AssetsCard(
                            engine = selectedEngine,
                            disk = selectedDisk,
                            firmware = selectedFirmware,
                            busy = busy || vmProcess?.isAlive == true,
                            onPickEngine = { enginePicker.launch(arrayOf("*/*")) },
                            onPickDisk = { diskPicker.launch(arrayOf("*/*")) },
                            onPickFirmware = { firmwarePicker.launch(arrayOf("*/*")) },
                        )
                        CommandCard(
                            profile = selectedProfile,
                            engine = selectedEngine,
                            disk = selectedDisk,
                            firmware = selectedFirmware,
                            busy = busy,
                            onLaunch = { launchVm() },
                            onStop = { stopVm() },
                            isRunning = vmProcess?.isAlive == true,
                            diagnosticsComplete = diagnostics != null,
                        )
                        ConsoleCard(console)
                        statusMessage?.let { MessageCard(it) }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        vmProcess?.takeIf { it.isAlive }?.destroy()
        super.onDestroy()
    }

    private fun recommendProfile(result: Diagnostics): VmProfile = when {
        result.nativeKvmReady && result.totalRamBytes >= 8L * 1024 * 1024 * 1024 -> VmProfile.WINDOWS_11
        result.nativeKvmReady && result.totalRamBytes >= Diagnostics.MIN_RECOMMENDED_RAM -> VmProfile.TINY_11
        else -> VmProfile.FALLBACK
    }

    private fun copyReport() {
        val result = diagnostics ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("DroidKVM compatibility report", result.compatibilityReport()))
        statusMessage = "Compatibility report copied to clipboard."
    }

    private fun requestShizukuPermission() {
        try {
            if (rikka.shizuku.Shizuku.pingBinder()) {
                rikka.shizuku.Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            } else {
                statusMessage = "Start the Shizuku service, then run the compatibility check again."
            }
        } catch (e: RuntimeException) {
            statusMessage = "Shizuku permission request failed: ${e.message ?: "service unavailable"}"
        }
    }

    @Deprecated("Deprecated in Android, retained for Shizuku permission callback compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == SHIZUKU_REQUEST_CODE) {
            statusMessage = if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                "Shizuku permission granted. Run the compatibility check again."
            } else {
                "Shizuku permission was not granted."
            }
        }
    }

    private fun runUnlockKvm() {
        val result = diagnostics ?: return
        if (!result.rootAvailable) {
            statusMessage = "Root or temporary-root access is required to unlock /dev/kvm."
            return
        }
        val command = """set -e; chmod 666 /dev/kvm; if command -v supolicy >/dev/null 2>&1; then supolicy --live "allow untrusted_app kvm_device chr_file { open read write ioctl }"; else echo "supolicy unavailable; SELinux policy unchanged"; fi; ls -l /dev/kvm"""
        runPrivilegedAction("Unlocking KVM device access") {
            DiagnosticRunner.runPrivilegedCommand(command, result)
        }
    }

    private fun fixEnvironment() {
        val result = diagnostics ?: return
        runPrivilegedAction("Updating max_phantom_processes") {
            DiagnosticRunner.runPrivilegedCommand(
                "device_config put activity_manager max_phantom_processes 2147483647 && " +
                    "test \"$(device_config get activity_manager max_phantom_processes)\" = 2147483647",
                result,
            )
        }
    }

    private fun runPrivilegedAction(label: String, action: () -> CommandResult) {
        busy = true
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { action() }
                statusMessage = if (result.succeeded) {
                    "$label completed.${result.output.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""}"
                } else {
                    "$label failed (exit ${result.exitCode}): ${result.output.ifBlank { "no command output" }}"
                }
                appendConsole(statusMessage!!)
                diagnostics = withContext(Dispatchers.IO) { DiagnosticRunner.run(this@MainActivity) }
            } catch (e: Exception) {
                statusMessage = "$label failed: ${e.message ?: "diagnostic refresh failed"}"
                appendConsole(statusMessage!!)
            } finally {
                busy = false
            }
        }
    }

    private fun importSelected(uri: Uri, kind: String, fixedName: String?) {
        lifecycleScope.launch {
            busy = true
            statusMessage = null
            try {
                val name = queryDisplayName(uri)
                if (kind == "disk" && !name.endsWith(".qcow2", true) && !name.endsWith(".img", true)) {
                    throw IOException("Choose a disk image ending in .qcow2 or .img.")
                }
                val targetName = fixedName ?: if (kind == "disk") {
                    if (name.endsWith(".qcow2", true)) "selected-disk.qcow2" else "selected-disk.img"
                } else name
                val target = withContext(Dispatchers.IO) { copyIntoAssets(uri, targetName) }
                when (kind) {
                    "engine" -> {
                        if (!target.setExecutable(true, true) && !target.canExecute()) {
                            throw IOException("Could not mark the selected QEMU binary executable.")
                        }
                        selectedEngine = target
                        appendConsole("Imported QEMU engine: ${target.name}")
                    }
                    "disk" -> {
                        selectedDisk = target
                        appendConsole("Imported disk image: ${target.name} (${formatBytes(target.length())})")
                    }
                    else -> {
                        selectedFirmware = target
                        appendConsole("Imported firmware: ${target.name}")
                    }
                }
                statusMessage = "Imported ${target.name} into app storage."
            } catch (e: Exception) {
                statusMessage = "Import failed: ${e.message ?: "could not read selected file"}"
                appendConsole(statusMessage!!)
            } finally {
                busy = false
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "selected-file"
    }

    @Throws(IOException::class)
    private fun copyIntoAssets(uri: Uri, name: String): File {
        val directory = File(filesDir, "vm-assets").apply { mkdirs() }
        if (!directory.isDirectory) throw IOException("Could not create private VM asset storage.")
        val target = File(directory, name)
        val temporary = File(directory, "$name.importing")
        contentResolver.openInputStream(uri)?.use { input ->
            temporary.outputStream().buffered().use { output -> input.copyTo(output) }
        } ?: throw IOException("The selected document could not be opened.")
        if (target.exists() && !target.delete()) {
            temporary.delete()
            throw IOException("Could not replace the existing imported file.")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("Could not finalize the imported file.")
        }
        return target
    }

    private fun launchVm() {
        val currentDiagnostics = diagnostics
        val engine = selectedEngine
        val disk = selectedDisk
        val firmware = selectedFirmware
        if (currentDiagnostics == null) {
            statusMessage = "Run the compatibility check before launching a VM."
            return
        }
        if (!currentDiagnostics.architecture.contains("aarch64", true)) {
            statusMessage = "QEMU ARM64 requires a 64-bit ARM Android device."
            return
        }
        if (engine == null || disk == null || firmware == null) {
            statusMessage = "Select a QEMU executable, disk image, and UEFI firmware first."
            return
        }
        if (selectedProfile.requiresKvm && !currentDiagnostics.nativeKvmReady) {
            statusMessage = "This profile requires accessible /dev/kvm with KVM API 12."
            return
        }
        if (selectedProfile == VmProfile.FALLBACK) {
            appendConsole("WARNING: TCG software CPU emulation is much slower than native KVM.")
        }
        val command = createQemuCommand(selectedProfile, disk, firmware)
        appendConsole("$ ${engine.absolutePath} ${command.arguments.joinToString(" ")}")
        busy = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val process = ProcessBuilder(listOf(engine.absolutePath) + command.arguments)
                    .directory(filesDir)
                    .redirectErrorStream(true)
                    .start()
                withContext(Dispatchers.Main) {
                    vmProcess = process
                    busy = false
                    statusMessage = "QEMU process started."
                }
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> appendConsole(line) }
                }
                val exitCode = process.waitFor()
                withContext(Dispatchers.Main) {
                    vmProcess = null
                    statusMessage = "QEMU exited with code $exitCode."
                    appendConsole(statusMessage!!)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    vmProcess = null
                    busy = false
                    statusMessage = "Could not launch QEMU: ${e.message ?: "engine execution failed"}"
                    appendConsole(statusMessage!!)
                }
            }
        }
    }

    private fun stopVm() {
        val process = vmProcess
        if (process?.isAlive == true) {
            process.destroy()
            statusMessage = "Stop signal sent to QEMU."
        }
    }

    private fun appendConsole(line: String) {
        runOnUiThread {
            console = (console.lines() + line).takeLast(160).joinToString("\n")
        }
    }

    companion object {
        private const val SHIZUKU_REQUEST_CODE = 7801
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(color = Emerald.copy(alpha = 0.14f), shape = RoundedCornerShape(14.dp)) {
            Text("DK", modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp), color = Emerald, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text("DroidKVM", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("ARM64 VM launcher · honest KVM diagnostics", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CompatibilityCard(
    diagnostics: Diagnostics?,
    busy: Boolean,
    onRunCheck: () -> Unit,
    onCopyReport: () -> Unit,
    onUnlockKvm: () -> Unit,
    onFixEnvironment: () -> Unit,
    onRequestShizuku: () -> Unit,
) {
    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = SurfaceColor)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("KVM compatibility", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        diagnostics?.let {
                            when {
                                !it.architecture.contains("aarch64", true) -> "Unsupported architecture"
                                it.nativeKvmReady -> "Native KVM ready"
                                else -> "Software emulation only"
                            }
                        } ?: "Run all four checks before launching",
                        color = diagnostics?.let { if (it.nativeKvmReady) Emerald else Amber } ?: Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                diagnostics?.let { CompatibilityBadge(it) }
                Button(onClick = onRunCheck, enabled = !busy) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Run check")
                    }
                }
            }
            (diagnostics?.checks ?: listOf(
                CheckItem("SoC & memory", "64-bit ARM, cores, total and available RAM", CheckState.WARN),
                CheckItem("Root / Shizuku", "Root and Shizuku provider/permission", CheckState.WARN),
                CheckItem("/dev/kvm & Hypervisor", "Device access and KVM_GET_API_VERSION 12", CheckState.WARN),
                CheckItem("Android process limit", "max_phantom_processes device_config value", CheckState.WARN),
            )).forEachIndexed { index, item -> CheckRow(index + 1, item) }
            if (diagnostics != null && !diagnostics.nativeKvmReady) {
                WarningBanner("No usable KVM API 12 detected. TCG fallback will be much slower than native KVM.")
            }
            if (diagnostics != null && diagnostics.totalRamBytes < Diagnostics.MIN_RECOMMENDED_RAM) {
                WarningBanner("Less than 6 GiB RAM detected. Guest memory can starve Android and cause instability.")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCopyReport, enabled = diagnostics != null, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy report")
                }
                OutlinedButton(
                    onClick = onRequestShizuku,
                    enabled = diagnostics?.shizukuInstalled == true && diagnostics?.shizukuAvailable != true,
                    modifier = Modifier.weight(1f),
                ) { Text("Authorize Shizuku") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onUnlockKvm,
                    enabled = diagnostics?.rootAvailable == true && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Unlock KVM (Root)") }
                OutlinedButton(
                    onClick = onFixEnvironment,
                    enabled = diagnostics != null &&
                        (diagnostics.rootAvailable || diagnostics.shizukuAvailable) && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Fix environment") }
            }
            Text(
                "KVM unlock makes /dev/kvm world-accessible (0666). Fix Environment changes a global Android setting; use only on a device you control.",
                color = Muted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun CheckRow(index: Int, item: CheckItem) {
    val color = when (item.state) {
        CheckState.PASS -> Emerald
        CheckState.WARN -> Amber
        CheckState.FAIL -> Red
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(color = color.copy(alpha = 0.14f), shape = CircleShape, modifier = Modifier.size(28.dp)) {
            Text("$index", color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(7.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(item.title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
            Text(item.detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Surface(color = color, shape = CircleShape, modifier = Modifier.size(9.dp)) {}
    }
}

@Composable
private fun CompatibilityBadge(diagnostics: Diagnostics) {
    val unsupported = !diagnostics.architecture.contains("aarch64", true)
    val ready = diagnostics.nativeKvmReady
    val label = when {
        unsupported -> "Unsupported"
        ready -> "Native KVM Ready"
        else -> "Slow CPU Emulation Only"
    }
    val color = when {
        unsupported -> Red
        ready -> Emerald
        else -> Amber
    }
    Surface(
        color = color.copy(alpha = 0.13f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
    ) {
        Text(label, color = color, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ProfileCard(
    diagnostics: Diagnostics?,
    selected: VmProfile,
    onSelect: (VmProfile) -> Unit,
) {
    SectionCard("VM profile", "Recommended profile selected from live KVM and memory results.") {
        Text(
            "DroidKVM supplies launch settings only, not Windows, a license, Secure Boot, or TPM provisioning. Guest images must be prepared for QEMU ARM64.",
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        VmProfile.entries.forEach { profile ->
            val available = diagnostics != null &&
                diagnostics.architecture.contains("aarch64", true) &&
                (!profile.requiresKvm || diagnostics.nativeKvmReady) &&
                (profile != VmProfile.TINY_11 || diagnostics.totalRamBytes >= Diagnostics.MIN_RECOMMENDED_RAM)
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = selected == profile,
                    onClick = { if (available) onSelect(profile) },
                    enabled = available,
                )
                Column(Modifier.weight(1f)) {
                    Text(profile.title, color = if (available) Color.White else Muted, fontWeight = FontWeight.Medium)
                    Text(profile.description, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (profile == VmProfile.FALLBACK) {
                WarningBanner("Fallback uses software CPU emulation; expect substantially slower performance.")
            }
        }
    }
}

@Composable
private fun AssetsCard(
    engine: File?,
    disk: File?,
    firmware: File?,
    busy: Boolean,
    onPickEngine: () -> Unit,
    onPickDisk: () -> Unit,
    onPickFirmware: () -> Unit,
) {
    SectionCard("VM files", "Imports are copied into private app storage.") {
        FilePickerRow("QEMU ARM64 binary", engine?.name ?: "Required · compatible executable", onPickEngine, !busy)
        FilePickerRow("Disk image", disk?.let { "${it.name} · ${formatBytes(it.length())}" } ?: ".qcow2 or .img", onPickDisk, !busy)
        FilePickerRow("UEFI firmware", firmware?.name ?: "Select QEMU_EFI.fd", onPickFirmware, !busy)
        Text(
            "The QEMU executable is not bundled. Select a compatible Android ARM64 build; large disk files need matching free storage.",
            color = Muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun FilePickerRow(title: String, value: String, onPick: () -> Unit, enabled: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.FolderOpen, null, tint = Emerald, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(value, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = onPick, enabled = enabled) { Text("Select") }
    }
}

@Composable
private fun CommandCard(
    profile: VmProfile,
    engine: File?,
    disk: File?,
    firmware: File?,
    busy: Boolean,
    onLaunch: () -> Unit,
    onStop: () -> Unit,
    isRunning: Boolean,
    diagnosticsComplete: Boolean,
) {
    val command = if (disk != null && firmware != null) createQemuCommand(profile, disk, firmware).preview else
        "Select a disk image and UEFI firmware to preview the QEMU command."
    SectionCard("QEMU command", "Generated from the selected profile and imported files.") {
        if (profile == VmProfile.FALLBACK) {
            WarningBanner("Fallback mode is software emulation, not KVM. It is much slower.")
        }
        Text(
            command,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0B1110), RoundedCornerShape(10.dp))
                .padding(12.dp),
            color = Emerald,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onLaunch,
                enabled = !isRunning && !busy && diagnosticsComplete &&
                    engine != null && disk != null && firmware != null,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF062016)),
            ) {
                Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(4.dp))
                Text("Launch VM")
            }
            OutlinedButton(onClick = onStop, enabled = isRunning) {
                Icon(Icons.Default.Stop, null)
                Text("Stop VM")
            }
        }
    }
}

@Composable
private fun ConsoleCard(console: String) {
    SectionCard("Live console", "QEMU output and diagnostic actions · latest 160 lines") {
        Text(
            console,
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .background(Color(0xFF080D0C), RoundedCornerShape(10.dp))
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            color = Color(0xFFC7D5CF),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = SurfaceColor)) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = Muted, style = MaterialTheme.typography.bodySmall)
                content()
            },
        )
    }
}

@Composable
private fun WarningBanner(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Amber.copy(alpha = 0.1f)),
        border = BorderStroke(1.dp, Amber.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(10.dp),
    ) {
        Row(
            Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Default.Warning, null, tint = Amber, modifier = Modifier.size(18.dp))
            Text(message, color = Amber, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MessageCard(message: String) {
    Text(message, modifier = Modifier.fillMaxWidth(), color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DroidKvmTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Emerald,
            onPrimary = Color(0xFF062016),
            background = Background,
            surface = SurfaceColor,
            onSurface = Color(0xFFE7F0EC),
            error = Red,
        ),
        content = content,
    )
}

private val Amber = Color(0xFFFFC45C)
private val Red = Color(0xFFFF697A)
