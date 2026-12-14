# Changes

## 0.1.6

- A native reaches the fields of the emulated objects it is called with. An object argument or receiver is passed to unidbg as a handle on the engine's object, and the native's field reads and writes (int, long, float, boolean, byte reads, object, String) go to the engine's fields, with a field of a superclass found through the subclass. Writes are held until the call has returned and then applied together; a call that fails changes nothing. A field the engine marked unknown, an unset reference read as the engine's null, and a field or type the backend cannot map fail the call instead of answering. Needs engine 0.4.32.
- A `ByteBuffer` argument works. `remaining`, `limit`, `position`, `capacity`, `isDirect`, `hasArray` and `array` are answered; `GetDirectBufferAddress` and `GetDirectBufferCapacity`, which unidbg leaves to return -1, give a direct buffer an address in emulator memory and copy what the native wrote back to the buffer, and answer NULL and -1 for a buffer without memory of its own, as JNI does. arm64 only.
- A `ClassLoader` argument is an opaque handle, and an `Object` result that is an emulated object, a host object the app passed in, a String or a byte array comes back as that value, so a native that returns its argument returns the same emulated object.
- New tests: `FieldMarshalTest` (14 cases) with a new C fixture, `fixtures/jnifields.c`, built with the NDK by `scripts/build-fixture.sh`.

## 0.1.5

- A receiver that carries fields runs instead of being refused. Since 0.1.4 a native that reads or changes its receiver's fields, or calls a method on it, fails loudly on the fresh object, so the refusal no longer protected anything and only stopped natives that never touch the receiver from answering. The `allow-stateful-receivers` option is still accepted, has no effect, and is logged once.
- New tests: a native that ignores its receiver's fields answers, a field read on a receiver with fields still fails, and the old option is accepted.

## 0.1.4

- A native whose JNI call fails no longer answers. unidbg catches the exception a refused field read, method call or class lookup raises inside the emulated call and returns -1 as the native's result, so a field-reading native on a fresh receiver used to return a plausible -1. The backend now installs unidbg's default JNI, keeps the first failure of each call and reports the method once, leaving the call unknown. The receiver guard stays: a native can still pass its receiver along without reading it.
- One native call is limited to `max-call-millis` (default 60000, 0 for no limit). unidbg's own timeout does not end a call, so a watchdog stops the CPU at the deadline. The call is reported once with the limit, and the runner is retired.
- Narrow results follow ART's JNI return conversion: jbyte and jshort sign-extend, jchar zero-extends, and a jboolean is the low byte, so 0x100 is false and 2 is true. A boolean native returning 2 used to fail.
- New tests: the narrowing (byte, short, char, both boolean cases), the call limit on a native that never returns, and a field-reading native on a plain and on a relaxed receiver. The arm64 test library gains `narrowBool256` and `readField`.

## 0.1.3

- The stateful-receiver refusal is now opt-in instead of absolute: the `allow-stateful-receivers` backend option runs a field-carrying receiver on a fresh object for callers who accept that the fields are not reproduced. Refusal stays the default. Each refusal is logged once per method at INFO (it used to be a DEBUG line nobody saw), and a relaxed run says so once per method too. The unpacker's diagnosis names the option on a zero-recovery run.
- The standalone runner reads the emulator bitness from the .so's ELF header (arm or arm64) instead of hardcoding a 64-bit emulator, exits non-zero on a usage error or an unusable file, and a 32-bit test library (`libjnitest32.so`, built from `fixtures/jnitest32.S`) runs the same emulated app against arm32 code.
- Resource handling: the emulator is closed on every `ready()` failure path, the extraction temp dir is registered with `deleteOnExit` as a fallback, and the runner list no longer grows without bound across `closeAll` calls.
- A runner whose native crashed (anything other than a rejected argument) is retired: later calls are refused once per method instead of reusing an emulator whose state is no longer trustworthy. `reported` is synchronized, `Error` and `InterruptedException` no longer vanish (Errors propagate, interrupts are restored).
- Docs: the duplicate `# Changes` heading is gone, the real-target proof note moved out of the SLF4J paragraph, the deploy script no longer names a stale engine default, and the allow-list is documented as name-based so every overload of a named method runs.
- The engine pin moved to 0.4.4 in commit 977173b (2026-11-30, verified by that day's gates); no line was recorded at the time.
- New tests: the option (refuse by default, run when set, refusal logged once), the crash retirement, the ELF bitness derivation (both checked-in fixtures plus synthetic headers), and the same emulated app running against the arm32 library.

## 0.1.2

- A receiver that carries fields (an engine `DvmObject` with state) is now refused with `NotHandled` instead of being silently replaced by a fresh unidbg object — a field-reading native would otherwise return a plausible but wrong answer. Field-less receivers and non-Dvm receivers (host objects, the standalone runner's marker) behave exactly as before.
- `requiredEmuVersion` declared as `0.3.0` (the backend uses the 0.3.0 `NativeBackend`/`NativeRequest` API, so the engine's compatibility gate can police it).
- Two regression tests cover the receiver guard.
- Real-target evidence: the standalone runner executed Target 2026.44.0's exported `BLECore.decrypt(IIII)J` (`libmodule-interface.so`), argument-dependent results (`4912760` / `8371127`).

## 0.1.1

Fixed the build. The tests need smali, which is hosted on Google's Maven repository, and the build file didn't list it, so `./gradlew test` and `scripts/deploy.sh` stopped at compiling the tests. No code changed.

## 0.1.0

The first version, as its own repo. It replaces the `native-unidbg` module that lived inside the unpacker, which could never be loaded: jadx-emu gives every extension jar its own class loader, so the unpacker couldn't see a backend in a second jar. This one registers through the engine's native backend registry instead (jadx-emu 0.3.0).

It also fixes things the old module got wrong. It loads only the libraries you name and runs only the methods you name. A native that returns null gives null, where before it was treated as unhandled. An unknown argument is never guessed at. Wrong settings and missing libraries are refused with a message that says what the apk does have.
