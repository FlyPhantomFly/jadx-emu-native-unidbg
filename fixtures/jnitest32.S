// 32-bit test library for jadx-emu-native-unidbg (the ARM32 sibling of jnitest.S). Class jnitest/Native.
//
//   static native int   triple(int)      x * 3
//   static native boolean isEven(int)
//   static native byte  narrowByte()     r0 = 384; a jbyte must read as -128 (N2)
//
// Build: scripts/build-fixture.sh (aarch64 GNU binutils for the 64-bit lib, the NDK's armv7a clang
// for this one - see the script). The result is checked in as src/test/resources/libjnitest32.so.

    .text
    .align 2

    .global JNI_OnLoad
    .type JNI_OnLoad, %function
JNI_OnLoad:
    mov     r0, #6
    mov     r0, r0, lsl #16            // JNI_VERSION_1_6
    bx      lr

    .global Java_jnitest_Native_triple
    .type Java_jnitest_Native_triple, %function
Java_jnitest_Native_triple:
    add     r0, r2, r2, lsl #1
    bx      lr

    .global Java_jnitest_Native_isEven
    .type Java_jnitest_Native_isEven, %function
Java_jnitest_Native_isEven:
    and     r0, r2, #1
    eor     r0, r0, #1
    bx      lr

    .global Java_jnitest_Native_narrowByte
    .type Java_jnitest_Native_narrowByte, %function
Java_jnitest_Native_narrowByte:
    mov     r0, #384                   // a jbyte must read as -128
    bx      lr
