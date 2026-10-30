package com.meera.edits.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_prefs")

data class UserPrefs(val notificationAsked: Boolean = false, val lastTreeUri: String? = null)

@Singleton
class UserPrefsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val notificationAsked = booleanPreferencesKey("notification_asked")
    private val lastTree = stringPreferencesKey("last_tree_uri")

    val prefs: Flow<UserPrefs> = context.dataStore.data.map { p ->
        UserPrefs(p[notificationAsked] ?: false, p[lastTree])
    }

    suspend fun setNotificationAsked(value: Boolean) { context.dataStore.edit { it[notificationAsked] = value } }
    suspend fun setLastTreeUri(value: String) { context.dataStore.edit { it[lastTree] = value } }
}
