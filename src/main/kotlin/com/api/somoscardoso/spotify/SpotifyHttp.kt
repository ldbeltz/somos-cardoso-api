package com.api.somoscardoso.spotify

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

@Component
class SpotifyHttp {
  private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
  @Volatile private var retryUntil = java.time.Instant.EPOCH
  private val mapper = JsonMapper.builder().build()

  fun request(
      method: String,
      url: String,
      authorization: String,
      body: String? = null,
      form: Boolean = false,
  ): JsonNode {
    if (java.time.Instant.now().isBefore(retryUntil))
        throw ResponseStatusException(
            HttpStatus.TOO_MANY_REQUESTS,
            "Spotify request limit reached. Wait before trying again.",
        )
    val request =
        HttpRequest.newBuilder(URI(url))
            .timeout(Duration.ofSeconds(12))
            .header("Authorization", authorization)
            .header(
                "Content-Type",
                if (form) "application/x-www-form-urlencoded" else "application/json",
            )
            .method(
                method,
                body?.let { HttpRequest.BodyPublishers.ofString(it) }
                    ?: HttpRequest.BodyPublishers.noBody(),
            )
            .build()
    val response =
        try {
          client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (_: InterruptedException) {
          Thread.currentThread().interrupt()
          throw ResponseStatusException(
              HttpStatus.BAD_GATEWAY,
              "Spotify request interrupted. Try again.",
          )
        } catch (_: Exception) {
          throw ResponseStatusException(
              HttpStatus.BAD_GATEWAY,
              "Could not reach Spotify. Try again.",
          )
        }
    if (response.statusCode() == 429) {
      val seconds =
          response
              .headers()
              .firstValue("Retry-After")
              .orElse("30")
              .toLongOrNull()
              ?.coerceIn(1, 3600) ?: 30
      retryUntil = java.time.Instant.now().plusSeconds(seconds)
    }
    if (response.statusCode() !in 200..299) {
      val status =
          when (response.statusCode()) {
            400 -> HttpStatus.BAD_REQUEST
            401 -> HttpStatus.UNAUTHORIZED
            403 -> HttpStatus.FORBIDDEN
            404 -> HttpStatus.NOT_FOUND
            429 -> HttpStatus.TOO_MANY_REQUESTS
            else -> HttpStatus.BAD_GATEWAY
          }
      val message =
          when (status) {
            HttpStatus.UNAUTHORIZED -> "Reconnect your Spotify account."
            HttpStatus.FORBIDDEN ->
                "Spotify denied access. Check Premium and app access permissions."
            HttpStatus.NOT_FOUND ->
                "Spotify device or playlist unavailable. Open Spotify and refresh devices."
            HttpStatus.TOO_MANY_REQUESTS ->
                "Spotify request limit reached. Wait before trying again."
            else -> "Spotify could not complete the request. Try again."
          }
      throw ResponseStatusException(status, message)
    }
    // Spotify's player PUT commands have no JSON response contract.
    return if (method == "PUT" || response.body().isBlank()) mapper.createObjectNode()
    else
        try {
          mapper.readTree(response.body())
        } catch (_: Exception) {
          throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Spotify response.")
        }
  }
}
