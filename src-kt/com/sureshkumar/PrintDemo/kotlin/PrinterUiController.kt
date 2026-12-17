package com.sureshkumar.PrintDemo.kotlin

import android.content.Context
import android.widget.CheckBox
import android.widget.TextView
import com.sureshkumar.PrintDemo.nativecore.NativePrintEngine

/**
 * Kotlin UI controller for Android main screen settings & native engine status.
 */
object PrinterUiController {

    private const val PREF_NAME = "printerone_kt_prefs"
    private const val KEY_PHOTO_ENHANCE = "photo_color_enhance_jjn_gcr"

    @JvmStatic
    fun isPhotoColorEnhanceEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PHOTO_ENHANCE, true)
    }

    @JvmStatic
    fun setPhotoColorEnhanceEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_PHOTO_ENHANCE, enabled).apply()
    }

    @JvmStatic
    fun bindEngineStatusView(statusView: TextView?) {
        if (statusView == null) return
        val prefix = if (NativePrintEngine.isAvailable) "⚡ " else "⚙ "
        statusView.text = prefix + NativePrintEngine.getEngineSummary()
    }

    @JvmStatic
    fun bindPhotoEnhanceCheckbox(context: Context, checkBox: CheckBox?) {
        if (checkBox == null) return
        checkBox.isChecked = isPhotoColorEnhanceEnabled(context)
        checkBox.setOnCheckedChangeListener { _, isChecked ->
            setPhotoColorEnhanceEnabled(context, isChecked)
        }
    }
}
