package com.chrisuthe.carsurvey

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.chrisuthe.carsurvey.bus.BusFactory
import com.chrisuthe.carsurvey.core.Engine
import com.chrisuthe.carsurvey.core.EventLog
import com.chrisuthe.carsurvey.core.LogThread
import com.chrisuthe.carsurvey.core.PressJournal
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Trouble
import com.chrisuthe.carsurvey.flow.ProgressStore
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The only owner of the process' [Engine]. It is kept until its shutdown has returned true; only then is
 * another one made, with a bus, a log and a journal of its own; the progress is the one of [store]. While the app is on the screen it is
 * kept from section to section, but do not hold on to it: ask for it again for every section. When it is
 * released, and all about the service, is decided by [policy], on the main thread.
 */
object Recorder {
    private class Held(val engine: Engine, val log: LogThread, val progress: Progress)

    private val main = Handler(Looper.getMainLooper())
    private val background =
        Executors.newSingleThreadExecutor { Thread(it, "survey-recorder").apply { isDaemon = true } }
    private val own: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val asking = AtomicBoolean()

    /** The problems that are written as lines already, by this log or one before it. */
    private val told: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    /** The one that the problems are given to, also while its engine is still being made. */
    @Volatile
    private var log: LogThread? = null

    /** The application, from its first moment. */
    @Volatile
    lateinit var app: Context
        private set

    /** Has the one progress of the process, which outlives the engines. */
    internal lateinit var store: ProgressStore
        private set

    /** A copy: asking the progress itself would wait for its disk. */
    @Volatile
    private var progressProblems: List<String> = emptyList()

    private val keeper = Keeper(::make, ::shutDown) { Thread.sleep(RETRY_MS) }

    private val wake: Runnable = Runnable { policy.onWake() }
    private val actions: ServicePolicy.Actions = object : ServicePolicy.Actions {
        override fun engine(): ServicePolicy.EngineView {
            val (stage, held) = keeper.view
            val s = held?.engine?.state
            return ServicePolicy.EngineView(stage, s?.section, s?.open == true, s?.touching == true)
        }

        override fun askEngine() = background.execute {
            get(app)
            main.post { policy.onAnswer() }
        }

        override fun startService() = RecorderService.startNow(app)
        override fun foreground() = RecorderService.foreground()
        override fun stopSelf(startId: Int) = RecorderService.stopSelf(startId)
        override fun begin(section: SectionId) = keeper.live?.engine?.startSection(section) != null

        override fun end() {
            current?.endSection()
        }

        // Asked again in the moment it is done: the engine's state may have changed since.
        override fun release() = keeper.release { h -> h.engine.state.run { section == null && !open && !touching } }

        override fun wakeIn(ms: Long?) {
            main.removeCallbacks(wake)
            if (ms != null) main.postDelayed(wake, ms)
        }
    }

    /** Only used on the main thread. */
    internal val policy: ServicePolicy = ServicePolicy(actions, SystemClock::elapsedRealtime)

    /** True once it is known that this is not a head unit: there is no bus, and so no engine. */
    @Volatile
    var unsupported = false
        private set

    /** The engine there is, if there is one; it may be shutting down, and then starts nothing more. Never waits. */
    val current: Engine? get() = keeper.current?.engine

    /** The progress of [current]. There may be no other on its file. */
    val progress: Progress? get() = keeper.current?.progress

    /** What went wrong since the process started. Never waits; what the progress says may be one call old. */
    val problems: List<String>
        get() {
            val h = keeper.current
            if (h != null && asking.compareAndSet(false, true)) {
                background.execute {
                    asking.set(false)
                    progressProblems = h.progress.problems
                }
            }
            return (synchronized(own) { own.toList() } + h?.log?.problems.orEmpty() + progressProblems).distinct()
        }

    /** What is wrong with the recording now. Never waits. */
    internal val trouble: Set<Trouble> get() = keeper.current?.log?.trouble.orEmpty()

    /** As [problems], without what the progress says. Never waits. */
    internal val logProblems: List<String>
        get() = synchronized(own) { own.toList() } + keeper.current?.log?.problems.orEmpty()

    /** What of [problems] this process wrote into the steps. Never waits. */
    internal val toldProblems: Set<String> get() = synchronized(told) { told.toSet() }

    /** Waits until what was recorded until now is on the disk: never on the main thread. False if it was not in time. */
    internal fun flushLog(timeoutMs: Long): Boolean = keeper.current?.log?.drained(timeoutMs) ?: true

    /** It is only handed over here, so that this may be called on any thread. */
    internal fun problem(text: String) {
        own.add(text)
        log?.problem(text)
    }

    /** Called once, first of all, on the main thread. */
    internal fun attach(application: Context) {
        app = application
        store = ProgressStore(filesDir(application), onProblem = ::problem, onChange = Hub::wake).also { it.load() }
    }

    fun filesDir(context: Context): File = File(context.filesDir, "survey")

    /**
     * The engine, made if there is none. Null if this is not a head unit, or if it could not be made (see
     * [problems]). It waits for the disk, and for an engine that is being shut down. But not on the main
     * thread: there it gives what there is, or null. Use [getAsync] there.
     */
    fun get(context: Context): Engine? {
        if (Looper.myLooper() == Looper.getMainLooper()) return keeper.live?.engine
        val engine = try {
            keeper.get()?.engine
        } catch (t: Throwable) {
            problem("recorder: ${t.javaClass.simpleName}")
            null
        }
        // Only now can the policy see it, and a press that was open from the start changes no state.
        main.post { policy.onChange() }
        return engine
    }

    /** As [get], without waiting. [onReady] is called on the main thread. */
    fun getAsync(context: Context, onReady: (Engine?) -> Unit) = onMain {
        policy.onAsk()
        background.execute {
            val engine = get(context)
            main.post {
                onReady(engine)
                policy.onAnswer()
            }
        }
    }

    /**
     * Starts recording [section], with the service, as soon as there is an engine for it. Call it while the app
     * is on the screen. [onOutcome] is called once, on the main thread.
     */
    fun startSection(section: SectionId, onOutcome: (StartOutcome) -> Unit = {}) =
        onMain { policy.startSection(section, onOutcome) }

    /** Withdraws a [startSection] that still waits for an engine. */
    fun cancelStart() = onMain { policy.cancelStart() }

    /** Ends the section, and withdraws a [startSection] that still waits. */
    fun endSection() = onMain { policy.endSection() }

    internal fun onMain(what: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) what() else main.post(what)
    }

    private fun make(): Held? {
        val context = app
        val bus = BusFactory.create(context, ::problem)
        unsupported = bus == null
        if (bus == null) return null
        val dir = filesDir(context)
        dir.mkdirs()
        val clock = AndroidClock(context)
        val log = LogThread(EventLog(dir, { dir.usableSpace }), clock, told = told)
        this.log = log
        // Those from before there was one. How many lines the one before dropped it has told of itself.
        synchronized(own) { own.toList() }.filterNot { it.startsWith("dropped ") }.forEach(log::problem)
        try {
            val progress = store.await()
            val engine = Engine(bus, PressJournal(File(dir, "press")), log, progress, clock)
            engine.addObserver(RecorderService.Watcher())
            engine.addObserver(Hub)
            engine.start()
            return Held(engine, log, progress)
        } catch (t: Throwable) {
            log.close(RETRY_MS) // No engine has it, and nothing was written yet.
            throw t
        }
    }

    private fun shutDown(h: Held): Boolean {
        if (h.engine.state.open) return false // Nothing else could release it.
        val down = h.engine.shutdown()
        if (down) {
            own.addAll(h.log.problems)
            own.addAll(h.progress.problems)
        }
        return down
    }

    private const val RETRY_MS = 5_000L
}
