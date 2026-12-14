package jadx.emu.ext.unidbg

import com.github.unidbg.AndroidEmulator
import com.github.unidbg.arm.backend.BackendFactory
import com.github.unidbg.linux.android.AndroidEmulatorBuilder
import com.github.unidbg.linux.android.AndroidResolver
import com.github.unidbg.linux.android.dvm.AbstractJni
import com.github.unidbg.linux.android.dvm.DvmObject
import com.github.unidbg.linux.android.dvm.Jni as UnidbgJni
import com.github.unidbg.linux.android.dvm.StringObject
import com.github.unidbg.linux.android.dvm.VM
import com.github.unidbg.linux.android.dvm.array.ByteArray as UnidbgByteArray
import jadx.plugins.emu.exec.NativeObjects
import java.io.File

/**
 * Builds a unidbg Android emulator, loads the given libraries and runs JNI methods in them.
 *
 * Nothing starts until the first [invoke]. Supported arguments are `int`-like types, `boolean`, `long`, `String`
 * and `byte[]`; results may also be void. Anything else is refused with an exception, never guessed.
 */
internal class UnidbgRunner(
    private val libs: List<File>,       // primary first; the rest are libraries it needs
    private val is64Bit: Boolean,
    private val options: BackendOptions,
    private val workDir: File? = null,  // deleted on close
) : NativeRunner {
    private var emulator: AndroidEmulator? = null
    private var vm: VM? = null
    private var direct: DirectBuffers? = null
    private var loadError: Throwable? = null
    private val engineJni = EngineJni()

    @Synchronized
    private fun ready(): Pair<AndroidEmulator, VM> {
        loadError?.let { throw IllegalStateException("libraries failed to load earlier: ${it.message}", it) }
        emulator?.let { return it to vm!! }
        var emu: AndroidEmulator? = null
        try {
            val e = builder().build()
            emu = e
            e.memory.setLibraryResolver(AndroidResolver(options.sdk))
            val v = e.createDalvikVM()
            v.setVerbose(options.verbose)
            // The default JNI throws for every field, method and class it cannot serve. unidbg catches that exception
            // inside the emulated call and returns -1 as if the native had answered, so the proxy keeps the first
            // failure of each call and invoke() rethrows it: such a native fails loudly instead of answering -1.
            v.setJni(recordingJni(engineJni))
            for (lib in libs.asReversed()) {       // dependencies first, the primary library last
                try {
                    v.loadLibrary(lib, options.jniOnLoad)
                } catch (t: Throwable) {
                    throw IllegalStateException("could not load ${lib.name}: $t", t)
                }
            }
            direct = DirectBuffers.install(e, v)
            emulator = e                            // the fields are only set once everything succeeded
            vm = v
            return e to v
        } catch (t: Throwable) {
            loadError = t
            runCatching { emu?.close() }            // close the LOCAL emulator on any failure path (N4)
            emulator = null
            throw t
        }
    }

    private fun builder(): AndroidEmulatorBuilder {
        val b = if (is64Bit) AndroidEmulatorBuilder.for64Bit() else AndroidEmulatorBuilder.for32Bit()
        unicorn2()?.let { b.addBackendFactory(it) }
        return b
    }

    /** unidbg 0.9.9 wants the unicorn2 CPU registered explicitly; 0.9.8 doesn't need it. Use it when it is on the classpath. */
    private fun unicorn2(): BackendFactory? = try {
        Class.forName("com.github.unidbg.arm.backend.Unicorn2Factory")
            .getConstructor(Boolean::class.javaPrimitiveType).newInstance(true) as BackendFactory
    } catch (_: ClassNotFoundException) {
        null
    }

    @Synchronized
    override fun invoke(className: String, method: String, signature: String, args: List<Any?>, receiver: Any?): Any? =
        invokeWith(className, method, signature, args, receiver, null)

    @Synchronized
    override fun invoke(className: String, method: String, signature: String, args: List<Any?>, receiver: Any?, objects: NativeObjects): Any? =
        invokeWith(className, method, signature, args, receiver, objects)

    private fun invokeWith(className: String, method: String, signature: String, args: List<Any?>, receiver: Any?, objects: NativeObjects?): Any? {
        val (emu, vm) = ready()
        val types = Jni.argTypes(signature)
        require(args.size == types.size) { "$method$signature takes ${types.size} argument(s), got ${args.size}" }
        val state = CallObjects(vm, objects, direct != null)
        val jniArgs = types.mapIndexed { i, t -> toNative(vm, state, args[i], t, i) }.toTypedArray()
        val cls = vm.resolveClass(className)
        val sig = method + signature          // unidbg wants "name(args)ret"
        val self: DvmObject<*>? = when {
            receiver == null -> null
            receiver is jadx.plugins.emu.exec.runtime.DvmObject && objects != null -> state.wrapReceiver(receiver, cls)
            else -> cls.newObject(null)
        }
        jniFailure = null
        engineJni.call = state
        val r = try {
            withLimit(emu, method + signature) { call(emu, cls, self, sig, signature, jniArgs, state) }
        } catch (t: Throwable) {
            state.discard(); direct?.discard()
            throw t
        } finally {
            engineJni.call = null
        }
        jniFailure?.let { state.discard(); direct?.discard(); throw JniFailureException("$method$signature: the native's JNI call failed: $it", it) }
        state.commit()
        direct?.commit()
        return r
    }

    @Volatile private var jniFailure: Throwable? = null

    private fun recordingJni(base: AbstractJni): UnidbgJni {
        return java.lang.reflect.Proxy.newProxyInstance(UnidbgJni::class.java.classLoader, arrayOf(UnidbgJni::class.java)) { _, m, a ->
            try {
                m.invoke(base, *(a ?: emptyArray()))
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val cause = e.targetException
                if (jniFailure == null) jniFailure = cause
                throw cause
            }
        } as UnidbgJni
    }

    /**
     * Runs [body] under the call limit. unidbg's own timeout does not end a call (its dispatcher starts the unfinished
     * task again), so a watchdog stops the CPU at the deadline, repeating until the call has returned.
     */
    private fun <T> withLimit(emu: AndroidEmulator, what: String, body: () -> T): T {
        if (options.maxCallMillis <= 0) return body()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val fired = java.util.concurrent.atomic.AtomicBoolean(false)
        val dog = Thread({
            try {
                Thread.sleep(options.maxCallMillis)
                while (!done.get()) {
                    fired.set(true)
                    runCatching { emu.backend.emu_stop() }
                    Thread.sleep(20)
                }
            } catch (_: InterruptedException) {
            }
        }, "unidbg-call-limit").apply { isDaemon = true; start() }
        try {
            val r = body()
            if (fired.get()) throw CallLimitException("$what ran past the call limit of ${options.maxCallMillis} ms (max-call-millis)")
            return r
        } catch (e: Exception) {
            if (fired.get() && e !is CallLimitException) throw CallLimitException("$what ran past the call limit of ${options.maxCallMillis} ms (max-call-millis)")
            throw e
        } finally {
            done.set(true)
            dog.interrupt()
        }
    }

    private fun call(emu: AndroidEmulator, cls: com.github.unidbg.linux.android.dvm.DvmClass, self: DvmObject<*>?, sig: String, signature: String, jniArgs: Array<Any>, state: CallObjects): Any? =
        when (val ret = Jni.returnType(signature)) {
            "V" -> { if (self != null) self.callJniMethod(emu, sig, *jniArgs) else cls.callStaticJniMethod(emu, sig, *jniArgs); Unit }
            // ART converts a JNI return to its declared type: jbyte and jshort sign-extend, jchar zero-extends,
            // and a jboolean is the low byte, so 0x100 is false and 2 is true
            "I", "S", "B", "C", "Z" -> {
                val w = if (self != null) self.callJniMethodInt(emu, sig, *jniArgs) else cls.callStaticJniMethodInt(emu, sig, *jniArgs)
                when (ret) {
                    "B" -> w.toByte().toInt()
                    "S" -> w.toShort().toInt()
                    "C" -> w and 0xffff
                    "Z" -> (w and 0xff) != 0
                    else -> w
                }
            }
            "J" -> if (self != null) self.callJniMethodLong(emu, sig, *jniArgs) else cls.callStaticJniMethodLong(emu, sig, *jniArgs)
            else -> {
                if (!ret.startsWith("L") && ret != "[B") throw UnsupportedOperationException("return type $ret is not supported")
                val o: DvmObject<*>? = if (self != null) self.callJniMethodObject(emu, sig, *jniArgs) else cls.callStaticJniMethodObject(emu, sig, *jniArgs)
                fromNative(o, ret, state)
            }
        }

    private fun toNative(vm: VM, state: CallObjects, v: Any?, type: String, index: Int): Any = when (type) {
        "I", "S", "B", "C" -> when (v) {
            is Int -> v
            is Short -> v.toInt()
            is Byte -> v.toInt()
            is Char -> v.code
            is Boolean -> if (v) 1 else 0
            else -> bad(index, type, v)
        }
        "Z" -> when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            else -> bad(index, type, v)
        }
        "J" -> when (v) {
            is Long -> v
            is Int -> v.toLong()
            else -> bad(index, type, v)
        }
        "Ljava/lang/String;" -> if (v == null) 0 else StringObject(vm, v as? String ?: bad(index, type, v))
        "[B" -> if (v == null) 0 else UnidbgByteArray(vm, v as? ByteArray ?: bad(index, type, v))
        else -> if (type.startsWith("L") && v != null) {
            try { state.wrap(v, type) ?: 0 } catch (e: UnsupportedOperationException) { throw UnsupportedOperationException("argument ${index + 1} has type $type, which is not supported: ${e.message}") }
        } else if (type.startsWith("L")) 0
        else throw UnsupportedOperationException("argument ${index + 1} has type $type, which is not supported")
    }

    private fun bad(index: Int, type: String, v: Any?): Nothing =
        throw IllegalArgumentException("argument ${index + 1} should be $type, got ${v?.javaClass?.simpleName ?: "null"}")

    private fun fromNative(o: DvmObject<*>?, type: String, state: CallObjects): Any? = when {
        o == null -> null
        type == "Ljava/lang/String;" -> o.value as? String ?: throw UnsupportedOperationException("the native returned a ${o.value?.javaClass?.simpleName} for a String")
        type == "[B" -> o.value as? ByteArray
        else -> state.unwrap(o)
    }

    @Synchronized
    override fun close() {
        runCatching { emulator?.close() }
        emulator = null
        vm = null
        workDir?.deleteRecursively()
    }
}

/** A JNI call the native made failed (a field, method or class the backend cannot serve); its result is not an answer. */
internal class JniFailureException(message: String, cause: Throwable) : RuntimeException(message, cause)

/** A native call stopped at the call limit. The emulator is left mid-function, so the runner must not be reused. */
internal class CallLimitException(message: String) : RuntimeException(message)
