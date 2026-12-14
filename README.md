# jadx-emu-native-unidbg

A native backend for [jadx-emu](https://github.com/FlyPhantomFly/jadx-emu). It runs an app's JNI methods in [unidbg](https://github.com/zhkl0228/unidbg), an Android emulator for native code, so other extensions can get answers out of a .so, for example a string table that only decrypts in native code.

On its own it does nothing. It registers itself as the backend `unidbg`, and an extension asks for it when it needs native code run.

## Install

You need the jadx-emu 0.4.32 engine installed and published to `~/.m2`. See its README.

```
./scripts/deploy.sh
```

That runs the tests, builds the jar and puts it in the jadx-emu extensions folder. The jar is around 29 MB because unidbg and its libraries are bundled, and jadx doesn't have them. Restart jadx. The log should show `registered native backend 'unidbg'`.

## Use it from an extension

```kotlin
val backend = ctx.emu.nativeBackend("unidbg")
val bridge = backend?.open(NativeRequest(apk, setOf("Lcom/foo/Bar;->decrypt"), listOf("libfoo.so")))
val vm = ctx.emu.engine.newVm(nativeBridge = bridge)
```

Look the backend up when you use it, not in `init`. `apk` is the file the library comes from. For a split app that's the arm64 split, `split_config.arm64_v8a.apk`, and not `base.apk`. List the main library first, then any others from the same apk that it needs.

Only the methods you name run. Every other native method behaves as if there were no backend. Settings go in `NativeRequest.options`: `sdk` is the Android SDK level (default 23), `verbose` turns on unidbg's own tracing, `jni-onload=false` skips a library's `JNI_OnLoad`, and `max-call-millis` limits one native call (default 60000, 0 for no limit). A call stopped at the limit is reported once and the backend refuses later calls, since the emulator was left mid-function.

## Try a library on its own

```
./gradlew run --args="libfoo.so com/foo/Bar decrypt (I)Ljava/lang/String; i:7"
```

Arguments after the signature are typed: `i:7` int, `j:7` long, `z:true` boolean, `s:text` String, `b:00ff` byte[]. Put `--instance` first for a non-static method. `UNIDBG_VERBOSE=1` turns on unidbg's tracing.

The jar ships no SLF4J provider, so a standalone run logs through a no-op logger. To see the backend's own debug lines, add one on the classpath, for example `-cp <jar>:slf4j-simple-2.0.17.jar`.

Real-target proof: Target 2026.44.0 exports `BLECore.decrypt(IIII)J` in `libmodule-interface.so`, which is in the arm64 split, not `base.apk`; the runner computed `4912760` and `8371127` for `(1,2,3,4)` / `(5,6,7,8)`.

## What it handles

Arguments of type int, short, byte, char, boolean, long, String and byte[], emulated objects, `ByteBuffer` and `ClassLoader`, and results of those types or void, for static and instance methods. arm64-v8a is what's tested; armeabi-v7a has its own 32-bit test library and takes no `ByteBuffer`. The allow-list is by class and method name, so every overload of a named method runs. An emulated object, as an argument or as the receiver, reaches the native with its fields: the native's field reads and writes go to the emulated object, and the writes are applied when the call returns, so a native that fails half way changes nothing. A field the engine cannot vouch for, a field type unidbg has no accessor for (byte, short, char) and a field that does not exist fail the call, which stays unknown. A `ByteBuffer` answers `remaining`, `limit`, `position`, `capacity`, `isDirect`, `hasArray` and `array`; a direct buffer has an address in emulator memory and what the native writes into it is copied back. A `ClassLoader` is an opaque handle: a native that calls methods on it fails.

## What it doesn't

- float and double, other arrays and other object types are refused, so that call stays unknown.
- Native code that calls back into Java is supported only for the fields of emulated objects and the `ByteBuffer` calls above. Any other call (a method call, a class lookup, a static field) fails, and the method is reported once and left unknown, instead of answering with the -1 unidbg would make up.
- A library whose code is packed on disk has nothing to run until it's unpacked. Brawl Stars' `libg.so` is one: its code segment isn't real code until the app loads it.
- A library that detects emulation may behave differently under unidbg.
- unidbg 0.9.9 hasn't been tried. It needs `UNIDBG_VERSION=0.9.9 UNIDBG_UNICORN2=true` when you build.

## Tests

`./gradlew test` runs real ARM64 code. `fixtures/jnitest.S` is a small test library, including a string table that decrypts at run time, and it's built into `src/test/resources/libjnitest.so`. You only need `scripts/build-fixture.sh` if you change the assembly, and it needs the aarch64 GNU binutils.

## License

GPLv2, because it links the GPLv2 jadx-emu engine. See `LICENSE` and `NOTICE`. The built jar bundles unidbg, which is Apache-2.0.
