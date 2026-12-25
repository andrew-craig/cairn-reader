package com.cairnapp.cairnreader.services

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The backend the app talks to: [DEFAULT_URL] unless the user saved another server, which is kept
 * in the app's preferences.
 */
class ServerConfig(private val preferences: DataStore<Preferences>) {
    suspend fun url(): String = preferences.data.first()[KEY] ?: DEFAULT_URL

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

        /**
         * Whether [url] names a server on the local network, which Android 17 lets an app reach only
         * with the user's permission: a private or link-local address, a `.local` name or a single
         * label (`nas`). Goes by the text alone, without a lookup, so a public name that resolves to a
         * private address is not recognised.
         */
        fun isLocalNetwork(url: String): Boolean {
            // Canonical: lowercase, IPv6 without brackets, an IPv4-mapped address as IPv4.
            val host = url.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
            if (':' in host) {
                // fe80::/10 (link-local) and fc00::/7 (unique local).
                val first = host.substringBefore(':').toIntOrNull(16) ?: return false
                return first and 0xffc0 == 0xfe80 || first and 0xfe00 == 0xfc00
            }
            val octets = host.split('.').map { it.toIntOrNull() }
            if (octets.size == 4 && null !in octets) {
                val (first, second) = octets.filterNotNull()
                return first == 10 || first == 172 && second in 16..31 || first == 192 && second == 168 ||
                    first == 169 && second == 254
            }
            return host.endsWith(".local") || '.' !in host && host != "localhost"
        }
    }
}
