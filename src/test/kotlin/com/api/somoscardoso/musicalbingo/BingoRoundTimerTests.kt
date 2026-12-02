package com.api.somoscardoso.musicalbingo

import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test

class BingoRoundTimerTests {
  @Test
  fun `should continue settling the batch when a round needs to be retried`() {
    val now = Instant.parse("2026-06-01T12:00:00Z")
    val rounds = mockk<BingoRoundRepository>()
    val service = mockk<BingoService>()
    every {
      rounds.findTop50ByEndsAtLessThanEqualAndRevealedAtIsNullAndStartedAtIsNotNullOrderByEndsAtAsc(
          now
      )
    } returns
        listOf(
            BingoRound(id = 1, bingoId = 101, songId = 1, number = 1, bucket = "BRAZIL"),
            BingoRound(id = 2, bingoId = 102, songId = 2, number = 1, bucket = "EUROPE"),
        )
    every { service.finishDue(101) } throws IllegalStateException("Temporary database error")
    every { service.finishDue(102) } returns true

    BingoRoundTimer(rounds, service, Clock.fixed(now, ZoneOffset.UTC)).settleDueRounds()

    verifyOrder {
      service.finishDue(101)
      service.finishDue(102)
    }
  }
}
