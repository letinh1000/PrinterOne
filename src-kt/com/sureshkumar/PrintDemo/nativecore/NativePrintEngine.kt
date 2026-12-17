package com.sureshkumar.PrintDemo.nativecore

import java.io.File

data class HeavyFileInfo(
    val detectedType: String,
    val sizeBytes: Long,
    val estimatedPdfPages: Int
) {
    val isHeavyPdf: Boolean
        get() = detectedType == "PDF" && (sizeBytes >= 20L * 1024L * 1024L || estimatedPdfPages >= 25)
}

/**
 * Kotlin JNI bridge to the Rust Android NDK native library (`libprinterone_core.so`).
 * Automatically falls back to pure JVM implementation if the native library is unavailable
 * on an unsupported CPU ABI.
 */
object NativePrintEngine {

    @JvmStatic
    val isAvailable: Boolean

    init {
        isAvailable = try {
            System.loadLibrary("printerone_core")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    private external fun nativeGetEngineInfo(): String

    @JvmStatic
    private external fun nativeEncodeCanonStripe(
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        yOffset: Int,
        isLastStripe: Boolean,
        printerWidthPx: Int,
        renderScale: Int,
        colorMode: Boolean,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int,
        photoEnhance: Boolean,
        errState: IntArray
    ): ByteArray?

    @JvmStatic
    private external fun nativeStreamFileRawTcp(
        filePath: String,
        host: String,
        port: Int,
        timeoutMs: Int
    ): Long

    @JvmStatic
    private external fun nativeInspectHeavyFile(filePath: String): String?

    @JvmStatic
    private external fun nativeEncodeUniversalPage(
        driverId: Int,
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        dpi: Int,
        isFirstPage: Boolean,
        isLastPage: Boolean,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int
    ): ByteArray?

    @JvmStatic
    fun getEngineSummary(): String {
        if (!isAvailable) return "Kotlin + JVM Fallback (Native Rust NDK unavailable on this ABI)"
        return try {
            nativeGetEngineInfo()
        } catch (_: Throwable) {
            "Kotlin + Rust NDK Core"
        }
    }

    @JvmStatic
    fun encodeCanonStripeOrNull(
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        yOffset: Int,
        isLastStripe: Boolean,
        printerWidthPx: Int,
        renderScale: Int,
        colorMode: Boolean,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int,
        photoEnhance: Boolean,
        errState: IntArray
    ): ByteArray? {
        if (!isAvailable) return null
        return try {
            nativeEncodeCanonStripe(
                argbPixels,
                srcW,
                srcH,
                yOffset,
                isLastStripe,
                printerWidthPx,
                renderScale,
                colorMode,
                ditherMode,
                brightness,
                darkness,
                contrast,
                photoEnhance,
                errState
            )
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun streamFileRawTcp(file: File, host: String, port: Int, timeoutMs: Int): Long {
        if (!isAvailable || !file.exists()) return -1L
        return try {
            nativeStreamFileRawTcp(file.absolutePath, host, port, timeoutMs)
        } catch (_: Throwable) {
            -1L
        }
    }

    @JvmStatic
    fun encodeUniversalPageOrNull(
        driverId: Int,
        argbPixels: IntArray,
        srcW: Int,
        srcH: Int,
        dpi: Int,
        isFirstPage: Boolean,
        isLastPage: Boolean,
        ditherMode: Int,
        brightness: Int,
        darkness: Int,
        contrast: Int
    ): ByteArray? {
        if (!isAvailable) return null
        return try {
            nativeEncodeUniversalPage(
                driverId, argbPixels, srcW, srcH, dpi,
                isFirstPage, isLastPage, ditherMode, brightness, darkness, contrast
            )
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun inspectHeavyFile(file: File?): HeavyFileInfo {
        if (file == null || !file.exists()) {
            return HeavyFileInfo("UNKNOWN", 0L, 0)
        }
        if (isAvailable) {
            try {
                val raw = nativeInspectHeavyFile(file.absolutePath)
                if (!raw.isNullOrEmpty()) {
                    val parts = raw.split("|")
                    if (parts.size >= 3) {
                        return HeavyFileInfo(
                            detectedType = parts[0],
                            sizeBytes = parts[1].toLongOrNull() ?: file.length(),
                            estimatedPdfPages = parts[2].toIntOrNull() ?: 0
                        )
                    }
                }
            } catch (_: Throwable) {
                // Fall through to lightweight fallback
            }
        }
        return HeavyFileInfo("UNKNOWN", file.length(), 0)
    }
}
