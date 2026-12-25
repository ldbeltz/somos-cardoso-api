package com.api.somoscardoso.musicalbingo

import com.api.somoscardoso.player.Player
import com.api.somoscardoso.player.PlayerRepository
import com.api.somoscardoso.user.User
import com.jayway.jsonpath.JsonPath
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationContext
import org.springframework.http.MediaType
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@SpringBootTest(
    properties =
        [
            "spring.datasource.url=jdbc:h2:mem:bingo-load;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.flyway.enabled=false",
            "spring.datasource.hikari.maximum-pool-size=10",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "GOOGLE_CLIENT_ID=",
            "GOOGLE_CLIENT_SECRET=",
        ]
)
@AutoConfigureMockMvc
class BingoConcurrencyTests {
  @Autowired lateinit var context: ApplicationContext
  @Autowired lateinit var mvc: MockMvc
  @Autowired lateinit var players: PlayerRepository
  @Autowired lateinit var catalog: BingoSongRepository

  private val base = "/api/v1/musical-bingos"

  @Test
  fun `should keep the JPA persistence context out of long lived room streams`() {
    assertTrue(context.getBeansOfType(OpenEntityManagerInViewInterceptor::class.java).isEmpty())
  }

  @Test
  fun `should admit 30 simultaneous players and accept all guesses without leaking the song`() {
    val dj = player("Host")
    val users = (1..30).map { player("Family $it") }
    catalog.saveAllAndFlush(
        (1..1500).map {
          BingoSong(
              name = "Song $it",
              artist = "Artist $it",
              year = 1960 + it % 65,
              region = BingoRegion.BRAZIL,
              link = "https://open.spotify.com/track/" + it.toString().padStart(22, '0'),
          )
        }
    )
    val room =
        send(dj, base, """{"name":"Family","targetPoints":3}""")
            .andExpect(status().isCreated)
            .json()
    val id = room.read<Number>("$.id").toLong()
    val code = room.read<String>("$.code")
    val path = "$base/$id"
    val pool = Executors.newFixedThreadPool(users.size)
    fun simultaneous(request: (Int, Player) -> Unit) {
      val gate = CountDownLatch(1)
      val tasks = users.mapIndexed { index, player ->
        pool.submit {
          gate.await()
          request(index, player)
        }
      }
      gate.countDown()
      tasks.forEach { it.get(45, TimeUnit.SECONDS) }
    }
    try {
      simultaneous { index, player ->
        if (index % 2 == 0) send(player, "$path/join").andExpect(status().isOk)
        else send(player, "$base/join", """{"code":"$code"}""").andExpect(status().isOk)
      }
      getAs(dj, path).andExpect(jsonPath("$.players.length()").value(31))
      val prepared = send(dj, "$path/rounds/prepare").andExpect(status().isOk).json()
      val roundId = prepared.read<Number>("$.round.id").toLong()
      val action = """{"roundId":$roundId}"""
      send(dj, "$path/rounds/start", action).andExpect(status().isOk)
      simultaneous { _, player ->
        getAs(player, path)
            .andExpect(jsonPath("$.phase").value("PLAYING"))
            .andExpect(jsonPath("$.round.song").doesNotExist())
            .andExpect(jsonPath("$.round.myGuess").doesNotExist())
      }
      simultaneous { index, player ->
        val year = 1980 + index
        val guess = """{"roundId":$roundId,"year":$year}"""
        send(player, "$path/guess", guess)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.round.myGuess").value(year))
            .andExpect(jsonPath("$.round.song").doesNotExist())
      }
    } finally {
      pool.shutdownNow()
    }
  }

  private fun player(name: String): Player =
      players.saveAndFlush(
          Player(name = name, user = User(name = name, email = "${UUID.randomUUID()}@bingo.test"))
      )

  private fun subject(player: Player): String = player.user!!.id.toString()

  private fun getAs(player: Player, path: String): ResultActions =
      mvc.perform(get(path).with(user(subject(player))))

  private fun send(player: Player, path: String, body: String = ""): ResultActions =
      mvc.perform(
          post(path)
              .with(user(subject(player)))
              .with(csrf())
              .contentType(MediaType.APPLICATION_JSON)
              .content(body),
      )

  private fun ResultActions.json() = JsonPath.parse(andReturn().response.contentAsString)
}
