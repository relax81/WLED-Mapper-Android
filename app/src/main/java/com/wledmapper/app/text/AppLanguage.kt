package com.wledmapper.app.text

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import java.util.Locale

/**
 * Language of the user interface. Stored by the app itself, so that it works the same way on all
 * supported Android versions (the per-app language of the system only exists since Android 13).
 */
enum class AppLanguage(private val tag: String?) {
    /** Follows the system language. */
    SYSTEM(null),
    GERMAN("de"),
    ENGLISH("en");

    /** Configuration that replaces only the language, or null if the system language applies. */
    fun overrideConfiguration(): Configuration? = tag?.let {
        Configuration().apply {
            // 0 = not set, otherwise the font size of the system would be ignored.
            fontScale = 0f
            setLocale(Locale.forLanguageTag(it))
        }
    }

    fun save(context: Context) = prefs(context).edit { putString(KEY, tag) }

    companion object {
        private const val KEY = "language"

        fun load(context: Context): AppLanguage {
            val tag = prefs(context).getString(KEY, null)
            return entries.firstOrNull { it.tag == tag } ?: SYSTEM
        }

        // Also called from attachBaseContext, where context.applicationContext may not be used yet.
        private fun prefs(context: Context) = context.getSharedPreferences("app_language", Context.MODE_PRIVATE)
    }
}
