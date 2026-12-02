package com.api.somoscardoso.spotify

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

@Component
class SpotifyConfiguration(
    @Value("\${app.spotify.client.id:}") val clientId: String,
    @Value("\${app.spotify.client.secret:}") val clientSecret: String,
    @Value("\${app.spotify.token-encryption:}") private val encryptionKey: String,
    @Value("\${app.spotify.redirect-uri:}") val redirectUri: String,
    @Value("\${app.frontend-url}") val frontendUrl: String,
) {
  val configured: Boolean
    get() = clientId.isNotBlank() && clientSecret.isNotBlank() && keyBytes() != null

  private fun keyBytes(): ByteArray? = runCatching {
    Base64.getDecoder().decode(encryptionKey).takeIf { it.size == 32 }
  }
      .getOrNull()

  fun requireConfigured() {
    if (!configured)
        throw ResponseStatusException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "Spotify is not configured on this server.",
        )
  }

  fun encrypt(value: String): String {
    requireConfigured()
    val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(keyBytes()!!, "AES"),
        GCMParameterSpec(128, nonce),
    )
    return Base64.getEncoder()
        .encodeToString(nonce + cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
  }

  fun decrypt(value: String): String {
    requireConfigured()
    return try {
      val bytes = Base64.getDecoder().decode(value)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(
          Cipher.DECRYPT_MODE,
          SecretKeySpec(keyBytes()!!, "AES"),
          GCMParameterSpec(128, bytes.copyOfRange(0, 12)),
      )
      String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    } catch (_: Exception) {
      throw ResponseStatusException(HttpStatus.UNAUTHORIZED, "Reconnect your Spotify account.")
    }
  }
}
