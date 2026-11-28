# MCU frame reference — Jeep Grand Cherokee WK2

Frames observed on `U_CANBUS_FRAME_TO_UI` (module 7, code 1019): the canbus
decoder box's serial stream, forwarded by the MCU and surfaced at the app layer
— no root, no access to `/dev/ttyS*` required.

**These are not CAN frames.** They are the decoder box's own protocol, with
translated values. The vendor's parser for this box (`k0.ec` in `com.syu.ms`)
is written up on the wiki:
[The Decoder Box Protocol](https://github.com/chrisuthe/7870-Projects/wiki/15-The-Decoder-Box-Protocol).

**Vehicle-specific.** Frame types and payload layouts depend on the box and the
canbus selection (here 2687350: base 374, variant 41).

## Frame format

```
2E <type> <len> <payload…> <cksum>
│    │      │                └── (type + len + payload) XOR 0xFF, low 8 bits
│    │      └── payload length in bytes
│    └── the box's message type
└── 0x2E start marker
```

Every frame type follows that one rule (421/421 frames in a 20 s capture). The
earlier "payload + checksum ≡ 212 (mod 256)" for `2E29` is the same rule:
255 − `0x29` − `0x02` = 212.

**One 1019 array is one MCU message, not one frame.** A frame can be split
across two arrays (a 27-byte `2E52` arrives as 18 + 9 bytes). Append arrays to a
buffer, cut frames at `2E`, wait for `len + 4` bytes, check the checksum, and
on failure drop one byte and resync.

## Decoded

### `2E 29` — steering angle · **confirmed**

```
2E 29 02 <lo> <hi> <cksum>
         └────┴── little-endian signed int16, 0.1° per LSB
```

Verified against three sustained positions on a stationary vehicle:

| Held position | Raw | Decoded |
|---|---|---|
| full left | `4B EB` | **−530.1°** |
| centre | `10 00` | **+1.6°** |
| full right | `E4 14` | **+534.8°** |

Symmetric to ±~535°, ≈1.5 turns each way — correct for a WK2.

**The named code `U_STEER_ANGLE` (MAIN, code 41) does not carry this.** It fired
93 times during the same lock-to-lock sweep and reported `[80, 160, 80]` every
time. It is a static descriptor, not an angle.

### `2E 21` — A/C · **confirmed** (vendor parser + live)

```
2E 21 08 CC 0F 45 44 01 00 00 00 71      live, engine running
```

P0 flags (power, A/C, recirc, AUTO, SYNC, MAX), P1 airflow + fan (`0F` = AUTO),
P2/P3 setpoints in °F (69/68), P4 defrost/MAX A/C/unit, P5 seat heat, P7 seat
vent + heated wheel. Full bit map on the wiki page.

### `2E 27` — outside temperature · **confirmed** (°F, vendor parser + live)

```
2E 27 02 <t> <unit> <cksum>              live: 2E 27 02 4D 01 88
```

`unit = 1` is °F and `t` is °F + 40 (`4D` = 37 °F). Published as MAIN
`U_TEMP_OUT` (40) = `(t*10 + 600) | 1<<28`. Bit 28 is the °F flag, and
`(v & 0xFFFF) - 1000` is tenths of a degree. `t = 0` means no reading. The °C
path is code-only.

### `2E 28` — road speed and engine speed · vendor parser (RPM matches live idle)

```
2E 28 04 <spd lo> <spd hi> <rpm lo> <rpm hi> <cksum>   live: 2E 28 04 00 00 B2 02 1F
```

Both little-endian: `U_CUR_SPEED` (1031) and `U_ENGINE_SPEED` (1032). This was
listed here as "likely a distance". The byte that climbed
`0x69 → 0x7B → 0x82 → 0x8C` during a reverse hold is the RPM low byte
(617 → 652 RPM).

## Reverse-related · **candidates**

These appear or grow **only** while `U_BACKCAR = 1`. Layouts not yet confirmed.

The rear parking sensors are frame `2E 22` (P0–P3). The vendor parser maps them
onto MAIN `U_RADAR_RL`…`_RR`.

### `2E 5A` — gains a 4-byte block in reverse

Outside reverse the frame ends after `…B3 40`. In reverse it carries four more
bytes whose sum is constant at 360. The last of them is the checksum, which is
why the sum is constant. This was read before frames were reassembled from
chunks. On a later idle capture every `2E 5A` has `len = 09`:

```
… B3 40  08 80 01 DF        08+80+01+DF = 360
… B3 40  09 80 01 DE
… B3 40  0A 80 01 DD
… B3 40  0B 80 01 DC
```

### `2E 40`, `2E 52`

`2E40` appears only in reverse. For variant 41 it is a multiplexed settings
frame (P0 = sub-id). `2E52` "lengthening" predates chunk reassembly. Every
reassembled idle `2E52` has `len = 0x17`.

## Activity summary

Distinct payloads per message id, idle baseline vs. driver actions. A message
that is frozen at rest and varied during an action is a candidate for that
signal.

| id | idle | steering sweep | vehicle actions |
|---|---|---|---|
| `2E29` | 1 | **67** | 4 |
| `2E28` | 1 | 18 | **16** (reverse only) |
| `2E52` | 23 | 138 | 60 |
| `2E5A` | 6 | 14 | **45** (reverse only) |
| `2E4D` | 6 | 5 | 12 |
| `2E30` | 2 | 2 | 4 |
| `2E14` `2E17` `2E21`–`2E27` `2E4E` `2E4F` `2E51` `2E53`–`2E59` | 1 | 1 | 1–4 |

At idle with no driver input the bus is **almost entirely frozen** — most ids
emit a single unchanging payload. That makes correlation a set difference
rather than a statistical exercise.

## Method

1. **Capture an idle baseline.** Engine running, nobody touching anything.
2. **Capture with sustained states.** Hold each position ~10s with clean pauses
   between. Holds beat sweeps — three stable plateaus make the correlating byte
   obvious where continuous motion smears it.
3. **Diff distinct payloads per message id.** Frozen at rest, varied during the
   action = candidate.
4. **Search byte order.** Try big- and little-endian, signed and unsigned. Plot
   the value over time and look for the shape you drove.

## Open questions

- ~~Progressive-prefix frames~~, ~~arrays not starting with `0x2E`~~:
  **settled** — they are chunks of the box stream, cut at MCU message
  boundaries. See [frame format](#frame-format).
- **Only 2 of 8 radar sensors** reported (`U_RADAR_FMR`, `U_RADAR_FR`, both
  `10`). The rear sensors come from `2E22`. A reverse capture decoded with the
  vendor's layout should settle the rest.
- **Road speed** — it is `2E28` bytes 0–1, but `U_CUR_SPEED` never fired
  stationary. A driving capture against the head unit's own GPS velocity
  should confirm the units.
