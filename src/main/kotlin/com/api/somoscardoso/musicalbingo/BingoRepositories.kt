package com.api.somoscardoso.musicalbingo

import jakarta.persistence.LockModeType
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface BingoSongRepository : JpaRepository<BingoSong, Long>

interface MusicalBingoRepository : JpaRepository<MusicalBingo, Long> {
  fun findByCode(code: String): MusicalBingo?

  fun findAllByLockedFalseAndPhaseNotOrderByIdDesc(phase: BingoPhase): List<MusicalBingo>

  fun findAllByPhase(phase: BingoPhase): List<MusicalBingo>

  fun findAllByPhaseNot(phase: BingoPhase): List<MusicalBingo>

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select b from MusicalBingo b where b.id = :id")
  fun lockById(@Param("id") id: Long): MusicalBingo?
}

interface BingoMemberRepository : JpaRepository<BingoMember, Long> {
  @Modifying
  @Query("delete from BingoMember m where m.bingoId = :bingoId")
  fun deleteForRoom(@Param("bingoId") bingoId: Long): Int

  fun findAllByBingoId(bingoId: Long): List<BingoMember>

  fun findByBingoIdAndPlayerId(bingoId: Long, playerId: UUID): BingoMember?

  fun findAllByPlayerId(playerId: UUID): List<BingoMember>
}

interface BingoRoundRepository : JpaRepository<BingoRound, Long> {
  @Modifying
  @Query("delete from BingoRound r where r.bingoId = :bingoId")
  fun deleteForRoom(@Param("bingoId") bingoId: Long): Int

  fun findAllByBingoIdOrderByNumberAsc(bingoId: Long): List<BingoRound>

  fun findFirstByBingoIdOrderByNumberDesc(bingoId: Long): BingoRound?

  fun findTop50ByEndsAtLessThanEqualAndRevealedAtIsNullAndStartedAtIsNotNullOrderByEndsAtAsc(
      now: Instant
  ): List<BingoRound>
}

interface BingoGuessRepository : JpaRepository<BingoGuess, Long> {
  @Modifying
  @Query(
      "delete from BingoGuess g where g.roundId in (select r.id from BingoRound r where r.bingoId = :bingoId)"
  )
  fun deleteForRoom(@Param("bingoId") bingoId: Long): Int

  fun findAllByRoundId(roundId: Long): List<BingoGuess>

  fun findByRoundIdAndPlayerId(roundId: Long, playerId: UUID): BingoGuess?
}

interface BingoScoreRepository : JpaRepository<BingoScore, Long> {
  @Modifying
  @Query("delete from BingoScore s where s.bingoId = :bingoId")
  fun deleteForRoom(@Param("bingoId") bingoId: Long): Int

  fun findAllByBingoId(bingoId: Long): List<BingoScore>

  fun findByBingoIdAndPlayerIdAndBucket(bingoId: Long, playerId: UUID, bucket: String): BingoScore?
}

interface BingoWinRepository : JpaRepository<BingoWin, Long> {
  fun findAllByBingoIdOrderByIdAsc(bingoId: Long): List<BingoWin>

  @Modifying
  @Query("delete from BingoWin w where w.bingoId = :bingoId")
  fun deleteForRoom(@Param("bingoId") bingoId: Long): Int
}
