package com.cairnapp.cairnreader.models

import kotlin.time.Instant
import kotlinx.serialization.Serializable

// User service wire types (services/users/api/openapi.yaml).

@Serializable
data class User(
    val id: String,
    /** Omitted for device-only accounts. */
    val email: String? = null,
    val emailVerified: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val lastLoginAt: Instant? = null,
)

/** Returned by login, register and token refresh. */
@Serializable
data class AuthResponse(
    val user: User,
    val accessToken: String,
    /** Opaque, not a JWT. */
    val refreshToken: String,
    /** Access token lifetime in seconds. */
    val expiresIn: Int,
)

/** Body of `POST /auth/login` and `POST /auth/register`. */
@Serializable
data class EmailCredentials(val email: String, val password: String)

/**
 * Body of `POST /auth/login/mobile` and `POST /auth/register/mobile`. The field keeps its Expo name
 * on the wire (`expo_device_id`); the Android value is `Settings.Secure.ANDROID_ID`.
 */
@Serializable
data class DeviceCredentials(val expoDeviceId: String)

/** Body of `POST /auth/refresh` and `POST /auth/logout`. */
@Serializable
data class RefreshTokenRequest(val refreshToken: String)

/** Body of `PUT /user/{id}/password`. */
@Serializable
data class ChangePasswordRequest(val currentPassword: String, val newPassword: String)
