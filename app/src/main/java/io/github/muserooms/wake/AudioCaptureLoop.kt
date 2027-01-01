package io.github.muserooms.wake

import android.util.Log
import io.github.muserooms.audio.MicLoan
import io.github.muserooms.audio.WakeCallGuard
import io.github.muserooms.base.CallDiagnostics
import io.github.muserooms.device.DeviceProfile
import io.github.muserooms.muse.wakeword.PreRollFrameBuffer
import io.github.muserooms.muse.wakeword.WakeSensitivity
import io.github.muserooms.state.MuseRoomsUiState
import io.github.muserooms.voice.DeafEar
import io.github.muserooms.voice.WakeEar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Holds the microphone while nothing else needs it, and opens it anew after a failure. What is heard goes to [Hearing]. */
internal class AudioCaptureLoop(
    /** A phone call on this device borrows the microphone. */
    private val loan: MicLoan,
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<MuseRoomsUiState>,
    private val preRollBuffer: PreRollFrameBuffer,
    private val wakeCalls: WakeCallGuard,
    private val openMic: () -> OpenMic,
    private val openEar: (WakeSensitivity) -> WakeEar,
    private val room: Hearing.Room,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private var audioLoopJob: Job? = null
    /** Only one loop may hold the microphone: one that was stopped closes it first. */
    private val turn = Mutex()

    private companion object {
        const val TAG = "MuseRooms"

        /**
         * Makes a frame louder in place, by this model's [io.github.muserooms.device.MicTuning.gain].
         * Past half of full scale the rest is squeezed, so loud speech near the phone is not cut flat.
         */
        fun amplify(pcm: ByteArray) {
            val gain = DeviceProfile.current.mic.gain
            if (gain == 1.0) return
            var i = 0
            while (i + 1 < pcm.size) {
                val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
                val signed = if (sample >= 32768) sample - 65536 else sample
                var louder = signed * gain
                val knee = 16000.0
                if (louder > knee) louder = knee + (louder - knee) / 4
                if (louder < -knee) louder = -knee + (louder + knee) / 4
                val out = louder.toInt().coerceIn(-32768, 32767)
                pcm[i] = (out and 0xFF).toByte()
                pcm[i + 1] = ((out shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }

    /** Opens the microphone anew. In turn with [ensureAudioLoop], which comes from other threads. */
    @Synchronized
    fun restartAudioLoop() {
        // Here and not in the next loop, which may itself be replaced before it begins.
        audioLoopJob?.cancel()
        audioLoopJob = null
        ensureAudioLoop()
    }

    @Synchronized
    fun ensureAudioLoop() {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            turn.withLock {
                while (isActive) {
                    if (!_state.value.hasMicPermission) {
                        _state.update { it.copy(wakeListeningActive = false) }
                        pause(2_000L)
                        continue
                    }
                    if (!loan.hold()) {
                        pause(100L)
                        continue
                    }
                    listenOnce()
                }
            }
        }
    }

    /** Opens the microphone and hears it until it is given away, comes back from another app, or fails. */
    private suspend fun CoroutineScope.listenOnce() {
        var record: OpenMic? = null
        var detector: WakeEar? = null
        var failed = false
        try {
            val sensitivity = _state.value.wakeSensitivity
            detector = openEar(sensitivity)
            val deaf = detector === DeafEar
            record = openMic()
            val hearing = Hearing(detector, sensitivity, deaf, _state, preRollBuffer, wakeCalls, room)

            // Deaf only until the owner's word can be read: then this opens anew.
            room.micCameBack() // It is being opened now anyway.
            while (isActive && _state.value.hasMicPermission && !loan.wanted && !(deaf && !WakeWords.state.value.unreadable)) {
                val generation = wakeCalls.generation
                val pcmBytes = record.nextFrame()
                amplify(pcmBytes)
                if (!hearing.hear(pcmBytes, generation)) break
            }
            if (loan.wanted) {
                Log.i(TAG, "Wake word off: phone_call, the call has the microphone")
                CallDiagnostics.note("wake phone_call")
                _state.update { it.copy(wakeListeningActive = false) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Audio capture loop restarting after error: ${e.message}")
            _state.update { it.copy(wakeListeningActive = false) }
            failed = true
        } finally {
            try {
                record?.close()
            } catch (_: Exception) {
            }
            loan.release()
            try {
                detector?.close()
            } catch (_: Exception) {
            }
        }
        // Only now, with the microphone given back: a phone call may want it.
        if (failed) pause(1_500L)
    }
}
