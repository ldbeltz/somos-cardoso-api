package com.api.somoscardoso.musicalbingo

import com.api.somoscardoso.player.Player
import com.api.somoscardoso.player.PlayerRepository
import com.api.somoscardoso.spotify.SpotifyGateway
import com.api.somoscardoso.spotify.SpotifyPlayback
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.Year
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class BingoService(
    private val bingos: MusicalBingoRepository,
    private val songs: BingoSongRepository,
    private val members: BingoMemberRepository,
    private val rounds: BingoRoundRepository,
    private val guesses: BingoGuessRepository,
    private val scores: BingoScoreRepository,
    private val players: PlayerRepository,
    private val clock: Clock,
    private val events: ApplicationEventPublisher,
    private val spotify: SpotifyPlayback,
    private val wins: BingoWinRepository,
) {
  private val logger = LoggerFactory.getLogger(javaClass)

  @Transactional(readOnly = true)
  fun list(subject: String): List<BingoSummary> {
    val ids = members.findAllByPlayerId(player(subject).id).map { it.bingoId }
    val sizes = roomSizes(ids)
    return bingos
        .findAllById(ids)
        .sortedByDescending { it.id }
        .map {
          val id = requireNotNull(it.id)
          BingoSummary(
              id,
              it.name,
              it.code,
              it.type,
              it.phase,
              sizes[id] ?: 0,
              it.regionFilters.toSet(),
          )
        }
  }

  @Transactional(readOnly = true)
  fun available(subject: String): List<AvailableBingo> {
    val joined = members.findAllByPlayerId(player(subject).id).map { it.bingoId }.toSet()
    val open =
        bingos.findAllByLockedFalseAndPhaseNotOrderByIdDesc(BingoPhase.FINISHED).filter {
          it.id !in joined
        }
    val sizes = roomSizes(open.map { requireNotNull(it.id) })
    return open.map {
      AvailableBingo(
          requireNotNull(it.id),
          it.name,
          it.type,
          it.phase,
          sizes[it.id] ?: 0,
          it.regionFilters.toSet(),
      )
    }
  }

  private fun roomSizes(ids: List<Long>): Map<Long, Int> =
      if (ids.isEmpty()) emptyMap()
      else members.roomSizes(ids).associate { it.roomId to it.total.toInt() }

  fun joinOpen(id: Long, subject: String) {
    val bingo = lock(id)
    val me = player(subject)
    if (bingo.locked) fail(HttpStatus.FORBIDDEN, "This room is locked. Join using its code.")
    addMember(bingo, me.id)
  }

  fun setLocked(id: Long, subject: String, input: BingoLockInput): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    bingo.locked = input.locked
    return changed(bingo, bingo.djId)
  }

  fun create(subject: String, input: CreateBingo): BingoRoom {
    val dj = player(subject)
    val name = required(input.name, "Room name", 120)
    input.durationSeconds?.let {
      check(it in listOf(30, 45, 60), "Use 30, 45, 60 seconds or manual stop")
    }
    check(input.targetPoints in 1..100, "Target points must be between 1 and 100")
    val catalog =
        songs
            .drawCatalog()
            .filter { input.regionFilters.isEmpty() || it.region in input.regionFilters }
            .distinctBy(::songIdentity)
    conflict(
        catalog.isNotEmpty(),
        if (input.regionFilters.isEmpty())
            "The song catalog is empty. Ask the administrator to add songs."
        else "No songs match the selected regions.",
    )
    catalog.forEach {
      required(it.name, "Song name", 200)
      required(it.artist, "Artist", 200)
      validateYear(it.year)
      link(it.link)
    }
    if (input.playbackMode == BingoPlaybackMode.SPOTIFY) {
      SpotifyGateway.requireDevice(input.deviceId.orEmpty())
      catalog.forEach { SpotifyGateway.resourceId(it.link.orEmpty(), "track") }
    }
    val bingo =
        bingos.save(
            MusicalBingo(
                name = name,
                code =
                    UUID.randomUUID().toString().replace("-", "").take(12).uppercase(Locale.ROOT),
                type = input.type,
                djId = dj.id,
                targetPoints = input.targetPoints,
                durationSeconds = input.durationSeconds,
                playbackMode = input.playbackMode,
                locked = input.locked,
                regionFilters = input.regionFilters.toMutableSet(),
                deviceId =
                    if (input.playbackMode == BingoPlaybackMode.SPOTIFY) input.deviceId else null,
            ),
        )
    members.save(BingoMember(bingoId = requireNotNull(bingo.id), playerId = dj.id))
    return view(bingo, dj.id, catalog.size)
  }

  fun join(subject: String, input: JoinBingo): Long {
    val bingo =
        bingos.findByCode(input.code.trim().uppercase(Locale.ROOT))
            ?: fail(HttpStatus.NOT_FOUND, "Room code not found")
    val joining = player(subject)
    addMember(bingo, joining.id)
    return requireNotNull(bingo.id)
  }

  @Transactional(readOnly = true)
  fun checkAccess(id: Long, subject: String) {
    find(id)
    requireMember(id, player(subject).id)
  }

  @Transactional(readOnly = true)
  fun room(id: Long, subject: String): BingoRoom {
    val bingo = find(id)
    val me = player(subject).id
    requireMember(id, me)
    return view(bingo, me)
  }

  @Transactional(readOnly = true)
  fun candidates(id: Long, subject: String): List<BingoCandidate> {
    host(find(id), subject)
    val joined = members.findAllByBingoId(id).map { it.playerId }.toSet()
    return players
        .findAll()
        .filter { it.id !in joined }
        .mapNotNull { it.user?.let { account -> BingoCandidate(account.id, account.name) } }
        .sortedBy { it.name }
  }

  fun add(id: Long, subject: String, input: AddBingoPlayer): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    val candidate =
        players.findByUserId(input.userId) ?: fail(HttpStatus.NOT_FOUND, "Player account not found")
    addMember(bingo, candidate.id)
    return view(bingo, bingo.djId)
  }

  fun addGuest(id: Long, subject: String, input: AddBingoGuest): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    requireBetweenRounds(bingo)
    val name = required(input.name, "Player name", 100)
    conflict(members.findAllByBingoId(id).size < 50, "The room is full")
    val guest = players.save(Player(name = name, bingoRoomId = id))
    addMember(bingo, guest.id)
    return view(bingo, bingo.djId)
  }

  fun prepare(id: Long, subject: String): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    requireBetweenRounds(bingo)
    conflict(members.findAllByBingoId(id).size >= 2, "Add at least one player before starting")
    val previous = rounds.findAllByBingoIdOrderByNumberAsc(id)
    val left = remaining(bingo, previous)
    val eligible = left.groupBy { BingoBuckets.of(it, bingo.type) }
    conflict(eligible.isNotEmpty(), "The song catalog has no songs left")
    val bucket = eligible.keys.random()
    val songId = requireNotNull(eligible.getValue(bucket).random().id)
    rounds.save(
        BingoRound(bingoId = id, songId = songId, number = previous.size + 1, bucket = bucket)
    )
    bingo.phase = BingoPhase.PREPARED
    events.publishEvent(BingoChanged(id))
    return view(bingo, bingo.djId, left.size - 1)
  }

  fun start(id: Long, subject: String, action: BingoRoundAction): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    val round = currentRound(id, action.roundId)
    conflict(bingo.phase == BingoPhase.PREPARED, "Prepare a round before starting")
    if (bingo.playbackMode == BingoPlaybackMode.SPOTIFY) {
      val track =
          SpotifyGateway.resourceId(songs.getReferenceById(round.songId).link.orEmpty(), "track")
      spotify.play(UUID.fromString(subject), requireNotNull(bingo.deviceId), "spotify:track:$track")
    }
    bingo.playbackError = null
    val now = clock.instant()
    round.startedAt = now
    round.endsAt = bingo.durationSeconds?.let { now.plusSeconds(it.toLong()) }
    bingo.phase = BingoPhase.PLAYING
    return changed(bingo, bingo.djId)
  }

  fun guess(id: Long, subject: String, input: BingoGuessInput) {
    val bingo = lock(id)
    val me = player(subject).id
    requireMember(id, me)
    if (me == bingo.djId) fail(HttpStatus.FORBIDDEN, "The DJ cannot guess")
    val round = currentRound(id, input.roundId)
    conflict(
        bingo.phase == BingoPhase.PLAYING &&
            round.endsAt?.let { clock.instant().isBefore(it) } != false,
        "Guessing is closed",
    )
    validateYear(input.year)
    val previous = guesses.findByRoundIdAndPlayerId(input.roundId, me)
    if (previous == null)
        guesses.save(BingoGuess(roundId = input.roundId, playerId = me, year = input.year))
    else previous.year = input.year
  }

  fun finish(id: Long, subject: String, action: BingoRoundAction): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    val round = currentRound(id, action.roundId)
    if (round.revealedAt != null) return view(bingo, bingo.djId)
    conflict(bingo.phase == BingoPhase.PLAYING, "Start the round before revealing it")
    if (bingo.playbackMode == BingoPlaybackMode.SPOTIFY && round.endsAt == null)
        round.endsAt = clock.instant()
    if (stopPlayback(bingo)) reveal(bingo, round)
    return view(bingo, bingo.djId)
  }

  fun finishDue(id: Long): Boolean {
    val bingo = bingos.lockById(id) ?: return false
    if (bingo.phase != BingoPhase.PLAYING) return false
    val round = rounds.findFirstByBingoIdOrderByNumberDesc(id) ?: return false
    val deadline = round.endsAt ?: return false
    if (clock.instant().isBefore(deadline)) return false
    if (!stopPlayback(bingo)) return false
    reveal(bingo, round)
    return true
  }

  fun device(id: Long, subject: String, input: BingoDeviceInput): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    conflict(
        bingo.phase in listOf(BingoPhase.LOBBY, BingoPhase.REVEALED, BingoPhase.PREPARED),
        "Cannot change the device during playback",
    )
    check(bingo.playbackMode == BingoPlaybackMode.SPOTIFY, "This room uses manual playback")
    SpotifyGateway.requireDevice(input.deviceId)
    bingo.deviceId = input.deviceId
    bingo.playbackError = null
    return changed(bingo, bingo.djId)
  }

  private fun stopPlayback(bingo: MusicalBingo): Boolean {
    if (bingo.playbackMode == BingoPlaybackMode.MANUAL) return true
    try {
      val userId =
          players.findById(bingo.djId).orElseThrow().user?.id
              ?: fail(HttpStatus.CONFLICT, "DJ account not found")
      spotify.pause(userId, requireNotNull(bingo.deviceId))
      bingo.playbackError = null
      return true
    } catch (error: ResponseStatusException) {
      val message =
          "Could not confirm that Spotify stopped. Check the DJ device and retry Stop and reveal."
      if (bingo.playbackError != message) {
        bingo.playbackError = message
        logger.warn(
            "Spotify pause could not be confirmed for bingo {} (HTTP {}).",
            bingo.id,
            error.statusCode.value(),
        )
        events.publishEvent(BingoChanged(requireNotNull(bingo.id)))
      }
      return false
    }
  }

  fun settings(id: Long, subject: String, input: BingoSettingsInput): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    requireBetweenRounds(bingo)
    val name = required(input.name, "Room name", 120)
    check(
        input.durationSeconds == null || input.durationSeconds in listOf(30, 45, 60),
        "Use 30, 45, 60 seconds or manual stop",
    )
    check(input.targetPoints in 1..100, "Target points must be between 1 and 100")
    bingo.name = name
    bingo.durationSeconds = input.durationSeconds
    bingo.targetPoints = input.targetPoints
    awardBingos(bingo, null)
    return changed(bingo, bingo.djId)
  }

  fun delete(id: Long, subject: String) {
    val bingo = lock(id)
    host(bingo, subject)
    if (bingo.phase == BingoPhase.PLAYING) {
      conflict(stopPlayback(bingo), "Stop playback before deleting this room")
    }
    // Bulk deletes execute in foreign-key order, within the room's existing write lock.
    scores.deleteForRoom(id)
    wins.deleteForRoom(id)
    guesses.deleteForRoom(id)
    rounds.deleteForRoom(id)
    members.deleteForRoom(id)
    players.deleteBingoGuests(id)
    bingos.delete(bingo)
    bingos.flush()
    events.publishEvent(BingoChanged(id))
  }

  fun adjust(id: Long, subject: String, input: BingoScoreInput): BingoRoom {
    val bingo = lock(id)
    host(bingo, subject)
    conflict(
        bingo.phase in listOf(BingoPhase.LOBBY, BingoPhase.REVEALED, BingoPhase.FINISHED),
        "Scores can only be adjusted between rounds or after the game.",
    )
    requireMember(id, input.playerId)
    check(input.playerId != bingo.djId, "The DJ does not score points")
    check(input.bucket in BingoBuckets.all(bingo.type), "Unknown scoring category")
    check(
        input.delta in -100..100 && input.delta != 0,
        "Use a nonzero adjustment within 100 points",
    )
    changeScore(id, input.playerId, input.bucket, input.delta)
    awardBingos(bingo, null)
    return changed(bingo, bingo.djId)
  }

  private fun reveal(bingo: MusicalBingo, round: BingoRound) {
    val id = requireNotNull(bingo.id)
    val song = songs.getReferenceById(round.songId)
    guesses
        .findAllByRoundId(requireNotNull(round.id))
        .filter { it.year == song.year }
        .forEach { changeScore(id, it.playerId, round.bucket, 1) }
    round.revealedAt = clock.instant()
    awardBingos(bingo, round.id)
    bingo.phase = if (remaining(bingo).isEmpty()) BingoPhase.FINISHED else BingoPhase.REVEALED
    events.publishEvent(BingoChanged(id))
  }

  private fun changeScore(id: Long, playerId: UUID, bucket: String, delta: Int) {
    val score =
        scores.findByBingoIdAndPlayerIdAndBucket(id, playerId, bucket)
            ?: BingoScore(bingoId = id, playerId = playerId, bucket = bucket)
    check(score.points + delta >= 0, "Scores cannot be negative")
    score.points += delta
    scores.save(score)
  }

  private fun changed(bingo: MusicalBingo, playerId: UUID): BingoRoom {
    events.publishEvent(BingoChanged(requireNotNull(bingo.id)))
    return view(bingo, playerId)
  }

  private fun addMember(bingo: MusicalBingo, playerId: UUID) {
    val id = requireNotNull(bingo.id)
    val roster = members.findAllByBingoId(id)
    if (roster.any { it.playerId == playerId }) return
    conflict(bingo.phase != BingoPhase.PLAYING, "Wait for the song to end, then join again.")
    conflict(bingo.phase != BingoPhase.FINISHED, "This game has finished.")
    conflict(roster.size < 50, "The room is full")
    members.save(BingoMember(bingoId = id, playerId = playerId))
    events.publishEvent(BingoChanged(id))
  }

  private fun view(bingo: MusicalBingo, playerId: UUID, knownRemaining: Int? = null): BingoRoom {
    val id = requireNotNull(bingo.id)
    val isDj = bingo.djId == playerId
    val buckets = BingoBuckets.all(bingo.type)
    val round = rounds.findFirstByBingoIdOrderByNumberDesc(id)
    val totals = scores.findAllByBingoId(id)
    val awards = wins.findAllByBingoIdOrderByIdAsc(id)
    val byPlayer = totals.groupBy { it.playerId }
    val roster = members.findAllByBingoId(id).map { it.playerId }
    val directory = players.findAllById(roster).associateBy { it.id }
    val winCounts = awards.groupingBy { it.playerId }.eachCount()
    val names = roster.map { memberId ->
      val playerScores = byPlayer[memberId].orEmpty().associate { it.bucket to it.points }
      val member = directory.getValue(memberId)
      BingoPlayerView(
          memberId,
          member.user?.name ?: member.name,
          buckets.associateWith { playerScores[it] ?: 0 },
          winCounts[memberId] ?: 0,
          member.bingoRoomId == id,
      )
    }
    val roundView = round?.let {
      val roundId = requireNotNull(it.id)
      val song =
          if (isDj || it.revealedAt != null)
              songs.getReferenceById(it.songId).let { track ->
                SongInput(track.name, track.artist, track.year, track.region, track.link)
              }
          else null
      BingoRoundView(
          roundId,
          it.number,
          it.bucket,
          it.startedAt,
          it.endsAt,
          song,
          guesses.findByRoundIdAndPlayerId(roundId, playerId)?.year,
      )
    }
    return BingoRoom(
        id,
        bingo.name,
        bingo.code,
        bingo.type,
        bingo.durationSeconds,
        bingo.targetPoints,
        bingo.phase,
        isDj,
        playerId,
        bingo.djId,
        names,
        buckets,
        awards.filter { it.roundId == round?.id }.map { it.playerId }.distinct(),
        roundView,
        remainingCount(bingo, round?.id, knownRemaining),
        bingo.playbackMode,
        if (isDj) bingo.deviceId else null,
        if (isDj) bingo.playbackError else null,
        bingo.locked,
        bingo.regionFilters.toSet(),
        clock.instant(),
    )
  }

  private fun awardBingos(bingo: MusicalBingo, roundId: Long?) {
    val id = requireNotNull(bingo.id)
    val totals = scores.findAllByBingoId(id)
    val winners =
        totals
            .filter { it.points >= bingo.targetPoints && it.playerId != bingo.djId }
            .map { it.playerId }
            .distinct()
    for (winner in winners) {
      wins.save(
          BingoWin(bingoId = id, playerId = winner, roundId = roundId, occurredAt = clock.instant())
      )
      totals
          .filter { it.playerId == winner }
          .forEach {
            it.points = 0
            scores.save(it)
          }
    }
  }

  private fun songIdentity(song: BingoSong): String =
      song.link?.let { SpotifyGateway.resourceIdOrNull(it, "track") }?.let { "spotify:$it" }
          ?: "${song.name.trim().lowercase(Locale.ROOT)}|${song.artist.trim().lowercase(Locale.ROOT)}|${song.year}"

  // Only the display count is shared. Selection and end-of-game checks always read live data.
  private data class SongCount(val roundId: Long?, val size: Int, val expires: Instant)

  private val counts = ConcurrentHashMap<Long, SongCount>()

  private fun remainingCount(bingo: MusicalBingo, roundId: Long?, known: Int?): Int {
    val id = requireNotNull(bingo.id)
    val now = clock.instant()
    // Serialize only a cold catalog read for the same room. Never share guesses or DJ fields.
    return counts
        .compute(id) { _, cached ->
          if (
              known == null &&
                  cached != null &&
                  cached.roundId == roundId &&
                  now.isBefore(cached.expires)
          )
              cached
          else SongCount(roundId, known ?: remaining(bingo).size, now.plusSeconds(10))
        }!!
        .size
  }

  @Scheduled(fixedDelay = 60_000)
  fun expireCounts() {
    val now = clock.instant()
    counts.entries.removeIf { !now.isBefore(it.value.expires) }
  }

  private fun remaining(
      bingo: MusicalBingo,
      previous: List<BingoRound> =
          rounds.findAllByBingoIdOrderByNumberAsc(requireNotNull(bingo.id)),
  ): List<BingoSong> {
    val playedIds = previous.map { it.songId }.toSet()
    val eligible = linkedMapOf<String, BingoSong>()
    val played = mutableSetOf<String>()
    for (song in songs.drawCatalog()) {
      if (bingo.regionFilters.isNotEmpty() && song.region !in bingo.regionFilters) continue
      val identity = songIdentity(song)
      if (song.id in playedIds) played.add(identity)
      eligible.putIfAbsent(identity, song)
    }
    played.forEach { eligible.remove(it) }
    return eligible.values.toList()
  }

  private fun find(id: Long): MusicalBingo =
      bingos.findById(id).orElseThrow {
        ResponseStatusException(HttpStatus.NOT_FOUND, "Bingo room not found")
      }

  private fun lock(id: Long): MusicalBingo =
      bingos.lockById(id) ?: fail(HttpStatus.NOT_FOUND, "Bingo room not found")

  private fun player(subject: String): Player =
      players.findByUserId(UUID.fromString(subject))
          ?: fail(HttpStatus.UNAUTHORIZED, "Sign in to continue")

  private fun host(bingo: MusicalBingo, subject: String) {
    if (player(subject).id != bingo.djId) fail(HttpStatus.FORBIDDEN, "Only the DJ can do this")
  }

  private fun requireMember(id: Long, playerId: UUID) {
    if (members.findByBingoIdAndPlayerId(id, playerId) == null)
        fail(HttpStatus.FORBIDDEN, "Join this bingo room first")
  }

  private fun currentRound(id: Long, roundId: Long): BingoRound {
    val round = rounds.findFirstByBingoIdOrderByNumberDesc(id)
    if (round == null || round.id != roundId)
        fail(HttpStatus.CONFLICT, "This round is no longer current")
    return round
  }

  private fun requireBetweenRounds(bingo: MusicalBingo) =
      conflict(
          bingo.phase in listOf(BingoPhase.LOBBY, BingoPhase.REVEALED),
          "This action is only available between rounds",
      )

  private fun validateYear(year: Int) =
      check(year in 1900..Year.now(clock).value, "Enter a valid release year")

  private fun required(text: String, field: String, max: Int): String =
      text.trim().also {
        check(it.length in 1..max, "$field must be between 1 and $max characters")
      }

  private fun link(value: String?): String? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = runCatching { URI(text) }.getOrNull()
    check(
        text.length <= 2048 &&
            uri?.scheme?.lowercase() in setOf("http", "https") &&
            uri?.host != null &&
            uri.userInfo == null,
        "Use an HTTP or HTTPS link",
    )
    return text
  }

  private fun check(condition: Boolean, message: String) {
    if (!condition) fail(HttpStatus.BAD_REQUEST, message)
  }

  private fun conflict(condition: Boolean, message: String) {
    if (!condition) fail(HttpStatus.CONFLICT, message)
  }

  private fun fail(status: HttpStatus, message: String): Nothing =
      throw ResponseStatusException(status, message)
}
