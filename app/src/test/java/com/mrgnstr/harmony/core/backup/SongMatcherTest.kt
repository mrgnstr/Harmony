package com.mrgnstr.harmony.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongMatcherTest {
    private fun s(id: Long, title: String, dur: Long, album: String = "Album", albumId: Long = 1) =
        SongIdentity(id, title, "Artist", "", album, albumId, dur)

    @Test fun matchesAcrossDevicesIgnoringCase() {
        val m = SongMatcher(listOf(s(7, "Song One", 180_000)))
        assertEquals(7L, m.song(" song one ", "ARTIST", "album", 180_500))
    }

    @Test fun rejectsADifferentLength() {
        assertNull(SongMatcher(listOf(s(7, "Song", 180_000))).song("Song", "Artist", "Album", 200_000))
    }

    @Test fun picksTheClosestThenLocal() {
        val m = SongMatcher(listOf(s(-3, "Song", 180_000), s(5, "Song", 180_000), s(6, "Song", 181_500)))
        assertEquals(5L, m.song("Song", "Artist", "Album", 180_000))
    }

    @Test fun findsAnAlbumByTitleAndArtist() {
        assertEquals(9L, SongMatcher(listOf(s(1, "A", 1000, "Rec", 9))).albumId("rec", "artist"))
    }
}
