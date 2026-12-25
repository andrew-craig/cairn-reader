package com.cairnapp.cairnreader.services

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The backend the app talks to: [DEFAULT_URL] unless the user saved another server, which is kept
 * in the app's preferences.
 */
class ServerConfig(private val preferences: DataStore<Preferences>) {
    /** The server's URL now and after each change. */
    val urls: Flow<String> = preferences.data.map { it[KEY] ?: DEFAULT_URL }.distinctUntilChanged()

    suspend fun url(): String = urls.first()

    /**
     * Saves [input] (normalized: trimmed, trailing slashes dropped, `https://` added when there is
     * no scheme; empty means the default). Returns whether the server changed.
     *
     * Tokens belong to the server that issued them, so a `true` result means the caller must clear
     * the session. Settings change the server through [AuthService], which does that.
     */
    suspend fun setURL(input: String): Boolean {
        val newURL = normalize(input)
        var changed = false
        preferences.edit { values ->
            changed = newURL != (values[KEY] ?: DEFAULT_URL)
            if (newURL == DEFAULT_URL) values.remove(KEY) else values[KEY] = newURL
        }
        return changed
    }

    companion object {
        const val DEFAULT_URL = "https://cairnreader.app"
        val KEY = stringPreferencesKey("serverURL")

        fun normalize(input: String): String {
            var text = input.trim().trimEnd('/')
            if (!text.contains(Regex("^https?://", RegexOption.IGNORE_CASE))) {
                // Drop a partial scheme such as "https:" or "http:/".
                val host = text.replace(Regex("^https?:/*", RegexOption.IGNORE_CASE), "")
                text = if (host.isEmpty()) "" else "https://$host"
            }
            return if (text.toHttpUrlOrNull() == null) DEFAULT_URL else text
        }
    }
}
