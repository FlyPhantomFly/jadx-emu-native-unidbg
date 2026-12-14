package jadx.emu.ext.unidbg

import jadx.emu.ext.unidbg.EmuTestDex.cls
import jadx.emu.ext.unidbg.EmuTestDex.staticMethod
import jadx.plugins.emu.api.Hooks
import jadx.plugins.emu.api.NativeRequest
import jadx.plugins.emu.exec.EngineContext
import jadx.plugins.emu.exec.ExecLimits
import jadx.plugins.emu.exec.HostBoundary
import jadx.plugins.emu.exec.runtime.DvmObject
import jadx.plugins.emu.exec.runtime.UnknownVal
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Natives that read and write the fields of emulated objects, and take a ByteBuffer and a ClassLoader. The emulated app
 * sees what the native did, as on a device; what the backend cannot serve fails loudly and changes nothing.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FieldMarshalTest {
    private val fields = "Ljnitest/Fields;"

    private val source = EmuTestDex.assemble(
        cls("Ljnitest/Base;", ".field public tag:I\n.method public constructor <init>()V\n.registers 1\nreturn-void\n.end method\n"),
        cls(
            "Ljnitest/Box;",
            """
            .field public a:I
            .field public big:J
            .field public flag:Z
            .field public f:F
            .field public name:Ljava/lang/String;
            .field public next:Ljnitest/Box;
            .method public constructor <init>()V
                .registers 1
                invoke-direct {p0}, Ljnitest/Base;-><init>()V
                return-void
            .end method
            """,
            "Ljnitest/Base;",
        ),
        cls(
            fields,
            """
            .field public a:I
            .method public constructor <init>()V
                .registers 1
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                return-void
            .end method
            .method public static native bump(Ljnitest/Box;)I
            .end method
            .method public static native fill(Ljnitest/Box;)V
            .end method
            .method public static native readBase(Ljnitest/Box;)I
            .end method
            .method public static native same(Ljava/lang/Object;)Ljava/lang/Object;
            .end method
            .method public static native peek(Ljnitest/Box;)Ljava/lang/Object;
            .end method
            .method public static native link(Ljnitest/Box;Ljnitest/Box;)V
            .end method
            .method public native twice()I
            .end method
            .method public static native remaining(Ljava/nio/ByteBuffer;)I
            .end method
            .method public static native direct(Ljava/nio/ByteBuffer;)I
            .end method
            .method public static native loader(Ljava/lang/ClassLoader;)I
            .end method
            .method public static native half(Ljnitest/Box;)V
            .end method
            """,
        ),
        cls(
            "LApp;",
            staticMethod("box()Ljnitest/Box;", 2, "new-instance v0, Ljnitest/Box;\ninvoke-direct {v0}, Ljnitest/Box;-><init>()V\nreturn-object v0") +
                staticMethod("bumpTwice(Ljnitest/Box;)I", 3, "invoke-static {p0}, $fields->bump(Ljnitest/Box;)I\nmove-result v0\ninvoke-static {p0}, $fields->bump(Ljnitest/Box;)I\nmove-result v1\nmul-int/lit16 v0, v0, 100\nadd-int/2addr v0, v1\niget v1, p0, Ljnitest/Box;->a:I\nmul-int/lit16 v1, v1, 10000\nadd-int/2addr v0, v1\nreturn v0") +
                staticMethod("fill(Ljnitest/Box;)V", 1, "invoke-static {p0}, $fields->fill(Ljnitest/Box;)V\nreturn-void") +
                staticMethod("readBase(Ljnitest/Box;)I", 2, "invoke-static {p0}, $fields->readBase(Ljnitest/Box;)I\nmove-result v0\nreturn v0") +
                staticMethod("same(Ljnitest/Box;)Ljava/lang/Object;", 2, "invoke-static {p0}, $fields->same(Ljava/lang/Object;)Ljava/lang/Object;\nmove-result-object v0\nreturn-object v0") +
                staticMethod("link(Ljnitest/Box;Ljnitest/Box;)Ljava/lang/Object;", 3, "invoke-static {p0, p1}, $fields->link(Ljnitest/Box;Ljnitest/Box;)V\ninvoke-static {p0}, $fields->peek(Ljnitest/Box;)Ljava/lang/Object;\nmove-result-object v0\nreturn-object v0") +
                staticMethod("peek(Ljnitest/Box;)Ljava/lang/Object;", 2, "invoke-static {p0}, $fields->peek(Ljnitest/Box;)Ljava/lang/Object;\nmove-result-object v0\nreturn-object v0") +
                staticMethod("twice(I)I", 3, "new-instance v0, $fields\ninvoke-direct {v0}, $fields-><init>()V\niput p0, v0, $fields->a:I\ninvoke-virtual {v0}, $fields->twice()I\nmove-result v1\niget v2, v0, $fields->a:I\nadd-int/2addr v1, v2\nreturn v1") +
                staticMethod("remaining(Ljava/nio/ByteBuffer;)I", 2, "invoke-static {p0}, $fields->remaining(Ljava/nio/ByteBuffer;)I\nmove-result v0\nreturn v0") +
                staticMethod("direct(Ljava/nio/ByteBuffer;)I", 2, "invoke-static {p0}, $fields->direct(Ljava/nio/ByteBuffer;)I\nmove-result v0\nreturn v0") +
                staticMethod("loader(Ljava/lang/ClassLoader;)I", 2, "invoke-static {p0}, $fields->loader(Ljava/lang/ClassLoader;)I\nmove-result v0\nreturn v0") +
                staticMethod("half(Ljnitest/Box;)V", 1, "invoke-static {p0}, $fields->half(Ljnitest/Box;)V\nreturn-void"),
        ),
    )

    private val backend = UnidbgBackend(LoggerFactory.getLogger("test"))
    private lateinit var apk: File
    private lateinit var engine: EngineContext
    private val names = listOf("bump", "fill", "readBase", "same", "peek", "link", "twice", "remaining", "direct", "loader", "half").map { "Ljnitest/Fields;->$it" }.toSet()

    @BeforeAll
    fun setUp() {
        apk = File.createTempFile("jnifields", ".apk")
        val so = javaClass.getResourceAsStream("/libjnifields.so")!!.readBytes()
        ZipOutputStream(apk.outputStream()).use { z -> z.putNextEntry(ZipEntry("lib/arm64-v8a/libjnifields.so")); z.write(so); z.closeEntry() }
        engine = EngineContext(source, ExecLimits(maxSteps = 200_000, maxMillis = 30_000, maxDepth = 32), HostBoundary(), Hooks())
    }

    @AfterAll
    fun tearDown() {
        backend.closeAll()
        apk.delete()
    }

    private fun vm() = engine.newVm(engine.limits, androidEnvUnknown = false, nativeBridge = backend.open(NativeRequest(apk, names, listOf("libjnifields.so"))))

    private fun newBox(v: jadx.plugins.emu.exec.Vm): DvmObject = v.invoke(EmuTestDex.method(source, "LApp;", "box()Ljnitest/Box;"), emptyList()) as DvmObject

    private fun call(v: jadx.plugins.emu.exec.Vm, m: String, vararg a: Any?): Any? = v.invoke(EmuTestDex.method(source, "LApp;", m), a.toList())

    @Test fun anIntTheNativeReadsAndWritesIsSeenByTheApp() {
        val v = vm()
        val box = newBox(v)
        box.fields["Ljnitest/Box;.a"] = 5
        // bump returns the old value and adds 6: 5 then 11, a ends at 17
        assertEquals(5 * 100 + 11 + 17 * 10000, call(v, "bumpTwice(Ljnitest/Box;)I", box))
        assertEquals(17, box.fields["Ljnitest/Box;.a"])
    }

    @Test fun longBooleanFloatAndObjectFieldsAreWrittenBack() {
        val v = vm()
        val box = newBox(v)
        call(v, "fill(Ljnitest/Box;)V", box)
        assertEquals(1L shl 40, box.fields["Ljnitest/Box;.big"])
        assertEquals(true, box.fields["Ljnitest/Box;.flag"])
        assertEquals(1.5f, box.fields["Ljnitest/Box;.f"])
        assertEquals("set by native", box.fields["Ljnitest/Box;.name"])
    }

    @Test fun aFieldOfTheSuperclassIsFoundThroughTheSubclass() {
        val v = vm()
        val box = newBox(v)
        box.fields["Ljnitest/Base;.tag"] = 7
        assertEquals(7, call(v, "readBase(Ljnitest/Box;)I", box))
    }

    @Test fun anObjectReturnedByTheNativeIsTheSameEmulatedObject() {
        val v = vm()
        val box = newBox(v)
        assertSame(box, call(v, "same(Ljnitest/Box;)Ljava/lang/Object;", box))
    }

    @Test fun anObjectFieldTheNativeSetsAndReadsKeepsIdentity() {
        val v = vm()
        val a = newBox(v)
        val b = newBox(v)
        assertSame(b, call(v, "link(Ljnitest/Box;Ljnitest/Box;)Ljava/lang/Object;", a, b))
        assertSame(b, a.fields["Ljnitest/Box;.next"])
    }

    @Test fun anUnsetObjectFieldReadsNull() {
        val v = vm()
        assertNull(call(v, "peek(Ljnitest/Box;)Ljava/lang/Object;", newBox(v)))
    }

    @Test fun anInstanceNativeWorksOnTheEmulatedReceiver() {
        // twice returns a*2 and stores it; the app adds the stored value: 2 * 21 + 42
        assertEquals(84, call(vm(), "twice(I)I", 21))
    }

    @Test fun aFailedCallLeavesTheFieldsAsTheyWere() {
        val v = vm()
        val box = newBox(v)
        box.fields["Ljnitest/Box;.a"] = 5
        call(v, "half(Ljnitest/Box;)V", box)
        // the native wrote 99 before its second JNI call failed: nothing of it reaches the object. The engine then
        // treats the field as unknown, as for any native that could not run, and never as 99.
        val a = box.fields["Ljnitest/Box;.a"]
        assertTrue(a != 99, "got $a")
    }

    @Test fun anObjectWhoseFieldsTheEngineCannotVouchForIsNotGuessedAt() {
        val v = vm()
        val box = newBox(v)
        box.fields["Ljnitest/Box;.a"] = 5
        val opaque = DvmObject::class.java.getDeclaredField("fieldsOpaque").apply { isAccessible = true }
        opaque.setBoolean(box, true)
        val r = call(v, "bumpTwice(Ljnitest/Box;)I", box)
        assertTrue(r is UnknownVal, "got $r")
        assertEquals(5, box.fields["Ljnitest/Box;.a"])
    }

    @Test fun aByteBufferIsReadThroughItsMethods() {
        val buf = ByteBuffer.wrap(ByteArray(10)).apply { position(3) }
        assertEquals(7, call(vm(), "remaining(Ljava/nio/ByteBuffer;)I", buf))
    }

    @Test fun aDirectBufferIsSeenByTheNativeAndWhatItWritesComesBack() {
        val buf = ByteBuffer.allocateDirect(8)
        buf.put(0, 3); buf.put(1, 4); buf.position(2)
        assertEquals(7008, call(vm(), "direct(Ljava/nio/ByteBuffer;)I", buf))
        assertEquals(0x55, buf.get(0).toInt())
        assertEquals(4, buf.get(1).toInt())
        assertEquals(2, buf.position())
    }

    @Test fun aBufferWithNoMemoryOfItsOwnHasNoAddress() {
        assertEquals(-1, call(vm(), "direct(Ljava/nio/ByteBuffer;)I", ByteBuffer.wrap(ByteArray(8))))
    }

    @Test fun aClassLoaderIsPassedAsAHandle() {
        assertEquals(1, call(vm(), "loader(Ljava/lang/ClassLoader;)I", ClassLoader.getSystemClassLoader()))
    }
}
