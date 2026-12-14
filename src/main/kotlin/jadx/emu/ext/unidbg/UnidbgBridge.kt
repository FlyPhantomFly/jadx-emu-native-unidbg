package jadx.emu.ext.unidbg

import jadx.plugins.emu.exec.NativeBridge
import jadx.plugins.emu.exec.NativeObjects
import jadx.plugins.emu.exec.NotHandled
import jadx.plugins.emu.exec.runtime.DvmObject
import jadx.plugins.emu.exec.runtime.UnknownVal
import org.slf4j.Logger

/**
 * The engine's view of the backend. Runs the methods in [allowed] and answers [NotHandled] for everything else,
 * so natives that weren't asked for behave exactly as they would with no backend.
 *
 * An instance native runs on a fresh unidbg object of the receiver's class. Every JNI call that would read or
 * change the receiver's state (a field read or write, a method call on it) is refused and reported, so a native that
 * needs the emulated instance's fields fails instead of answering from the fresh object, and a native that does not
 * touch them answers as on a device. The fresh object has no identity across calls.
 */
internal class UnidbgBridge(
    private val allowed: Set<String>,
    private val runner: NativeRunner,
    private val options: BackendOptions,
    private val log: Logger,
) : NativeBridge {
    private val reported = HashSet<String>()
    private val refusals = HashSet<String>()
    @Volatile private var dead = false
    private var deadReason = ""

    override fun call(className: String, methodName: String, signature: String, args: List<Any?>, receiver: Any?): Any? =
        run(className, methodName, signature, args, receiver, null)

    override fun call(className: String, methodName: String, signature: String, args: List<Any?>, receiver: Any?, objects: NativeObjects): Any? =
        run(className, methodName, signature, args, receiver, objects)

    private fun run(className: String, methodName: String, signature: String, args: List<Any?>, receiver: Any?, objects: NativeObjects?): Any? {
        val key = Jni.key(className, methodName)
        if (key !in allowed) return NotHandled
        if (dead) {
            if (refusals.add(key)) log.info("unidbg: {}{} skipped, the runner crashed earlier ({})", key, signature, deadReason)
            return NotHandled
        }
        if (args.any { it is UnknownVal } || receiver is UnknownVal) {
            log.debug("unidbg: {}{} skipped, an argument is unknown", key, signature)
            return NotHandled
        }
        return try {
            val result = if (objects != null) runner.invoke(className, methodName, signature, args, receiver, objects) else runner.invoke(className, methodName, signature, args, receiver)
            log.debug("unidbg: {}{} -> {}", key, signature, describe(result))
            result
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            // a rejected argument or a JNI call the backend cannot serve leaves the emulator usable (unidbg unwinds
            // the call); anything else, a call stopped at the limit included, leaves it mid-function
            val crash = e !is IllegalArgumentException && e !is UnsupportedOperationException && e !is JniFailureException
            if (crash) {
                // the emulator's state is no longer trustworthy: refuse everything after this
                dead = true; deadReason = e.toString()
            }
            // say it loudly once per method; a decryptor called from thousands of places would otherwise flood the log
            val first = synchronized(reported) { reported.add(key + signature) }
            if (first) log.warn("unidbg: {}{} failed: {}", key, signature, e.toString())
            else log.debug("unidbg: {}{} failed again: {}", key, signature, e.toString())
            NotHandled
        }
    }

    private fun describe(r: Any?): String = when (r) {
        null -> "null"
        is Unit -> "void"
        is ByteArray -> "byte[${r.size}]"
        is String -> "\"${r.take(40)}\"" + if (r.length > 40) "..." else ""
        else -> r.toString()
    }
}
