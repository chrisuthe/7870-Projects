# How the modem wakes the head unit

The unit sleeps with the radio off when the vehicle is parked, but the modem can still wake it: on the night of the SIM
loss (see [README.md](README.md)) it woke the unit 36 times. This page traces that path from the kernel and RIL logs of that
night. "Radio off" turns off the modem's radio. It does not turn off the modem core, and the modem keeps talking to the SIM.

## The short version

```
modem PS core ── shared memory (SIPC sbuf) ── mailbox interrupt (IRQ 85, wake-enabled) ──► AP resumes
                                                                                          │
                          urild reads /dev/stty_nr3 ◄── stty driver ◄── SIPC channel 6 ◄──┘
                                   │
            "+SPERRLOG …" / "plug Out" ──► Android telephony ──► SIM ABSENT
```

The modem and the application processor (AP) are separate cores on one chip. They share memory and signal each other
through a hardware mailbox. The mailbox interrupt is a wake source, so a message from the modem resumes a suspended AP.
That is what lets a phone ring while it is asleep. The same path delivered the SIM errors at night.

## The evidence, step by step

### 1. The wake source is the mailbox interrupt

The Unisoc power debug driver (`[SPRD_PDBG]`) prints the interrupt that ended each suspend:

```
[SPRD_PDBG] #---------PDBG WAKEUP SCENE START---------#
[SPRD_PDBG] [1:12:0:76] | [85] | action: 64600000.mailbox | handler: … [unisoc_mailbox]
```

Between parking (17:42) and starting the truck (07:26) there were 37 wake scenes: **36 from IRQ 85, `64600000.mailbox`**,
and one from the power key (the morning start).

### 2. The mailbox carries an SIPC message from the modem

The `unisoc_mailbox` driver logs the message it read when it handles the interrupt:

| Count | Message |
|---|---|
| 35 | `irq read smsg: dst=5, channel=6, type=4, flag=0x0001, value=0x00000003` |
| 1 | `irq read smsg: dst=5, channel=5, type=4, flag=0x0001, value=0x00000000` |

- **`dst=5` is the modem's protocol-stack core (PS CP).** At boot the kernel logs `sprd-cp-dvfs dvfs_pscp: sbuf_dst=5`, and
  the PHY core is `dvfs_phycp: sbuf_dst=7`.
- **Channel 6 carries the modem's AT/tty traffic.** The SIPC power manager names its receive buffers on that channel
  `sbuf-5-6-<n>-rx` (buffers 1, 3, 4 and 5 were active that night), which matches the numbered `/dev/stty_nr<n>` ports.
- **`value=3` names buffer 3, i.e. `/dev/stty_nr3`.** The RIL (`urild`) opens `stty_nr0`–`2` on one thread and `stty_nr3`–`5`
  on another, one group per SIM slot. The SIM is in slot 1. The SIM error was read by the RIL thread that also handles
  slot 1's network events, which fits `stty_nr3` being slot 1's unsolicited-message channel.
- `type=4` with `flag=1` reads as "new data in the shared buffer". That's an inference from the pattern: every wake on
  channel 6 is followed by an AT message in the RIL.
- **Channel 5 is not identified.** It produced the very first wake of the night (below), with value 0. From the Unisoc SIPC
  channel layout, the modem log pipe (`slog_nr`) is the likely candidate, and the modem PS log was enabled at the time, but
  this has not been confirmed on the device.

### 3. What happened at the first wake

| Time | Kernel / RIL |
|---|---|
| 00:53:26.5 | Mailbox message `dst=5, channel=5`. The kernel reports `kernel suspend 25826654ms`: 7.2 h asleep. |
| 00:53:27.5 | Nothing holds the AP awake, so it suspends again. |
| 00:53:32.6 | Mailbox message `dst=5, channel=6, value=3`. The AP resumes again. |
| 00:53:34.4 | The RIL reads `+SPERRLOG: 1,…` (a SIM error report) and logs `onSimStatusChanged plug Out for socketId 1`. |
| 00:53:34.4 | Android asks for the SIM status. The RIL answers no SIM (`hasSim = 0`) and telephony marks the slot ABSENT. |
| 00:53:38 – 00:53:41 | Four suspend attempts abort: `Abort: Pending Wakeup Sources: sipc-pscp-mpm-5`. |

`sipc-pscp-mpm-5` is the wakeup source of the SIPC modem power manager for the PS core. It is held while messages from the
modem are being handled, so the AP cannot go back to sleep in the middle of an exchange with the modem.

### 4. The retries each wake the unit again

From 01:13:43 the modem re-detected the card every 10 s for two minutes, then at 30 s, 2 min and 10 min intervals. Each
attempt was a new SIM error message on channel 6, buffer 3, and each one woke the AP.

## What it costs

From the kernel log, between 17:43 and 07:26: **45 resumes and about 26 s awake in total**, with 6 suspend attempts aborted by
a pending modem wakeup source. The battery cost of the wake-ups themselves is small. The cost that matters is that the
modem gave up and left the SIM absent.

## Why the modem sees the SIM with the radio off

Turning the radio off (airplane mode, or the head unit's sleep) stops the modem from transmitting and receiving. The modem
core stays up and keeps the SIM powered and in use: Android still shows the SIM as loaded in airplane mode. So the modem
notices when the card stops answering, even overnight, and reports it like any other unsolicited event.

## Live checks on the unit

Read-only, with the unit up for about 20 h:

- `/proc/interrupts`: IRQ 85 is `GICv3 76 Level 64600000.mailbox`, with about 2.4 million interrupts. Nearly all of them
  arrive while the unit is awake. The mailbox carries all modem traffic, not only wake-ups.
- `/sys/kernel/irq/85/wakeup` reads **`disabled`**, but this interrupt woke the unit 36 times in one night. So the wake does
  not depend on Linux's wake flag for the IRQ. The likely explanation is that Unisoc's sleep firmware or power controller
  wakes the AP on the mailbox by itself. That is not confirmed.
- `/proc/device-tree` has no `stty`, `slog`, `sipc` or `sbuf` nodes. On this kernel the SIPC channel numbers are not in the
  device tree, so this route does not identify channel 5.
- `sipc-pscp-mpm-5` is not among the 30 entries in `/sys/class/wakeup/`, and debugfs `wakeup_sources` is not mounted, so
  its counters cannot be read this way.

Still open: what channel 5 carries, and what the sleep firmware does with the mailbox.

## Incoming SMS: a way to wake the unit from outside

A phone wakes for a text message through this same path, so a text could let another device (a phone, Home Assistant
through an SMS gateway) wake the parked unit. Checked with the unit awake, not yet from sleep:

- **Android does not discard incoming SMS.** `cmd overlay lookup android android:bool/config_sms_capable` gives `true`,
  and `telephony.sms_receive` (a per-SIM override) is not set. On builds where it is `false`, telephony acknowledges each
  SMS to the network and then drops it.
- **A text from a phone was delivered in full.** `GsmInboundSmsHandler` took its wake lock, delivered `SMS_DELIVER` to
  Google Messages (the default SMS app, 118 ms) and then broadcast `SMS_RECEIVED` (58 ms). Every app with `RECEIVE_SMS`
  gets the second broadcast, so a wake listener does not have to be the default SMS app.
- **The handler's wake lock lasts about 3 s** after the message. A listener must take its own wake lock within that time,
  or the unit can suspend again.
- No `ImsSmsDispatcher` lines appeared around the text, so it most likely came through the RIL rather than over IMS. Not
  confirmed.
- The carrier also sends visual voicemail notices as data SMS to port 1808. With no visual voicemail app installed,
  telephony drops them (`Visual voicemail SMS dropped`). A data SMS to a port of your choice would be a quieter doorbell,
  since it never appears in the messaging app, but most SMS gateways only send plain text.
- The line number is not in the `siminfo` table (`number=NULL`), and `dumpsys isub` masks it. On this build,
  `service call iphonesubinfo 16 i32 <subId> s16 android s16 null` run as uid 1000 (`su 1000 -c …`) returns it
  (`getLine1NumberForSubscriber`). Transaction numbers change between Android versions.

Not yet shown:

- **That a text wakes the unit from sleep.** The radio is off while the truck is parked, so as things stand no text
  reaches the unit then. The radio goes off because `com.syu.ms` turns on airplane mode at sleep, when its "sleep
  airplane" setting is on (the default). MAIN command 48 switches that setting. See [../sleep/](../sleep/README.md).
- **That a listener survives sleep.** `com.syu.ms` force-stops apps when the unit sleeps (see the
  [root README](../README.md)), and a force-stopped app receives no broadcasts.

To see how Android handled a text, while the unit is awake:

```sh
adb logcat -b radio -d | grep -E "InboundSmsHandler|support receiving SMS"
```

The radio log carries phone numbers and SIM identifiers. Keep it private.

## How to repeat this

In a ylog kernel log (`0-kernel.log` after decoding):

```sh
grep -A2 "WAKEUP SCENE START" 0-kernel.log                       # the interrupt that ended each suspend
grep "unisoc-mailbox irq read smsg" 0-kernel.log                 # the modem message behind each mailbox wake
grep -E "Pending Wakeup Sources|kernel suspend" 0-kernel.log     # what kept the unit awake, and how long it slept
grep "sprd-mpm:" 0-kernel.log                                    # which SIPC buffers had traffic
```
