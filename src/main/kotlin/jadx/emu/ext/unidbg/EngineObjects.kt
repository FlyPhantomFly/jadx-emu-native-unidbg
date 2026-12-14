package jadx.emu.ext.unidbg

import com.github.unidbg.linux.android.dvm.AbstractJni
import com.github.unidbg.linux.android.dvm.BaseVM
import com.github.unidbg.linux.android.dvm.DvmObject
import com.github.unidbg.linux.android.dvm.StringObject
import com.github.unidbg.linux.android.dvm.VM
import com.github.unidbg.linux.android.dvm.VarArg
import com.github.unidbg.linux.android.dvm.VaList
import com.github.unidbg.linux.android.dvm.array.ByteArray as UnidbgByteArray
import jadx.plugins.emu.exec.NativeObjects
import jadx.plugins.emu.exec.model.FieldRef
import jadx.plugins.emu.exec.runtime.UnknownVal
import java.nio.ByteBuffer
import java.util.IdentityHashMap
import jadx.plugins.emu.exec.runtime.DvmObject as EngineObject

/**
 * The objects of one native call. An emulated object is handed to the native as a unidbg object that carries the engine's
 * object; the field reads and writes the native makes go to the engine's fields through [EngineJni].
 *
 * Writes are held back until the call has returned, then applied together ([commit]), so a native that fails half way
 * leaves the emulated object as it was. A field the engine cannot vouch for, a type or a field the backend cannot map
 * is refused with an exception and never guessed at.
 */
internal class CallObjects(private val vm: VM, private val objects: NativeObjects?, private val buffers: Boolean = true) {
    private val handles = IdentityHashMap<Any, DvmObject<*>>()
    private val pending = LinkedHashMap<Pair<EngineObject, FieldRef>, Any?>()

    /** The engine's [value] as the native sees it. */
    fun wrap(value: Any?, declared: String? = null): DvmObject<*>? = when (value) {
        null -> null
        is String -> StringObject(vm, value)
        is ByteArray -> UnidbgByteArray(vm, value)
        is EngineObject -> {
            requireNotNull(objects) { "an emulated object of ${value.type} needs the engine's object access (NativeObjects)" }
            handles.getOrPut(value) { vm.resolveClass(internal(value.type)).newObject(value) }
        }
        is ByteBuffer -> if (!buffers) throw UnsupportedOperationException("a ByteBuffer is served on arm64 only") else handles.getOrPut(value) { vm.resolveClass("java/nio/ByteBuffer").newObject(value) }
        is ClassLoader -> handles.getOrPut(value) { vm.resolveClass("java/lang/ClassLoader").newObject(value) }
        else -> throw UnsupportedOperationException("a ${value.javaClass.name} value${declared?.let { " for $it" } ?: ""} cannot be handed to a native")
    }

    /** The receiver of an instance native: the engine's object, under the declaring class so the native's symbol is found. */
    fun wrapReceiver(value: EngineObject, declaring: com.github.unidbg.linux.android.dvm.DvmClass): DvmObject<*> {
        requireNotNull(objects) { "a receiver of ${value.type} needs the engine's object access (NativeObjects)" }
        return handles.getOrPut(value) { declaring.newObject(value) }
    }

    /** What the native handed back, as the engine's value. */
    fun unwrap(o: DvmObject<*>?): Any? {
        if (o == null) return null
        return when (val v = o.value) {
            null -> null
            is String, is ByteArray, is EngineObject, is ByteBuffer, is ClassLoader -> v
            else -> throw UnsupportedOperationException("a ${v.javaClass.name} value from the native cannot be handed to the emulated code")
        }
    }

    private fun internal(desc: String) = desc.removePrefix("L").removeSuffix(";")

    private fun engineObject(o: DvmObject<*>): EngineObject =
        o.value as? EngineObject ?: throw UnsupportedOperationException("the native read a field of ${o.objectType?.className ?: "an object"}, which is not an emulated object")

    /** `pkg/Cls->name:T` to the declared field of that name and type. */
    private fun field(obj: EngineObject, signature: String): FieldRef {
        val arrow = signature.indexOf("->")
        val colon = signature.lastIndexOf(':')
        require(arrow > 0 && colon > arrow) { "bad field signature $signature" }
        val owner = "L${signature.substring(0, arrow)};"
        val name = signature.substring(arrow + 2, colon)
        val type = signature.substring(colon + 1)
        val declared = objects!!.instanceFields(obj.type) ?: throw UnsupportedOperationException("the fields of ${obj.type} are not known")
        val candidates = declared.map { it.ref }.filter { it.name == name && it.type == type }
        // a field hidden by a subclass's own of the same name: the class the native named wins, else the most derived
        return (candidates.firstOrNull { it.declClass == owner } ?: candidates.lastOrNull())
            ?: throw UnsupportedOperationException("no field $name:$type on ${obj.type} (as $owner)")
    }

    fun read(dvm: DvmObject<*>, signature: String): Any? {
        val obj = engineObject(dvm)
        val f = field(obj, signature)
        val key = obj to f
        val v = if (pending.containsKey(key)) pending[key] else objects!!.get(obj, f)
        if (v is UnknownVal) throw UnsupportedOperationException("field ${f.name} of ${obj.type} is unknown to the engine")
        return v
    }

    fun write(dvm: DvmObject<*>, signature: String, value: Any?) {
        val obj = engineObject(dvm)
        pending[obj to field(obj, signature)] = value
    }

    /** Applies the writes the native made. Call only after a call that returned. */
    fun commit() {
        for ((k, v) in pending) objects!!.set(k.first, k.second, v)
        pending.clear()
    }

    fun discard() = pending.clear()

    /** A reference field's value for the native; an unmarked 0 in a field that can only hold an object is the engine's null. */
    fun refField(f: Any?, signature: String): DvmObject<*>? {
        if (f is Int && f == 0) {
            val type = signature.substring(signature.lastIndexOf(':') + 1)
            if (type == "Ljava/lang/Object;" || type == "Ljava/lang/Number;" || type == "Ljava/lang/Integer;" || type == "Ljava/io/Serializable;" || type == "Ljava/lang/Comparable;")
                throw UnsupportedOperationException("field $signature holds 0, which may be null or a boxed integer")
            return null
        }
        return wrap(f, signature)
    }
}

/**
 * The JNI the emulator uses. Field accesses on an emulated object go to its engine fields, a few reads of a
 * `ByteBuffer` handle are answered as on a device, and everything else fails loudly as before.
 */
internal class EngineJni : AbstractJni() {
    @Volatile var call: CallObjects? = null

    private fun co(dvm: DvmObject<*>): CallObjects? = if (dvm.value is EngineObject) call else null

    override fun getIntField(vm: BaseVM, o: DvmObject<*>, sig: String): Int =
        co(o)?.let { (it.read(o, sig) as? Number)?.toInt() ?: throw UnsupportedOperationException("$sig does not hold an int") } ?: super.getIntField(vm, o, sig)

    override fun getLongField(vm: BaseVM, o: DvmObject<*>, sig: String): Long =
        co(o)?.let { (it.read(o, sig) as? Number)?.toLong() ?: throw UnsupportedOperationException("$sig does not hold a long") } ?: super.getLongField(vm, o, sig)

    override fun getFloatField(vm: BaseVM, o: DvmObject<*>, sig: String): Float =
        co(o)?.let { (it.read(o, sig) as? Number)?.toFloat() ?: throw UnsupportedOperationException("$sig does not hold a float") } ?: super.getFloatField(vm, o, sig)

    override fun getByteField(vm: BaseVM, o: DvmObject<*>, sig: String): Byte =
        co(o)?.let { (it.read(o, sig) as? Number)?.toByte() ?: throw UnsupportedOperationException("$sig does not hold a byte") } ?: super.getByteField(vm, o, sig)

    override fun getBooleanField(vm: BaseVM, o: DvmObject<*>, sig: String): Boolean =
        co(o)?.let {
            when (val v = it.read(o, sig)) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                else -> throw UnsupportedOperationException("$sig does not hold a boolean")
            }
        } ?: super.getBooleanField(vm, o, sig)

    override fun getObjectField(vm: BaseVM, o: DvmObject<*>, sig: String): DvmObject<*>? =
        co(o)?.let { it.refField(it.read(o, sig), sig) } ?: if (co(o) != null) null else super.getObjectField(vm, o, sig)

    override fun setIntField(vm: BaseVM, o: DvmObject<*>, sig: String, value: Int) {
        co(o)?.write(o, sig, value) ?: super.setIntField(vm, o, sig, value)
    }

    override fun setLongField(vm: BaseVM, o: DvmObject<*>, sig: String, value: Long) {
        co(o)?.write(o, sig, value) ?: super.setLongField(vm, o, sig, value)
    }

    override fun setFloatField(vm: BaseVM, o: DvmObject<*>, sig: String, value: Float) {
        co(o)?.write(o, sig, value) ?: super.setFloatField(vm, o, sig, value)
    }

    override fun setDoubleField(vm: BaseVM, o: DvmObject<*>, sig: String, value: Double) {
        co(o)?.write(o, sig, value) ?: super.setDoubleField(vm, o, sig, value)
    }

    override fun setBooleanField(vm: BaseVM, o: DvmObject<*>, sig: String, value: Boolean) {
        co(o)?.write(o, sig, value) ?: super.setBooleanField(vm, o, sig, value)
    }

    override fun setObjectField(vm: BaseVM, o: DvmObject<*>, sig: String, value: DvmObject<*>?) {
        val c = co(o)
        if (c == null) super.setObjectField(vm, o, sig, value) else c.write(o, sig, c.unwrap(value))
    }

    // reads of a ByteBuffer handle, with the answers a device gives
    private fun buffer(o: DvmObject<*>): ByteBuffer? = o.value as? ByteBuffer

    private fun int(o: DvmObject<*>, sig: String): Int? {
        val b = buffer(o) ?: return null
        return when (sig) {
            "java/nio/ByteBuffer->remaining()I" -> b.remaining()
            "java/nio/ByteBuffer->limit()I" -> b.limit()
            "java/nio/ByteBuffer->position()I" -> b.position()
            "java/nio/ByteBuffer->capacity()I" -> b.capacity()
            else -> null
        }
    }

    private fun bool(o: DvmObject<*>, sig: String): Boolean? {
        val b = buffer(o) ?: return null
        return when (sig) {
            "java/nio/ByteBuffer->isDirect()Z" -> b.isDirect
            "java/nio/ByteBuffer->hasArray()Z" -> b.hasArray()
            else -> null
        }
    }

    private fun array(vm: BaseVM, o: DvmObject<*>, sig: String): DvmObject<*>? {
        val b = buffer(o) ?: return null
        if (sig != "java/nio/ByteBuffer->array()[B") return null
        if (!b.hasArray()) throw UnsupportedOperationException("ByteBuffer.array() on a buffer without an array throws on a device")
        return UnidbgByteArray(vm as VM, b.array())
    }

    override fun callIntMethod(vm: BaseVM, o: DvmObject<*>, sig: String, va: VarArg): Int = int(o, sig) ?: super.callIntMethod(vm, o, sig, va)
    override fun callIntMethodV(vm: BaseVM, o: DvmObject<*>, sig: String, va: VaList): Int = int(o, sig) ?: super.callIntMethodV(vm, o, sig, va)
    override fun callBooleanMethod(vm: BaseVM, o: DvmObject<*>, sig: String, va: VarArg): Boolean = bool(o, sig) ?: super.callBooleanMethod(vm, o, sig, va)
    override fun callBooleanMethodV(vm: BaseVM, o: DvmObject<*>, sig: String, va: VaList): Boolean = bool(o, sig) ?: super.callBooleanMethodV(vm, o, sig, va)
    override fun callObjectMethod(vm: BaseVM, o: DvmObject<*>, sig: String, va: VarArg): DvmObject<*>? = array(vm, o, sig) ?: super.callObjectMethod(vm, o, sig, va)
    override fun callObjectMethodV(vm: BaseVM, o: DvmObject<*>, sig: String, va: VaList): DvmObject<*>? = array(vm, o, sig) ?: super.callObjectMethodV(vm, o, sig, va)
}
