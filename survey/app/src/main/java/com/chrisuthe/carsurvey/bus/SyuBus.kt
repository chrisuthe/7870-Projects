package com.chrisuthe.carsurvey.bus

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException
import com.chrisuthe.carsurvey.core.Bus
import com.chrisuthe.carsurvey.core.BusListener
import com.chrisuthe.carsurvey.core.GatedCommand
import com.chrisuthe.carsurvey.core.Registration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The car, through the head unit's vendor service. Binding is done on one thread, registering on another
 * ([Registrar]), sending on the caller's. Calls and callbacks after [stop] do nothing, but that [send] throws;
 * it is not used again after that.
 *
 * The vendor's interfaces are hand-written (there is no AIDL): the transaction numbers and the order inside
 * the parcels are those that were verified on a head unit. A callback carries the code but not the module, so
 * there is one per module.
 */
class SyuBus(private val context: Context, private val problem: (String) -> Unit) : Bus {
    private val registrar = Registrar(::register, ::isLive, problem)
    private val binding = ScheduledThreadPoolExecutor(1) { Thread(it, "survey-bind").apply { isDaemon = true } }

    /** Held for moving to another connection and for passing something on, never across a call to the vendor. */
    private val lock = Any()

    // Guarded by lock.
    private var listener: BusListener? = null
    private var stopped = false
    private var attempt: Connection? = null
    private var retry: Future<*>? = null

    /** The connection that the listener was told of. Set with the lock. */
    @Volatile
    private var current: Connection? = null

    override fun start(listener: BusListener): Unit = synchronized(lock) {
        if (stopped || this.listener != null) return
        this.listener = listener
        bindIn(0)
    }

    override fun register(module7Codes: List<Int>) {
        synchronized(lock) { current?.let { registrar.register(it, module7Codes) } }
    }

    override fun registerAll() {
        synchronized(lock) { current?.let { registrar.registerAll(it) } }
    }

    override fun stop(): Unit = synchronized(lock) {
        if (stopped) return
        stopped = true
        val last = current
        val bound = attempt
        current = null
        attempt = null
        retry?.cancel(false)
        registrar.end { if (last != null) unregisterAll(last) }
        binding.execute {
            bound?.let(::unbind)
            binding.shutdown()
        }
    }

    // Binding, on the thread "survey-bind".

    /** Call with the lock. */
    private fun bindIn(ms: Long) {
        retry?.cancel(false)
        retry = binding.schedule({ bind() }, ms, TimeUnit.MILLISECONDS)
    }

    /** Asks again every [REBIND_MS] until there is a connection. */
    private fun bind() {
        val fresh = Connection()
        val old = synchronized(lock) {
            if (stopped || current != null) return
            bindIn(REBIND_MS)
            attempt.also { attempt = fresh }
        }
        try {
            val intent = Intent(TOOLKIT_ACTION).setPackage(VENDOR_PACKAGE)
            if (!context.bindService(intent, fresh, Context.BIND_AUTO_CREATE)) problem("bus: the vendor service refused")
        } catch (t: Throwable) {
            problem("bus: bind ${t.javaClass.simpleName}")
        }
        old?.let(::unbind) // After the new one, so that a service that is slow to start is not let go of.
    }

    /** Also needed for an attempt that was refused. */
    private fun unbind(c: Connection) {
        try {
            c.toolkit?.unlinkToDeath(c, 0)
        } catch (_: Throwable) {
        }
        try {
            context.unbindService(c)
        } catch (_: Throwable) {
        }
    }

    private fun lost(c: Connection, rebindMs: Long = REBIND_FIRST_MS): Unit = synchronized(lock) {
        if (stopped || attempt !== c) return
        attempt = null
        if (current === c) {
            current = null
            listener?.onDisconnected()
        }
        binding.execute { unbind(c) }
        bindIn(rebindMs)
    }

    /** One bind. Its callbacks come on the main thread, [binderDied] on a binder thread; they only pass on. */
    private inner class Connection : ServiceConnection, IBinder.DeathRecipient {
        @Volatile
        var toolkit: IBinder? = null
        val modules = ConcurrentHashMap<Int, IBinder>()

        /** Strongly held: the vendor's side only has a binder to them. */
        val callbacks = ConcurrentHashMap<Int, ModuleCallback>()

        val isAlive: Boolean get() = toolkit?.isBinderAlive == true

        override fun onServiceConnected(name: ComponentName?, service: IBinder): Unit = synchronized(lock) {
            if (stopped || attempt !== this) return
            if (current === this) return lost(this) // Another binder, though nobody said the first was gone.
            toolkit = service
            try {
                service.linkToDeath(this, 0)
            } catch (_: Throwable) {
                return lost(this)
            }
            retry?.cancel(false)
            current = this
            listener?.onConnected()
            registrar.connected(this)
        }

        override fun onServiceDisconnected(name: ComponentName?) = lost(this)
        override fun onBindingDied(name: ComponentName?) = lost(this)
        override fun onNullBinding(name: ComponentName?) = lost(this, REBIND_MS)
        override fun binderDied() = lost(this)
    }

    // Calls to the vendor, on the registrar's thread.

    private fun isLive(c: Connection): Boolean = current === c && c.isAlive

    private fun register(c: Connection, module: Int, code: Int) {
        val binder = c.modules[module] ?: getRemoteModule(c, module).also { c.modules[module] = it }
        val callback = c.callbacks.getOrPut(module) { ModuleCallback(c, module) }
        call { data, reply ->
            data.writeInterfaceToken(MODULE_DESC)
            data.writeStrongBinder(callback.asBinder())
            data.writeInt(code)
            data.writeInt(REGISTER_FLAG)
            taken(binder.transact(TXN_REGISTER, data, reply, 0))
            reply.readException()
        }
    }

    private fun getRemoteModule(c: Connection, module: Int): IBinder = call { data, reply ->
        val toolkit = c.toolkit ?: throw RemoteException("not connected")
        data.writeInterfaceToken(TOOLKIT_DESC)
        data.writeInt(module)
        taken(toolkit.transact(TXN_GET_MODULE, data, reply, 0))
        reply.readException()
        reply.readStrongBinder() ?: throw RemoteException("no module")
    }

    /** Otherwise the vendor would go on calling callbacks that nobody listens to, for as long as we live. */
    private fun unregisterAll(c: Connection) {
        for ((module, callback) in c.callbacks) {
            val binder = c.modules[module] ?: continue
            for (code in Registration.MODULES[module].orEmpty()) {
                if (!c.isAlive) return
                try {
                    unregister(binder, callback, code)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun unregister(binder: IBinder, callback: ModuleCallback, code: Int) = call { data, reply ->
        data.writeInterfaceToken(MODULE_DESC)
        data.writeStrongBinder(callback.asBinder())
        data.writeInt(code)
        taken(binder.transact(TXN_UNREGISTER, data, reply, 0))
        reply.readException()
    }

    /** Takes no lock and waits for nothing but the vendor's answer. */
    override fun send(command: GatedCommand) {
        val c = current
        val binder = c?.modules?.get(GatedCommand.MODULE)
        if (c == null || binder == null || !c.isAlive || !binder.isBinderAlive) throw RemoteException("not connected")
        call { data, reply ->
            data.writeInterfaceToken(MODULE_DESC)
            data.writeInt(command.profile.command)
            data.writeIntArray(intArrayOf(command.n, command.value))
            data.writeFloatArray(null)
            data.writeStringArray(null)
            taken(binder.transact(TXN_CMD, data, reply, 0))
            reply.readException()
        }
    }

    private inline fun <T> call(what: (Parcel, Parcel) -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            return what(data, reply)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun taken(result: Boolean) {
        if (!result) throw RemoteException("not taken")
    }

    // Callbacks, on binder threads.

    private fun deliver(
        c: Connection, module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?,
    ) {
        synchronized(lock) { if (current === c) listener?.onEvent(module, code, ints, floats, strings) }
    }

    private inner class ModuleCallback(private val c: Connection, private val module: Int) : Binder(), IInterface {
        init {
            attachInterface(this, CALLBACK_DESC)
        }

        override fun asBinder(): IBinder = this

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(CALLBACK_DESC)
                return true
            }
            if (code != TXN_UPDATE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK_DESC)
            val signal = data.readInt()
            val ints = data.createIntArray()
            val floats = data.createFloatArray()
            val strings = data.createStringArray()
            deliver(c, module, signal, ints, floats, strings)
            reply?.writeNoException()
            return true
        }
    }

    companion object {
        private const val VENDOR_PACKAGE = "com.syu.ms"
        private const val TOOLKIT_ACTION = "com.syu.ms.toolkit"

        private const val TOOLKIT_DESC = "com.syu.ipc.IRemoteToolkit"
        private const val MODULE_DESC = "com.syu.ipc.IRemoteModule"
        private const val CALLBACK_DESC = "com.syu.ipc.IModuleCallback"

        private const val TXN_GET_MODULE = 1
        private const val TXN_CMD = 1
        private const val TXN_REGISTER = 3
        private const val TXN_UNREGISTER = 4
        private const val TXN_UPDATE = 1
        private const val REGISTER_FLAG = 1

        private const val REBIND_FIRST_MS = 1_000L
        private const val REBIND_MS = 5_000L

        /** Whether this is a head unit that has the vendor's service. */
        fun isAvailable(context: Context): Boolean = try {
            context.packageManager.getPackageInfo(VENDOR_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
