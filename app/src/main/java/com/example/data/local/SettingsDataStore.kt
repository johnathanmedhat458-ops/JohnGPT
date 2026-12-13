package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.ThemePreference
import com.example.data.model.safeEnumValueOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "johngpt_settings")

object DefaultUrls {
    const val COURSE_DRIVE_FOLDER =
        "https://drive.google.com/drive/folders/1ZGpJTp0aw4ZAeFBncZgEg75n-Z7gG5ev?usp=drive_link"
}

class SettingsRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme_preference")
    private val driveUrlKey = stringPreferencesKey("drive_folder_url")

    val themePreference: Flow<ThemePreference> = context.settingsDataStore.data.map { prefs ->
        safeEnumValueOf(prefs[themeKey], ThemePreference.LIGHT)
    }

    val driveFolderUrl: Flow<String> = context.settingsDataStore.data.map { prefs ->
        prefs[driveUrlKey]?.takeIf { it.isNotBlank() } ?: DefaultUrls.COURSE_DRIVE_FOLDER
    }

    suspend fun setThemePreference(preference: ThemePreference) {
        context.settingsDataStore.edit { prefs ->
            prefs[themeKey] = preference.name
        }
    }

    suspend fun setDriveFolderUrl(url: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[driveUrlKey] = url.trim().ifBlank { DefaultUrls.COURSE_DRIVE_FOLDER }
        }
    }
}
