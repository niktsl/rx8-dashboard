package com.rx8.dash.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSessionPriorityTest {

    @Test
    fun spotifyWinsOverAnotherPlayingSessionWhenSpotifyIsPaused() {
        val sessions = listOf(
            MediaSessionCandidate("com.example.radio", isPlaying = true),
            MediaSessionCandidate(MediaPanelController.SPOTIFY_PACKAGE, isPlaying = false),
        )

        assertEquals(1, choosePreferredMediaSession(sessions))
    }

    @Test
    fun playingSpotifyWinsOverPausedSpotifyAndOtherApps() {
        val sessions = listOf(
            MediaSessionCandidate(MediaPanelController.SPOTIFY_PACKAGE, isPlaying = false),
            MediaSessionCandidate("com.example.radio", isPlaying = true),
            MediaSessionCandidate(MediaPanelController.SPOTIFY_PACKAGE, isPlaying = true),
        )

        assertEquals(2, choosePreferredMediaSession(sessions))
    }

    @Test
    fun noSessionsReturnsNull() {
        assertNull(choosePreferredMediaSession(emptyList()))
    }

    @Test
    fun playLaunchesSpotifyWhenNoSessionExists() {
        var launched = false
        val sent = mutableListOf<MediaAction>()

        routeMediaAction(
            hasSession = false,
            action = MediaAction.PLAY,
            openSpotify = { launched = true },
            sendToSession = { sent.add(it) },
        )

        assertEquals(true, launched)
        assertEquals(emptyList<MediaAction>(), sent)
    }

    @Test
    fun transportActionsGoToTheSelectedSession() {
        val sent = mutableListOf<MediaAction>()
        var launched = false

        MediaAction.values().forEach { action ->
            routeMediaAction(
                hasSession = true,
                action = action,
                openSpotify = { launched = true },
                sendToSession = { sent.add(it) },
            )
        }

        assertEquals(MediaAction.values().toList(), sent)
        assertEquals(false, launched)
    }

    @Test
    fun nonPlayActionsDoNothingWithoutASession() {
        val sent = mutableListOf<MediaAction>()
        var launched = false

        listOf(MediaAction.PAUSE, MediaAction.NEXT, MediaAction.PREVIOUS).forEach { action ->
            routeMediaAction(
                hasSession = false,
                action = action,
                openSpotify = { launched = true },
                sendToSession = { sent.add(it) },
            )
        }

        assertEquals(emptyList<MediaAction>(), sent)
        assertEquals(false, launched)
    }
}
