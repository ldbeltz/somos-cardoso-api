package com.api.somoscardoso.gallery

import com.api.somoscardoso.user.User
import jakarta.persistence.*
import java.time.Instant
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository

@Entity
@Table(name = "family_photos")
class FamilyPhoto(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) var id: Long? = null,
    @ManyToOne(optional = false) @JoinColumn(name = "uploaded_by") var uploadedBy: User,
    @Column(nullable = false) var uploadedAt: Instant,
    @Column(nullable = false, length = 255) var fileName: String,
    @Column(nullable = false, unique = true, length = 64) var storagePath: String,
    @Column(nullable = false, length = 32) var contentType: String,
)

interface FamilyPhotoRepository : JpaRepository<FamilyPhoto, Long> {
  @EntityGraph(attributePaths = ["uploadedBy"]) fun findAllByOrderByIdDesc(): List<FamilyPhoto>
}

data class PhotoView(
    val id: Long,
    val uploadedBy: String,
    val uploadedAt: Instant,
    val fileName: String,
)
