package com.sureshkumar.PrintDemo.services;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import com.sureshkumar.PrintDemo.Constants;

/**
 * Persists user-selected Appearance (System / Light / Dark) and Language (Vietnamese / English).
 */
public class AppSettings {

    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    public static final String LANG_VI = "vi";
    public static final String LANG_EN = "en";

    private static final String KEY_THEME = "printerone_theme_mode";
    private static final String KEY_LANG = "printerone_language";

    public static int getThemeMode(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        return prefs.getInt(KEY_THEME, THEME_SYSTEM);
    }

    public static void setThemeMode(Context context, int mode) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        prefs.edit().putInt(KEY_THEME, mode).apply();
    }

    public static boolean isDarkMode(Context context) {
        int mode = getThemeMode(context);
        if (mode == THEME_DARK) return true;
        if (mode == THEME_LIGHT) return false;
        int nightFlags = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightFlags == Configuration.UI_MODE_NIGHT_YES;
    }

    public static String getLanguage(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        return prefs.getString(KEY_LANG, LANG_VI);
    }

    public static void setLanguage(Context context, String lang) {
        String safe = LANG_EN.equalsIgnoreCase(lang) ? LANG_EN : LANG_VI;
        SharedPreferences prefs = context.getSharedPreferences(Constants.DEMO_PREFERENCES, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_LANG, safe).apply();
    }

    public static boolean isEnglish(Context context) {
        return LANG_EN.equalsIgnoreCase(getLanguage(context));
    }

    public static String t(Context context, String vi, String en) {
        return isEnglish(context) ? en : vi;
    }
}
