package com.api.somoscardoso.spotify

import io.mockk.*
import java.time.*
import java.util.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpSession
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.json.JsonMapper

class SpotifyTests {
  private val now = Instant.parse("2026-11-25T10:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val key = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
  private val config =
      SpotifyConfiguration(
          "client",
          "secret",
          key,
          "https://app.test/api/v1/spotify/callback",
          "https://app.test",
      )
  private val repo = mockk<SpotifyAccountRepository>(relaxed = true)
  private val http = mockk<SpotifyHttp>()
  private val service = SpotifyGateway(repo, config, http, clock)
  private val user = UUID.randomUUID()
  private val id = "1234567890123456789012"
  private val mapper = JsonMapper.builder().build()

  private fun json(value: String) = mapper.readTree(value)

  private fun account() =
      SpotifyAccount(
          user,
          config.encrypt("access"),
          config.encrypt("refresh"),
          now.plusSeconds(3600),
          "DJ",
          true,
      )

  private fun stubAccount(): SpotifyAccount {
    val account = account()
    every { repo.findLockedByUserId(user) } returns account
    every { repo.save(any()) } answers { firstArg() }
    return account
  }

  @Test
  fun `should encrypt tokens with a fresh nonce and reject invalid configuration and corrupted data`() {
    val first = config.encrypt("secret token")
    assertNotEquals(first, config.encrypt("secret token"))
    assertEquals("secret token", config.decrypt(first))
    assertFalse(first.contains("secret token"))
    assertThrows(ResponseStatusException::class.java) { config.decrypt("broken") }
    for (key in listOf("", "not base64", Base64.getEncoder().encodeToString(ByteArray(3)))) {
      val invalid =
          SpotifyConfiguration("id", "secret", key, "https://app.test", "https://app.test")
      assertFalse(invalid.configured)
      assertThrows(ResponseStatusException::class.java) { invalid.requireConfigured() }
    }
  }

  @Test
  fun `should link encrypted account tokens and expose no tokens in status`() {
    every { http.request("POST", any(), any(), any(), true) } returns
        json("""{"access_token":"access","refresh_token":"refresh","expires_in":3600}""")
    every {
      http.request("GET", "https://api.spotify.com/v1/me", "Bearer access", null, false)
    } returns json("""{"display_name":"DJ","product":"premium"}""")
    every { repo.save(any()) } answers { firstArg() }
    service.connect(user, "authorization code")
    val saved = slot<SpotifyAccount>()
    verify { repo.save(capture(saved)) }
    assertEquals("access", config.decrypt(saved.captured.accessToken))
    assertEquals("refresh", config.decrypt(saved.captured.refreshToken))
    assertEquals(now.plusSeconds(3600), saved.captured.expiresAt)
    every { repo.findById(user) } returns Optional.of(saved.captured)
    assertEquals(SpotifyStatus(true, true, "DJ", true), service.status(user))
    every { repo.findById(user) } returns Optional.empty()
    assertEquals(SpotifyStatus(true, false), service.status(user))
    service.disconnect(user)
    verify { repo.deleteById(user) }
    every { http.request("POST", any(), any(), any(), true) } returns json("{}")
    assertThrows(ResponseStatusException::class.java) { service.connect(user, "bad code") }
  }

  @Test
  fun `should refresh expired tokens with rotation and retry an unauthorized API response only once`() {
    val account = stubAccount()
    account.expiresAt = now
    every { http.request("POST", any(), any(), any(), true) } returnsMany
        listOf(
            json("""{"access_token":"new","refresh_token":"rotated","expires_in":3600}"""),
            json("""{"access_token":"newer","expires_in":3600}"""),
        )
    every { http.request("GET", any(), any(), null, false) } throws
        ResponseStatusException(HttpStatus.UNAUTHORIZED) andThen
        json(
            """{"devices":[{"id":null},{"id":"pc","name":"Computer","type":"Computer","is_active":true,"is_restricted":false}]}"""
        )
    val devices = service.devices(user)
    assertEquals(listOf(SpotifyDevice("pc", "Computer", "Computer", true, false)), devices)
    assertEquals("rotated", config.decrypt(account.refreshToken))
    assertEquals("newer", config.decrypt(account.accessToken))
    verify(exactly = 2) { http.request("POST", any(), any(), any(), true) }
    every { http.request("GET", any(), any(), null, false) } throws
        ResponseStatusException(HttpStatus.FORBIDDEN)
    assertEquals(
        HttpStatus.FORBIDDEN,
        assertThrows(ResponseStatusException::class.java) { service.devices(user) }.statusCode,
    )
    every { http.request("GET", any(), any(), null, false) } throws
        ResponseStatusException(HttpStatus.UNAUTHORIZED)
    assertEquals(
        HttpStatus.CONFLICT,
        assertThrows(ResponseStatusException::class.java) { service.devices(user) }.statusCode,
    )
    every { repo.findLockedByUserId(user) } returns null
    assertEquals(
        HttpStatus.CONFLICT,
        assertThrows(ResponseStatusException::class.java) { service.devices(user) }.statusCode,
    )
  }

  @Test
  fun `should play one validated URI on the selected device and pause it`() {
    stubAccount()
    every { http.request("PUT", any(), any(), any(), false) } returns json("{}")
    service.play(user, "device /", "spotify:track:$id")
    verify {
      http.request(
          "PUT",
          "https://api.spotify.com/v1/me/player/play?device_id=device+%2F",
          "Bearer access",
          """{"uris":["spotify:track:$id"],"position_ms":0}""",
          false,
      )
    }
    service.pause(user, "device /")
    verify {
      http.request(
          "PUT",
          "https://api.spotify.com/v1/me/player/pause?device_id=device+%2F",
          "Bearer access",
          null,
          false,
      )
    }
    assertThrows(ResponseStatusException::class.java) { service.play(user, "pc", "injected\"uri") }
    assertThrows(ResponseStatusException::class.java) { service.pause(user, " ") }
    assertThrows(ResponseStatusException::class.java) {
      SpotifyGateway.requireDevice("x".repeat(201))
    }
    assertEquals(id, SpotifyGateway.resourceId("https://open.spotify.com/track/$id?si=ok", "track"))
    assertEquals(id, SpotifyGateway.resourceId("spotify:playlist:$id", "playlist"))
    for (link in
        listOf(
            "http://open.spotify.com/track/$id",
            "https://evil.test/track/$id",
            "https://open.spotify.com/playlist/$id",
            "https://x@open.spotify.com/track/$id",
            "[",
        )) {
      assertThrows(ResponseStatusException::class.java) { SpotifyGateway.resourceId(link, "track") }
    }
  }

  private fun track(id: String = this.id) =
      """{"type":"track","id":"$id","name":"Song","artists":[{"name":"Artist"}],"album":{"release_date":"1984-01-01"}}"""

  @Test
  fun `should bind single use OAuth state to the signed in user and expire it`() {
    val gateway = mockk<SpotifyGateway>(relaxed = true)
    val controller = SpotifyController(gateway, config, clock)
    val principal = java.security.Principal { user.toString() }
    val session = MockHttpSession()
    val authorization = controller.authorize(principal, session)
    assertEquals(302, authorization.statusCode.value())
    assertTrue(
        authorization.headers.location
            .toString()
            .startsWith("https://accounts.spotify.com/authorize?")
    )
    fun state() = session.getAttribute("spotify.oauth.state") as SpotifyOAuthState
    var value = state().value
    assertTrue(
        controller
            .callback(principal, session, value, "code", null)
            .headers
            .location
            .toString()
            .endsWith("spotify=connected")
    )
    verify(exactly = 1) { gateway.connect(user, "code") }
    assertTrue(
        controller
            .callback(principal, session, value, "code", null)
            .headers
            .location
            .toString()
            .endsWith("spotify=error")
    )
    controller.authorize(principal, session)
    value = state().value
    session.setAttribute("spotify.oauth.state", state().copy(createdAt = now.minusSeconds(601)))
    controller.callback(principal, session, value, "code", null)
    controller.authorize(principal, session)
    controller.callback(
        java.security.Principal { UUID.randomUUID().toString() },
        session,
        state().value,
        "code",
        null,
    )
    controller.authorize(principal, session)
    controller.callback(principal, session, "wrong", "code", null)
    controller.authorize(principal, session)
    controller.callback(principal, session, state().value, null, "access_denied")
    controller.authorize(principal, session)
    every { gateway.connect(user, any()) } throws ResponseStatusException(HttpStatus.BAD_GATEWAY)
    assertTrue(
        controller
            .callback(principal, session, state().value, "bad", null)
            .headers
            .location
            .toString()
            .endsWith("spotify=error")
    )
    controller.status(principal)
    controller.devices(principal)
    controller.disconnect(principal)
    verify(exactly = 1) {
      gateway.status(user)
      gateway.devices(user)
      gateway.disconnect(user)
    }
  }

  @Test
  fun `should identify token and profile failures without persisting an account or exposing secrets`() {
    every { http.request("POST", any(), any(), any(), true) } throws
        ResponseStatusException(HttpStatus.UNAUTHORIZED, "private-provider-response")
    val tokenError =
        assertThrows(SpotifyConnectionException::class.java) {
          service.connect(user, "private-code")
        }
    assertEquals("token", tokenError.step)
    assertEquals(HttpStatus.UNAUTHORIZED, tokenError.statusCode)
    assertFalse(tokenError.message.orEmpty().contains("private-provider-response"))
    every { http.request("POST", any(), any(), any(), true) } returns
        json("""{"access_token":"access","refresh_token":"refresh"}""")
    every { http.request("GET", "https://api.spotify.com/v1/me", any(), null, false) } throws
        ResponseStatusException(HttpStatus.FORBIDDEN, "private-provider-response")
    val profileError =
        assertThrows(SpotifyConnectionException::class.java) {
          service.connect(user, "private-code")
        }
    assertEquals("profile", profileError.step)
    assertEquals(HttpStatus.FORBIDDEN, profileError.statusCode)
    verify(exactly = 0) { repo.save(any()) }
  }

  @Test
  fun `should return actionable callback codes without reflecting callback data`() {
    val gateway = mockk<SpotifyGateway>(relaxed = true)
    val controller = SpotifyController(gateway, config, clock)
    val principal = java.security.Principal { user.toString() }
    val session = MockHttpSession()
    fun state(): String {
      controller.authorize(principal, session)
      return (session.getAttribute("spotify.oauth.state") as SpotifyOAuthState).value
    }
    fun code(location: String) =
        java.net
            .URI(location)
            .query
            .split("&")
            .first { it.startsWith("spotify_error=") }
            .substringAfter("=")
    state()
    assertEquals(
        "state_invalid",
        code(
            controller
                .callback(principal, session, null, "private-code", null)
                .headers
                .location
                .toString()
        ),
    )
    var value = state()
    assertEquals(
        "code_missing",
        code(
            controller.callback(principal, session, value, null, null).headers.location.toString()
        ),
    )
    for ((step, status) in
        listOf(
            "token" to HttpStatus.BAD_REQUEST,
            "token" to HttpStatus.UNAUTHORIZED,
            "profile" to HttpStatus.FORBIDDEN,
        )) {
      value = state()
      every { gateway.connect(user, any()) } throws
          SpotifyConnectionException(
              step,
              ResponseStatusException(status, "private-provider-response"),
          )
      val location =
          controller
              .callback(principal, session, value, "private-code", null)
              .headers
              .location
              .toString()
      assertEquals("${step}_${status.value()}", code(location))
      assertFalse(location.contains("private-code"))
      assertFalse(location.contains("private-provider-response"))
      assertFalse(location.contains(value))
    }
    value = state()
    assertEquals(
        "authorization_denied",
        code(
            controller
                .callback(principal, session, value, null, "private-provider-response")
                .headers
                .location
                .toString()
        ),
    )
  }

  @Test
  fun `should accept an uncertain pause only when Spotify confirms the selected device is paused`() {
    stubAccount()
    for (status in listOf(HttpStatus.NOT_FOUND, HttpStatus.FORBIDDEN, HttpStatus.BAD_GATEWAY)) {
      every { http.request("PUT", any(), any(), null, false) } throws
          ResponseStatusException(status)
      every {
        http.request("GET", "https://api.spotify.com/v1/me/player", any(), null, false)
      } returns json("""{"device":{"id":"computer"},"is_playing":false}""")
      service.pause(user, "computer")
    }
    verify(exactly = 3) {
      http.request("GET", "https://api.spotify.com/v1/me/player", any(), null, false)
    }
  }

  @Test
  fun `should keep the original pause failure when playback is active unknown or belongs to another device`() {
    stubAccount()
    val failure = ResponseStatusException(HttpStatus.NOT_FOUND)
    every { http.request("PUT", any(), any(), null, false) } throws failure
    for (state in
        listOf(
            "{}",
            """{"device":{"id":"other"},"is_playing":false}""",
            """{"device":{"id":"computer"},"is_playing":true}""",
            """{"device":{"id":"computer"}}""",
            """{"device":{"id":"computer"},"is_playing":null}""",
            """{"device":{"id":"computer"},"is_playing":0}""",
        )) {
      every {
        http.request("GET", "https://api.spotify.com/v1/me/player", any(), null, false)
      } returns json(state)
      assertSame(
          failure,
          assertThrows(ResponseStatusException::class.java) { service.pause(user, "computer") },
      )
    }
    every { http.request("GET", "https://api.spotify.com/v1/me/player", any(), null, false) } throws
        ResponseStatusException(HttpStatus.BAD_GATEWAY)
    assertSame(
        failure,
        assertThrows(ResponseStatusException::class.java) { service.pause(user, "computer") },
    )
  }
}
