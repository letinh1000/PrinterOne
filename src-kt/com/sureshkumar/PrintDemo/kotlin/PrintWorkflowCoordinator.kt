package com.sureshkumar.PrintDemo.kotlin

import com.sureshkumar.PrintDemo.nativecore.HeavyFileInfo
import com.sureshkumar.PrintDemo.nativecore.NativePrintEngine
import java.io.File

/**
 * Kotlin main print workflow coordinator.
 * Orchestrates Rust NDK acceleration for:
 *  1) Zero-OOM heavy file inspection (magic bytes & PDF page estimation)
 *  2) High-speed 256 KiB native RAW TCP streaming to printer
 *  3) Perceptual Color Photo CMYK (JJN + Smooth GCR) raster acceleration
 */
object PrintWorkflowCoordinator {

    @JvmStatic
    fun inspectIncomingFile(file: File?): HeavyFileInfo {
        return NativePrintEngine.inspectHeavyFile(file)
    }

    @JvmStatic
    fun tryNativeRawTcpStream(file: File, host: String, port: Int, timeoutMs: Int): Boolean {
        if (!NativePrintEngine.isAvailable) return false
        val sent = NativePrintEngine.streamFileRawTcp(file, host, port, timeoutMs)
        return sent >= 0L
    }

    @JvmStatic
    fun formatFileSizeMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB", mb) else "${bytes / 1024} KB"
    }
}
