// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.data.Movies
import org.junit.Assert.*
import org.junit.Test

class MoviesTest {
    private fun p(name: String, min: Int, mb: Long, w: Int = 1920, h: Int = 1080, dir: String = "/storage/emulated/0/Download", row: Boolean = false) = Movies.chance(name, dir, min * 60_000L, mb * 1_000_000, w, h, row)
    private fun yes(name: String, min: Int, mb: Long, w: Int = 1920, h: Int = 1080, dir: String = "/storage/emulated/0/Download") = p(name, min, mb, w, h, dir).let { assertTrue("$name $it", it >= Movies.LIMIT) }
    private fun no(name: String, min: Int, mb: Long, w: Int = 1920, h: Int = 1080, dir: String = "/storage/emulated/0/Download", row: Boolean = false) = p(name, min, mb, w, h, dir, row).let { assertTrue("$name $it", it < Movies.LIMIT) }

    @Test fun films() {
        yes("Train to Busan Tagalog (720p)", 118, 900, 1280, 720); yes("Rise of the Guardians", 93, 700, 1280, 544); yes("Ghost Rider", 110, 1400)
        yes("The.Matrix.1999.1080p.BluRay.x264.YIFY", 136, 1900, 1920, 800); yes("Hello_Love_Goodbye_Full_Movie", 117, 500); yes("Avengers Endgame", 181, 2500, 1920, 800)
        yes("Old Cartoon 1953 DVDRip", 64, 500, 640, 480); yes("Seven Samurai (1954)", 207, 2000, 1440, 1080); yes("2012", 158, 1500, 1920, 800); yes("The Conjuring 2", 134, 1200, 1920, 800)
    }
    @Test fun filmsSavedByDownloadApps() {
        val d = "/storage/emulated/0/DCIM/MovieBox"
        yes("Ferdinand_[Tagalog]_720P", 98, 498, 1280, 720, d); yes("Merantau_1080P_261128192046", 112, 811, 1920, 1080, d); yes("Metamorphosis_[Tagalog]_360P", 112, 153, 720, 306, d); yes("The_Descent_720P", 103, 676, 1682, 720, d)
        yes("Wildwood_1080P", 130, 1336, 1920, 800, d); yes("Below_480P", 105, 187, 640, 360, d); yes("Underwater_480P", 95, 214, 1296, 540, d); yes("The Ruins (2008) 720p", 93, 1087, 1694, 720, d); yes("Mission_Cross_2_[Tagalog]_480P", 113, 376, 850, 480, d)
        yes("Commando", 90, 1156, 1280, 720, d); yes("Rise of the Guardians", 93, 1138, 1280, 720, d); yes("Ghost Rider", 110, 913, 1280, 532, d); yes("Avengers_Doomsday_1080P", 149, 2913, 1920, 834, d)
        no("Our outing", 80, 5000, 1920, 1080, "/storage/emulated/0/DCIM"); no("Our outing", 80, 5000, 1920, 1080, "/storage/emulated/0/DCIM/100ANDRO"); no("Our outing", 80, 900, 1280, 720, "/storage/emulated/0/DCIM/Screen Recordings")
    }
    @Test fun notFilms() {
        no("VID_20231225_143012", 75, 4000, dir = "/storage/emulated/0/DCIM/Camera"); no("Screenrecorder-2025-03-01-10-11-12-345", 90, 900, 720, 1600); no("Breaking Bad S01E03 1080p BluRay", 48, 900)
        no("One Piece Episode 1071", 24, 300); no("Calculus lecture 4", 80, 400); no("Mobile Legends gameplay", 95, 1500); no("Wedding of Ana and Ben", 120, 5000); no("Creep live", 4, 40)
        no("My cousin dancing", 100, 900, 720, 1280); no("Naruto 012", 45, 300, row = true); no("received_1234567", 80, 100); no("Lofi mix", 600, 900); no("VID-20240101-WA0003", 41, 60)
    }
}
