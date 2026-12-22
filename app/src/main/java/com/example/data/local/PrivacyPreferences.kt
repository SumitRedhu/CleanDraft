package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.privacyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "cleandraft_privacy_prefs"
)

data class PrivacySettings(
    val stripMetadataOnExportDefault: Boolean = true,
    val stripActiveContentOnExportDefault: Boolean = false,
    val paranoidRasterExportDefault: Boolean = false,
    val biometricLockEnabled: Boolean = false,
    val flagSecureEnabled: Boolean = false
)

class PrivacyPreferences(private val context: Context) {

    private object Keys {
        val STRIP_METADATA_DEFAULT = booleanPreferencesKey("strip_metadata_on_export_default")
        val STRIP_ACTIVE_CONTENT_DEFAULT = booleanPreferencesKey("strip_active_content_on_export_default")
        val PARANOID_RASTER_EXPORT_DEFAULT = booleanPreferencesKey("paranoid_raster_export_default")
        val BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val FLAG_SECURE_ENABLED = booleanPreferencesKey("flag_secure_enabled")
    }

    val settings: Flow<PrivacySettings> = context.privacyDataStore.data.map { prefs ->
        PrivacySettings(
            stripMetadataOnExportDefault = prefs[Keys.STRIP_METADATA_DEFAULT] ?: true,
            stripActiveContentOnExportDefault = prefs[Keys.STRIP_ACTIVE_CONTENT_DEFAULT] ?: false,
            paranoidRasterExportDefault = prefs[Keys.PARANOID_RASTER_EXPORT_DEFAULT] ?: false,
            biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK_ENABLED] ?: false,
            flagSecureEnabled = prefs[Keys.FLAG_SECURE_ENABLED] ?: false
        )
    }

    suspend fun setStripMetadataOnExportDefault(enabled: Boolean) {
        context.privacyDataStore.edit { prefs ->
            prefs[Keys.STRIP_METADATA_DEFAULT] = enabled
        }
    }

    suspend fun setStripActiveContentOnExportDefault(enabled: Boolean) {
        context.privacyDataStore.edit { prefs ->
            prefs[Keys.STRIP_ACTIVE_CONTENT_DEFAULT] = enabled
        }
    }

    suspend fun setParanoidRasterExportDefault(enabled: Boolean) {
        context.privacyDataStore.edit { prefs ->
            prefs[Keys.PARANOID_RASTER_EXPORT_DEFAULT] = enabled
        }
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.privacyDataStore.edit { prefs ->
            prefs[Keys.BIOMETRIC_LOCK_ENABLED] = enabled
        }
    }

    suspend fun setFlagSecureEnabled(enabled: Boolean) {
        context.privacyDataStore.edit { prefs ->
            prefs[Keys.FLAG_SECURE_ENABLED] = enabled
        }
    }
}
