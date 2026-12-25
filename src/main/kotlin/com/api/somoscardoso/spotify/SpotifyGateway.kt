package com.api.somoscardoso.spotify

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.Base64
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.JsonNode

internal class SpotifyConnectionException(val step: String, error: ResponseStatusException) :
    ResponseStatusException(error.statusCode, "Could not connect Spotify.")

interface SpotifyPlayback {
  fun play(userId: UUID, deviceId: String, trackUri: String)

  fun pause(userId: UUID, deviceId: String)
}

data class SpotifyStatus(
    val configured: Boolean,
    val connected: Boolean,
    val displayName: String? = null,
    val premium: Boolean? = null,
)

data class SpotifyDevice(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val isRestricted: Boolean,
)

@Service
@Transactional(noRollbackFor = [ResponseStatusException::class])
class SpotifyGateway(
    private val accounts: SpotifyAccountRepository,
    private val config: SpotifyConfiguration,
    private val http: SpotifyHttp,
    private val clock: Clock,
) : SpotifyPlayback {
  fun status(userId: UUID): SpotifyStatus {
    val account = accounts.findById(userId).orElse(null)
    return SpotifyStatus(config.configured, account != null, account?.displayName, account?.premium)
  }

  fun disconnect(userId: UUID) {
    accounts.deleteById(userId)
  }

  fun connect(userId: UUID, code: String) {
    config.requireConfigured()
    val token =
        connectionStep("token") {
          token(
              "grant_type=authorization_code&code=${encode(code)}&redirect_uri=${encode(config.redirectUri)}"
          )
        }
    val access = required(token, "access_token")
    val refresh = required(token, "refresh_token")
    val profile = connectionStep("profile") { http.request("GET", "$API/me", "Bearer $access") }
    accounts.save(
        SpotifyAccount(
            userId,
            config.encrypt(access),
            config.encrypt(refresh),
            clock.instant().plusSeconds(token.path("expires_in").asLong(3600)),
            profile.path("display_name").asString("").take(200),
            profile.path("product").asString("") == "premium",
        )
    )
  }

  private fun connectionStep(step: String, action: () -> JsonNode): JsonNode =
      try {
        action()
      } catch (error: ResponseStatusException) {
        throw SpotifyConnectionException(step, error)
      }

  fun devices(userId: UUID): List<SpotifyDevice> =
      api(userId, "GET", "/me/player/devices").path("devices").mapNotNull {
        val id = it.path("id").asString("")
        if (id.isBlank()) null
        else
            SpotifyDevice(
                id,
                it.path("name").asString("Spotify"),
                it.path("type").asString(""),
                it.path("is_active").asBoolean(false),
                it.path("is_restricted").asBoolean(false),
            )
      }

  override fun play(userId: UUID, deviceId: String, trackUri: String) {
    requireDevice(deviceId)
    if (!Regex("spotify:track:[A-Za-z0-9]{22}").matches(trackUri))
        throw ResponseStatusException(
            HttpStatus.BAD_REQUEST,
            "Use a Spotify track link for every song.",
        )
    api(
        userId,
        "PUT",
        "/me/player/play?device_id=${encode(deviceId)}",
        "{\"uris\":[\"$trackUri\"],\"position_ms\":0}",
    )
  }

  override fun pause(userId: UUID, deviceId: String) {
    requireDevice(deviceId)
    try {
      api(userId, "PUT", "/me/player/pause?device_id=${encode(deviceId)}")
    } catch (pauseError: ResponseStatusException) {
      // A command can be applied even if its acknowledgement fails, or arrive after a pause.
      val state =
          try {
            api(userId, "GET", "/me/player")
          } catch (_: ResponseStatusException) {
            throw pauseError
          }
      if (
          state.path("device").path("id").asString("") != deviceId ||
              !state.path("is_playing").isBoolean ||
              state.path("is_playing").asBoolean()
      )
          throw pauseError
    }
  }

  private fun api(userId: UUID, method: String, path: String, body: String? = null): JsonNode =
      try {
        authenticatedApi(userId, method, path, body)
      } catch (error: ResponseStatusException) {
        if (error.statusCode.value() == 401)
            throw ResponseStatusException(HttpStatus.CONFLICT, "Reconnect your Spotify account.")
        throw error
      }

  private fun authenticatedApi(
      userId: UUID,
      method: String,
      path: String,
      body: String?,
  ): JsonNode {
    config.requireConfigured()
    val account =
        accounts.findLockedByUserId(userId)
            ?: throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Connect your Spotify account first.",
            )
    if (!clock.instant().plusSeconds(30).isBefore(account.expiresAt)) refresh(account)
    return try {
      http.request(method, API + path, "Bearer ${config.decrypt(account.accessToken)}", body)
    } catch (error: ResponseStatusException) {
      if (error.statusCode.value() != 401) throw error
      refresh(account)
      http.request(method, API + path, "Bearer ${config.decrypt(account.accessToken)}", body)
    }
  }

  private fun refresh(account: SpotifyAccount) {
    val response =
        token(
            "grant_type=refresh_token&refresh_token=${encode(config.decrypt(account.refreshToken))}"
        )
    account.accessToken = config.encrypt(required(response, "access_token"))
    response
        .path("refresh_token")
        .asString("")
        .takeIf { it.isNotBlank() }
        ?.let { account.refreshToken = config.encrypt(it) }
    account.expiresAt = clock.instant().plusSeconds(response.path("expires_in").asLong(3600))
    accounts.save(account)
  }

  private fun token(body: String): JsonNode =
      http.request(
          "POST",
          "https://accounts.spotify.com/api/token",
          "Basic " +
              Base64.getEncoder()
                  .encodeToString("${config.clientId}:${config.clientSecret}".toByteArray(UTF_8)),
          body,
          true,
      )

  private fun required(node: JsonNode, field: String): String =
      node.path(field).asString("").takeIf { it.isNotBlank() }
          ?: throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Spotify response.")

  companion object {
    private const val API = "https://api.spotify.com/v1"

    fun encode(value: String): String = URLEncoder.encode(value, UTF_8)

    fun requireDevice(value: String) {
      if (value.isBlank() || value.length > 200)
          throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a Spotify device.")
    }

    private val resourcePattern = Regex("[A-Za-z0-9]{22}")

    fun resourceId(value: String, type: String): String =
        resourceIdOrNull(value, type)
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a Spotify $type link.")

    fun resourceIdOrNull(value: String, type: String): String? {
      val trimmed = value.trim()
      val uri = runCatching { URI(trimmed) }.getOrNull()
      val id =
          if (trimmed.startsWith("spotify:$type:")) trimmed.removePrefix("spotify:$type:")
          else if (uri?.scheme == "https" && uri.host == "open.spotify.com" && uri.userInfo == null)
              uri.path.removePrefix("/$type/")
          else ""
      return id.takeIf(resourcePattern::matches)
    }
  }
}
