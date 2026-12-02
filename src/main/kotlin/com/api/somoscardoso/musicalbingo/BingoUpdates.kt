package com.api.somoscardoso.musicalbingo

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

data class BingoChanged(val roomId: Long)

@Component
class BingoUpdates {
  private val subscribers = ConcurrentHashMap<SseEmitter, Long>()
  private val changed = ConcurrentHashMap.newKeySet<Long>()

  fun subscribe(roomId: Long): SseEmitter {
    val emitter = SseEmitter(90_000L)
    emitter.onCompletion { subscribers.remove(emitter) }
    emitter.onTimeout { subscribers.remove(emitter) }
    emitter.onError { subscribers.remove(emitter) }
    subscribers[emitter] = roomId
    send(emitter, refresh())
    return emitter
  }

  @TransactionalEventListener
  fun roomChanged(event: BingoChanged) {
    changed.add(event.roomId)
  }

  @Scheduled(fixedDelay = 1000)
  fun flush() {
    val batch = changed.toList().filter { changed.remove(it) }.toSet()
    subscribers.forEach { emitter, roomId -> if (roomId in batch) send(emitter, refresh()) }
  }

  @Scheduled(fixedDelay = 15_000)
  fun keepAlive() {
    subscribers.keys.forEach { send(it, SseEmitter.event().comment("keep-alive")) }
  }

  private fun refresh() = SseEmitter.event().name("room").data("refresh")

  private fun send(emitter: SseEmitter, event: SseEmitter.SseEventBuilder) {
    try {
      emitter.send(event)
    } catch (_: IOException) {
      subscribers.remove(emitter)
    } catch (_: IllegalStateException) {
      subscribers.remove(emitter)
    }
  }
}
