package com.api.somoscardoso.musicalbingo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BingoBucketsTests {
  @Test
  fun `should classify release years at each specified decade boundary`() {
    val ranges =
        mapOf(
            1900 to "UP_TO_1969",
            1969 to "UP_TO_1969",
            1970 to "1970_1989",
            1989 to "1970_1989",
            1990 to "1990_2009",
            2009 to "1990_2009",
            2010 to "2010_PLUS",
            2026 to "2010_PLUS",
        )
    ranges.forEach { (year, bucket) ->
      val song =
          BingoSong(name = "Song", artist = "Artist", year = year, region = BingoRegion.BRAZIL)
      assertEquals(bucket, BingoBuckets.of(song))
    }
  }
}
