package com.sureshkumar.PrintDemo.kotlin

import com.sureshkumar.PrintDemo.nativecore.HeavyFileInfo
import com.sureshkumar.PrintDemo.nativecore.NativePrintEngine
import java.io.File

/**
 * Kotlin main print workflow coordinator.
 * Orchestrates Rust NDK acceleration for:
 *  1) Zero-OOM heavy file inspection (magic bytes & PDF page estimation)
 *  2) Paced 32 KiB native RAW TCP streaming to printer (zero duplicate resend)
 *  3) Clean UCR + Gamma Color Photo raster acceleration
 */
object PrintWorkflowCoordinator {

    const val STREAM_UNAVAILABLE: Long = -1L
    const val STREAM_CONNECT_FAILED: Long = -10L
    const val STREAM_MID_ERROR: Long = -20L

    @JvmStatic
    fun inspectIncomingFile(file: File?): HeavyFileInfo {
        return NativePrintEngine.inspectHeavyFile(file)
    }

    /**
     * Streams a print file via Rust NDK TCP streamer.
     * Returns:
     *  >= 0 : exact bytes transmitted (success)
     *  -1   : native engine unavailable (safe to use Java socket)
     *  -10  : connect failed before sending any bytes (safe to fallback)
     *  -20  : connection dropped mid-stream after sending >0 bytes (do NOT resend duplicate!)
     */
    @JvmStatic
    fun streamRawTcpWithStatus(file: File, host: String, port: Int, timeoutMs: Int): Long {
        if (!NativePrintEngine.isAvailable) return STREAM_UNAVAILABLE
        return NativePrintEngine.streamFileRawTcp(file, host, port, timeoutMs)
    }

    @JvmStatic
    fun formatFileSizeMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format("%.1f MB", mb) else "${bytes / 1024} KB"
    }
}
