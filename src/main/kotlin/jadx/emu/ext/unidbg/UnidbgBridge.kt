package jadx.emu.ext.unidbg

import jadx.plugins.emu.exec.NativeBridge
import jadx.plugins.emu.exec.NotHandled
import jadx.plugins.emu.exec.runtime.DvmObject
import jadx.plugins.emu.exec.runtime.UnknownVal
import org.slf4j.Logger

/**
 * The engine's view of the backend. Runs the methods in [allowed] and answers [NotHandled] for everything else,
 * so natives that weren't asked for behave exactly as they would with no backend.
 *
 * A receiver that carries fields is refused by default: the backend cannot reproduce an instance's fields in the
 * emulated VM, so running the native on a fresh object can return plausible but wrong data. Callers that accept
 * that risk set the `allow-stateful-receivers` option; refusals and relaxed runs are logged once per method.
 */
internal class UnidbgBridge(
    private val allowed: Set<String>,
    private val runner: NativeRunner,
    private val options: BackendOptions,
    private val log: Logger,
) : NativeBridge {
    private val reported = HashSet<String>()
    private val refusals = HashSet<String>()
    private val relaxedNotes = HashSet<String>()
    @Volatile private var dead = false
    private var deadReason = ""

    override fun call(className: String, methodName: String, signature: String, args: List<Any?>, receiver: Any?): Any? {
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
        // The backend cannot reproduce an instance's fields in the emulated VM, so a receiver that carries
        // state would get silently replaced by a fresh object and a field-reading native would answer with
        // plausible but wrong data. Refusing it (NotHandled) is the honest default; the allow-stateful-receivers
        // option runs it anyway on a fresh object. Non-Dvm receivers (host objects, the standalone runner's
        // marker) and field-less receivers keep running as before.
        if (receiver is DvmObject && receiver.fields.isNotEmpty()) {
            if (!options.allowStatefulReceivers) {
                if (refusals.add(key)) log.info("unidbg: {}{} refused: the receiver carries {} field(s) the backend cannot reproduce; run it anyway with the option allow-stateful-receivers=true", key, signature, receiver.fields.size)
                return NotHandled
            }
            if (relaxedNotes.add(key)) log.info("unidbg: {}{} runs on a fresh object; its {} field(s) are not reproduced (allow-stateful-receivers)", key, signature, receiver.fields.size)
        }
        return try {
            val result = runner.invoke(className, methodName, signature, args, receiver)
            log.debug("unidbg: {}{} -> {}", key, signature, describe(result))
            result
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            val crash = e !is IllegalArgumentException && e !is UnsupportedOperationException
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
