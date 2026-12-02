package com.api.somoscardoso.spotify

import jakarta.servlet.http.HttpSession
import java.net.URI
import java.security.MessageDigest
import java.security.Principal
import java.time.Clock
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.server.ResponseStatusException

internal data class SpotifyOAuthState(
    val value: String,
    val userId: UUID,
    val createdAt: java.time.Instant,
) : java.io.Serializable

@RestController
@RequestMapping("/api/v1/spotify")
class SpotifyController(
    private val gateway: SpotifyGateway,
    private val config: SpotifyConfiguration,
    private val clock: Clock,
) {
  private val logger = LoggerFactory.getLogger(javaClass)

  @GetMapping("/status")
  fun status(principal: Principal) = gateway.status(UUID.fromString(principal.name))

  @PostMapping("/disconnect")
  @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
  fun disconnect(principal: Principal) = gateway.disconnect(UUID.fromString(principal.name))

  @GetMapping("/devices")
  fun devices(principal: Principal) = gateway.devices(UUID.fromString(principal.name))

  @GetMapping("/authorize")
  fun authorize(principal: Principal, session: HttpSession): ResponseEntity<Void> {
    config.requireConfigured()
    val state = UUID.randomUUID().toString() + UUID.randomUUID().toString()
    synchronized(session) {
      session.setAttribute(
          STATE,
          SpotifyOAuthState(state, UUID.fromString(principal.name), clock.instant()),
      )
    }
    val params =
        linkedMapOf(
            "response_type" to "code",
            "client_id" to config.clientId,
            "redirect_uri" to config.redirectUri,
            "state" to state,
            "scope" to "user-read-playback-state user-modify-playback-state user-read-private",
        )
    return redirect(
        "https://accounts.spotify.com/authorize?" +
            params.entries.joinToString("&") { "${it.key}=${SpotifyGateway.encode(it.value)}" }
    )
  }

  @GetMapping("/callback")
  fun callback(
      principal: Principal,
      session: HttpSession,
      @RequestParam(required = false) state: String?,
      @RequestParam(required = false) code: String?,
      @RequestParam(required = false) error: String?,
  ): ResponseEntity<Void> {
    val expected =
        synchronized(session) {
          (session.getAttribute(STATE) as? SpotifyOAuthState).also {
            session.removeAttribute(STATE)
          }
        }
    var failure =
        when {
          expected == null -> "session_missing"
          state == null || expected.userId != UUID.fromString(principal.name) -> "state_invalid"
          !clock.instant().isBefore(expected.createdAt.plusSeconds(600)) -> "state_expired"
          !MessageDigest.isEqual(expected.value.toByteArray(), state.toByteArray()) ->
              "state_invalid"
          error != null -> "authorization_denied"
          code.isNullOrBlank() -> "code_missing"
          else -> null
        }
    if (failure == null) {
      try {
        gateway.connect(UUID.fromString(principal.name), requireNotNull(code))
      } catch (error: SpotifyConnectionException) {
        failure = "${error.step}_${error.statusCode.value()}"
      } catch (_: ResponseStatusException) {
        failure = "provider_error"
      }
    }
    val suffix =
        if (failure == null) "spotify=connected"
        else {
          // Fixed internal code only: never log the callback URL, authorization code, or tokens.
          logger.warn("Spotify account linking failed: {}", failure)
          "spotify_error=$failure&spotify=error"
        }
    return redirect(config.frontendUrl.trimEnd('/') + "/musical-bingo?$suffix")
  }

  private fun redirect(url: String) =
      ResponseEntity.status(302)
          .location(URI(url))
          .header("Cache-Control", "no-store")
          .build<Void>()

  companion object {
    private const val STATE = "spotify.oauth.state"
  }
}
