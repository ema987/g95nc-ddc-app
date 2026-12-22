# Protocol & Hardware Investigations

This document collects real-hardware findings, unresolved DDC/CI protocol questions, and
deliberately-deferred fixes for the [G95NC DDC/CI Controller App](README.md). Nothing here should
block ordinary use of the app - each entry explains why it hasn't just been "fixed" outright, and
what real-hardware data would be needed to do so safely rather than by guessing. The app's own
Settings has a debug mode (see the README) that can help gather that data.

## How the monitor works

The measured protocol (E2 state bits and write codes, what each write does in each state, E3
formats, timing, identifying the monitor on Windows, black screens on mode switches) is written up
in [docs/PROTOCOL.md](docs/PROTOCOL.md). This file keeps the open questions and the app-specific
history.

## HDMI 3 input switching is confirmed working

The [g95nc-ddc protocol notes](https://github.com/mwd102/g95nc-ddc/blob/main/docs/protocol.md)
flag `SourceCode.HDMI3`'s MCCS code (`0x60 = 0x32`) as unconfirmed - live testing against the real
monitor (2026-09-06) confirmed it switches correctly, so this app's own code treats it as a
normal, confirmed input rather than a tentative one. (The protocol repo itself is left as-is; this
just documents that our usage of it is verified.)

## 3-way PBP `E3` readback format (resolved)

Previously, `DdcStatusReader.readStatus()` decoded VCP `0xE3` as two 8-bit values (`PANE_1`/`PANE_2`),
which worked for 2-way PBP and PiP but broke in 3-way PBP (`PBP_3_*`) because the monitor returns a
packed 16-bit value that does not match two 8-bit `SourceCode.e3Code` bytes.

**Confirmed 3-way format (firmware `1009.2`, verified live 2026-12-22):**
- Bit 15 (`0x8000`): `1` (3-way marker)
- Bits 14..10 (`(e3 shr 10) and 0x1F`): `PaneChannel.PANE_1` (Left) `SourceCode.e3Code`
- Bits 9..5 (`(e3 shr 5) and 0x1F`): `PaneChannel.PANE_2` (Middle) `SourceCode.e3Code`
- Bits 4..0 (`e3 and 0x1F`): `PaneChannel.PANE_3` (Right) `SourceCode.e3Code`

Observed real-hardware captures confirming the encoding:
- `0xC022` (`1 | 10000 | 00001 | 00010`) — Linux/`ddcutil`, `E2 = 0x3907`: DP / HDMI 2 / HDMI 3
- `0xC020` (`1 | 10000 | 00001 | 00000`) — Linux/`ddcutil`, after `setvcp E3 0x0200`: DP / HDMI 2 / HDMI 1
- `0x8602` (`1 | 00001 | 10000 | 00010`) — Windows/DXVA2 (reported in PR #11): HDMI 2 / DP / HDMI 3

Note for `ddcutil` on Linux: `ddcutil setvcp E3 <value>` reports `DDCRC_VERIFY` unless `--noverify`
is passed, because the monitor returns the packed status rather than echoing the write payload.

**Fix applied:** `DdcStatusReader.decodeE2()` / `layoutFromE2()` decodes E2 as bit fields (mapping
`0x3907` to `Layout.PBP_3_EQUAL`), and `DdcStatusReader.panesFromE3()` decodes all three 5-bit pane
fields for `LayoutGroup.THREE_WAY` (keeping the 2-byte decode for 2-way/PiP). Regression tests
covering these captures, all source-code combinations, invalid/non-3-way echoes, and
`Preset.matchesStatus()` are in `DdcStatusReaderTest.kt`.

## The app can show "Off/Single Source" when the monitor never actually left PBP

Observed live (2026-09-06), on macOS/`betterdisplaycli`: on at least one occurrence, the app's
displayed status flipped to Off/Single Source ("No signal") shortly after an audio-pane switch,
but the physical monitor **stayed in PBP the entire time** (confirmed directly by the user watching
the real screen) - this was a false status read, not a real mode change. The most likely mechanism:
this file already documents that "the DDC bus can echo stale/busy values (`0x00`/`0x3900`) for a
while after a source or layout switch" - the audio write-verify-retry loop below (up to 3 write+
read cycles) adds real extra traffic right before the next status check, plausibly leaving the bus
in exactly that echoing state for long enough to satisfy the old confirmation count
(`zeroConfirmations`) with *stale* readings, not a genuine settled one.

**Mitigation applied**: `BetterDisplayCliController.getStatus()` raised `zeroConfirmations` from 3
to 5 (and `maxAttempts` 15 → 20 to give the extra confirmations room) - requiring more consecutive
matching reads before trusting a "Single Source" result makes a transient noisy burst far less
likely to be mistaken for a real one. Not yet re-verified live given how much back-and-forth this
already took in one session; if "Off/Single Source" still shows up spuriously, this number may need
to go even higher, or the audio retry loop's write traffic may need to be reduced instead.

**This casts some doubt on the earlier-documented "monitor drops PBP, `50/50` write doesn't
recover it" finding below** - it's now unclear whether every one of those occurrences was a real
hardware mode change or partly this same false-read phenomenon. At least one observed occurrence
*was* accompanied by the physical display actually losing signal and macOS locking the session as a
result, which a misread status alone can't explain - so a real mode-drop mechanism likely still
exists separately. Both are left documented until there's enough real-hardware data to tell them
apart reliably.

### Original finding: the monitor can drop out of PBP entirely, and won't necessarily accept the "50/50" write back

**Explained (2026-11-30).** Writing `0x03` (50/50) while the monitor is in single source doesn't
fail randomly: while off, any layout write only changes the remembered layout, and `0x01` is what
turns PBP on (see [docs/PROTOCOL.md](docs/PROTOCOL.md)). That's why `PBP_2_LAST` (`0x01`) "worked" and `0x03`
didn't. `LayoutWriter` now writes the layout and then `0x01`.

Still unexplained: what causes a genuine, unplanned drop to single source. The observed
occurrences happened during heavy unrelated disk I/O; the black screens on mode switches described
in [docs/PROTOCOL.md](docs/PROTOCOL.md) may be related.

## The DDC/CI channel itself can degrade under sustained heavy use, independent of any app code

Observed live (2026-09-06), after a very long session of DDC traffic (many hundreds of read/write
commands over several hours of testing): the audio source still would not reliably switch even with
the settle-confirmed write-verify-retry logic above. Diagnosed by querying `betterdisplaycli`
directly from a terminal, bypassing the app entirely:

```
betterdisplaycli get --tagID=7 --feature=ddcAlt --vcp=0xE2   # 14593 (0x3901, plausible)
betterdisplaycli get --tagID=7 --feature=ddcAlt --vcp=0xE2   # 0 (same tag, same code, moments later)
betterdisplaycli get --tagID=7 --feature=ddcAlt --vcp=0xE2   # 14593 again
```

The same tag, same VCP code, queried repeatedly with nothing in between, returned different answers
across consecutive calls. That rules out a tag-selection bug (this monitor exposes itself as two
separate macOS display identifiers, tagID 6 and 7, and one theory going in was that the app's
tag-discovery might be locking onto the "wrong" one for a given feature - the instability shows up
even holding the tag and VCP code fixed, so that's not the whole story) - this is the DDC/CI
channel itself failing to return trustworthy answers, independent of anything this app's code does.

Restarting the `BetterDisplay.app` helper (`osascript -e 'tell application "BetterDisplay" to
quit'`, then relaunch) partially, transiently improved things but did not fully resolve the
instability during that testing. Not yet tried: a longer cooldown period with zero DDC traffic at all,
or a physical power-cycle of the monitor.

**Practical implication**: this app - and its `getvcp`/`setvcp`-based recovery via more retries -
cannot fix a degraded DDC/CI channel. If switching still doesn't stick after a reasonable number of
tries, further automated retries are unlikely to help and just add more traffic to an already
struggling channel; a `BetterDisplay.app` restart or monitor power-cycle is the next thing to try,
not more software-side polling.

## Undecoded vendor VCP codes

A full read-only scan of `E0`-`FF` on a real G95NC (2026-11-30) found these answering besides
`E2`/`E3`/`E8`: `E0`, `E1`, `E4`, `E5`, `E6`, `E9`, `EB`, `EC`, `ED`, `EE`, `EF`, `F1`, `F2`, `F5`,
`F7`, `F8`, `F9`, `FA`, `FC`, `FD`, `FE` (some only intermittently). That includes the six seen in
Samsung's own DDC traffic by the upstream tracer (`ED`, `EF`, `F1`, `F8`, `F9`, `FA`). The Settings
debug panel reads all of them. Observations so far:

- `ED`/`EF`/`EE` read `0x00FD` while PBP/PiP is on and `0x0000` while off: likely mirrors of the
  on/off state.
- `FE` read `2` in Large-1 / Small-2 and `1` in 50/50, but not consistently enough to rely on.
- `F2` changed (`0x0000` → `0x0010`) when the PiP position was changed in the monitor's menu, but
  it also changes between sessions on its own.
- PiP size and position show up in E2 (bits 4-6) rather than in a separate code. No code that
  *sets* them is known; finding one safely would mean tracing what Samsung's own software sends,
  not trying writes to unknown codes.

None of these are written by the app. The capabilities string couldn't be read over DXVA2.

## Layout transition timing

Windows: `LayoutWriter` and `PaneSourceWriter` confirm every change from the monitor's readback
(see `MonitorController.confirmsWrites`), so `MonitorActions` no longer uses fixed delays there.
Measured: 1.2-6s per switch (see docs/PROTOCOL.md).

Linux/macOS: unchanged. They still use `MonitorActions.LAYOUT_SETTLE_DELAY_MS` and
`SOURCE_SETTLE_DELAY_MS` (4s each) plus a `LayoutWriter.Fixed` wait for the new Off sequence
(1s after a layout write while off, before `01`). Their transports (`ddcutil`,
`betterdisplaycli`) start a process per read, and macOS's channel is documented above as
degrading under heavy traffic, so readback polling is left until it's tested on real hardware.
