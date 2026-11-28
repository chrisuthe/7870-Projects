# Car Survey Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One APK that walks another FYT unit's owner through a full capture of their car and leaves a zip to send back.

**Architecture:** `survey/` is its own Gradle project. `:core` (pure Kotlin/JVM, unit-tested) holds every rule that could hurt a car or leak data: the send gate, press sequencing, the privacy filter, frames, steps, report. `:app` (plain Views) holds binder, foreground service, screens and export, and can only send what `:core` hands it.

**Tech Stack:** Kotlin 2.3.0, AGP 9.0.1, Gradle 9.1.0, JUnit 4.13.2, Android Views. No runtime dependencies.

**Spec:** `docs/superpowers/specs/2026-11-28-car-survey-app-design.md`. Read it with this plan; "spec: X" below means its section X.

## Global Constraints

- All paths below are under `survey/`. Core package `com.chrisuthe.carsurvey.core`, app package and applicationId `com.chrisuthe.carsurvey`, label "Car Survey".
- JVM 17, compileSdk 36, minSdk 26, targetSdk 33. `release` build type signed with the debug keystore, not minified.
- The only commands that may ever leave the app: module 7, the profile's command code (never 6, always below 1000), `{N, 1}` or `{N, 0}`, N from that profile, on that profile's ids. The one profile: code 10, N in {2, 3, 9, 10, 23, 25}, ids 1507707 and 1573243.
- Generic first: no id, index, signal limit or car name appears outside `Profiles.kt`, `KnownHandlers` (Task 7), tests and FakeBus.
- Lint may be silenced only for the exact permission line that needs it (`QueryAllPackagesPermission`, `ProtectedPermissions`), with `tools:ignore`.
- Permissions exactly as spec: Permissions. No INTERNET. One exported component, the launcher activity. No broadcast receiver that can reach a send.
- Every timing decision uses `elapsedRealtime` passed in as `nowMs: Long`; core never reads a clock.
- Nothing is written to disk before it has been through `PrivacyFilter`.
- Commits: no mention of any model or assistant, no Co-Authored-By.
- Tests: `./gradlew :core:test` from `survey/`. `./gradlew build` must pass at the end of every task.

## Review Focus

1. **UNDO at the edge of the range** (fan went 5 to 6, or temperature 280 to 285): undo must be allowed. Task 3.
2. **Code 1000 reports 0 or a passing value during an id change**: never becomes the original id, never unlocks the gate. Task 2.
3. **The unit's wall clock jumps** (GPS sync after boot) mid-confirmation: gate timing unaffected; events carry both clocks. Tasks 3, 8.
4. **Storage fills or a write throws while recording**: the recorder keeps running, raw frames stop, the report says so. Task 8.
5. **Double tap on SEND, or the activity is recreated mid-press**: exactly one press. Tasks 4, 13.

---

### Task 1: Project, car profiles and build checks

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, wrapper (copy from `C:/CodeProjects/wk2-climate`), `.gitignore`
- Create: `core/build.gradle.kts`, `core/src/main/kotlin/com/chrisuthe/carsurvey/core/Profiles.kt`, `core/.../GatedCommand.kt`
- Create: `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/chrisuthe/carsurvey/MainActivity.kt` (blank screen)
- Create: `.github/workflows/survey.yml` (repo root): on `survey/**`, JDK 17, `./gradlew build --no-daemon`, no APK upload (a runner signs with its own debug key, so its APK would not install over a release). Model on wk2-climate's `build.yml`.
- Test: `core/src/test/kotlin/com/chrisuthe/carsurvey/core/ProfilesTest.kt`

**Interfaces:**
- Produces:
  - `data class TouchTest(val key: String, val label: String, val n: Int, val code: Int, val undoN: Int, val direction: Int)` (direction +1, -1, or 0 for a toggle)
  - `enum class Veto { AUTO, FAN, TEMP, POWER }` and `data class Limit(val code: Int, val allowed: IntRange, val veto: Veto)`
  - `enum class StopReason { POWER, DEFROST, AUTO, WRONG_WAY }`
  - `enum class Confirm { PARKED, ENGINE_RUNNING, CLIMATE_ON, AUTO_OFF, FAN_MIDDLE, TEMP_MIDDLE }`
  - `data class SuggestedRun(val key: String, val title: String, val ids: Set<Int>, val base: Int?)` with `fun expects(id: Int): Boolean`
  - `data class CarProfile(val key: String, val name: String, val ids: Set<Int>, val command: Int, val touches: List<TouchTest>, val limits: List<Limit>, val speedCode: Int, val speedLimit: Int, val stopCodes: Map<Int, StopReason>, val sentinels: Set<Int>, val confirms: Set<Confirm>, val runs: List<SuggestedRun>)`, with `val ns: Set<Int>` (every n and undoN). `init` requires command in 0..999 and not 6, and every touch's undoN to be some touch's n
  - `object Profiles { val ALL: List<CarProfile>; fun forId(id: Int): CarProfile? }`; ids may not overlap between profiles
  - `class GatedCommand internal constructor(val profile: CarProfile, val n: Int, val value: Int)`, whose `init` requires `n in profile.ns` and `value in 0..1`; `const val MODULE = 7` in its companion
  - `interface CommandSink { fun send(command: GatedCommand) }` (blocking; throws on failure)
- The CTS profile: key `cts-bnr`, name "Cadillac CTS (BNR)", command 10. Touches in order: temp_up(3,27,undo 2,+1), temp_down(2,27,3,-1), fan_up(10,21,9,+1), fan_down(9,21,10,-1), ac(23,11,23,0), recirc(25,12,25,0). Limits: 49 in 0..0 AUTO, 21 in 2..5 FAN, 27 in 180..280 TEMP, 10 in 1..1 POWER. speedCode 1031, speedLimit 5. Stops: 10 POWER; 15, 16, 65 DEFROST; 49 AUTO. Sentinels -1, -2, -3. All six confirms. Runs: `cts_l` "CTS_L (BNR)" ids {1507707}; `cts_h` "CTS_H (BNR)" ids {1573243}; `xp` "XP" base 25.

- [ ] **Step 1: Write the failing test**

```kotlin
val cts = Profiles.forId(1507707)!!
@Test fun `the CTS profile is exactly this`() {
    assertEquals(setOf(1507707, 1573243), cts.ids); assertEquals(10, cts.command)
    assertEquals(setOf(2, 3, 9, 10, 23, 25), cts.ns)
    assertEquals(listOf("temp_up", "temp_down", "fan_up", "fan_down", "ac", "recirc"), cts.touches.map { it.key })
}
@Test fun `no profile for any other id`() { for (id in listOf(2687350, 379, 25, 1507706, 852347, 0, -1)) assertNull(Profiles.forId(id)) }
@Test fun `no two profiles share an id`() = assertEquals(Profiles.ALL.sumOf { it.ids.size }, Profiles.ALL.flatMap { it.ids }.toSet().size)
@Test fun `a profile cannot set the CAN id or use code 6`() {
    for (c in listOf(1000, 1001, 6, -1)) assertThrows(IllegalArgumentException::class.java) { cts.copy(command = c) }
}
@Test fun `nothing else can be built`() {
    for (n in -1..60) if (n !in cts.ns) assertThrows(IllegalArgumentException::class.java) { GatedCommand(cts, n, 1) }
    assertThrows(IllegalArgumentException::class.java) { GatedCommand(cts, 3, 2) }
}
@Test fun `suggested runs expect the right ids`() { }   // cts_l only 1507707; cts_h only 1573243; xp 25 and 131097, not 1507707
```

- [ ] **Step 2: Run `./gradlew :core:test`.** Expected: compilation failure, `Profiles` unresolved.
- [ ] **Step 3: Implement `Profiles.kt` and `GatedCommand.kt`.**
- [ ] **Step 4: Add a Gradle task `checkManifest` to `:app`, hooked into `check`**, that fails unless the merged release manifest has exactly one `android:exported="true"` component, no `<receiver>`, and no permission outside the spec's list.
- [ ] **Step 5: Run `./gradlew build`.** Expected: BUILD SUCCESSFUL. Then temporarily add INTERNET to the manifest; expected: `checkManifest` fails. Remove it.
- [ ] **Step 6: Commit** `survey: project, car profiles and build checks`

### Task 2: Vehicle state

**Files:** Create `core/.../VehicleState.kt`; Test `VehicleStateTest.kt`

**Interfaces:**
- Produces: `class VehicleState(originalId: Int? = null)`:
  - `fun onConnected()`, `fun onDisconnected()`, `fun onValue(module: Int, code: Int, ints: IntArray)`, `fun onGps(speedMps: Float, nowMs: Long)`
  - `val connected: Boolean`, `val id: Int?` (null until reported in this connection), `val originalId: Int?`
  - `fun value(code: Int): Int?` (module 7, first int), `fun live(code: Int): Int?` (null unless live)
  - `val gpsSpeedMps: Float?`, `val gpsAtMs: Long`
  - `val epoch: Int`, which increments on every connect, disconnect and id change
- Live means changed, or arrived non-zero, since the last id change or connection (spec: What is registered).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `zero after an id change is not live`() {
    val s = connectedWith(1507707); s.onValue(7, 21, intArrayOf(3)); assertEquals(3, s.live(21))
    s.onValue(7, 1000, intArrayOf(1573243)); s.onValue(7, 21, intArrayOf(0))
    assertNull(s.live(21)); assertEquals(0, s.value(21))
}
@Test fun `a change to zero is live`() { /* 3 then 0, same id */ assertEquals(0, s.live(21)) }
@Test fun `ids of zero or below are ignored`() {
    val s = VehicleState(); s.onConnected(); s.onValue(7, 1000, intArrayOf(0)); s.onValue(7, 1000, intArrayOf(-1))
    assertNull(s.id); assertNull(s.originalId)
}
@Test fun `original id is the first valid one and never moves`() { /* 25 then 1507707 */ assertEquals(25, s.originalId) }
@Test fun `disconnect clears the id and liveness`() { assertNull(s.id); assertNull(s.live(21)) }
@Test fun `same code on another module is separate`() { s.onValue(0, 1000, intArrayOf(1507707)); assertNull(s.id) }
@Test fun `epoch moves on connect, disconnect and id change only`() { }
```

Fill the last test's body with those four transitions plus one ordinary value that must not move it.

- [ ] **Step 2: Run; expected FAIL.** **Step 3: Implement.** **Step 4: Run; expected PASS.**
- [ ] **Step 5: Commit** `survey: vehicle state`

### Task 3: The send gate

**Files:** Create `core/.../SendGate.kt`; Test `SendGateTest.kt`

**Interfaces:**
- Consumes: `VehicleState` (Task 2); `Profiles`, `CarProfile`, `TouchTest`, `Veto`, `Confirm` (Task 1). The profile is always `Profiles.forId(state.id)`
- Produces:
  - `enum class Refusal { NOT_CONNECTED, WRONG_ID, NOT_CONFIRMED, MOVING, TOO_SOON, PRESS_OPEN, LOCKED_OUT, VETO_AUTO, VETO_FAN, VETO_TEMP, VETO_POWER, STOPPED, NOT_ON_LIST }` (NOT_ON_LIST also when the test is not one of the live profile's)
  - `data class PressStatus(val open: Boolean, val lockedOut: Boolean, val stopped: Boolean, val undoAllowed: TouchTest?, val lastPressAtMs: Long?)`
  - `class SendGate(state: VehicleState)`: `fun confirm(items: Set<Confirm>, nowMs: Long)`, `fun press(test: TouchTest, status: PressStatus, nowMs: Long): GateResult`, `fun undo(of: TouchTest, status: PressStatus, nowMs: Long): GateResult`
  - `sealed interface GateResult { class Allowed internal constructor(val profile: CarProfile, val test: TouchTest, val isUndo: Boolean, val id: Int) : GateResult { val n: Int }; data class Refused(val why: Refusal) : GateResult }`
- `undo` requires `status.undoAllowed == of`, ignores `stopped`, and skips VETO_FAN and VETO_TEMP only.
- Fixed limits: confirmation (all of the profile's `confirms`) 10 min and same epoch; GPS fix under 5 s old refuses at 1.34 m/s (3 mph) or more; 2 s spacing. From the profile: its speed code live and at or over the limit; each `Limit`'s code live and outside its range (sentinels are outside every range). `n` is `undoN` when `isUndo`.

- [ ] **Step 1: Write the failing tests.** A helper `ready()` returns a state and gate that allow `fan_up`; each test breaks one thing.

```kotlin
@Test fun `ready is allowed`() = assertEquals(10, (press(fan_up) as GateResult.Allowed).n)
@Test fun `every id but two is refused`() {
    for (id in listOf(2687350, 379, 25, 1507706, 1573244, 852347)) assertRefused(WRONG_ID, withId(id))
}
@Test fun `no id yet is refused`() = assertRefused(WRONG_ID, connectedNoId())
@Test fun `five of six confirmations is not confirmed`() = Confirm.entries.forEach { assertRefused(NOT_CONFIRMED, confirmedAllBut(it)) }
@Test fun `confirmation lasts ten minutes`() { assertAllowedAt(600_000); assertRefusedAt(600_001, NOT_CONFIRMED) }
@Test fun `confirmation dies with an id change and back`() { }        // 1507707 -> 1573243 -> 1507707: NOT_CONFIRMED
@Test fun `confirmation dies with a reconnect`() { }                   // NOT_CONFIRMED
@Test fun `gps motion refuses, stale gps does not`() { }               // 1.34 at 4999 ms old: MOVING; at 5000 ms old: allowed; 1.33: allowed
@Test fun `bus speed refuses only when live`() { }                     // 1031 = 5: MOVING; never reported: allowed
@Test fun `spacing is two seconds`() { }                               // 1999: TOO_SOON; 2000: allowed
@Test fun `vetoes apply only to live signals`() { }                    // each of 49=1, 21=1, 21=6, 27=179, 27=281, 27=-1, 10 1->0; and none live: allowed
@Test fun `open, locked out and stopped refuse`() { }
@Test fun `undo at the edge is allowed`() { }                          // 21=6 after fan_up, 27=285 after temp_up: allowed, n = undoN
@Test fun `undo still needs everything else`() { }                     // AUTO on, moving, wrong id, unconfirmed, locked out, open: refused
@Test fun `undo works while stopped, once named`() { }                 // undoAllowed = fan_up: fan_up allowed, temp_up NOT_ON_LIST
```

Each `{ }` body is exactly the cases in its comment.

- [ ] **Step 2: Run; expected FAIL.** **Step 3: Implement.** **Step 4: Run; expected PASS.**
- [ ] **Step 5: Commit** `survey: the send gate`

### Task 4: Press, release, journal, recovery, lockout

**Files:** Create `core/.../PressJournal.kt`, `core/.../PressSequencer.kt`; Test `PressJournalTest.kt`, `PressSequencerTest.kt`

**Interfaces:**
- Consumes: `CommandSink`, `GatedCommand`, `Profiles.forId`, `GateResult.Allowed`
- Produces:
  - `data class OpenPress(val n: Int, val id: Int, val bootCount: Int, val wallMs: Long)`
  - `class PressJournal(file: File)`: `fun open(p: OpenPress)`, `fun close()`, `fun read(): OpenPress?`. `open` and `close` call `FileDescriptor.sync()`. An unreadable or torn file reads as null only if it is empty; otherwise it reads as `OpenPress(n = -1, ...)`, which locks out.
  - `data class Timings(val releaseAfterMs: Long = 100, val watchdogMs: Long = 1000, val retryEveryMs: Long = 100, val retryForMs: Long = 2000, val recoverWithinMs: Long = 10_000)`
  - `class PressSequencer(sink: CommandSink, journal: PressJournal, bootCount: () -> Int, recheck: (GateResult.Allowed) -> Boolean, timings: Timings = Timings(), wallMs: () -> Long, log: (String) -> Unit)` (wallMs is recorded in the journal and decides nothing):
    - `fun submit(allowed: GateResult.Allowed): Boolean` (false if a press is open or locked out; at most one press per call)
    - `fun onConnected(id: Int?)`, `fun onId(id: Int)`, `fun onDisconnected()`, `fun onAcc(on: Boolean)`, `fun testerPowerCycled()`, `fun tick(nowMs: Long)`
    - `val open: Boolean`, `val lockedOut: Boolean`, `fun shutdown()`
- `recheck` runs on the sender thread immediately before the press (spec: gate checked again in the sender). If it returns false, nothing is sent and the journal is never opened.
- A recovery release is built from `Profiles.forId(journal.id)`; if that is null, or `n` is not in its `ns`, it locks out and sends nothing.
- Order and guarantees: spec, Release guarantee steps 1-5, Recovery, Lockout.

- [ ] **Step 1: Write the failing tests.** `FakeSink` records `(n, value, thread)` and can block, throw on press, or throw N times on release. Timings in tests: 10/50/5/100/200 ms.

```kotlin
@Test fun `press then release`() = assertEquals(listOf(3 to 1, 3 to 0), sent())
@Test fun `release is at least releaseAfterMs after the press returns`() { }
@Test fun `press that throws is still released`() = assertEquals(3 to 0, sent().last())
@Test fun `blocked press gets a watchdog release, then its own`() = assertEquals(listOf(3 to 1, 3 to 0, 3 to 0), sent())
@Test fun `release is retried until it goes out`() { }                       // throws 3 times, then closes the journal
@Test fun `retries run out, press stays open, submit refuses`() { }          // open = true, submit = false, journal still set
@Test fun `double submit sends one press`() { }                              // two threads, one returns true; one press in sink
@Test fun `recheck false sends nothing and leaves no journal`() { }
@Test fun `journal is on disk before the press`() { }                        // FakeSink reads the journal inside send(value=1)
@Test fun `new process with an open press sends one release, same n`() { }   // same id: exactly [3 to 0]
@Test fun `different id locks out and sends nothing`() { }
@Test fun `id unknown for recoverWithinMs locks out`() { }
@Test fun `service death between press and release recovers on reconnect`() { }
@Test fun `id change between press and release never sends to the new handler`() { }
@Test fun `boot count, ACC 0 to 1, tester tap each clear lockout`() { }      // and ACC 1 without a 0 first does not
@Test fun `a torn journal locks out rather than guessing n`() { }
@Test fun `shutdown mid-press waits for the release`() { }
```

- [ ] **Step 2: Run; expected FAIL.** **Step 3: Implement.** One single-thread executor for press and release, one for the watchdog. The sequencer tracks the current id and checks it against the journal's before every release, including retries.
- [ ] **Step 4: Run 20 times (`./gradlew :core:test --rerun-tasks` in a loop); expected PASS every time.**
- [ ] **Step 5: Commit** `survey: press sequencing, recovery and lockout`

### Task 5: Stop rule

**Files:** Create `core/.../TouchWatch.kt`; Test `TouchWatchTest.kt`

**Interfaces:**
- Consumes: `CarProfile`, `TouchTest`, `StopReason`
- Produces: `class TouchWatch(profile: CarProfile, test: TouchTest, isUndo: Boolean, before: Map<Int, Int>, startMs: Long)`: `fun onValue(code: Int, value: Int, nowMs: Long)`, `fun result(nowMs: Long): Result?` (null before 5000 ms unless stopped). `data class Result(val before: Int?, val after: Int?, val moved: Boolean, val stop: StopReason?, val undoAllowed: Boolean)`. `StopReason`, stop codes and sentinels come from the profile; an undo's right way is the opposite of its test's.
- Also `class DeadStreak { fun record(moved: Boolean, answer: Answer): Boolean }` (true when stopping should be offered: two in a row not moved and answered NO), `enum class Answer { YES, NO, NOT_SURE }`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `wrong way stops`() { }              // temp_up 200 -> 195: WRONG_WAY; fan_down 3 -> 4: WRONG_WAY
@Test fun `right way does not`() { }           // temp_up 200 -> 205, moved = true, stop = null
@Test fun `sentinels have no direction`() { }  // temp_up 310 -> -3 and -2 -> 160: stop = null, moved = true
@Test fun `an undo's right way is reversed`() { }   // undo of fan_up: 4 -> 3 no stop; 4 -> 5 WRONG_WAY
@Test fun `toggles have no direction`() { }    // AC 1 -> 0 and 0 -> 1: stop = null
@Test fun `power, defrost and auto stop`() { } // 10 -> POWER; 15, 16, 65 -> DEFROST; 49 -> AUTO
@Test fun `an unchanged repeat is not a change`() { }   // before has 10=1, onValue(10, 1): stop = null
@Test fun `after five seconds nothing counts`() { }     // 10 changes at 5001: stop = null
@Test fun `undo is allowed unless power changed`() { }
@Test fun `dead streak`() { }                  // NO,NO -> true; NO,NOT_SURE,NO -> false; moved resets
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: what a touch test did`

### Task 6: Raw frames

**Files:** Create `core/.../Frames.kt`; Test `FramesTest.kt`

**Interfaces:**
- Produces: `data class Frame(val type: Int, val payload: IntArray)`; `class FrameParser { fun reset(); fun onChunk(ints: IntArray): List<Frame>; val shape: Shape; val unparsedBytes: Long; val leadingBytes: Map<Int, Int> }`; `enum class Shape { UNDECIDED, BOX_2E, TYPE_LEN }`.
- Bytes are masked with `and 0xFF` (the second path delivers signed ints). While undecided, both parsers run over held chunks (64 KB at most); the first to 3 `BOX_2E` frames or 8 `TYPE_LEN` frames wins and its held frames are returned. `reset()` is called on every id change and connection. A `TYPE_LEN` chunk is accepted only if `payload length == len`.

- [ ] **Step 1: Write the failing tests**

```kotlin
val AC = intArrayOf(0x2E,0x21,0x08,0xCC,0x0F,0x45,0x44,0x01,0x00,0x00,0x00,0x71)   // live WK2 frame
@Test fun `whole frames decode`() { }                 // 20 x AC -> 20 frames, type 0x21, payload 8 bytes
@Test fun `a frame split across chunks is joined`() { }   // AC cut at 5
@Test fun `a bad checksum is skipped and the next frame survives`() { }
@Test fun `2E inside a payload does not break framing`() { }
@Test fun `type-len chunks decode, signed`() { }      // 20 x {0x0B, 2, -1, 16}: payload [255, 16]
@Test fun `wrong length is counted, not guessed`() { }    // {0x0B, 3, 1, 2}: no frame, unparsedBytes = 4
@Test fun `undecided holds at most 64 KB`() { }
@Test fun `noise never yields a frame in TYPE_LEN by luck of one`() { }   // 19 matching chunks: still UNDECIDED
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: box frames from both raw paths`

### Task 7: Registration table and privacy filter

**Files:** Create `core/.../Registration.kt`, `core/.../PrivacyFilter.kt`; Test `RegistrationTest.kt`, `PrivacyFilterTest.kt`

**Interfaces:**
- Consumes: `Frame`, `FrameParser`
- Produces:
  - `object Registration { val MODULES: Map<Int, List<Int>>; fun onIdChange(): List<Int> }` with exactly the spec table; `onIdChange` is every module 7 code except 1000, 1019 and 1052 (1031, the speed, must be in it)
  - `sealed interface Record { data class Value(val module: Int, val code: Int, val ints: IntArray?, val floats: FloatArray?, val strings: List<String>?, val note: String?) : Record; data class RawFrame(val type: Int, val len: Int, val payload: IntArray?, val changed: Boolean) : Record }`
  - `class PrivacyFilter { var fullRaw: Boolean; fun onId(id: Int); fun onEvent(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?): List<Record>; fun property(name: String): Boolean }`
- `object KnownHandlers { val TEXT_TYPES: Map<Int, Set<Int>> }`: base to frame types that carry text: 379 and 25, both {0x08, 0x64}. Adding a base here is how another handler becomes known.
- `onEvent` routes 1019 and 1052 through `FrameParser`. A known base is `id and 0xFFFF` in `KnownHandlers`. `changed` compares with the last payload of that type.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `the table is the spec's`() { }  // 0: 1..57 minus 28,35,37,49; 1: 0..60; 4: 1..120 minus 82; 7: 0..206 + 1000..1060; 8: 0..60 + 500; 15: 0..60; no other key
@Test fun `phone number and text codes are dropped`() { }      // (7,115) and (7,202): empty list, ints or strings
@Test fun `module 7 strings become a length, 1005 survives`() { }   // "<string 11 chars>"; (7,1005,"18DRG") whole
@Test fun `radio text becomes a length`() { }
@Test fun `type 08 and 64 keep only type and length on known bases`() { }
@Test fun `type 30 is kept whole on every id`() { }
@Test fun `unknown ids keep only type, length and changed`() { }    // id 2687350: payload == null; changed true then false
@Test fun `unknown ids mask long value arrays`() { }                // 5 ints: masked; 4 ints: kept
@Test fun `fullRaw writes frames whole except 08`() { }
@Test fun `a changed id forgets fullRaw`() { }                      // set, onId(other): payload == null again
@Test fun `eight printable ASCII or UTF-16 characters mask the payload everywhere`() { }  // 7 kept, 8 masked, UTF-16LE and BE 8 masked; type 30 exempt
@Test fun `raw bytes never appear as a Value`() { }                 // 1019 and 1052 with noise: no Record.Value
@Test fun `properties`() { }  // ro.fyt.canbus_id, persist.syu.isshowouttemp true; ro.fyt.serialno, persist.syu.bt.name, ro.product.mac_addr, gsm.sim.state, persist.fyt.wifi false; persist.fyt.keyboard true (word match, not substring)
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: what is registered and what may be written`

### Task 8: Event log

**Files:** Create `core/.../Json.kt` (writer only), `core/.../EventLog.kt`; Test `EventLogTest.kt`

**Interfaces:**
- Consumes: `Record`
- Produces: `class EventLog(dir: File, freeBytes: () -> Long, rawCapBytes: Long = 500 MB, minFreeBytes: Long = 500 MB)`: `fun event(record: Record, elapsedMs: Long, wallMs: Long)`, `fun step(stepId: String, kind: StepKind, text: String, elapsedMs: Long, wallMs: Long)`, `fun flush()`, `fun close()`, `val problems: List<String>`. `enum class StepKind { START, PROMPT, TAP, ANSWER, SIGNAL, SENT, END }`. Files `events.jsonl` and `steps.jsonl`, appended, one JSON object per line, each with `"t"` (elapsed) and `"w"` (wall). Steps are flushed on every line; the owner calls `flush()` every 2 s for events.
- No method throws. A write failure is added to `problems` once per kind and the log goes on. Raw frames stop at the cap or low space; values stop only if the write itself fails, and repeats of an unchanged value are not written.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `lines are valid JSON with both clocks`() { }   // strings with quote, backslash, newline, U+0001
@Test fun `appends across instances`() { }
@Test fun `a torn last line from a kill is repaired on open`() { }   // next line starts on its own line
@Test fun `raw stops at the cap, values and steps go on`() { }
@Test fun `raw stops when free space is low`() { }
@Test fun `a failing disk never throws and is reported once`() { }   // dir deleted / read-only stream
@Test fun `unchanged values are written once`() { }
@Test fun `a wall clock that goes backwards does not reorder t`() { }
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: the event log`

### Task 9: Runs, steps and saved progress

**Files:** Create `core/.../Survey.kt`, `core/.../Progress.kt`; Test `SurveyTest.kt`, `ProgressTest.kt`

**Interfaces:**
- Produces:
  - `data class SectionId(val value: String)`: `run:current`, `run:<suggested key>`, `run:added-<n>`, `audio`, `radio`, `drive`, `apps`, `notes`
  - `sealed interface Step { val id: String }` with `Snapshot`, `PhysicalButton(name)`, `Units`, `ClimateOffOn`, `Body(action)`, `Touch(test)`, and the section-specific ones in Task 14
  - `class Survey(profile: CarProfile?, added: List<String>)`: `fun sections(): List<SectionId>`, `fun title(s: SectionId): String`, `fun expects(s: SectionId, id: Int): Boolean`, `fun steps(s: SectionId, live: CarProfile?): List<Step>`. Order and topics from spec: Flow and Steps in a run. A run ends with one `Touch` step per touch of `live`, the profile of the id now reported; none if `live` is null.
  - `enum class Outcome { DONE, SKIPPED, NOT_FITTED }`
  - `class Progress(file: File)`: `fun mark(section: SectionId, stepId: String, outcome: Outcome, answers: Map<String, String>)`, `fun outcome(section, stepId): Outcome?`, `fun answers(section, stepId): Map<String, String>`, `fun next(section): Step?`, `var originalId: Int?`, `var profileKey: String?` (null until asked, `other` for another car), `var rawIncluded: Set<SectionId>`, `var addedRuns: List<String>` (names as typed). Written to a temp file and renamed on every change.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `every step id is unique within its section`() { }
@Test fun `with a live profile a run ends with its touch tests in order`() { }
@Test fun `without one there are no touch steps in any run`() { }
@Test fun `sections with the CTS profile, with none, and with two added runs`() { }
@Test fun `added and current runs expect any id`() { }
@Test fun `progress survives a new instance`() { }
@Test fun `a half-written file falls back to the previous one`() { }
@Test fun `next skips done, skipped and not fitted`() { }
@Test fun `answers with newlines, equals and tabs round trip`() { }
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: steps and saved progress`

### Task 10: Report

**Files:** Create `core/.../Report.kt`, `core/.../VendorHashes.kt`; Test `ReportTest.kt`

**Interfaces:**
- Consumes: `Progress`, `Survey`, `EventLog.problems`
- Produces: `object VendorHashes { fun same(pkg: String, sha256: String): Boolean? }` (null when we hold no copy: `com.syu.air`; hashes from spec: Evidence) and `object Report { fun text(progress: Progress, device: DeviceFacts, problems: List<String>): String }`, where `data class DeviceFacts(val build: String, val display: String, val mcu: String?, val boxVersion: String?, val ids: List<Int>, val vendor: List<VendorApk>)` and `data class VendorApk(val pkg: String, val version: String, val sha256: String)`.
- Sections in order: what this is; unit and box; CAN settings seen and whether the original was restored; per run, a table of physical buttons with the codes that changed; touch tests (sent, signal before and after, their answer, undo); audio grid; drive summary; problems; what was left out for privacy.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `touch table shows echo without movement`() { }    // moved, answered NO -> line contains "signal moved, car did not"
@Test fun `hash comparison`() { }                            // ours true, other false, com.syu.air null
@Test fun `original setting not restored is stated first`() { }
@Test fun `an empty survey still reports`() { }
@Test fun `problems are listed`() { }
```

- [ ] **Steps 2-4: FAIL, implement, PASS.** **Step 5: Commit** `survey: the readable report`

### Task 11: Vendor bus, recorder service, fake bus

**Files:**
- Create: `app/src/main/java/com/chrisuthe/carsurvey/bus/Bus.kt`, `SyuBus.kt`, `RecorderService.kt`, `Recorder.kt`
- Create: `app/src/debug/java/com/chrisuthe/carsurvey/bus/BusFactory.kt`, `FakeBus.kt`; `app/src/release/java/com/chrisuthe/carsurvey/bus/BusFactory.kt`
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- Consumes: everything in Tasks 1-9
- Produces:
  - `interface Bus : CommandSink { fun start(listener: Listener); fun stop() }`; `Listener { onConnected(); onDisconnected(); onEvent(module, code, ints, floats, strings) }`. `BusFactory.create(context): Bus?` is null in release when `com.syu.ms` is absent.
  - `class Recorder`, a process-wide singleton owned by `RecorderService`: `state: VehicleState`, `gate`, `sequencer`, `log`, `progress`, `filter`; `fun startSection(SectionId)`, `fun endSection()`, `fun touched()` (resets the 30-minute stop), `fun observe(listener)`; `fun submitTouch(test)`, `fun submitUndo(test)` returning `Refusal?`

- [ ] **Step 1: `SyuBus`.** Copy the parcel layouts from wk2-climate `SyuVehicleBus` (transactions, descriptors, one callback per module, held). Registers module 7 code 1000 first and then the rest of `Registration.MODULES`, paced at 100 codes per 100 ms on a background thread, each in its own try/catch; on every id change including the first report of a connection, `Registration.onIdChange()`, after `VehicleState` has taken the new id. Rebinds 1 s after a disconnect. `send` is the only place that writes a `cmd` parcel and takes only `GatedCommand`: module 7, code `profile.command`, `intArrayOf(n, value)`, null floats, null strings, flags 0.
- [ ] **Step 2: Add a Gradle check to `checkManifest`'s group, `checkSendSite`**, that fails unless `TXN_CMD` is used in exactly one function across `app/src/main`, and `FakeBus` is absent from the release APK's dex.
- [ ] **Step 3: `RecorderService`.** Foreground, not exported, `foregroundServiceType` unset (targetSdk 33). Every event goes `VehicleState` → `PressSequencer` (id, MAIN 50) → `PrivacyFilter` → `EventLog`, on one thread. Flush every 2 s. Returns `START_STICKY` only while `sequencer.open`, otherwise `START_NOT_STICKY`. `onDestroy` calls `sequencer.shutdown()` and closes the log. Stops after 30 minutes without `touched()`, unless a press is open.
- [ ] **Step 4: `FakeBus` (debug).** Connects after 500 ms; reports id 25, then whatever the debug-only menu picks (25, 1507707, 1573243, 2687350); answers CTS presses on release by moving the right signal, or not, or wrong-way, or throwing, by menu choice; emits 1019 chunks of the WK2 `0x21` frame at 20 Hz; 1031/1032 in Drive.
- [ ] **Step 5: Crash capture.** An uncaught-exception handler writes `crash.txt` (stack trace only) and then runs the previous handler.
- [ ] **Step 6: Verify on the emulator.** `./gradlew :app:installDebug`, start, `adb shell run-as com.chrisuthe.carsurvey ls files/survey`; expected `events.jsonl` growing, and after `adb shell run-as com.chrisuthe.carsurvey kill -9 <pid>` at most 2 s missing. (`am kill` does not kill a process with a foreground service.)
- [ ] **Step 7: Run `./gradlew build`; expected SUCCESSFUL. Commit** `survey: the bus, the recorder and a fake car`

### Task 12: Home, welcome, permissions and run screens

**Files:** Create `app/src/main/java/com/chrisuthe/carsurvey/ui/` `Screen.kt` (base: title, body, large buttons, scrolls), `WelcomeScreen.kt`, `HomeScreen.kt`, `RunStartScreen.kt`, `StepScreens.kt`, `RestoreScreen.kt`; Modify `MainActivity.kt`

**Interfaces:**
- Consumes: `Recorder`, `Survey`, `Progress`
- Produces: `abstract class Screen(val host: MainActivity)` with `fun view(): View`, `fun onBack(): Boolean`; `MainActivity.show(Screen)`; the current section and step id survive recreation through `Progress`.

- [ ] **Step 1: Screens.** `WelcomeScreen` ends by asking which car (one button per `Profiles.ALL`, and ANOTHER CAR). `HomeScreen` has ADD ANOTHER CAN SETTING. Text 18 sp minimum, buttons 72 dp minimum, one scroll container, no fixed pixel sizes. Flow and questions: spec, Flow and Steps in a run. Every step has SKIP and BACK; physical-button steps add NOT FITTED.
- [ ] **Step 2: `PhysicalButton`, `Units`, `ClimateOffOn`, `Body`** use one shared watcher: record START and PROMPT, show codes that changed in the window as `code 21: 3 -> 4`, then ask the step's question.
- [ ] **Step 3: `RunStartScreen`.** Shows the live id, base and type; asks for Bluetooth off; the raw-data tick for unknown ids; for every run but the current setting, the instruction to note the current entry and choose the named one. Continues when `expects` is true for the live id; otherwise offers CARRY ON (READ-ONLY).
- [ ] **Step 4: `RestoreScreen`** after every run but the current setting, and before export: done when `state.id == progress.originalId`, or the tester taps I PUT IT BACK (recorded as unverified).
- [ ] **Step 5: Verify on the emulator** at 768x1024, 1080x1920 and 1024x600 (`adb shell wm size`): screenshot every screen; nothing cut off, every button reachable. Kill mid-step and reopen; expected the same step.
- [ ] **Step 6: `./gradlew build`; commit** `survey: the guided run`

### Task 13: Touch test screen

**Files:** Create `app/src/main/java/com/chrisuthe/carsurvey/ui/TouchScreen.kt`, `ConfirmScreen.kt`, `LockoutScreen.kt`

**Interfaces:** Consumes `Recorder.submitTouch/submitUndo`, `TouchWatch`, `DeadStreak`, `Refusal`

- [ ] **Step 1: `ConfirmScreen`**: one tick per confirm in the live profile, none pre-ticked, and the warning: "This presses a real climate button in your car. Use the car's own controls if anything looks wrong."
- [ ] **Step 2: `TouchScreen`**: layout:

```
 TOUCH TEST 2 of 6          CTS_H
 Fan up, one press
 [ SEND ONE PRESS ]   [ SKIP ]

 Signal: 3 -> 4   Did the fan change?
 [ YES ]  [ NO ]  [ NOT SURE ]      [ UNDO ]
```

SEND is disabled from the tap until the watch ends. A refusal shows one plain sentence per `Refusal`. No key event, long press or accessibility repeat may send: the handler ignores a click within 2 s of the last.
- [ ] **Step 3: `LockoutScreen`** replaces `TouchScreen` while `lockedOut`, with the spec's sentence and I SWITCHED THE CAR OFF AND ON.
- [ ] **Step 4: Verify on the emulator with FakeBus**, reading `steps.jsonl` after each: normal; no response twice (stop offered); wrong way (tests end, UNDO offered); undo from fan 6; throwing release (lockout); `run-as ... kill -9` during a blocked press, reopen (exactly one release, value 0); rotate during the watch (one press); ten fast taps (one press); id 2687350 (no SEND reachable).
- [ ] **Step 5: `./gradlew build`; commit** `survey: touch tests`

### Task 14: Audio, radio, drive, apps and notes

**Files:** Create `app/src/main/java/com/chrisuthe/carsurvey/ui/` `AudioScreen.kt`, `RadioScreen.kt`, `DriveScreen.kt`, `AppsScreen.kt`, `NotesScreen.kt`; `app/src/main/java/com/chrisuthe/carsurvey/` `Tones.kt`, `Gps.kt`, `UsageReport.kt`; `core/.../UsageNames.kt` with Test `UsageNamesTest.kt`; `core/.../ToneWave.kt` with Test `ToneWaveTest.kt`

**Interfaces:**
- Produces: `class UsageNames(showAll: Boolean) { fun name(pkg: String): String }`; `object ToneWave { fun stereo(hz: Int, ms: Int, left: Boolean, right: Boolean, gain: Float, rate: Int = 48000): ShortArray }`; section steps for AUDIO (wiring questions, then 5 settings x 4 tones), RADIO, DRIVE, APPS, NOTES added to `Survey.steps`

- [ ] **Step 1: Failing core tests**

```kotlin
@Test fun `unknown packages get stable aliases`() { }   // a.b -> app1, c.d -> app2, a.b -> app1; com.syu.x, com.fyt.x, com.android.x shown; com.syusomething -> alias
@Test fun `showAll shows names`() { }
@Test fun `left only leaves right silent, and ramps 10 ms in and out`() { }
@Test fun `gain 0_1 peaks at a tenth of full scale`() { }
```

- [ ] **Step 2: FAIL, implement, PASS.**
- [ ] **Step 3: Audio.** Wiring questions first. `AudioTrack` on `USAGE_MEDIA`, 2 s tones, gain starts at 0.1 and is the tester's to raise to 0.5 at most. Left and right at 400 Hz, both at 400 Hz, both at 40 Hz. Answers FL FR RL RR SUB NONE, multi-select.
- [ ] **Step 4: Drive.** "For a passenger" must be ticked; then one full-width STOP and a timer. `LocationManager.GPS_PROVIDER`, 500 ms; only `speed` and `accuracy` leave `Gps.kt`. Back is ignored; STOP is the only exit.
- [ ] **Step 5: Apps.** Opens the usage access settings screen (with a plain fallback message if the unit has none), then writes `usage.jsonl` through `UsageNames`: 7 days, event types in the spec, plus own `getHistoricalProcessExitReasons` (API 30+), boot time and uptime.
- [ ] **Step 6: Radio and Notes.** As spec; Notes shows the names-and-addresses warning.
- [ ] **Step 7: Verify on the emulator** (each screen; tones audible; `usage.jsonl` aliased; no coordinates: `grep -iE "lat|lon|bearing" files/survey/*` finds nothing). **Commit** `survey: audio, radio, drive, apps and notes`

### Task 15: Device facts and export

**Files:** Create `app/src/main/java/com/chrisuthe/carsurvey/` `DeviceInfo.kt`, `Exporter.kt`, `ui/ExportScreen.kt`, `res/xml/file_paths.xml`; Modify `AndroidManifest.xml`

**Interfaces:** Consumes `Report`, `VendorHashes`, `PrivacyFilter.property`

- [ ] **Step 1: `DeviceInfo`**: `Build` fields except SERIAL and fingerprint host/user, display, `PackageManager` versions and SHA-256 of `sourceDir` for `com.syu.*` and `com.fyt.*` (streamed, on a background thread), `getprop` output through `PrivacyFilter.property`, Camera2 ids and facing, `AudioManager.getDevices` types only, stream volumes. Every part in its own try/catch, with the failure recorded in `device.json`.
- [ ] **Step 2: `Exporter`**: the zip and the vendor zip as in spec: Export, streamed, free space checked first, to MediaStore Downloads; on API 28 and below to the app's external files directory. `FileProvider` comes from a small own `ContentProvider` (no androidx), not exported, `grantUriPermissions`, serving only the two export files.
- [ ] **Step 3: `ExportScreen`**: `RestoreScreen` first if needed; list of contents and sizes; vendor ticks only for a package whose hash is not ours; SAVE, SHARE, SAVE A COPY (`ACTION_CREATE_DOCUMENT`, hidden if nothing handles it); text: "Upload this to a file-sharing service and send the link privately. Don't attach it to a public GitHub issue."
- [ ] **Step 4: Verify on the emulator**: export, `adb pull`, unzip, every line of every `.jsonl` parses as JSON (`python -I`), `report.txt` reads correctly, zip has only the listed files. Share opens the chooser. Fill the disk (`adb shell dd`) and export: a plain message, no partial file left.
- [ ] **Step 5: `./gradlew build`; commit** `survey: export`

### Task 16: Documentation, truck pass and release preparation

**Files:** Create `survey/README.md`, `survey/RELEASE_NOTES.md`; Modify root `README.md` (one row)

- [ ] **Step 1: README** (not specific to any tester or car): what it does, what it sends and when, what it never collects, how to add a car profile, how to build, how to read a returned zip.
- [ ] **Step 2: Release notes draft**: install steps (including Play Protect and that it needs no accessibility service), time needed, "nobody has tried a touch command on a CTS yet", how to return the file, how to uninstall.
- [ ] **Step 3: Release APK**: `./gradlew :app:assembleRelease`; `apksigner verify --print-certs` shows `06:70:58:…:A1:FD:0A`; `aapt2 dump permissions` matches the spec.
- [ ] **Step 4: Privacy pass on a real export**: search the truck's zip for phone digits, names, coordinates, SSIDs and the unit's serial. Expected: none.
- [ ] **Step 5: Truck pass (needs the owner)**: install the release APK; snapshot, physical buttons, drive; expected id 2687350, frames parsed as `BOX_2E`, no SEND reachable anywhere, factory bar and WK2 Climate unaffected, export returned and read.
- [ ] **Step 6: Commit and push** `survey: docs and release preparation`. **Do not publish the release; ask the owner.**
