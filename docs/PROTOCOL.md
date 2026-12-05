# How the Samsung Odyssey G95NC's DDC/CI control works

A reference for anyone controlling the G95NC's picture-by-picture (PBP) and picture-in-picture
(PiP) modes over DDC/CI. It covers what the monitor actually does, how to read its state, how to
get from any state to any other, and what is still unknown.

**Where this comes from.** Measured on a real G95NC (firmware `1009.2`) from Windows 11 through
DXVA2 (the API this app uses on Windows), on 2026-11-30, with the monitor's own menu as the
reference for what each value means. It builds on the reverse-engineering in
[mwd102/g95nc-ddc](https://github.com/mwd102/g95nc-ddc) and corrects it where the two disagree
(see [Differences from the earlier notes](#differences-from-the-earlier-notes)). Older firmware
(`1007.0`, `1008.2`) doesn't support these codes at all. Linux (`ddcutil`) and macOS
(`betterdisplaycli`) use the same codes, but their timing hasn't been measured.

Open questions and app-specific history are in [INVESTIGATIONS.md](../INVESTIGATIONS.md).

## The codes

| VCP | What it controls | Read | Write |
|---|---|---|---|
| `E2` | PBP/PiP mode and layout | State: on/off, layout, PiP size/position | Mode commands (below) |
| `E3` | Input shown in each pane | Pane inputs, packed | `(pane << 8) \| input` |
| `E8` | Which pane's audio plays | Pane number | Pane number |
| `60` | Main input when PBP/PiP is off (standard MCCS) | MCCS input code | MCCS input code |

All four are vendor-specific apart from `60`. Values are 16-bit; only the bits described below
mean anything.

## The monitor's state

Think of the monitor as holding three things:

1. **On or off.** "Off" means PBP/PiP is off: the monitor shows a single input full-screen.
2. **A remembered mode and layout.** One of nine: 50/50, Large-1 / Small-2, Small-1 / Large-2, the
   four 3-way layouts, or PiP. It's kept while off, and "on" returns to it.
3. **The last PBP layout.** Separately remembered, so leaving PiP can return to it.

Panes are numbered 1-2-3 from left to right (in PiP: 1 = main picture, 2 = sub picture).

## Reading the state: E2

E2 reads `0x39NN`. The high byte is always `0x39` on this monitor, which also makes it a good way
to recognise the G95NC. The low byte is a set of bit fields:

| Bits | Mask | Meaning |
|---|---|---|
| 0 | `0x01` | 1 = PBP/PiP on, 0 = off |
| 1-3 | `0x0E` | Layout number (table below). Kept while off: it's the layout "on" will return to. |
| 4-6 | `0x70` | PiP size and position. Present in **every** layout, not just PiP. |

| # | Layout | Pane widths (px) | Read when on | Read when off |
|---|---|---|---|---|
| 0 | 50/50 | 3840 + 3840 | `0x3901` | `0x3900` |
| 1 | Large-1 / Small-2 | 5120 + 2560 | `0x3903` | `0x3902` |
| 2 | Small-1 / Large-2 | 2560 + 5120 | `0x3905` | `0x3904` |
| 3 | Equal split 1-2-3 | 2560 × 3 | `0x3907` | `0x3906` |
| 4 | Large-1 / Small-2-3 | 3840 + 1920 + 1920 | `0x3909` | `0x3908` |
| 5 | Large-2 / Small-1-3 | 1920 + 3840 + 1920 | `0x390B` | `0x390A` (expected) |
| 6 | Large-3 / Small-1-2 | 1920 + 1920 + 3840 | `0x390D` | `0x390C` (expected) |
| 7 | PiP | full screen + inset | `0x390F` | `0x390E` |

Every pane is the panel's full 2160 px height.

**Always decode by masking, never by comparing whole values.** Once PiP's size or position has
been changed in the menu, bits 4-6 are set in every layout. For example, after setting PiP to
large and top-right, Large-1 / Small-2 reads `0x3953` instead of `0x3903`, and PiP reads `0x395F`.
Only two values of these bits are known: `0x10` = large, `0x40` = top-right.

`0x0000` was never read on this monitor; other setups have reported it as a stale echo while the
bus is busy, so treat it as "unknown, read again".

## Changing the mode: E2 writes

| Write | Effect |
|---|---|
| `00` | Turn PBP/PiP off (keeps the remembered layout) |
| `01` | Turn on, into the remembered layout (which may be 3-way or PiP). Not a layout itself. |
| `02` | **Leave PiP**: back to the last PBP layout. In PBP it does nothing except make the screen blink. |
| `03` | 50/50 |
| `04` | Large-1 / Small-2 |
| `05` | Small-1 / Large-2 |
| `06` | Equal split 1-2-3 |
| `07` | Large-1 / Small-2-3 |
| `08` | Large-2 / Small-1-3 |
| `09` | Large-3 / Small-1-2 |
| `10` | PiP |

These nine layouts are exactly the ones in the monitor's own menu. E2 reports a maximum of `0x7F`,
but `0A`-`0F` and `11` and up have never been tried.

### What a write does depends on the current state

| Current state | Layout write (`03`-`10`) | `01` | `02` | `00` |
|---|---|---|---|---|
| **On, PBP** | Switches directly | Not tested | Screen blinks only | Turns off |
| **On, PiP** | **Ignored** | No effect | Back to the last PBP layout | Turns off |
| **Off, PBP layout remembered** | Only changes the remembered layout; nothing visible happens (readback follows within ~0.6 s) | Turns on into the remembered layout | Not tested | Already off |
| **Off, PiP remembered** | **Ignored** (also when followed by `01`) | Turns on into PiP | Not tested | Already off |

So:

- A layout write while off doesn't turn anything on. That's the bug this app originally had:
  sending `03` while off appeared to do nothing.
- PiP is a separate mode that layout writes can't leave. Only `02` (or `00`) gets out of it.
- Turning PiP off first and then writing a layout doesn't work: the monitor stays off,
  remembering PiP, until something turns it on again.

### Getting from any state to any layout

Each "switch" below is one visible mode change.

| From | To a PBP layout X | To PiP | To off |
|---|---|---|---|
| On, PBP | write X (1 switch) | `10` (1) | `00` (1) |
| On, PiP | `02`, then X if the last PBP layout isn't X (1-2) | already there | `00` (1) |
| Off, PBP remembered | X, wait for the readback, then `01` (1) | `10`, then `01` (1) | already there |
| Off, PiP remembered | `01`, then `02`, then X if needed (2-3) | `01` (1) | already there |

Wait for E2 to confirm each step before the next write. The last row could probably be shortened
if `02` works while off, which hasn't been tested.

## Timing

| What | Measured |
|---|---|
| A layout write while off showing up in the readback | ~0.6 s |
| A switch while on (e.g. 2-way ↔ 3-way) until E2 reports it | 1.2-2 s |
| Turning on from off (`01`) | 3-6 s |
| Leaving PiP with `02` | ~4 s |

During a switch, reads often fail for a few seconds: Windows re-detects the displays, and the
monitor stops answering DDC/CI. Treat failed reads during a switch as "not yet", not as failure.

**E2 can report the new layout before the monitor has finished.** Leaving PiP for Large-1 / Small-2
once left the newly sized DP pane black for a while. During that time E2 already read the new
layout, but almost every other code failed, and the monitor's own menu didn't respond either. It
recovered by itself. Before writing inputs after a switch, wait until a full status read (E2, E3
and `60`) succeeds.

## Pane inputs: E3

**Writing.** `(pane << 8) | input`, with pane `0`-`2` from left to right and input:

| Input | E3 code | MCCS code for `60` |
|---|---|---|
| HDMI 1 | `00` | `0x11` |
| HDMI 2 | `01` | `0x12` |
| HDMI 3 | `02` | `0x32` |
| DisplayPort | `10` | `0x0F` |

For example, `0x0202` sets pane 3 to HDMI 3. Confirmed for pane 3 in a 3-way layout.

**Reading** depends on the layout:

| Layout | E3 read | Example |
|---|---|---|
| 2-way, PiP, and off | High byte = pane 1, low byte = pane 2 | `0x0110` = pane 1 HDMI 2, pane 2 DP |
| 3-way | Low byte = pane 3; panes 1 and 2 are packed into the high byte in an unknown way | `0x8602` = pane 3 HDMI 3 (with pane 1 HDMI 2, pane 2 DP) |

**While off**, the full-screen input is VCP `60`, using the MCCS codes above.

## Audio: E8

E8 selects which pane's audio plays: the pane number (`0`-`2`), with a reported maximum of `0x02`.
Only the low byte matters. Writes don't always take on the first try, and a read straight after a
write can return the old value, so confirm with two matching reads in a row and resend if needed.
This part comes from the earlier work and the app's existing behaviour; it wasn't re-measured here.

## Finding the monitor (Windows)

- The G95NC appears **once per cable** connected to the PC. Any connection can be used for
  control; they report the same state.
- Its hardware ID **changes with the layout** (seen: `SAM747A`, `SAM747C`, `SAM747E`, `SAM747F`,
  `SAM7478`, `SAM741E`, `SAM73CF`, `SAM73D3`, `SAM73D4`). Match the `SAM` prefix, not a full ID.
- The reliable test is an E2 read in the `0x39xx` family. Never fall back to "the first monitor":
  E2 and E3 are vendor codes, and writing them to another monitor could change something on it.
- One connection once returned a stale E2 (`0x3907` while the screen was in `0x3903`) and failed
  more `60` reads than the other. Reading E2 a few times on each connection and using the one that
  answers most consistently avoids it.
- The monitor's capabilities string couldn't be read over DXVA2.
- **DisplayPort 2.1 doesn't answer DDC/CI** outside PBP/PiP: reads fail with `0xC0262589`
  (`ERROR_GRAPHICS_DDCCI_INVALID_MESSAGE_COMMAND`) and writes are ignored. With the monitor's
  DisplayPort version set to 1.4 it answers, but 7680×2160 then runs at 60 Hz at most (240 Hz
  only at 5120×1440). Measured on an RTX 5070 Ti, matching the RTX 5090 report in
  [#10](https://github.com/ema987/g95nc-ddc-app/issues/10), which also found it stays broken after
  dropping back from 240 Hz until the link is reset.
- **HDMI answers even when it isn't on the Windows desktop**, but DXVA2 only reaches displays that
  are. With DisplayPort as the only desktop display and HDMI also connected, the app talks to the
  HDMI connection through NVIDIA's NVAPI I2C functions (`NvAPI_I2CWrite` / `NvAPI_I2CRead`, DDC
  port, address `0x6E`), framing DDC/CI itself. It reports the same state, and layout, input,
  brightness and lighting writes all work over it. NVAPI on the active DisplayPort 2.1 output
  returned nothing, so a single DisplayPort cable can't be reached this way.
- Two programs talking DDC/CI to the monitor at the same time (e.g. another monitor-control tool
  polling it) garble each other's replies. Replies are checksummed, so they're rejected and retried.

## Other codes that answer

A read-only scan of `E0`-`FF` found these answering besides E2, E3 and E8: `E0`, `E1`, `E4`,
`E5`, `E6`, `E9`, `EB`, `EC`, `ED`, `EE`, `EF`, `F1`, `F2`, `F5`, `F7`, `F8`, `F9`, `FA`, `FC`,
`FD`, `FE` (some only intermittently). `F8`-`FA` are the rear lighting (below); the others'
meanings are unknown. What's been seen:

- `ED`, `EE` and `EF` read `0x00FD` while PBP/PiP is on and `0x0000` while off.
- `F2` changed from `0x0000` to `0x0010` when the PiP position was changed in the menu, but it
  also changes on its own between sessions.
- `FE` read `2` in Large-1 / Small-2 and `1` in 50/50, not consistently.
- Other values in Large-1 / Small-2: `E1`=`0x0001`, `EB`=`0x00A0`, `F1`=`0x0100`,
  `F8`=`0x0001`, `F9`=`0x0003`, `FA`=`0x0026`; `E0`, `E4`, `E5`, `E6`, `E9`, `EC`, `F5`, `F7`, `FC`
  and `FD` read `0x0000`.

None of these should be written without knowing what they do. No code is known that **sets** PiP
size or position; finding one safely would mean tracing what Samsung's own software sends.

## Brightness and Core Lighting

Brightness is the standard MCCS `10`, with a maximum of `50` on this monitor (not `100`).

The rear Core Lighting uses three codes that the capabilities string doesn't list, decoded in
[genedeng-ca's notes](https://gist.github.com/genedeng-ca/5ac2fb01ed7764c4122e1d2eef354414) and
confirmed here (read and write, firmware 1009.2):

| VCP | Meaning | Values |
|---|---|---|
| `F8` | Lighting source | `00` off, `01` manual; `03` = CoreSync, read-only |
| `F9` | Effect (manual) | `00` Aurora, `01` Aurora Rotation, `02` Comet, `03` Static, `04` Rainbow, `05` Breathing |
| `FA` | Colour | `00`-`33`: the menu's 13 × 4 palette, row-major (`row * 13 + column`) |

`F9` and `FA` read `0xFD` when they don't apply (lighting off, an effect without colour, or
CoreSync). While CoreSync is on, all three are read-only; it can only be turned off in the menu.

## Things to know before testing

- **Mode switches can black out the screen**, even from the monitor's own menu with no DDC traffic
  at all. Seen: a display that stayed black until the PC restarted; the bottom half of the screen
  showing colour noise after setting PiP to large, until a monitor power-cycle; and the case above,
  which recovered by itself. On Windows, Win + Ctrl + Shift + B (resets the graphics driver) is
  the first thing to try, then a monitor power-cycle.
- **Keep DDC traffic light.** Long sessions of heavy traffic have been seen to make the channel
  return inconsistent answers (see INVESTIGATIONS.md); polling every ~500 ms during a switch was
  fine.

## Still unknown

- Whether `02` works while off with PiP remembered (it would save a mode switch).
- The format of panes 1 and 2 in E3's high byte in 3-way layouts. Needs readings while changing
  pane 1 or pane 2 one at a time.
- The full meaning of E2 bits 4-6 (PiP size and position), and any code that sets them.
- What E2 values `0A`-`0F` and `11`+ do.
- Timing on Linux (`ddcutil`) and macOS (`betterdisplaycli`).
- The off-state readback for layouts 5 and 6 (`0x390A`, `0x390C` expected but not seen).

## Differences from the earlier notes

Compared with [mwd102/g95nc-ddc's protocol notes](https://github.com/mwd102/g95nc-ddc/blob/main/docs/protocol.md):

| Topic | Earlier notes | Measured |
|---|---|---|
| E2 `01` | "2-way, last split" | Turns on into the remembered layout, which can be 3-way or PiP |
| E2 `02` | "Large-left / small-right" | Leaves PiP; in PBP it only blinks |
| E2 `04` | "21:9 left pane" | Large-1 / Small-2 (5120 px is a 21:9 pane) |
| E2 `05` | "Uneven" | Small-1 / Large-2 |
| E2 `06` | "Square center" | Equal split 1-2-3 |
| E2 readback | A table of whole values | Bit fields: on/off, layout, PiP size/position |
| Turning on from off | Write a layout | Write the layout (only remembered), then `01` |
| E3 read in 3-way | Not decodable | Low byte = pane 3; panes 1-2 still unknown |
| HDMI 3 via `60` (`0x32`) | Unconfirmed | Works (confirmed 2026-09-06) |
