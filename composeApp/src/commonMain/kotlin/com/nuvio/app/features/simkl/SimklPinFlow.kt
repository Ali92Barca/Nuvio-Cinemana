package com.nuvio.app.features.simkl

import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val pinJson = Json { ignoreUnknownKeys = true }
private val pinPattern = Regex("[a-zA-Z0-9]{4,12}")

@Serializable
private data class SimklPinPayload(
    val result: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_url") val verificationUrl: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val interval: Long? = null,
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("device_code") val deviceCode: String? = null,
)

internal data class SimklPinSession(
    val code: String,
    val url: String,
    val deadline: Long,
    val intervalMs: Long,
    val deviceCode: String? = null,
)

internal data class SimklDeviceAccess(val token: String, val expiresAt: Long, val refreshToken: String?)

internal fun parseSimklDeviceAccess(body: String, now: Long): SimklDeviceAccess? {
    val token = pinJson.decodeFromString<SimklPinPayload>(body)
    val access = token.accessToken?.takeIf(String::isNotBlank) ?: return null
    val expiry = token.expiresIn?.takeIf { it in 1..31_536_000 } ?: return null
    return SimklDeviceAccess(access, now + expiry * 1000, token.refreshToken?.takeIf(String::isNotBlank))
}

internal suspend fun awaitSimklDeviceToken(
    session: SimklPinSession,
    now: () -> Long,
    wait: suspend (Long) -> Unit = { delay(it) },
    poll: suspend (String) -> String,
): SimklDeviceAccess? {
    val deviceCode = session.deviceCode ?: return null
    var intervalMs = session.intervalMs
    while (session.deadline - now() > intervalMs) {
        wait(intervalMs)
        if (now() >= session.deadline) return null
        val body = try {
            poll(deviceCode)
        } catch (error: SimklApiException) {
            when (error.errorCode) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    intervalMs += 5_000
                    continue
                }
                "expired_token", "access_denied" -> return null
                else -> throw error
            }
        }
        return parseSimklDeviceAccess(body, now())
    }
    return null
}

internal fun parseSimklPinSession(body: String, now: Long, deviceFlow: Boolean = false): SimklPinSession? {
    val payload = runCatching { pinJson.decodeFromString<SimklPinPayload>(body) }.getOrNull() ?: return null
    if (deviceFlow) {
        if (payload.result != null || payload.deviceCode.isNullOrBlank()) return null
    } else if (payload.result != "OK" || payload.deviceCode != null) return null
    val code = payload.userCode?.takeIf {
        pinPattern.matches(it) || (deviceFlow && Regex("[a-zA-Z0-9]{4}-[a-zA-Z0-9]{4}").matches(it))
    } ?: return null
    val link = payload.verificationUrl ?: payload.verificationUri ?: return null
    if (!link.matches(Regex("https://(?:www\\.)?simkl\\.com/pin/?"))) return null
    val expiry = payload.expiresIn?.takeIf { it in 1..3600 } ?: return null
    val interval = payload.interval?.takeIf { it in 1..300 } ?: return null
    val completeUrl = payload.verificationUriComplete?.takeIf {
        deviceFlow && it in setOf("https://simkl.com/pin?user_code=$code", "https://www.simkl.com/pin?user_code=$code")
    }
    return SimklPinSession(code, completeUrl ?: link, now + expiry * 1000, interval * 1000, payload.deviceCode)
}

internal suspend fun awaitSimklPinToken(
    session: SimklPinSession,
    now: () -> Long,
    wait: suspend (Long) -> Unit = { delay(it) },
    poll: suspend (String) -> String,
): String? {
    while (now() + session.intervalMs < session.deadline) {
        wait(session.intervalMs)
        if (now() >= session.deadline) return null
        val response = pinJson.decodeFromString<SimklPinPayload>(poll(session.code))
        if (response.deviceCode != null) return null
        when (response.result) {
            "KO" -> continue
            "OK" -> return response.accessToken?.takeIf { it.isNotBlank() }
            else -> return null
        }
    }
    return null
}
