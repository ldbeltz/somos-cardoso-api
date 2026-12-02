package com.api.somoscardoso.spotify

import jakarta.persistence.*
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

@Entity
@Table(name = "spotify_accounts")
class SpotifyAccount(
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "user_id", columnDefinition = "char(36)")
    var userId: UUID,
    @Column(name = "access_token", nullable = false, columnDefinition = "text")
    var accessToken: String = "",
    @Column(name = "refresh_token", nullable = false, columnDefinition = "text")
    var refreshToken: String = "",
    @Column(name = "expires_at", nullable = false) var expiresAt: Instant = Instant.EPOCH,
    @Column(name = "display_name", length = 200) var displayName: String? = null,
    @Column(nullable = false) var premium: Boolean = false,
)

interface SpotifyAccountRepository : JpaRepository<SpotifyAccount, UUID> {
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select a from SpotifyAccount a where a.userId = :userId")
  fun findLockedByUserId(userId: UUID): SpotifyAccount?
}
