package com.api.somoscardoso.gallery

import com.api.somoscardoso.auth.ApiExceptionHandler
import com.api.somoscardoso.user.User
import com.api.somoscardoso.user.UserRepository
import com.api.somoscardoso.user.UserRole
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.context.transaction.TestTransaction
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

@SpringBootTest(
    properties =
        [
            "spring.datasource.url=jdbc:h2:mem:gallery;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.flyway.enabled=false",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "GOOGLE_CLIENT_ID=",
            "GOOGLE_CLIENT_SECRET=",
        ]
)
@AutoConfigureMockMvc
@Transactional
class PhotoIntegrationTests {
  companion object {
    @JvmField @TempDir var directory: java.nio.file.Path? = null

    @JvmStatic
    @DynamicPropertySource
    fun configure(registry: DynamicPropertyRegistry) {
      registry.add("app.photos.directory") { directory.toString() }
    }
  }

  @Autowired lateinit var mvc: MockMvc
  @Autowired lateinit var users: UserRepository
  @MockitoSpyBean lateinit var photos: FamilyPhotoRepository
  private val path = "/api/v1/photos"

  private fun image(format: String): ByteArray {
    val output = ByteArrayOutputStream()
    ImageIO.write(BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), format, output)
    return output.toByteArray()
  }

  private fun member() = users.saveAndFlush(User(name = "Maria", email = "maria@photos.test"))

  @Test
  fun `should limit viewing and uploading to signed in users with CSRF protection`() {
    val file = MockMultipartFile("file", "pic.png", "image/png", image("png"))
    mvc.perform(get(path)).andExpect(status().isUnauthorized)
    mvc.perform(get("$path/1")).andExpect(status().isUnauthorized)
    mvc.perform(multipart(path).file(file).with(csrf())).andExpect(status().isUnauthorized)
    mvc.perform(multipart(path).file(file).with(user(member().id.toString())))
        .andExpect(status().isForbidden)
    assertEquals(413, ApiExceptionHandler().tooLarge().statusCode.value())
  }

  @Test
  fun `should save files under unique keys and return only safe metadata newest first`() {
    val account = member()
    val dj = user(account.id.toString())
    mvc.perform(get(path).with(dj)).andExpect(jsonPath("$").isEmpty)
    val bytes = image("png")
    repeat(2) {
      mvc.perform(
              multipart(path)
                  .file(MockMultipartFile("file", "../../reunion.png", "image/png", bytes))
                  .with(dj)
                  .with(csrf())
          )
          .andExpect(status().isCreated)
          .andExpect(jsonPath("$.uploadedBy").value("Maria"))
          .andExpect(jsonPath("$.uploadedAt").exists())
          .andExpect(jsonPath("$.fileName").value("reunion.png"))
          .andExpect(jsonPath("$.storagePath").doesNotExist())
    }
    val saved = photos.findAllByOrderByIdDesc()
    assertEquals(account.id, saved.first().uploadedBy.id)
    assertNotEquals(saved.first().storagePath, saved.last().storagePath)
    val latest = saved.first()
    mvc.perform(get(path).with(dj))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].id").value(latest.id))
    mvc.perform(get("$path/${latest.id}").with(dj))
        .andExpect(status().isOk)
        .andExpect(content().contentType("image/png"))
        .andExpect(content().bytes(bytes))
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
    val file = requireNotNull(directory).resolve(latest.storagePath)
    assertArrayEquals(bytes, Files.readAllBytes(file))
    Files.delete(file)
    mvc.perform(get("$path/${latest.id}").with(dj)).andExpect(status().isNotFound)
    mvc.perform(get("$path/99999").with(dj)).andExpect(status().isNotFound)
  }

  private fun savePhoto(uploader: User): FamilyPhoto {
    mvc.perform(
            multipart(path)
                .file(MockMultipartFile("file", "reunion.png", "image/png", image("png")))
                .with(user(uploader.id.toString()))
                .with(csrf())
        )
        .andExpect(status().isCreated)
    return photos.findAllByOrderByIdDesc().first()
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  fun `should only allow an admin with CSRF to delete a members photo and its file`() {
    val uploader = member()
    val admin =
        users.saveAndFlush(User(name = "Admin", email = "admin@photos.test", role = UserRole.ADMIN))
    val host = user(admin.id.toString()).roles("ADMIN")
    val photo = savePhoto(uploader)
    val url = "$path/${photo.id}"
    val file = requireNotNull(directory).resolve(photo.storagePath)
    try {
      mvc.perform(delete(url).with(csrf())).andExpect(status().isUnauthorized)
      mvc.perform(delete(url).with(user(uploader.id.toString())).with(csrf()))
          .andExpect(status().isForbidden)
      mvc.perform(delete(url).with(user(uploader.id.toString()).roles("ADMIN")).with(csrf()))
          .andExpect(status().isForbidden)
      mvc.perform(delete(url).with(host)).andExpect(status().isForbidden)
      assertTrue(Files.exists(file))
      assertTrue(photos.existsById(requireNotNull(photo.id)))
      mvc.perform(delete(url).with(host).with(csrf())).andExpect(status().isNoContent)
      assertFalse(Files.exists(file))
      assertFalse(photos.existsById(requireNotNull(photo.id)))
      mvc.perform(get(url).with(host)).andExpect(status().isNotFound)
      mvc.perform(delete(url).with(host).with(csrf())).andExpect(status().isNotFound)
      mvc.perform(get(path).with(host)).andExpect(jsonPath("$").isEmpty)
    } finally {
      users.delete(admin)
      users.delete(uploader)
    }
  }

  @Test
  fun `should restore the photo file if the deletion transaction rolls back`() {
    val admin =
        users.saveAndFlush(
            User(name = "Admin", email = "rollback@photos.test", role = UserRole.ADMIN)
        )
    val photo = savePhoto(admin)
    val file = requireNotNull(directory).resolve(photo.storagePath)
    val before = Files.readAllBytes(file)
    mvc.perform(
            delete("$path/${photo.id}").with(user(admin.id.toString()).roles("ADMIN")).with(csrf())
        )
        .andExpect(status().isNoContent)
    assertFalse(Files.exists(file))
    TestTransaction.flagForRollback()
    TestTransaction.end()
    assertArrayEquals(before, Files.readAllBytes(file))
  }

  @Test
  fun `should remove stale metadata and refuse paths outside storage`() {
    val admin =
        users.saveAndFlush(
            User(name = "Admin", email = "storage@photos.test", role = UserRole.ADMIN)
        )
    val host = user(admin.id.toString()).roles("ADMIN")
    val stale = savePhoto(admin)
    Files.delete(requireNotNull(directory).resolve(stale.storagePath))
    mvc.perform(delete("$path/${stale.id}").with(host).with(csrf())).andExpect(status().isNoContent)
    val other = savePhoto(admin)
    other.storagePath = "../outside.png"
    photos.saveAndFlush(other)
    mvc.perform(delete("$path/${other.id}").with(host).with(csrf())).andExpect(status().isNotFound)
    other.storagePath = "folder"
    Files.createDirectories(requireNotNull(directory).resolve(other.storagePath))
    mvc.perform(delete("$path/${other.id}").with(host).with(csrf())).andExpect(status().isNotFound)
  }

  @Test
  fun `should reject fake corrupt oversized and unsupported images without storing them`() {
    val dj = user(member().id.toString())
    fun upload(bytes: ByteArray, name: String = "test.jpg") =
        mvc.perform(
            multipart(path)
                .file(MockMultipartFile("file", name, "image/jpeg", bytes))
                .with(dj)
                .with(csrf())
        )
    upload("<svg onload='alert(1)'/>".toByteArray()).andExpect(status().isBadRequest)
    upload(image("png").copyOf(16)).andExpect(status().isBadRequest)
    upload(image("bmp")).andExpect(status().isBadRequest)
    upload(image("gif"), "../").andExpect(status().isBadRequest)
    upload(ByteArray(10 * 1024 * 1024 + 1)).andExpect(status().isPayloadTooLarge)
    val huge = image("gif")
    val descriptor = huge.indexOf(0x2c.toByte())
    huge.fill(0x7f, descriptor + 5, descriptor + 9)
    upload(huge).andExpect(status().isBadRequest)
    assertEquals(0, photos.count())
  }

  @Test
  fun `should clean up the file when saving metadata fails`() {
    val dj = user(member().id.toString())
    val before = Files.list(requireNotNull(directory)).use { it.count() }
    Mockito.doThrow(DataIntegrityViolationException("failed insert"))
        .`when`(photos)
        .saveAndFlush(Mockito.any(FamilyPhoto::class.java))
    mvc.perform(
            multipart(path)
                .file(MockMultipartFile("file", "family.jpg", "image/jpeg", image("jpeg")))
                .with(dj)
                .with(csrf())
        )
        .andExpect(status().isConflict)
    assertEquals(before, Files.list(directory).use { it.count() })
  }
}
