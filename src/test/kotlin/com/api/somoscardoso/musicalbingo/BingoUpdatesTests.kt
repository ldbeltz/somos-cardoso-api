package com.api.somoscardoso.musicalbingo

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import org.junit.jupiter.api.Test
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

class BingoUpdatesTests {
  @Test
  fun `should remove stale streams without interrupting the remaining players`() {
    val updates = BingoUpdates()
    val disconnected = mockk<SseEmitter>()
    val completed = mockk<SseEmitter>()
    val active = mockk<SseEmitter>(relaxed = true)
    every { disconnected.send(any<SseEmitter.SseEventBuilder>()) } throws
        IOException("disconnected")
    every { completed.send(any<SseEmitter.SseEventBuilder>()) } throws
        IllegalStateException("completed")
    @Suppress("UNCHECKED_CAST")
    val streams =
        ReflectionTestUtils.getField(updates, "subscribers") as MutableMap<SseEmitter, Long>
    streams.putAll(mapOf(disconnected to 1L, completed to 1L, active to 1L))

    updates.keepAlive()
    updates.keepAlive()

    verify(exactly = 1) { disconnected.send(any<SseEmitter.SseEventBuilder>()) }
    verify(exactly = 1) { completed.send(any<SseEmitter.SseEventBuilder>()) }
    verify(exactly = 2) { active.send(any<SseEmitter.SseEventBuilder>()) }
  }
}
