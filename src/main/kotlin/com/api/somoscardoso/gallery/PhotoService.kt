package com.api.somoscardoso.gallery

import com.api.somoscardoso.auth.AuthService
import com.api.somoscardoso.user.UserRole
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.UUID
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.FileSystemResource
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.server.ResponseStatusException

@Service
class PhotoService(
    private val photos: FamilyPhotoRepository,
    private val auth: AuthService,
    private val clock: Clock,
    private val transaction: TransactionTemplate,
    @Value("\${app.photos.directory:./data/photos}") directory: String,
) {
  private val root = Path.of(directory).toAbsolutePath().normalize()

  private fun view(photo: FamilyPhoto) =
      PhotoView(requireNotNull(photo.id), photo.uploadedBy.name, photo.uploadedAt, photo.fileName)

  fun list() = photos.findAllByOrderByIdDesc().map(::view)

  fun upload(subject: String, file: MultipartFile): PhotoView {
    val uploader = auth.current(subject)
    val format = validateImage(file)
    val name =
        file.originalFilename.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
    if (name.isBlank() || name.length > 255 || name.any { it.isISOControl() })
        throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid photo filename.")
    Files.createDirectories(root)
    val path = root.resolve("${UUID.randomUUID()}.$format")
    Files.createFile(path)
    try {
      file.inputStream.use { source -> Files.newOutputStream(path).use { source.copyTo(it) } }
      val photo =
          FamilyPhoto(
              uploadedBy = uploader,
              uploadedAt = clock.instant(),
              fileName = name,
              storagePath = path.fileName.toString(),
              contentType = "image/$format",
          )
      transaction.executeWithoutResult { photos.saveAndFlush(photo) }
      return view(photo)
    } catch (failure: Exception) {
      Files.deleteIfExists(path)
      throw failure
    }
  }

  fun image(id: Long): Pair<FileSystemResource, String> {
    val photo = photos.findById(id).orElseThrow { missing() }
    val path = storedPath(photo)
    if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw missing()
    return FileSystemResource(path) to photo.contentType
  }

  fun delete(subject: String, id: Long) {
    transaction.executeWithoutResult {
      if (auth.current(subject).role != UserRole.ADMIN)
          throw ResponseStatusException(HttpStatus.FORBIDDEN, "Only admins can delete photos.")
      val photo = photos.findById(id).orElseThrow { missing() }
      val path = storedPath(photo)
      photos.delete(photo)
      photos.flush()

      // A missing file can still have a stale gallery entry. Never move a directory or symlink.
      if (Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
          return@executeWithoutResult
      if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw missing()
      val staged = root.resolve(".${UUID.randomUUID()}.deleting")
      Files.move(path, staged)
      TransactionSynchronizationManager.registerSynchronization(
          object : TransactionSynchronization {
            override fun afterCompletion(status: Int) {
              if (status == TransactionSynchronization.STATUS_COMMITTED)
                  Files.deleteIfExists(staged)
              else Files.move(staged, path)
            }
          }
      )
    }
  }

  private fun storedPath(photo: FamilyPhoto): Path {
    val path = root.resolve(photo.storagePath).normalize()
    if (path.parent != root) throw missing()
    return path
  }

  private fun missing() = ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found.")

  private fun validateImage(file: MultipartFile): String {
    if (file.size > 10L * 1024 * 1024)
        throw ResponseStatusException(
            HttpStatus.PAYLOAD_TOO_LARGE,
            "The photo must be 10 MB or smaller.",
        )
    try {
      file.inputStream.use { stream ->
        MemoryCacheImageInputStream(stream).use { input ->
          val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: invalid()
          try {
            reader.input = input
            val format = reader.formatName.lowercase()
            if (format !in setOf("jpeg", "png", "gif")) invalid()
            if (reader.getWidth(0).toLong() * reader.getHeight(0) > 25_000_000)
                throw ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "The photo exceeds 25 megapixels.",
                )
            reader.read(0)
            return format
          } finally {
            reader.dispose()
          }
        }
      }
    } catch (_: IOException) {
      invalid()
    }
  }

  private fun invalid(): Nothing =
      throw ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          "Choose a valid JPEG, PNG or GIF image.",
      )
}
