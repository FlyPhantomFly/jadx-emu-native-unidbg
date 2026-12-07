package jadx.emu.ext.unidbg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The ELF-header bitness derivation the standalone runner uses (X1). */
class BitnessTest {
    private fun header(machineLe: Int, bigEndian: Boolean = false): ByteArray {
        val b = ByteArray(20)
        b[0] = 0x7F; b[1] = 'E'.code.toByte(); b[2] = 'L'.code.toByte(); b[3] = 'F'.code.toByte()
        if (bigEndian) b[5] = 2
        if (bigEndian) { b[18] = (machineLe shr 8).toByte(); b[19] = machineLe.toByte() }
        else { b[18] = machineLe.toByte(); b[19] = (machineLe shr 8).toByte() }
        return b
    }

    @Test
    fun theCheckedInArm64FixtureReadsAs64Bit() {
        assertEquals(64, Jni.elfBitness(javaClass.getResourceAsStream("/libjnitest.so")!!.readNBytes(64)))
    }

    @Test
    fun theCheckedInArm32FixtureReadsAs32Bit() {
        assertEquals(32, Jni.elfBitness(javaClass.getResourceAsStream("/libjnitest32.so")!!.readNBytes(64)))
    }

    @Test
    fun syntheticArmAndAarch64HeadersReadCorrectly() {
        assertEquals(64, Jni.elfBitness(header(183)))   // EM_AARCH64
        assertEquals(32, Jni.elfBitness(header(40)))    // EM_ARM
    }

    @Test
    fun bigEndianHeadersAreRead() {
        assertEquals(32, Jni.elfBitness(header(40, bigEndian = true)))
        assertEquals(64, Jni.elfBitness(header(183, bigEndian = true)))
    }

    @Test
    fun truncatedForeignAndNonElfHeadersGiveNull() {
        assertNull(Jni.elfBitness(ByteArray(10)))
        assertNull(Jni.elfBitness("NOT AN ELF".toByteArray()))
        assertNull(Jni.elfBitness(header(62)))   // EM_X86_64: not an arm machine
        assertNull(Jni.elfBitness(header(0)))    // EM_NONE
    }
}
