# Car Survey 0.1.0 (pre-release)

*Published as the pre-release [survey-v0.1.0](https://github.com/chrisuthe/7870-Projects/releases/tag/survey-v0.1.0).*

Car Survey is an app for Android car head units of the FYT/SYU kind. It walks you through your car step by step and
records what the car tells the head unit. At the end it makes one file. With that file others can find out what can be
made to work in your car. You need no computer, no account and no knowledge of any of this.

**Nobody has tried this app on a car yet. Nobody has tried a touch command on a CTS yet.** It was only tried on an
emulator. Expect that something does not work. You can leave out any step and stop at any time.

What was not tried at all: **a press itself.** In this app it has never gone to a head unit's own software, only to a
made-up one on the emulator. How the app talks to that software was copied from a tool of ours that did work on a head
unit. Which command presses which button we only read.

## Before you start

- **Time.** The app says about 45 minutes. Nobody has timed it in a car, and it can take longer, above all with more
  than one CAN setting. You can stop anywhere and go on another day. A part of it is useful too.
- **Place.** Park outdoors, on level ground, with the parking brake on. Some steps need the engine running. Never run
  it in a closed garage.
- **Phone.** Turn Bluetooth off on your phone, so that as little of it as possible can be recorded.
- **CAN setting.** The app may ask you to choose another CAN setting in the head unit's own settings. Write down or
  photograph the one you have now, before you change anything. Some units ask for a password there; your seller can
  tell you.
- **Free space.** Have 1 GB free on the unit. Below 500 MB the app leaves details out, and says so on the screen.

## Install

The unit needs Android 8 or later. How the screens look differs between units, and none of this was tried on one.

1. Download the APK file of this release with the unit's browser. Or copy it to a USB stick and open it with the
   unit's file app.
2. Tap the file. Android may say that this source is not allowed to install apps. Tap Settings there, allow it for the
   browser or file app that you used, and go back. You can take that back afterwards.
3. Play Protect may ask, because the app is not from the Play Store. If it offers "More details" and "Install anyway",
   you can go on that way. If the unit refuses, stop there and tell us. Do not switch Play Protect off.
4. Open **Car Survey**.

The app needs no accessibility service, no login and no root. If anything asks you for one of those in its name, stop.

It asks for two permissions, or one on Android 12 and before, and says why. You can say no to both:

- **Notifications:** so that you see that it records.
- **Location:** only for your speed. Where you are is never recorded. If you said no, the app offers ALLOW once more
  before the tests that press buttons, and before the drive.

A third one, usage access, is asked for only in *Apps and restarts*. If you do not want it, or the unit does not let
you switch it on, tap SKIP.

## In the car

1. Say which car it is. Go by the car: choose Cadillac CTS (BNR) if your car is a Cadillac CTS, and only then. BNR is
   the maker of a decoder box; which box you have is a matter of the CAN setting. If your car is not listed, choose
   ANOTHER CAR. **Check this before the first run:** correcting it later is tedious (see below).
2. Begin with **Current setting** and leave the CAN setting as it is. Follow the screen. For a button, tap I'M DOING
   IT NOW and then press the car's own button, not the screen. If your car does not have it, tap NOT FITTED.
3. Before a run with another CAN setting the app tells you which one to choose, and waits for you to come back. While
   another setting is chosen **the unit can look different or behave differently**: the climate display, the reversing
   camera, the wheel buttons. If anything is wrong with that, put your own setting back.
4. **Put your own CAN setting back at the end.** The app asks for it and checks it where it can. Do not drive with
   another one.
5. *Audio*, *Radio*, *Apps and restarts* and *Notes* are in any order. In *Audio* turn the volume down first.
6. *Drive* is for a passenger. The driver does not touch the unit.
7. If the app was closed, open it again and tap RESUME. A recording ends by itself after 30 minutes without a touch.
8. If the app says that the unit's own service does not answer, restart the unit, or tap HOME and export what there is.
   If it asks again which car it is, its saved answers were damaged. Say it again; it goes on from there.

On a CAN setting that the app does not know, it asks whether to include full raw data. That helps us a lot, but it
could hold phone or media text. It is off unless you tick it.

Where you type something: no names and no addresses, please.

## The tests that press buttons

They come at the end of a run, and only if both are so: you chose Cadillac CTS (BNR) as your car, and the CAN setting
on the unit is one of the two for a Cadillac CTS with a box by BNR. With ANOTHER CAR there are none. **Choose the
Cadillac only if your car is one. If they are offered in another car, tap SKIP ALL TESTS.**

If you chose the wrong car: tap HOME, MORE, CHANGE THE CAR, choose the right one, and HOME. A run that you began
before that has no tests any more. If you want them: tap the run on Home and go to its end; SKIP is enough. Then tap
the run on Home once more, and DO IT ALL AGAIN. What was saved is kept until each step is done again.

One tap on SEND ONE PRESS presses one climate button once and lets it go again: temperature, fan, A/C or
recirculation. Then you say whether the car really changed. You can leave out all of them.

- Before the first one the app asks you to tick what is true: the car is in Park with the parking brake on, the engine
  runs, the climate is on, AUTO is off, fan and temperature are in the middle. Do not tick what is not true. The app
  cannot always check it, and without GPS it may not see whether the car stands still.
- Keep a hand near the car's own controls, and use them if anything looks wrong. Nobody's hands in the vents or in the
  engine bay.
- **Keep the app open during these tests.** If it is closed while a button is pressed, the button can stay held: the
  app is made to come back by itself and let it go, but Android may delay that. Open the app again. If a button seems
  held, or the app says that one may be, **switch the car off and on**. If the app then says that the unit's own
  service has not come back, restart the unit itself.
- If the app says that the tests end, use the car's own controls. It is meant to stop early.

## Send the file back

1. On Home tap **EXPORT**. The page lists what is inside. Tap SAVE. Nothing is sent by that.
2. The file is `carsurvey-` with the date and time, in the unit's Downloads folder. On Android 8 and 9, and where the
   page says that Downloads did not take it, it is in `Android/data/com.chrisuthe.carsurvey/files/Download`. A file app
   may not get at that folder. SHARE and SAVE A COPY do.
3. Upload it to a file-sharing service. SHARE gives it to an app on the unit that can do that. SAVE A COPY puts it on
   a USB stick, if the unit has Android's file picker. Otherwise use the unit's browser or a file app.
4. Send the link **privately** to whoever asked you for it. Do not attach the file to a public GitHub issue and do not
   post the link.

If the page says that it could not be saved, there is a word in brackets. Tell us that word.

If the page offers files of the unit's maker: they help us to compare, but they are large. They go into a second file.
It is off unless you tick it. Do not post that file publicly.

You can export as often as you like. What you record later is in the next file.

### What is in it

What you did, tapped and typed, and what the car and the unit reported. What kind of unit it is, and which software of
the unit's maker it has. If you gave usage access, when apps came and went; other apps are app1, app2 and so on unless
you ticked "Show all app names". If the app failed, where.

The app does not look for accounts, contacts, call lists, or the names of Wi-Fi networks and Bluetooth devices. Of GPS
it keeps only the speed and how exact it is. What the car sends is masked as far as the app can tell, and less of it
if "Include full raw data" is ticked. A mask cannot see everything. For example text that the car sends in pieces or
as numbers, a phone number with separators or a short serial number in the unit's properties can get through. That is
why the link stays private. The whole list is in `survey/README.md` of this repository.

## What we cannot find out with it

- Why the screen goes black, or why the unit crashes. At most when an app closed or the unit restarted.
- Whether a lead is connected, or a subwoofer output is broken. Only where you hear something.
- What the decoder box could do with other software of its own.
- Anything that the box does not pass on to the head unit.
- Whether buttons can be pressed on CAN settings other than the two. There is no test for those.

The app repairs nothing, and it is not a climate app. What comes of your file, nobody knows before it is read.

## Uninstall

Nobody has tried this on a head unit. It is how Android does it elsewhere.

1. Export first, if you still want to. Put your own CAN setting back.
2. In Android's settings: Apps, Car Survey, Uninstall. That removes the app, what it recorded, and the access you gave
   it.
3. The exported files in Downloads stay. Delete them yourself. On Android 8 and 9, and where the page named the app's
   own folder, they are removed with the app: copy them first.
4. If you allowed the browser or file app to install apps, take that back.
