package com.api.somoscardoso.musicalbingo

import java.security.Principal
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

@RestController
@RequestMapping("/api/v1/musical-bingos")
class BingoController(private val service: BingoService, private val updates: BingoUpdates) {
  @GetMapping fun list(principal: Principal) = service.list(principal.name)

  @GetMapping("/available") fun available(principal: Principal) = service.available(principal.name)

  @PostMapping("/{id}/join")
  fun joinOpen(@PathVariable id: Long, principal: Principal): BingoRoom {
    service.joinOpen(id, principal.name)
    return service.room(id, principal.name)
  }

  @PutMapping("/{id}/lock")
  fun lock(@PathVariable id: Long, principal: Principal, @RequestBody input: BingoLockInput) =
      service.setLocked(id, principal.name, input)

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  fun create(principal: Principal, @RequestBody input: CreateBingo) =
      service.create(principal.name, input)

  @PostMapping("/join")
  fun join(principal: Principal, @RequestBody input: JoinBingo) =
      service.room(service.join(principal.name, input), principal.name)

  @GetMapping("/{id}")
  fun room(@PathVariable id: Long, principal: Principal) = service.room(id, principal.name)

  @GetMapping("/{id}/events", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
  fun events(@PathVariable id: Long, principal: Principal): ResponseEntity<SseEmitter> {
    service.checkAccess(id, principal.name)
    return ResponseEntity.ok()
        .header("Cache-Control", "no-store, no-transform")
        .header("X-Accel-Buffering", "no")
        .body(updates.subscribe(id))
  }

  @GetMapping("/{id}/candidates")
  fun candidates(@PathVariable id: Long, principal: Principal) =
      service.candidates(id, principal.name)

  @PostMapping("/{id}/players")
  fun add(@PathVariable id: Long, principal: Principal, @RequestBody input: AddBingoPlayer) =
      service.add(id, principal.name, input)

  @PostMapping("/{id}/guests")
  fun addGuest(@PathVariable id: Long, principal: Principal, @RequestBody input: AddBingoGuest) =
      service.addGuest(id, principal.name, input)

  @PutMapping("/{id}/settings")
  fun settings(
      @PathVariable id: Long,
      principal: Principal,
      @RequestBody input: BingoSettingsInput,
  ) = service.settings(id, principal.name, input)

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  fun delete(@PathVariable id: Long, principal: Principal) = service.delete(id, principal.name)

  @PostMapping("/{id}/device")
  fun device(@PathVariable id: Long, principal: Principal, @RequestBody input: BingoDeviceInput) =
      service.device(id, principal.name, input)

  @PostMapping("/{id}/rounds/prepare")
  fun prepare(@PathVariable id: Long, principal: Principal) = service.prepare(id, principal.name)

  @PostMapping("/{id}/rounds/start")
  fun start(@PathVariable id: Long, principal: Principal, @RequestBody input: BingoRoundAction) =
      service.start(id, principal.name, input)

  @PostMapping("/{id}/rounds/finish")
  fun finish(@PathVariable id: Long, principal: Principal, @RequestBody input: BingoRoundAction) =
      service.finish(id, principal.name, input)

  @PostMapping("/{id}/guess")
  fun guess(
      @PathVariable id: Long,
      principal: Principal,
      @RequestBody input: BingoGuessInput,
  ): BingoRoom {
    service.guess(id, principal.name, input)
    return service.room(id, principal.name)
  }

  @PostMapping("/{id}/scores")
  fun scores(@PathVariable id: Long, principal: Principal, @RequestBody input: BingoScoreInput) =
      service.adjust(id, principal.name, input)
}
