// Test library for jadx-emu-native-unidbg: natives that read and write the fields of the objects they are given,
// and take a ByteBuffer and a ClassLoader. Class jnitest/Fields; nothing here is from a real app.
//
//   static native int    bump(Box)              box.a += 6 (an int the native reads and writes); returns the old a
//   static native void   fill(Box)              box.big = 1L << 40, box.flag = true, box.f = 1.5f, box.name = "set by native"
//   static native int    readBase(Box)          returns box.tag, a field of Box's superclass, through Box's class
//   static native Object same(Object)           returns its argument
//   static native Object peek(Box)              returns box.next, an object field
//   static native void   link(Box, Box)         first.next = second
//   native int           twice()                this.a = this.a * 2; returns this.a
//   static native int    remaining(ByteBuffer)  CallIntMethod remaining()
//   static native int    direct(ByteBuffer)     (b[0] + b[1]) * 1000 + capacity through GetDirectBufferAddress, then b[0] = 0x55; -1 for a buffer with no memory of its own
//   static native int    loader(ClassLoader)    1 when the argument is not null
//   static native void   half(Box)              box.a = 99, then reads a field that does not exist (the call must change nothing)
//
// Build: scripts/build-fixture.sh with the NDK. The result is checked in as src/test/resources/libjnifields.so.
#include <jni.h>

static jfieldID fid(JNIEnv *e, jobject o, const char *name, const char *sig) {
    jclass c = (*e)->GetObjectClass(e, o);
    return (*e)->GetFieldID(e, c, name, sig);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *r) { return JNI_VERSION_1_6; }

JNIEXPORT jint JNICALL Java_jnitest_Fields_bump(JNIEnv *e, jclass k, jobject o) {
    jfieldID a = fid(e, o, "a", "I");
    jint old = (*e)->GetIntField(e, o, a);
    (*e)->SetIntField(e, o, a, old + 6);
    return old;
}

JNIEXPORT void JNICALL Java_jnitest_Fields_fill(JNIEnv *e, jclass k, jobject o) {
    (*e)->SetLongField(e, o, fid(e, o, "big", "J"), 1LL << 40);
    (*e)->SetBooleanField(e, o, fid(e, o, "flag", "Z"), JNI_TRUE);
    (*e)->SetFloatField(e, o, fid(e, o, "f", "F"), 1.5f);
    (*e)->SetObjectField(e, o, fid(e, o, "name", "Ljava/lang/String;"), (*e)->NewStringUTF(e, "set by native"));
}

JNIEXPORT jint JNICALL Java_jnitest_Fields_readBase(JNIEnv *e, jclass k, jobject o) {
    return (*e)->GetIntField(e, o, fid(e, o, "tag", "I"));
}

JNIEXPORT jobject JNICALL Java_jnitest_Fields_same(JNIEnv *e, jclass k, jobject o) { return o; }

JNIEXPORT jobject JNICALL Java_jnitest_Fields_peek(JNIEnv *e, jclass k, jobject o) {
    return (*e)->GetObjectField(e, o, fid(e, o, "next", "Ljnitest/Box;"));
}

JNIEXPORT void JNICALL Java_jnitest_Fields_link(JNIEnv *e, jclass k, jobject a, jobject b) {
    (*e)->SetObjectField(e, a, fid(e, a, "next", "Ljnitest/Box;"), b);
}

JNIEXPORT jint JNICALL Java_jnitest_Fields_twice(JNIEnv *e, jobject self) {
    jfieldID a = fid(e, self, "a", "I");
    jint v = (*e)->GetIntField(e, self, a) * 2;
    (*e)->SetIntField(e, self, a, v);
    return v;
}

JNIEXPORT jint JNICALL Java_jnitest_Fields_remaining(JNIEnv *e, jclass k, jobject b) {
    jclass c = (*e)->GetObjectClass(e, b);
    jmethodID m = (*e)->GetMethodID(e, c, "remaining", "()I");
    return (*e)->CallIntMethod(e, b, m);
}

JNIEXPORT jint JNICALL Java_jnitest_Fields_direct(JNIEnv *e, jclass k, jobject b) {
    signed char *p = (signed char *)(*e)->GetDirectBufferAddress(e, b);
    if (!p) return -1;
    jlong cap = (*e)->GetDirectBufferCapacity(e, b);
    jint s = p[0] + p[1];
    p[0] = 0x55;
    return s * 1000 + (jint)cap;
}

JNIEXPORT jint JNICALL Java_jnitest_Fields_loader(JNIEnv *e, jclass k, jobject l) { return l != 0; }

JNIEXPORT void JNICALL Java_jnitest_Fields_half(JNIEnv *e, jclass k, jobject o) {
    (*e)->SetIntField(e, o, fid(e, o, "a", "I"), 99);
    (*e)->GetIntField(e, o, fid(e, o, "missing", "I"));
}
