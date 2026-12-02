package com.api.somoscardoso.player

import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PlayerRepository : JpaRepository<Player, UUID> {
  @Modifying
  @Query("delete from Player p where p.bingoRoomId = :roomId")
  fun deleteBingoGuests(@Param("roomId") roomId: Long): Int

  fun findByUserId(userId: UUID): Player?

  fun findByPhoneNumber(phoneNumber: String): Player?
}
