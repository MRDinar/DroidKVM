package com.mrdinar.droidkvm

import java.io.File

enum class VmProfile(
    val title: String,
    val description: String,
    val memoryMb: Int,
    val requiresKvm: Boolean,
) {
    WINDOWS_11("Windows 11 ARM (KVM Native)", "4 vCPUs · 4 GiB · VirtIO", 4096, true),
    TINY_11("Tiny11 ARM (Low RAM / KVM)", "4 vCPUs · 3 GiB · VirtIO", 3072, true),
    FALLBACK("Fallback Mode (No KVM — Slow)", "TCG software emulation · 4 vCPUs", 3072, false),
}

data class QemuCommand(
    val arguments: List<String>,
    val preview: String,
)

fun createQemuCommand(
    profile: VmProfile,
    disk: File,
    firmware: File,
): QemuCommand {
    val imageFormat = if (disk.extension.equals("qcow2", ignoreCase = true)) "qcow2" else "raw"
    val arguments = buildList {
        add("-machine")
        add("virt")
        add("-m")
        add(profile.memoryMb.toString())
        add("-smp")
        add("4")
        if (profile.requiresKvm) {
            add("-enable-kvm")
            add("-cpu")
            add("host")
        } else {
            add("-accel")
            add("tcg,thread=multi")
            add("-cpu")
            add("max")
        }
        add("-bios")
        add(firmware.absolutePath)
        add("-drive")
        add("file=${disk.absolutePath},if=none,id=drive0,format=$imageFormat")
        add("-device")
        add("virtio-blk-pci,drive=drive0")
        add("-netdev")
        add("user,id=net0")
        add("-device")
        add("virtio-net-pci,netdev=net0")
        add("-device")
        add("virtio-gpu-pci")
        add("-display")
        add("none")
        add("-serial")
        add("mon:stdio")
    }
    return QemuCommand(
        arguments = arguments,
        preview = (listOf("qemu-system-aarch64") + arguments).joinToString(" ") { it.shellQuote() },
    )
}

private fun String.shellQuote(): String =
    if (all { it.isLetterOrDigit() || it in "/._,:=+-" }) this
    else "'" + replace("'", "'\\''") + "'"
