package app.winters.octo.desktop.audio

import app.winters.octo.audio.AutomixSettings
import app.winters.octo.audio.ClientCertificate
import app.winters.octo.audio.DspSettings
import app.winters.octo.audio.Engine
import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.EngineException
import app.winters.octo.audio.EngineListener
import app.winters.octo.audio.EqSettings
import app.winters.octo.audio.PlaybackState
import app.winters.octo.audio.QueueItem
import app.winters.octo.audio.ReplayGainSettings
import app.winters.octo.audio.SongProfile
import app.winters.octo.audio.TrustedCertificate
import app.winters.octo.audio.PanicHeader
import app.winters.octo.audio.enginePanicCounts
import app.winters.octo.audio.panicNotesWritten
import app.winters.octo.audio.setPanicNoteFolder
import app.winters.octo.desktop.system.CrashNote
import app.winters.octo.desktop.system.NoteKind
import com.sun.jna.Native
import java.io.File
import app.winters.octo.audio.OutputDevice as EngineDevice
import app.winters.octo.audio.OutputFormat as EngineFormat
import app.winters.octo.audio.RepeatMode as EngineRepeat

// Where the engine's clock says the listener is: which queue item, how far
// in (with a fraction, for word-by-word lyrics), and its length when known.
data class Heard(val itemId: String?, val positionMs: Double, val durationMs: Long?)

// How many events wait in the engine for the listener, and how many calls
// wait for the engine's own thread.
data class EngineQueued(val events: Long, val commands: Long)

// The calls the desktop player makes on the audio engine. The real one is
// the Rust engine through its bindings; the tests give a pretend one that
// writes down what it was asked, so the player's side can be checked
// without a sound device or the native library.
interface AudioEngine : AutoCloseable {
    fun setListener(listener: (EngineEvent) -> Unit)

    fun load(items: List<QueueItem>, startIndex: Int, startMs: Long, play: Boolean)

    // Replaces the whole queue around the song the engine is playing, which
    // carries on. The engine finds that song in `items` by its id, and uses
    // `current` only when it is not there.
    fun replaceQueue(items: List<QueueItem>, current: Int)

    fun skipTo(index: Int)

    fun play()

    fun pause()

    fun stop()

    fun seek(positionMs: Long)

    fun setVolume(linear: Float)

    fun setRepeat(mode: EngineRepeat)

    fun setStopAfterCurrent(on: Boolean)

    // How much of a stream is ready before a song starts, in milliseconds.
    fun setStartAfter(ms: Int)

    fun setCrossfade(ms: Int)

    // How blends are chosen and shaped: smart transitions, filter sweeps,
    // tempo matching and the longest blend.
    fun setAutomix(settings: AutomixSettings)

    // The server's transition profile of the song queued as `itemId`, which
    // the engine then plans that song's blends from; null forgets it.
    fun setSongProfile(itemId: String, profile: SongProfile?)

    fun setEq(eq: EqSettings)

    fun setReplayGain(settings: ReplayGainSettings)

    fun setDsp(dsp: DspSettings)

    fun setSpeed(speed: Float, pitch: Float)

    // Plays to one device, or follows the system's default with null.
    fun setOutputDevice(id: String?)

    fun devices(): List<EngineDevice>

    fun currentDevice(): EngineDevice?

    // What the open device runs at, once one is open.
    fun outputFormat(): EngineFormat?

    // How many times the engine opened its output device again since it
    // started; null when it cannot say.
    fun deviceReopens(): Long? = null

    // What waits in the engine's queues now; null when it cannot say.
    fun queued(): EngineQueued? = null

    fun heard(): Heard

    fun state(): PlaybackState

    // Sends a Position event this often while playing; 0 for none.
    fun setPositionInterval(ms: Int)

    // The certificates the listener trusted, as pins by host (a key's or,
    // kept from before, a whole certificate's SHA-256), so songs stream from
    // the servers the app itself may reach.
    // Replaces the ones given before.
    fun setTrustedCertificates(pins: Map<String, String>)

    // The client certificate offered to the server's own origins from the
    // next connection on, or none with null. One the engine cannot present
    // throws EngineException, and none is offered then.
    fun setClientCertificate(certificate: ClientCertificate?)
}

// The Rust engine behind the interface. Every call returns at once; the
// engine does the work on its own threads.
class NativeAudioEngine(private val engine: Engine) : AudioEngine {
    // Once closed, calls do nothing and questions get the last answer: the
    // window can draw a frame, and the media controls hear a last change,
    // after the engine is gone on the way out.
    @Volatile
    private var closed = false

    @Volatile
    private var lastHeard = Heard(null, 0.0, null)

    private inline fun <T> ifOpen(otherwise: T, call: () -> T): T {
        if (closed) return otherwise
        return try {
            call()
        } catch (e: IllegalStateException) {
            // Closed on another thread while this call was on its way.
            if (closed) otherwise else throw e
        }
    }

    override fun setListener(listener: (EngineEvent) -> Unit) {
        engine.setListener(
            object : EngineListener {
                // JNA attaches the engine's event thread to the JVM for each
                // call and detaches it after, a new Java thread every time.
                // Kept attached, it is one Java thread until the engine ends
                // it, when JNA detaches it.
                private val attached = ThreadLocal.withInitial { false }

                override fun onEvent(event: EngineEvent) {
                    if (!attached.get()) {
                        Native.detach(false)
                        attached.set(true)
                    }
                    try {
                        listener(event)
                    } catch (e: Throwable) {
                        // The engine's thread must never see a throw from the app's listener.
                        runCatching { CrashNote.record(Thread.currentThread(), e, NoteKind.Error) }
                    }
                }
            },
        )
    }

    override fun load(items: List<QueueItem>, startIndex: Int, startMs: Long, play: Boolean) = ifOpen(Unit) { engine.load(items, startIndex.coerceAtLeast(0).toUInt(), startMs.coerceAtLeast(0).toULong(), play) }

    override fun replaceQueue(items: List<QueueItem>, current: Int) = ifOpen(Unit) { engine.replaceQueue(items, current.coerceAtLeast(0).toUInt()) }

    override fun skipTo(index: Int) = ifOpen(Unit) { engine.skipTo(index.coerceAtLeast(0).toUInt()) }

    override fun play() = ifOpen(Unit) { engine.play() }

    override fun pause() = ifOpen(Unit) { engine.pause() }

    override fun stop() = ifOpen(Unit) { engine.stop() }

    override fun seek(positionMs: Long) = ifOpen(Unit) { engine.seek(positionMs.coerceAtLeast(0).toULong()) }

    override fun setVolume(linear: Float) = ifOpen(Unit) { engine.setVolume(linear) }

    override fun setRepeat(mode: EngineRepeat) = ifOpen(Unit) { engine.setRepeat(mode) }

    override fun setStopAfterCurrent(on: Boolean) = ifOpen(Unit) { engine.setStopAfterCurrent(on) }

    override fun setStartAfter(ms: Int) = ifOpen(Unit) { engine.setStartAfter(ms.coerceAtLeast(0).toUInt()) }

    override fun setCrossfade(ms: Int) = ifOpen(Unit) { engine.setCrossfade(ms.coerceAtLeast(0).toUInt()) }

    override fun setAutomix(settings: AutomixSettings) = ifOpen(Unit) { engine.setAutomix(settings) }

    // A profile the engine finds not whole is left out: the song is read
    // from its stream as before.
    override fun setSongProfile(itemId: String, profile: SongProfile?) = ifOpen(Unit) {
        try {
            engine.setSongProfile(itemId, profile)
        } catch (e: EngineException) {
            System.err.println("automix: the profile for $itemId was not taken: ${e.message}")
        }
    }

    override fun setEq(eq: EqSettings) = ifOpen(Unit) { engine.setEq(eq) }

    override fun setReplayGain(settings: ReplayGainSettings) = ifOpen(Unit) { engine.setReplaygain(settings) }

    override fun setDsp(dsp: DspSettings) = ifOpen(Unit) { engine.setDsp(dsp) }

    override fun setSpeed(speed: Float, pitch: Float) = ifOpen(Unit) { engine.setSpeed(speed, pitch) }

    override fun setOutputDevice(id: String?) = ifOpen(Unit) { engine.setOutputDevice(id) }

    override fun devices(): List<EngineDevice> = ifOpen(emptyList()) { engine.devices() }

    override fun currentDevice(): EngineDevice? = ifOpen(null) { engine.currentDevice() }

    override fun outputFormat(): EngineFormat? = ifOpen(null) { engine.outputFormat() }

    override fun deviceReopens(): Long? = ifOpen(null) { engine.deviceReopens().toLong() }

    override fun queued(): EngineQueued? = ifOpen(null) {
        engine.queued().let { EngineQueued(it.events.toLong(), it.commands.toLong()) }
    }

    override fun heard(): Heard = ifOpen(lastHeard) {
        val p = engine.position()
        Heard(p.itemId, p.positionMs, p.durationMs?.toLong()).also { lastHeard = it }
    }

    override fun state(): PlaybackState = ifOpen(PlaybackState.IDLE) { engine.state() }

    override fun setPositionInterval(ms: Int) = ifOpen(Unit) { engine.setPositionInterval(ms.coerceAtLeast(0).toUInt()) }

    override fun setTrustedCertificates(pins: Map<String, String>) = ifOpen(Unit) {
        engine.setTrustedCertificates(pins.map { (host, fingerprint) -> TrustedCertificate(host, fingerprint) })
    }

    override fun setClientCertificate(certificate: ClientCertificate?) = ifOpen(Unit) { engine.setClientCertificate(certificate) }

    override fun close() {
        if (closed) return
        closed = true
        engine.shutdown()
        engine.close()
    }

    companion object {
        // The engine playing to the system's devices, or a silent one for
        // tests and machines with no sound.
        fun open(silent: Boolean = false): NativeAudioEngine {
            EnginePanic.setup()
            val engine = if (silent) Engine.newSilent() else Engine()
            EnginePanic.opened = true
            return NativeAudioEngine(engine)
        }
    }
}

// Where the engine writes its panic notes, set once before the first engine
// opens. `config` is null in tests and in a build run from source with no
// logs folder, and then nothing is installed.
object EnginePanic {
    class Config(val folder: File, val version: String, val build: String, val os: String, val processStartMs: Long, val zone: String)

    @Volatile var config: Config? = null

    // True once an engine has been made; the watchdog's reader waits for it.
    @Volatile var opened: Boolean = false
    private var done = false

    @Synchronized
    fun setup() {
        val c = config ?: return
        if (done) return
        done = true
        runCatching {
            setPanicNoteFolder(
                c.folder.path,
                PanicHeader(c.version, c.build, c.os, ProcessHandle.current().pid().toUInt(), c.processStartMs.toULong(), c.zone),
            )
        }
    }

    // The engine's panic notes written so far; 0 before an engine exists.
    fun written(): Long = if (opened) runCatching { panicNotesWritten().toLong() }.getOrDefault(0L) else 0L

    // The count of panics per location, for the report's "Happened n times".
    fun counts(): Map<String, Int> =
        if (opened) runCatching { enginePanicCounts().associate { it.location to it.count.toInt() } }.getOrDefault(emptyMap()) else emptyMap()
}
