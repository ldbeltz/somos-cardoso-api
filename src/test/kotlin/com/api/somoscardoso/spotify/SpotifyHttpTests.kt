package com.api.somoscardoso.spotify

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.web.server.ResponseStatusException

class SpotifyHttpTests {
  @Test
  fun `should send authenticated bounded requests and safely translate provider responses`() {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var status = 200
    var body = "{\"ok\":true}"
    var received = ""
    server.createContext("/") { exchange ->
      received =
          exchange.requestHeaders.getFirst("Authorization") +
              ":" +
              String(exchange.requestBody.readAllBytes())
      val bytes = body.toByteArray()
      exchange.sendResponseHeaders(status, if (status == 204) -1 else bytes.size.toLong())
      if (status != 204) exchange.responseBody.write(bytes)
      exchange.close()
    }
    server.start()
    val url = "http://127.0.0.1:${server.address.port}/"
    val http = SpotifyHttp()
    try {
      assertTrue(http.request("POST", url, "Bearer test", "payload").path("ok").asBoolean())
      assertEquals("Bearer test:payload", received)
      status = 204
      http.request("PUT", url, "Bearer test")
      status = 200
      body = "Playback paused"
      http.request("PUT", url, "Bearer test")
      body = "bad-json"
      assertEquals(
          502,
          assertThrows(ResponseStatusException::class.java) {
                http.request("GET", url, "Bearer test")
              }
              .statusCode
              .value(),
      )
      for (code in listOf(400, 401, 403, 404, 429, 500)) {
        status = code
        val error =
            assertThrows(ResponseStatusException::class.java) {
              SpotifyHttp().request("POST", url, "Basic test", "a=b", true)
            }
        assertEquals(if (code == 500) 502 else code, error.statusCode.value())
        assertFalse(error.reason.orEmpty().contains("bad-json"))
      }
      status = 429
      assertThrows(ResponseStatusException::class.java) { http.request("GET", url, "Bearer test") }
      assertThrows(ResponseStatusException::class.java) { http.request("GET", url, "Bearer test") }
      val fresh = SpotifyHttp()
      Thread.currentThread().interrupt()
      assertThrows(ResponseStatusException::class.java) { fresh.request("GET", url, "Bearer test") }
      assertTrue(Thread.interrupted())
    } finally {
      Thread.interrupted()
      server.stop(0)
    }
    assertThrows(ResponseStatusException::class.java) {
      SpotifyHttp().request("GET", url, "Bearer test")
    }
  }
}
