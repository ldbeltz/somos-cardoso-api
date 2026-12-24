package com.api.somoscardoso.gallery

import com.api.somoscardoso.auth.ApiExceptionHandler
import com.api.somoscardoso.user.User
import com.api.somoscardoso.user.UserRepository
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
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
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
