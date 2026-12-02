package com.api.somoscardoso.musicalbingo

import java.time.Clock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class BingoRoundTimer(
    private val rounds: BingoRoundRepository,
    private val service: BingoService,
    private val clock: Clock,
) {
  private val logger = LoggerFactory.getLogger(javaClass)

  @Scheduled(fixedDelay = 1000)
  fun settleDueRounds() {
    rounds
        .findTop50ByEndsAtLessThanEqualAndRevealedAtIsNullAndStartedAtIsNotNullOrderByEndsAtAsc(
            clock.instant()
        )
        .forEach {
          try {
            service.finishDue(it.bingoId)
          } catch (error: RuntimeException) {
            logger.warn(
                "Failed to settle Musical Bingo round {}. It will be retried.",
                it.id,
                error,
            )
          }
        }
  }
}
