# Car Survey

An Android app for FYT/SYU head units that use the vendor service `com.syu.ms`. It records what the car's CAN decoder
box tells the head unit, while someone in the car follows steps on the screen. It needs no adb, no root and no
computer. At the end it makes one zip file to give to whoever asked for it.

On cars with a profile that is compiled in, it can also press a few climate buttons, one press for one tap, under the
conditions in [Touch tests](#touch-tests).

**Not tried yet (version 0.1.0).** Nobody has tried this app on a head unit or in a car. No touch test has been tried
on any car. What there is: unit tests on a JVM and on Android 15, and an Android 15 emulator with a made-up car that
is only in the debug build. Android 8 to 14, a real GPS, a USB stick, an app that takes the shared file, and the
second file with the unit maker's APKs were not tried at all. How it talks to the vendor service was copied from
[probe/](../probe/README.md), which did work on a head unit.

The rules behind all of this are in the [design](../docs/superpowers/specs/2026-11-28-car-survey-app-design.md). Where
it and the code differ, this file goes by the code. What a tester is told is in [RELEASE_NOTES.md](RELEASE_NOTES.md).

## What it does

- **Runs.** One run for the CAN setting that the unit has, one for each that the car's profile suggests, and any that
  the tester adds. A run has a 20 second snapshot with hands off, the car's climate buttons one at a time, temperature
  units, climate off and on, doors, lights, reverse, engine revs, and the touch tests if there are any. Where
  something is done, the page then shows which signals changed. A step that has no answer yet can be skipped.
- **Audio.** Questions about the wiring, then short tones that the app plays itself: the tester says where they hear
  them. Fade and balance are set by the tester, on the unit's own screen.
- **Radio.** One FM and one AM station, and how well they come in.
- **Drive.** For a passenger. After START there is one button, STOP.
- **Apps and restarts.** The last 7 days of which apps came and went and when the unit started and shut down, if the
  tester gives usage access. Nothing is read without a tap.
- **Notes**, and questions about the car and the unit.
- **EXPORT.** Makes the zip in Downloads (before Android 10: in the app's own folder). SHARE and SAVE A COPY give it
  to another app, or to a place that the tester chooses. If Downloads does not take the file (Android refuses to make,
  open or publish it), it goes once into the app's own folder instead, and the page says so. EXPORT waits while a press
  is sent, watched or being let go, but not while one stays open and nothing is done about it.

Runs, Audio, Radio and Drive are recorded, each from its start until the tester leaves or finishes it, or until
nothing was touched for 30 minutes. It goes on while another app is in front, because the CAN setting is changed
there. It does not go on by itself after the app was killed: Home has RESUME. While none of them is recorded, nothing
is written of what the car reports, except the first CAN id, whether it is back, and what becomes of a press. What the
tester types or asks for is saved all the same: notes and details, names of runs, the chosen car, Apps and restarts,
an export. So is where the app itself failed, and what went wrong in it (step `problem`, see
[Reading a zip](#reading-a-zip)).

## What it sends, and what it never does

- It has no INTERNET permission. Nothing leaves the unit unless the tester shares or copies the file.
- It binds to the vendor service, asks it for its modules, registers ("tell me when this code changes") and
  unregisters. By what we read in the vendor's code, registering sends nothing to the car. Two of the registrations
  (module 7 codes 1019 and 1024) set flags in `com.syu.ms` that stay until it restarts: 1019 has raw frames passed on.
- The one thing it can send to the car is a press and its release: module 7, the profile's command code, `{N, 1}` and
  then `{N, 0}`. Only a finger on SEND ONE PRESS or UNDO starts that. The one send without a tap is a release that is
  still owed.
- It has no command that can be typed, no broadcast receiver, and one exported component, the launcher activity. It
  changes no stored setting of the unit. The app asks for the CAN setting to be changed, and to be put back; the tester
  does it.
- It does not listen to a microphone, take pictures, or look for accounts, contacts, call lists, messages, or the
  names and addresses of Wi-Fi networks and Bluetooth devices.
- It is not an accessibility service and draws over no other app.

## Permissions

| Permission | Why | If it is refused |
|---|---|---|
| `FOREGROUND_SERVICE` | recording goes on while another app is in front | (Android gives it without asking) |
| `POST_NOTIFICATIONS` | shows that it records | everything else works |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | speed, and how accurate the fix is. COARSE is there because Android 12 and later ignore a request for FINE alone. GPS is on only while the app is on the screen and records | no GPS speed; the app says that it cannot check that the car stands still, and offers ALLOW again before the touch tests and the drive |
| `PACKAGE_USAGE_STATS` | Apps and restarts. Given by the tester in Android's settings | that part can be skipped. SKIP still writes when the unit started, and how this app's own process ended |
| `QUERY_ALL_PACKAGES` | finds `com.syu.*` and `com.fyt.*` packages; no other package that it finds is written down | (Android gives it without asking) |

The build fails if the merged manifest has any other permission, a receiver, or a second exported component.

## What is in the file

`carsurvey-<yyyyMMdd-HHmm>.zip` (the unit's local time) has these files, as far as they are there, and no others.

| File | What |
|---|---|
| `report.txt` | A summary to read: the unit, the CAN settings, each step with its answers, the touch tests, problems. Also what the tester typed in Notes and about the car |
| `device.json` | What kind of unit it is. It is read when EXPORT is opened, not during a run; the CAN ids and the versions of MCU and box when SAVE is tapped |
| `steps.jsonl` | What was shown, tapped and answered, and what became of each press, with times. Typed answers are in it as they were typed, and so is the name that the tester gave a run |
| `events.jsonl` | What the car and the unit reported, after the filter |
| `usage.jsonl` | Only if Apps and restarts was done or skipped there with SKIP |
| `crash.txt` | Only if the app itself failed: the last 5, with class names and stack frames, without messages |

A second file, `carsurvey-vendor-<yyyyMMdd-HHmm>.zip`, is made only if the tester ticks it. It has the complete APK
files of `com.syu.ms`, `com.syu.canbus` or `com.syu.air`, as ticked. It is not offered for one whose SHA-256 is the
same as ours. They are the unit maker's files: to compare, not to publish.

`device.json` has: the app's version; a fixed list of Android build values; the display; for each `com.syu.*` and
`com.fyt.*` package its version, size, SHA-256, install and update time, and whether it is the `same` as ours (null:
we hold no copy); system properties; camera ids and where they face; types of audio outputs (that there is a Bluetooth
one shows, but not which); volumes; the CAN ids seen in each section (`ids`); the id now (`idNow`); what the MCU and
the box last said that they are (`mcu`, `box`); and how many values were `masked`.

### What is never in it, and what is masked

- **Location.** Of a GPS fix only speed and accuracy are kept. No coordinates, direction or height.
- **Text from the car and the unit.** Two strings are kept: the MCU's version (module 0 code 34) and the box's version
  (module 7 code 1005). Every other string is written as `<string N chars>`. Module 7 codes 115 (a phone number) and
  202 (a handler's text) are dropped.
- **Codes that are not registered:** the navigation app, the MCU's serial and the song title on module 0 (28, 35, 49),
  code 37 there, and every module but 0, 1, 4, 7, 8 and 15. So nothing of the Bluetooth module.
- **Long arrays on module 7.** More than 4 values are masked on codes of 1000 and up, and on every code if we have not
  read that CAN setting's handler. The line then has a note such as `12 ints masked`. Those values are not in the steps
  and the report either: there it says `1234:masked`, which is only that it changed. If the same code comes with 4
  values or fewer at another time, the first of those is there as that of any other, with `masked` as what it was
  before: `1234:masked>4`. But a code of which anything was masked during a step has no values in that step. The tick
  below does not change any of that. (The CAN id itself is the first value of code 1000, whatever else comes with it.)
- **Raw frames.** Bytes that are not a frame are not written, only counted: how many, how long the chunks were and,
  from 8 chunks on, which bytes they began with. Type `0x08` (a phone number) keeps type, length, time and whether it
  changed, so that a call can show as one. On handlers that we have read (`KnownHandlers.kt`) so does `0x64`, and the
  version frame `0x30` is always kept whole. On any other CAN setting every frame keeps only these, unless the tester
  ticked "Include full raw data" for it. The tick is off at first, and off again at the end of a section and when the
  CAN id changes. Apart from that version frame, a frame with 8 or more printable characters in a row, as ASCII or 16
  bit, is never written whole.
- **System properties.** Only names that begin with `ro.build.`, `ro.board.`, `ro.product.`, `ro.fyt.`,
  `persist.fyt.`, `persist.syu.`, `persist.lsec.` or `sys.fyt.`, and `ro.boot.verifiedbootstate`. Names that sound
  like a person, phone, network, account or serial are left out; `properties.leftOut` is how many names were not
  written, for whatever reason. A value of several lines is left out uncounted. Values with a MAC address, 12 or more
  hex digits in a row that mix letters and digits, 15 digits in a row or something like a VIN become `<masked>`. So
  do, under `persist.`, `sys.` and `ro.fyt.`, values with 10 letters or digits in a row of which 4 are digits, values
  of more than 64 characters, and values with unusual characters. The build values and package versions go through the
  first of these rules.
- **Other apps.** In `usage.jsonl` they are `app1`, `app2` and so on, unless the tester ticks "Show all app names".
  Names that begin with `com.syu.`, `com.fyt.` or `com.android.` are shown, and this app's own. `device.json` and the
  report name packages too, but only `com.syu.*` and `com.fyt.*`. What the tester types can name any.
- **Files of the app itself:** its saved progress, its press journal and half-written files are not exported as they
  are. What is in the progress is in the report.

**What the masks cannot see:**

- a phone number with separators, or a short serial, inside a property's value;
- in a frame: text in other encodings (most UTF-8 and GBK, BCD), shorter than 8 characters, or split over several
  frames;
- text or somebody's number that comes as plain numbers: 4 or fewer in a line, and any amount on modules other than 7
  and on codes below 1000 of a handler that we have read;
- text in the two version strings and in the `0x30` frame;
- the name of whoever built the unit's software, in a build value;
- what the tester types. The screens ask for no names and no addresses;
- with "Include full raw data" ticked, whatever a frame of that CAN setting holds that is not of type `0x08` and has
  no 8 printable characters in a row.

So a zip is for the person it was meant for, and not for a public issue.

## Touch tests

They are offered only in a run whose CAN id is exactly one of a profile's, and only if that profile's car is the one
that was chosen in the app. **Both decide:** anybody can set a CAN id, and which car it is only the tester knows. A
run that was carried on without tests has none until it is begun again from its button on Home, with CONTINUE. RESUME
keeps it so, and so does START THIS RUN AGAIN after a RESUME or after another CARRY ON WITHOUT TESTS.

A run that is begun with another car chosen is begun without tests, without asking. The same happens to a run if the
car is changed after it was begun. It stays so, also if the car is changed back, until the run is started again: DO IT
ALL AGAIN, or START THIS RUN AGAIN at another id. CONTINUE and RESUME are not enough. So for who chose the wrong car:
HOME, MORE, CHANGE THE CAR. Then open the run on Home and go to its end (SKIP is enough), open it once more on Home,
and tap DO IT ALL AGAIN. What was saved of earlier tests stays, and a press that a kill left open is let go whatever
car is chosen.

If the saved answers were not read from their own file (it was damaged, and an older copy or a file of an unfinished
save was there instead), the car in them may not be the last one that was chosen. Then no car counts as chosen, also
after a restart, until the tester has said again which one it is. The app asks for that first.

The one profile is *Cadillac CTS (BNR)*, ids 1507707 and 1573243, command code 10:

| Test | N | Signal that should change | Undo |
|---|---|---|---|
| Temperature up | 3 | 27 | N 2 |
| Temperature down | 2 | 27 | N 3 |
| Fan up | 10 | 21 | N 9 |
| Fan down | 9 | 21 | N 10 |
| A/C | 23 | 11 | N 23 |
| Recirculation | 25 | 12 | N 25 |

**A press is a press and a release.** `{N, 1}` goes out, and 100 ms after the call returned or failed `{N, 0}`, if the
CAN id is still the same. It does not repeat while the finger stays, and there is no series. If the call has not
returned after 1 s, a release is sent anyway under the same condition, and another one when it returns.

**The gate** is asked at the tap and again right before sending. It refuses unless all of this is so:

- connected, the id that this connection reported is one of the profile's, and the chosen car is that profile's;
- confirmed in the last 10 minutes, since the last connection or id change, and since the accessory power (module 0
  code 50) last went to 0: in Park with the brake on, engine running, climate on, AUTO off, fan and temperature in the
  middle;
- GPS below 3 mph, if there is a fix less than 5 s old, and signal 1031 below 5, if it is live (its unit is not
  known);
- where live: AUTO (49) is 0, fan (21) is 2 to 5, temperature (27) is 180 to 280 (tenths of a degree C), power (10) is
  1. An undo is not held to the fan and the temperature;
- 2 s since the last press, no press open, not locked out, tests not stopped (but the UNDO of the press that stopped
  them is let through);
- the test is in the profile's list.

A signal is *live* once it has changed, or came with something else than 0, since the connection or the last id
change. One that is not live refuses nothing, and neither does GPS without a fix. So on a box that reports little, it
is the tester's ticks that count. If a live signal is what refuses a press, the page names it: "Signal 49 is 1."

**The button** takes one finger on the screen, for at most 3 s, that stays on it. A key, an accessibility service, a
second finger, or another app's window over that place does not count.

**After a press** the signals are watched for 5 s, then the tester says whether the car really changed. UNDO is
offered if the signal moved or they said yes. It is one press more, through the same gate. The tests of a run end for
good if power, defrost or AUTO changed, if the temperature or the fan went the wrong way, or if nobody could watch
what the car did: the app was closed in the watch, or the watch did not come about. If a watched press was what ended
them, its UNDO is still offered, unless power changed, and until the connection or the CAN id changes. A press whose
watch is only cut short, because the connection or the CAN id changed in it, does not end them, unless one of these
changes was seen before that. The page says that it does not count, offers no UNDO, and CONTINUE goes back to the
test.

**The release** is sent by a thread that does not depend on the screen, and retried for 2 s. Before the press, the app
writes to disk that a press is open. If the process dies, the release alone is sent as soon as the app runs again and
is connected with the same id. If the id is another one, or the release did not go out within 10 s of a connection,
nothing more is pressed and the screen asks to switch the car off and on. That ends when the release goes out, when
the unit was restarted, when the ignition was seen to go off and on, or when the tester says that they switched the
car off and on. The last two wait for a call to the vendor service that has not come back. If it never does, they
change nothing, and the page says that the unit itself is to be restarted. Android may delay the restart of a killed
app, so a button can stay held for a while.

## Adding a car profile

A profile is code: an entry in `core/src/main/kotlin/com/chrisuthe/carsurvey/core/Profiles.kt`. It is never read from
a file or the network. Without one a car can be recorded, only without touch tests.

What a review must look at:

1. **The key.** Its own, not blank and not `other`; that is checked. The chosen car is saved by it, and it is half of
   what a press needs: it must not be changed or used again for another car later.
2. **The ids.** Each one is the exact CAN id (base in the low 16 bits, type in the high 16). Two profiles may not
   share one. Whoever has that id and chose that car gets these tests, whatever car it really is.
3. **The command code.** Read from the handler of exactly these ids, not taken over from another car. The code refuses
   6 and everything from 1000 up: 1000 sets the unit's CAN id, and 6 is another message on the handler of the first
   profile. Below 1000 nothing but the review knows what a code does.
4. **Every N**, in more than one source. None that switches climate power, defrost, MAX A/C, AUTO, seats or airflow.
   Each undo must be a test's N; that is checked, but not that it is the right one.
5. **Directions and codes:** which signal answers, and which way it must move. 0 is for a toggle, which has no wrong
   way.
6. **Limits, stop codes, sentinels, speed.** From this handler: another one numbers its signals differently. The codes
   of the tests must be below 1000, and the ids' base in `KnownHandlers.kt`: otherwise the first value of a masked
   array would stand in the lines of the touch tests. `ProfilesTest` checks both.
7. **Confirmations.** Leave out none without a reason.
8. **`KnownHandlers.kt`** is a separate decision. A base goes in only if its whole decoder was read for frames that
   carry text. Being in it means that frames are written whole without a tick.
9. **Tests.** `ProfilesTest` has the first profile word for word. A new one gets the same.

## Building and testing

CI uses JDK 17; the Android SDK needs platform 36. From `survey/`:

```bash
./gradlew build
```

That runs the unit tests and lint, builds both APKs, and runs three checks: `checkManifest` (permissions and exported
components), `checkSendSite` (one function sends commands, a press and an undo are asked for in one place each, no
fake car in the release) and `checkInternal` (only core can make a command).

The APK is `app/build/outputs/apk/release/app-release.apk`. A build of your own is signed with the debug key of your
machine, so it installs only over one from the same machine.

The APKs to use come from GitHub Actions (`.github/workflows/survey.yml`). One job builds. Another one, which runs
nothing of Gradle, signs with Car Survey's own key and checks the SHA-256 of the certificate,
`d5cb4fb28a3ee08af17b0409eda93863743eadf8203802dde43453967871d22d`. So a later APK installs over an earlier one.

- Every push to `main` that changes `survey/`: the run has the artifact `car-survey`. You have to be signed in to
  GitHub to download it, and GitHub deletes it after a while.
- A tag `survey-v...`: also a draft release with the APK. It is not public until it is published by hand.

The first 0.1.0 was signed with a debug key: export and uninstall it before you install a later one. The version code
is the number of commits. The version name comes from the last tag.

The debug build has a fake car (`FakeBus`) where `com.syu.ms`
is missing, so that every screen can be seen on an emulator.

`core/` has the rules, without Android. In `app/`, `flow/` has plain classes with tests, `ui/` thin views, and the
rest is what needs Android.

### The tests on Android

The unit tests run on a JVM and do not see Android's pattern engine (ICU). It refuses some patterns that the JVM
takes, such as a closing `}` or `]` that is not escaped, and the class that holds one then cannot be loaded. So before
a release, and after changing a `Regex`, run them on Android too. The app does not have to be installed for that:

1. Copy `survey/` elsewhere. In the copy give every test with a name in backticks a plain one: with the options below
   d8 does not take names with spaces or commas. For example, with Python:
   ```python
   import glob, itertools, re
   n = itertools.count(1)
   for f in glob.glob('*/src/test*/**/*.kt', recursive=True):
       s = open(f, encoding='utf-8').read()
       s = re.sub(r'fun `[^`]+`\(', lambda m: f'fun t{next(n)}(', s)
       open(f, 'w', encoding='utf-8', newline='').write(s)
   ```
2. Compile the copy: `./gradlew :core:compileTestKotlin :app:compileDebugUnitTestKotlin`
3. Put the classes into one jar, from `core/build/classes/kotlin/main` and `test`, and from
   `app/build/intermediates/built_in_kotlinc/`: `debug/compileDebugKotlin/classes` and
   `debugUnitTest/compileDebugUnitTestKotlin/classes`.
4. Dex it with d8 of the SDK's build tools (`com.android.tools.r8.D8 --min-api 26 --lib <platform>/android.jar`),
   together with the jars of JUnit 4.13.2, Hamcrest core 1.3, kotlin-stdlib and JetBrains annotations from Gradle's
   cache. Put `classes.dex` into a `tests.jar`.
5. Push it, and run one class at a time:
   ```bash
   adb -s <serial> push tests.jar /data/local/tmp/tests.jar
   adb -s <serial> shell 'mkdir -p /data/local/tmp/t; CLASSPATH=/data/local/tmp/tests.jar \
     app_process -Djava.io.tmpdir=/data/local/tmp/t / org.junit.runner.JUnitCore com.chrisuthe.carsurvey.core.PrivacyFilterTest'
   ```

For 0.1.0 all 1470 were run like this on an Android 15 emulator, and all but one passed. The one is "30 MB of events
are not held in memory" in `ExportJobTest`: it counts memory with `java.lang.management`, which Android does not have.

## Reading a zip

Begin with `report.txt`. A warning at its top says if the CAN setting may not have been put back.

**Lines.** The `.jsonl` files have one JSON object per line. A line that does not parse was cut short when the app was
killed or the disk failed. Leave it out. `t` is milliseconds since the unit started (it begins again at every start of
the unit), `w` is the unit's clock in milliseconds since 1970. The clock can jump, above all right after a start.

**Order.** The lines of `events.jsonl` are in the order in which they were written. Cut them by that order and not by
`t`: look for the first and the last line of a section with the times of its START and END in `steps.jsonl`, and take
everything between them as it stands. A frame that was held until the shape of the stream was known keeps the time at
which it arrived, so `t` can go back, and START can be a millisecond later than the section's first line.

### events.jsonl

| Line | Meaning |
|---|---|
| `t w m c i f s n` | A value: module, code, then ints, floats and strings if there are any. `n` is a note of what was masked |
| `t w raw type len p ch` | A frame from code 1019 or 1052. `type` and `len` are decimal, `p` is the payload in hex, and is missing if it may not be written. `ch`: it differs from the frame of that type before |
| `t w sum` | Counts of the raw bytes, at the end of a section, at a connection and at a new id: chunks, bytes, shape, bytes that were no frame, and histograms. The histograms of bytes are empty below 8 chunks |

- Modules: 0 main, 1 radio, 4 sound, 7 CAN bus, 8 tyre pressure, 15 amplifier. **-1 is the app itself:** `m` -1 `c` 1
  is GPS, as `[speed in cm/s, accuracy in 10 cm]`, with -1 for an accuracy that is not known.
- Module 7 code 1000 is the CAN id, 1005 the box's version. After an id change the vendor service sets every module 7
  value below 1000 to 0: a 0 right after one is not from the car.
- A value that is the same as the one before is not written again in the section, until a new connection or id. So
  where no line was lost, no line means no change. A standing car has few GPS lines for that reason. But what is
  masked is compared as it is written: an array by its note, a string by its length. There no line says nothing.
- Frames are written once the shape of the stream is known: `BOX_2E` after 3 frames with a good checksum, `TYPE_LEN`
  after 8 chunks of exactly `type len payload`. With `UNDECIDED` in the summary, none were.
- Frames stop, and values do not, at 500 MB of events or below 500 MB of free space. Other lines can be missing if the
  disk failed or was too slow. The report's *Problems* says so: first of the time since the app was last started, then
  with `earlier:` in front what the app wrote into `steps.jsonl` (step `problem`) in the times before, the newest 50
  that differ. What could not be written there is not among them.

### steps.jsonl

`step` is the step, `kind` is START, PROMPT (what was on the screen), TAP, ANSWER, SIGNAL, SENT or END, and `text` is
what was said. The START and END of a section itself have its key as the step, such as `run:current`. `start` is the
page before a run and `raw` the page with the tick. A run's `start` in the report has `withoutTests` true if touch
tests are left out, `otherCar` if that is because of the chosen car, and then `carriedOn` if the tester had carried on
without them as well. `starts` is each start as `id:withoutTests`. In a button's step, `changed=21:3>4` is: code 21
went from 3 to 4; `-` is "no value before"; `21:3>4>3` went and came back. `21:masked` changed, but the values may not
be written, and in `21:masked>4` that is so only of the value before.

Three steps are the app's own, each with kind SIGNAL:

- `bus`: `connected` or `disconnected`, when that happens in a section. A vendor service that works answers at the
  start of every section. So a section without such a line and without any event of module 0 and up is not of a quiet
  car: the service was not there, or did not answer.
- `problem`: something went wrong in the app. It says where, and of what was thrown the class and no more. Each text is
  written once in the life of a process, when it comes up, also outside sections. `dropped <n> ...` is written at most
  once a minute for each kind of line, with how many there were until then. A problem that could not be written is
  tried again with the next line.
- `input`: the first touch of each section, in Android's numbers: `tool=1 source=4098 flags=0 pointers=1` is one
  finger on a touch screen. SEND ONE PRESS and UNDO take only tool 1 from a source that has the bits 4098, without the
  flags 1 and 2048. If a tester says that their taps do not count, look here.

A press has two kinds of lines:

- Step `touch:<test>`: `SENT accepted` is the gate's yes. `SIGNAL` is what became of it: `3 > 4, stop none` (the
  signal before and after, `?` if none came, and why the tests stopped if they did; with `, cut short` behind it if
  the connection or the id changed in the watch, and then it is only of what came before), `refused: <why>`, `not
  sent` or `sent, not watched`. If a live signal refused it, that and its value stand behind it: `refused: VETO_AUTO,
  signal 49 is 1` (`unknown` if the value may not be written). With `undo` in front it is the undo's.
- Step `press`: `n=3 value=1` is written right before the press is handed to the vendor service, `n=3 value=0` before
  each release. There can be more than one release. With `threw` behind it, that call failed. The thread that sends
  has lines of its own there: `not pressed: ...`, `<what> failed: <class>` (press, release, watchdog release, recheck,
  journal open, journal close, boot count, wall clock, job), `the sender thread refused: <class>`, `watchdog: nothing
  sent, ...`, `the press on id <id> stays open`, `locked out: ...`, `the open press is cleared without a release` and
  `shutdown did not wait any longer`. These lines can stand outside a section. `value=1` without `threw` says that the
  service took the call, unless it never came back or the process died there. It does not say that the car did
  anything.

### The touch tests in the report

Each line begins with a verdict:

| Word | Meaning |
|---|---|
| `WORKED` | the signal moved, and the tester saw the car change |
| `SIGNAL ONLY` | the signal moved, the car did not |
| `CAR ONLY` | the car changed, the signal did not |
| `NOTHING` | neither |
| `UNSURE` | not known: no answer, NOT SURE, not watched, or the press may not have arrived |
| `NOT SENT` | nothing was pressed |

Then come the test, whether it was sent, the signal before and after, the answer, the stop and the undo, and below it
the other answers by their keys:

- "may have been sent" (on the screen: "may have been pressed"): the app was closed, the connection or the CAN id
  changed, or nobody could watch, before it was known. `why` says which. Count it as pressed when you look at what the
  car did, and as unknown when you judge the command.
- "sent, error: may not have arrived" is `sendFailed`: the service reported an error for the press, or had not come
  back from it. A signal that did not move then says nothing.
- "undo sent" is a second press, the one in the profile's table. "undo may have been sent" is an undo of which nobody
  knows.
- `againMaybe`: the test was answered, and may have been pressed once more after that, without an answer. The line is
  of the press before.
- `again` is the round, if the run was done again. `id` is the CAN id at which it was done.

### usage.jsonl

- `t type pkg`: `t` is the unit's clock. `type` is Android's number: 1 resumed, 2 paused and 23 stopped (an app's
  screen); 15 screen on, 16 off; 17 lock screen shown, 18 hidden; 26 shutting down, 27 started.
- `t reason status importance`: how this app's own process ended (Android 11 and later), with Android's numbers from
  `ApplicationExitInfo`.
- The last line has when the unit started (`boot`), how long it had been up, when this was read, whether there was
  `access`, how many `events` there are, whether older ones were `cut` (above 200000), and `allNames`. With `allNames`
  false other apps are `app1`, `app2` and so on, in the order in which they come in this file. Another zip numbers
  them anew.
- With SKIP there are no events, only the app's own ends and the last line.

### device.json

- `idNow` null means that at the export the app was not connected, or the unit had not said an id. It does not mean
  that there is none. The ids of the runs are in `ids`.
- `mcu` and `box` are the last that were recorded; null if none was, or if the events could not be read.
- `masked` counts values that became `<masked>`, in the build values, the package versions and the properties.
  `leftOut` counts names.
- A part that could not be read is `{"error": "<class>"}`, and is named under *Problems* in the report.
