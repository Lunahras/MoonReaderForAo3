package com.moonreader.app.data.repo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ReaderSettings(
    val font: String = "serif",          // serif | sans | mono
    val textSize: Float = 18f,
    val lineHeight: Float = 1.5f,
    val margin: Int = 18,
    val bgColor: Long = 0L,              // 0 = follow app theme
    val textColor: Long = 0L,            // 0 = follow app theme
    val fullscreenMode: Int = 1,         // 0 disabled, 1 one tap, 2 double tap
    val progressPosition: Int = 0,       // 0 top, 1 bottom, 2 left, 3 right
    val paragraphSpacing: Float = 1.1f,  // space after each paragraph, in multiples of the text size
    val selectableText: Boolean = false,
    val keepScreenOn: Boolean = false,
    val statusBarInFullscreen: Boolean = false,
    val useWorkColors: Boolean = true,   // colours from the creator's work skin
)

@Serializable
data class AppSettings(
    val themeMode: Int = 0,              // 0 system, 1 light, 2 dark
    val accentColor: Long = 0xFF7E57C2,
    val statusScheme: Int = 0,           // reading-status colours: 0 magenta/blue, 1 orange/green, 2 purple/mint
    val showMature: Boolean = true,
    val showExplicit: Boolean = true,
    val notifications: Boolean = true,
    val queueLimit: Int = 20,
    val autoMarkRead: Boolean = true,
    /** Download works only visible to logged-in users? (Those downloads add the work to AO3 history.) */
    val allowLoggedInDownloads: Boolean = false,
    val reader: ReaderSettings = ReaderSettings(),
    val lastWorkId: Long = 0L,
    val lastReadAt: Long = 0L,           // when you last read in the app (for Firefox's "Keep reading")
    val downloadTreeUri: String = "",    // "" = app's internal storage
    val backupTreeUri: String = "",      // "" = ask every time
    // Firefox sync through a private GitHub Gist (token is stored separately, encrypted)
    val syncEnabled: Boolean = false,
    val syncGistId: String = "",
    val syncLogin: String = "",
    val syncLastAt: Long = 0L,
    val syncLastError: String = "",
    val syncApplied: Map<String, Long> = emptyMap(), // browser device id -> last change applied
    val syncInboxId: String = "",        // gist the extension writes its changes to
    val syncVersion: Int = 0,            // 2 = split gists + small change files
    /** Automatic background work (update checks, Firefox sync, automatic downloads) only on Wi-Fi. */
    val backgroundWifiOnly: Boolean = false,
    val lastSubsListFetch: Long = 0L,
    /** Refresh button on Updates: check every subscribed work (true) or only those due by activity. */
    val manualCheckAll: Boolean = true,
    /** Automatic checks while on Wi-Fi (or another unmetered network) check every subscribed work. */
    val wifiCheckAll: Boolean = false,
    val lastUpdateCheck: Long = 0L,
)

private val Context.settingsStore by preferencesDataStore(name = "app_settings")

class SettingsRepository(private val context: Context) {
    private val key = stringPreferencesKey("settings_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decode(s: String?): AppSettings =
        s?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() } ?: AppSettings()

    val flow: Flow<AppSettings> = context.settingsStore.data
        .catch { emit(emptyPreferences()) }
        .map { decode(it[key]) }
        .distinctUntilChanged()

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.settingsStore.edit { p -> p[key] = json.encodeToString(transform(decode(p[key]))) }
    }

    suspend fun replace(s: AppSettings) = update { s }
}
