package jadx.emu.ext.unidbg

import jadx.plugins.emu.api.NativeRequest
import jadx.plugins.emu.exec.NotHandled
import jadx.plugins.emu.exec.runtime.DvmObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.LoggerFactory
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Narrow results follow ART's JNI return conversion, a native that never returns is stopped by the call limit,
 * and a native that reads its receiver's fields fails loudly instead of answering from a fresh object.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NativeFidelityTest {
    private val backend = UnidbgBackend(LoggerFactory.getLogger("test"))
    private lateinit var apk: File
    private val all = setOf("narrowByte", "narrowShort", "narrowChar", "narrowBool", "narrowBool256", "spinForever", "readField", "triple")
        .map { "Ljnitest/Native;->$it" }.toSet()

    @BeforeAll
    fun setUp() {
        apk = File.createTempFile("jnitest", ".apk")
        val so = javaClass.getResourceAsStream("/libjnitest.so")!!.readBytes()
        ZipOutputStream(apk.outputStream()).use { z -> z.putNextEntry(ZipEntry("lib/arm64-v8a/libjnitest.so")); z.write(so); z.closeEntry() }
    }

    @AfterAll
    fun tearDown() {
        backend.closeAll()
        apk.delete()
    }

    private fun bridge(options: Map<String, String> = emptyMap()) =
        backend.open(NativeRequest(apk, all, listOf("libjnitest.so"), options = options))

    @Test fun narrowResultsKeepOnlyTheirDeclaredWidth() {
        val b = bridge()
        assertEquals(-128, b.call("jnitest/Native", "narrowByte", "()B", emptyList(), null))
        assertEquals(-32768, b.call("jnitest/Native", "narrowShort", "()S", emptyList(), null))
        assertEquals(0x8000, b.call("jnitest/Native", "narrowChar", "()C", emptyList(), null))
    }

    @Test fun aBooleanIsTheLowByteOfTheReturnRegister() {
        val b = bridge()
        assertEquals(true, b.call("jnitest/Native", "narrowBool", "()Z", emptyList(), null))
        assertEquals(false, b.call("jnitest/Native", "narrowBool256", "()Z", emptyList(), null))
    }

    @Test fun aNativeThatNeverReturnsIsStoppedByTheCallLimit() {
        val b = bridge(mapOf("max-call-millis" to "500"))
        val t0 = System.nanoTime()
        assertSame(NotHandled, b.call("jnitest/Native", "spinForever", "()V", emptyList(), null))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 30_000, "the spin ran for $ms ms")
    }

    @Test fun aNativeReadingItsReceiversFieldFailsLoudly() {
        // no JNI is installed: the field read must fail, never answer from a fresh object
        val b = bridge()
        val recv = DvmObject("Ljnitest/Native;")
        assertSame(NotHandled, b.call("jnitest/Native", "readField", "()I", emptyList(), recv))
    }

    @Test fun aReceiverWithFieldsStillCannotAnswerAFieldRead() {
        // the native runs on a fresh object; a read of the fields it lacks must fail, never answer
        val b = bridge()
        val recv = DvmObject("Ljnitest/Native;").apply { fields["Ljnitest/Native;->count:I"] = 7 }
        assertSame(NotHandled, b.call("jnitest/Native", "readField", "()I", emptyList(), recv))
    }

    @Test fun aNativeThatIgnoresItsReceiversFieldsAnswers() {
        val b = bridge()
        val recv = DvmObject("Ljnitest/Native;").apply { fields["Ljnitest/Native;->count:I"] = 7 }
        assertEquals(15, b.call("jnitest/Native", "triple", "(I)I", listOf(5), recv))
    }
}
