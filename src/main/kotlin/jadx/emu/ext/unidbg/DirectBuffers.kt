package jadx.emu.ext.unidbg

import com.github.unidbg.AndroidEmulator
import com.github.unidbg.Emulator
import com.github.unidbg.arm.Arm64Svc
import com.github.unidbg.linux.android.dvm.DvmObject
import com.github.unidbg.linux.android.dvm.VM
import com.github.unidbg.memory.MemoryBlock
import com.github.unidbg.arm.context.RegisterContext
import java.nio.ByteBuffer
import java.util.IdentityHashMap

/**
 * `GetDirectBufferAddress` and `GetDirectBufferCapacity` for a `ByteBuffer` handed to a native. unidbg does not implement
 * them: a call is logged and the native reads -1. A direct buffer's bytes are copied into emulator memory the first time the
 * native asks for its address and copied back when the call returned, so what the native wrote into the buffer is visible
 * to the emulated app. A buffer without its own memory answers NULL and -1, as JNI specifies.
 *
 * Only arm64 is served. On arm32 a buffer argument is refused before the native runs.
 */
internal class DirectBuffers private constructor(private val emu: AndroidEmulator, private val vm: VM) {
    private val blocks = IdentityHashMap<ByteBuffer, MemoryBlock>()

    private fun buffer(arg: Int): ByteBuffer? {
        val p = emu.getContext<RegisterContext>().getPointerArg(arg) ?: return null
        val o = vm.getObject<DvmObject<*>>(p.toIntPeer())
        return o?.value as? ByteBuffer
    }

    private fun install() {
        val table = vm.jniEnv.getPointer(0)
        val svc = emu.svcMemory
        // JNIEnv function table, 8 bytes per slot: GetDirectBufferAddress is 230, GetDirectBufferCapacity 231
        table.setPointer(230L * 8, svc.registerSvc(object : Arm64Svc() {
            override fun handle(emulator: Emulator<*>): Long {
                val b = buffer(1)?.takeIf { it.isDirect } ?: return 0
                val block = blocks.getOrPut(b) {
                    val cap = b.capacity()
                    val m = emu.memory.malloc(maxOf(cap, 1), true)
                    val bytes = ByteArray(cap)
                    b.duplicate().apply { clear() }.get(bytes)
                    m.pointer.write(0, bytes, 0, cap)
                    m
                }
                return block.pointer.peer
            }
        }))
        table.setPointer(231L * 8, svc.registerSvc(object : Arm64Svc() {
            override fun handle(emulator: Emulator<*>): Long = buffer(1)?.takeIf { it.isDirect }?.capacity()?.toLong() ?: -1L
        }))
    }

    /** Copies what the native wrote back into its buffers and releases the emulator memory. */
    fun commit() {
        for ((b, m) in blocks) {
            val bytes = m.pointer.getByteArray(0, b.capacity())
            b.duplicate().apply { clear() }.put(bytes)
        }
        discard()
    }

    fun discard() {
        for (m in blocks.values) runCatching { m.free() }
        blocks.clear()
    }

    companion object {
        /** Serves the two functions on [vm]; null for a 32-bit emulator. */
        fun install(emu: AndroidEmulator, vm: VM): DirectBuffers? {
            if (emu.pointerSize != 8) return null
            return DirectBuffers(emu, vm).also { it.install() }
        }
    }
}
