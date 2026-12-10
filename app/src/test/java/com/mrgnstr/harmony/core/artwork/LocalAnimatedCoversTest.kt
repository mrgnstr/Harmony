package com.mrgnstr.harmony.core.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Matching videos in the animated covers folder to albums by name (the file names are what was moved there on the 11T). */
class LocalAnimatedCoversTest {
    private val index = LocalAnimatedCovers.Index(
        listOf(
            "Sabrina Carpenter - Short n' Sweet (Deluxe) (Dolby Atmos)",
            "Britney Spears - Oops!...I Did It Again",
            "Conan Gray - Superache",
            "Taylor Swift - reputation",
            "girl in red - we fell in love in october - forget her - Single (Dolby Atmos)",
            "Dua Lipa - Radical Optimism",
            "Greatest Hits",
            "Queen - Greatest Hits II",
            "ABBA - Greatest Hits II",
        ).map { it to it },
    )

    @Test fun artistAndAlbum() {
        assertEquals("Conan Gray - Superache", index.find("Superache", "Conan Gray"))
        assertEquals("Taylor Swift - reputation", index.find("Reputation", "taylor swift"))
    }

    @Test fun punctuationAndCharactersFileNamesCannotHold() {
        assertEquals("Britney Spears - Oops!...I Did It Again", index.find("Oops!... I Did It Again", "Britney Spears"))
        // The album's "/" became " - " in the file name.
        assertEquals(
            "girl in red - we fell in love in october - forget her - Single (Dolby Atmos)",
            index.find("we fell in love in october / forget her - Single (Dolby Atmos)", "girl in red"),
        )
    }

    @Test fun albumAloneWhenTheArtistDiffers() {
        // Now Playing has the song's artist, which may name a featured one.
        assertEquals("Dua Lipa - Radical Optimism", index.find("Radical Optimism", "Dua Lipa feat. Someone"))
        assertEquals("Greatest Hits", index.find("Greatest Hits", null))
    }

    @Test fun ambiguousAlbumNamesNeedTheArtist() {
        assertEquals("Queen - Greatest Hits II", index.find("Greatest Hits II", "Queen"))
        assertNull(index.find("Greatest Hits II", "Someone Else"))
    }

    @Test fun editionsAndSingleSuffixes() {
        assertEquals("Sabrina Carpenter - Short n' Sweet (Deluxe) (Dolby Atmos)", index.find("Short n' Sweet (Deluxe)", "Sabrina Carpenter"))
        assertEquals("Conan Gray - Superache", index.find("Superache (Deluxe)", "Conan Gray"))
        assertEquals("Taylor Swift - reputation", index.find("reputation - Single", null))
    }

    @Test fun noMatch() {
        assertNull(index.find("Happier Than Ever", "Billie Eilish"))
    }

    @Test fun strip() {
        assertEquals("Short n' Sweet", LocalAnimatedCovers.strip("Short n' Sweet (Deluxe) (Dolby Atmos)"))
        assertEquals("City Blue", LocalAnimatedCovers.strip("City Blue - Single"))
        assertEquals("(What's the Story) Morning Glory?", LocalAnimatedCovers.strip("(What's the Story) Morning Glory?"))
    }
}
