package app.hermesandroid.auto

import app.hermesandroid.auto.CarAudio.CarPlaybackGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAudioTest {
    @Test fun microphoneWaitsForQueuedAndBufferedSpeechAndItsEchoTail() {
        val gate = CarPlaybackGate()
        assertTrue(gate.canForwardMic(0, 0))
        gate.enqueue(4800)
        assertFalse(gate.canForwardMic(0, 10))
        assertTrue(gate.hasPendingAudio(1200))
        assertFalse(gate.canForwardMic(1200, 50))
        assertFalse(gate.hasPendingAudio(2400))
        assertFalse(gate.canForwardMic(2400, 100))
        assertFalse(gate.canForwardMic(2400, 299))
        assertTrue(gate.canForwardMic(2400, 300))
    }

    @Test fun anotherSpeechChunkExtendsTheMicrophoneBlock() {
        val gate = CarPlaybackGate()
        gate.enqueue(200)
        assertFalse(gate.canForwardMic(100, 100))
        gate.enqueue(200)
        assertFalse(gate.canForwardMic(100, 300))
        assertFalse(gate.canForwardMic(200, 400))
        assertTrue(gate.canForwardMic(200, 600))
    }

    @Test fun flushingClearsPendingSpeechButStillSuppressesResidualEcho() {
        val gate = CarPlaybackGate()
        gate.enqueue(4800)
        assertTrue(gate.hasPendingAudio(1200))
        gate.clear(100)
        assertFalse(gate.hasPendingAudio(0))
        assertFalse(gate.canForwardMic(0, 299))
        assertTrue(gate.canForwardMic(0, 300))
        gate.enqueue(200)
        assertFalse(gate.canForwardMic(0, 301))
        assertFalse(gate.canForwardMic(100, 400))
        assertTrue(gate.canForwardMic(100, 600))
    }
}
