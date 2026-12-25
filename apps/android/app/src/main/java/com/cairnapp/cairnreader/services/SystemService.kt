package com.cairnapp.cairnreader.services

import kotlinx.serialization.Serializable

/** Backend metadata that is not tied to a session. */
class SystemService(private val client: HTTPClient) {
    /**
     * The version the server reports from `/health/live`, or null when it reports none (a
     * deployment that predates version embedding).
     */
    suspend fun serverVersion(): String? =
        client.send(HTTPRequest(HTTPRequest.Method.GET, "/health/live"), Health.serializer()).version

    @Serializable
    private data class Health(val version: String? = null)
}
