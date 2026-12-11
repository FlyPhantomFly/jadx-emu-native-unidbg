// Test library for jadx-emu-native-unidbg. Class jnitest/Native, nothing here is from a real app.
//
//   static native int     triple(int)           x * 3
//   static native boolean isEven(int)
//   static native long    mulLong(long, long)
//   static native String  name(int)             a tiny string table; entries are stored xor 0x5a and
//                                               decrypted at call time, the shape of a native decryptor
//   static native int     length(byte[])        GetArrayLength
//   static native byte[]  same(byte[])          returns its argument
//   native int            bump(int)             instance method, x + 100
//   static native void    touch()               does nothing; for the void path
//   static native void    spinForever()         never returns; the N1 watchdog fixture
//   static native byte    narrowByte()          w0 = 0x180; a jbyte must read as -128 (N2)
//   static native short   narrowShort()         w0 = 0x18000; a jshort must read as -32768 (N2)
//   static native char    narrowChar()          w0 = 0x18000; a jchar must read as 0x8000 (N2)
//   static native boolean narrowBool()          w0 = 2; a jboolean must read as true (N2)
//   static native boolean narrowBool256()       w0 = 0x100; a jboolean is the low byte, so false
//   native int            readField()           GetObjectClass, GetFieldID("count", "I"), GetIntField on
//                                               the receiver: a native that reads its receiver's state
//
// Build: scripts/build-fixture.sh (aarch64 GNU binutils, or the NDK's clang when they are not
// installed - see the script). The result is checked in as src/test/resources/libjnitest.so so
// the tests don't need a toolchain.

    .text
    .align 2

    .global JNI_OnLoad
    .type JNI_OnLoad, %function
JNI_OnLoad:
    mov     w0, #6
    movk    w0, #1, lsl #16            // JNI_VERSION_1_6
    ret

    .global Java_jnitest_Native_triple
    .type Java_jnitest_Native_triple, %function
Java_jnitest_Native_triple:
    add     w0, w2, w2, lsl #1
    ret

    .global Java_jnitest_Native_isEven
    .type Java_jnitest_Native_isEven, %function
Java_jnitest_Native_isEven:
    and     w0, w2, #1
    eor     w0, w0, #1
    ret

    .global Java_jnitest_Native_mulLong
    .type Java_jnitest_Native_mulLong, %function
Java_jnitest_Native_mulLong:
    mul     x0, x2, x3
    ret

    .global Java_jnitest_Native_bump
    .type Java_jnitest_Native_bump, %function
Java_jnitest_Native_bump:
    add     w0, w2, #100
    ret

    .global Java_jnitest_Native_touch
    .type Java_jnitest_Native_touch, %function
Java_jnitest_Native_touch:
    ret

    .global Java_jnitest_Native_same
    .type Java_jnitest_Native_same, %function
Java_jnitest_Native_same:
    mov     x0, x2
    ret

    .global Java_jnitest_Native_length
    .type Java_jnitest_Native_length, %function
Java_jnitest_Native_length:
    ldr     x8, [x0]
    ldr     x8, [x8, #0x558]           // GetArrayLength
    mov     x1, x2
    br      x8

    .global Java_jnitest_Native_name
    .type Java_jnitest_Native_name, %function
Java_jnitest_Native_name:
    cmp     w2, #2
    b.hi    2f                          // index out of range -> null
    stp     x29, x30, [sp, #-48]!
    mov     x29, sp
    adr     x4, enc_table
    add     x4, x4, w2, uxtw #4         // &entry[idx], 16 bytes each
    add     x5, sp, #16                 // 16-byte stack buffer
    mov     x6, #0
    mov     w9, #0x5a                   // the key (not encodable as an eor immediate)
1:  ldrb    w7, [x4, x6]
    eor     w7, w7, w9
    strb    w7, [x5, x6]
    add     x6, x6, #1
    cmp     x6, #16
    b.lo    1b
    mov     x1, x5
    ldr     x8, [x0]
    ldr     x8, [x8, #0x538]           // NewStringUTF
    blr     x8
    ldp     x29, x30, [sp], #48
    ret
2:  mov     x0, #0
    ret

    .align 4
enc_table:
    .byte 0x3b, 0x36, 0x2a, 0x32, 0x3b, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a    // "alpha" xor 0x5a
    .byte 0x38, 0x28, 0x3b, 0x2c, 0x35, 0x77, 0x31, 0x3f, 0x23, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a, 0x5a    // "bravo-key" xor 0x5a
    .byte 0x12, 0x3f, 0x36, 0x36, 0x35, 0x76, 0x7a, 0x2f, 0x34, 0x33, 0x3e, 0x38, 0x3d, 0x7b, 0x5a, 0x5a    // "Hello, unidbg!" xor 0x5a

// N1: spins forever - a native that never returns must be cut off by a watchdog, not hang the
// calling VM (the engine deadline cannot interrupt a native call).
    .global Java_jnitest_Native_spinForever
    .type Java_jnitest_Native_spinForever, %function
Java_jnitest_Native_spinForever:
1:  b       1b

// N2: narrow returns with garbage in the upper bits of w0. ART narrows the return to the
// declared jtype (sign-extends jbyte/jshort, zero-extends jchar/jboolean), so the upper bits
// must not leak into the Java value. The extension must normalise the same way.
    .global Java_jnitest_Native_narrowByte
    .type Java_jnitest_Native_narrowByte, %function
Java_jnitest_Native_narrowByte:
    mov     w0, #0x180                 // 384 - a jbyte must read as -128
    ret

    .global Java_jnitest_Native_narrowShort
    .type Java_jnitest_Native_narrowShort, %function
Java_jnitest_Native_narrowShort:
    mov     w0, #0x18000               // 98304 - a jshort must read as -32768
    ret

    .global Java_jnitest_Native_narrowChar
    .type Java_jnitest_Native_narrowChar, %function
Java_jnitest_Native_narrowChar:
    mov     w0, #0x18000               // 98304 - a jchar must read as 0x8000
    ret

    .global Java_jnitest_Native_narrowBool
    .type Java_jnitest_Native_narrowBool, %function
Java_jnitest_Native_narrowBool:
    mov     w0, #2                     // 2 - a jboolean must read as true (1)
    ret

    .global Java_jnitest_Native_narrowBool256
    .type Java_jnitest_Native_narrowBool256, %function
Java_jnitest_Native_narrowBool256:
    mov     w0, #0x100                 // 256 - ART keeps the low byte of a jboolean: false
    ret

    .global Java_jnitest_Native_readField
    .type Java_jnitest_Native_readField, %function
Java_jnitest_Native_readField:
    stp     x29, x30, [sp, #-32]!
    mov     x29, sp
    stp     x19, x20, [sp, #16]
    mov     x19, x0                    // env
    mov     x20, x1                    // this
    ldr     x8, [x19]
    ldr     x8, [x8, #0xf8]            // GetObjectClass
    mov     x0, x19
    mov     x1, x20
    blr     x8
    mov     x1, x0                     // the receiver's class
    ldr     x8, [x19]
    ldr     x8, [x8, #0x2f0]           // GetFieldID
    mov     x0, x19
    adr     x2, 1f
    adr     x3, 2f
    blr     x8
    mov     x2, x0                     // the field id
    ldr     x8, [x19]
    ldr     x8, [x8, #0x320]           // GetIntField
    mov     x0, x19
    mov     x1, x20
    blr     x8
    ldp     x19, x20, [sp, #16]
    ldp     x29, x30, [sp], #32
    ret
1:  .asciz  "count"
2:  .asciz  "I"
    .align 2
