# Changelog

All notable changes to this project are documented here. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

When releasing, rename `[Unreleased]` to the new version and date, then push the matching tag -
the release workflow uses that section as the GitHub release notes.

## [Unreleased]

### Added
- Native Windows ARM64 (`.msi`) installer build for Snapdragon and other ARM64 Windows devices.

## [1.2.0] - 2026-12-29

Based on measurements from a real G95NC (firmware 1009.2, Windows, macOS & Linux); details in
[docs/PROTOCOL.md](docs/PROTOCOL.md).

### Added
- [docs/PROTOCOL.md](docs/PROTOCOL.md): how the G95NC's DDC/CI control works, as measured -
  state bits, what each command does in each state, how to get from any state to any layout,
  timing, pane inputs, and what's still unknown.
- Opening the app again while it's running (e.g. from the desktop shortcut while it sits in the
  tray) brings up the dashboard instead of an "Already running" message. A login autostart stays
  in the background. If an older version is the one running, the old message still appears.
- Settings: "Close to system tray" ("Close to menu bar" on macOS). On by default, as before; turned
  off, closing the dashboard quits the app (once a change or safety countdown in progress is over).

### Fixed
- Turning PBP/PiP on from Off did nothing. While Off, the monitor treats a layout write as "remember
  this layout" without turning on. The app now writes the layout, then `0x01` to turn on straight
  into it (one mode switch).
- Switching out of PiP to another layout silently did nothing: the monitor ignores layout writes in
  PiP. The app now sends `0x02` to switch PiP back to the last PBP layout, then writes the chosen
  layout if it's a different one (using readback confirmation on Windows, and gentle stage
  confirmation with retry on macOS and Linux).
- macOS: switching layouts changes the G95NC's EDID product ID and caused BetterDisplay to assign a
  new `tagID`, leaving subsequent reads/writes targeting the stale `tagID` until restart. The app
  now clears its cached `tagID` after layout writes and refreshes it automatically on stale-tag
  failures.
- Windows: a layout change could leave the app stuck loading. Writes Windows rejects while it
  re-enumerates the displays are retried, a layout or turn-on the monitor missed is resent, the
  app never turns on into the old layout if the new one wasn't taken, and every wait has a
  real-time limit so slow reads can't stall it. If it can't read the monitor's current layout, it
  says so instead of guessing a route.
- Windows: after a layout change, the app waits for the monitor to answer a full status read
  before setting any inputs or audio, and leaves them alone (with a message) if it never does. After
  PiP -> Large-1 / Small-2 the monitor confirmed the layout while everything else, including its
  own menu, stayed unresponsive for a while.
- The layout readback (E2) was matched against a handful of whole values. It's actually bit
  fields (on/off, layout number, PiP size/position), so most layouts showed as the wrong one or
  as "Off", and after changing the PiP size or position every layout showed as "Off". Status, the
  "Active" badge, Save Current as Preset and the safety revert now decode it properly, and Off shows
  which layout the monitor will turn on into.
- Windows: after a layout change (which changes the monitor's resolution) the app's contents could
  be cut off until the window was resized by hand. The app now re-lays out its windows when their
  display changes and after each layout change it sees.
- Error messages after a failed action stay until closed (they disappeared after 6s), and they
  and the debug panel's raw VCP values can be selected and copied (the debug panel has a Copy
  button).
- 3-way PBP status detection failed to connect or omitted panes: decode the verified 16-bit packed
  `0xE3` format (`bit 15 = 1`, three 5-bit `SourceCode.e3Code` fields left-to-right) so all three
  panes are reported and confirmed properly.
- Windows: the app could pick a monitor that isn't the G95NC (it fell back to the first monitor).
  It now only uses a Samsung monitor that answers with a PBP status, preferring the connection
  that answers most reliably when the G95NC is connected by two cables.
- Windows: "G95NC not found" whenever PIP/PBP was off and the G95NC was connected by two cables.
  Windows then lists both connections on one display, and the array the app passed to
  `GetPhysicalMonitorsFromHMONITOR` wasn't one contiguous block of memory, which JNA rejects once
  it holds two or more monitors. The not-found message also no longer asks whether DDC/CI is
  enabled in the monitor's menu; the G95NC has no such setting.
- Windows: DXVA2 I2C calls are now serialized with a 50 ms minimum gap and retry transient read
  errors (e.g. `0xC0262585`) on the same handle before rediscovering monitors; failed discovery now
  surfaces the Win32 error code and likely cause (such as `0xC0262589` on DP 2.1 or Intel iGPU
  native HDMI ports, and `0xC0262582` on I2C transmit failures); uncaught exceptions are logged to
  `~/.config/g95nc-controller/crash.log` and shown in an error dialog instead of jpackage's generic
  "Failed to launch JVM" message.

### Changed
- Layout list now matches the monitor's own menu, in its order and wording, grouped 2-way / 3-way
  with each layout's pane widths and aspect ratios (e.g. 21:9 + 11:9) on hover: 50/50,
  Large-1 / Small-2, Small-1 / Large-2, Equal split 1-2-3, Large-1 / Small-2-3,
  Large-2 / Small-1-3, Large-3 / Small-1-2, PiP. Removed "large-left / small-right" (`0x02`,
  which only leaves PiP) and "last split" (`0x01` isn't a layout); the
  old "21:9 left pane" is Large-1 / Small-2. Existing presets keep working under the new names.
- Panes are labelled 1-2-3 from left to right (Main / Sub in PiP), as on the monitor.
- Windows: layout and pane-source changes now wait for the monitor to confirm them instead of fixed
  4-second delays, so presets apply faster, and a switch that doesn't happen is reported ("The
  monitor didn't switch to ..."). Linux/macOS timing is unchanged until it's tested on real hardware.
- When the monitor can't be reached, the dashboard suggests recovering a black screen
  (Win + Ctrl + Shift + B on Windows, or a monitor power-cycle).
- Debug panel: shows the decoded E2 value and reads every vendor code a real G95NC answers.

## [1.1.1] - 2026-11-16

### Fixed
- Packaged app crash at launch (`ClassNotFoundException: java.net.http.HttpClient`) by using
  `HttpURLConnection` (`java.base`) in `UpdateChecker` instead of the unbundled `java.net.http`
  module.

## [1.1.0] - 2026-11-16

> **Note:** Packaged `1.1.0` builds crash at launch (`java.net.http` missing from the bundled
> runtime) — use [1.1.1] instead.

### Added
- Preset editor dialog: create presets from scratch (layout, per-pane inputs, audio source)
  and edit all fields of existing presets, alongside "Save Current as Preset".
- Firmware `1009.2` requirement notice: one-time first-launch dialog, connection-failure hint,
  and README documentation.
- Update checker against GitHub Releases: automatic check at launch with a dismissible
  dashboard banner, a "Check for updates at launch" setting, and a manual "Check for Updates"
  button in the About dialog.

### Changed
- Monochrome split-screen system tray / menu bar icon adapting to OS light and dark themes
  across macOS, Linux, and Windows (keeping the full-color app/Dock icon).

## [1.0.0] - 2026-10-11

First public release.

### Added
- Control the Samsung Odyssey G95NC's PBP/PIP layouts, input sources and audio source over DDC/CI,
  from a dashboard window or straight from the system tray / menu bar.
- Presets: save, apply, rename, reorder and delete layout + source combinations.
- Safe Mode: changes auto-revert after a countdown unless confirmed.
- Light, dark and follow-system themes.
- Lives in the tray / menu bar: on macOS it has no Dock icon, and on Linux it keeps running in the
  tray when the dashboard is closed.
- Start at login, quietly in the tray / menu bar: a Settings option on macOS, and an option of the
  Linux portable build's `install.sh`.
- Installers for macOS (Apple Silicon and Intel `.dmg`), Windows (`.msi`, untested) and Linux
  (`.deb`, `.rpm`), plus a portable Linux `.tar.gz` for immutable distros (Bazzite, Silverblue,
  SteamOS...) whose `install.sh` adds a start menu entry and supports `--update` and `--uninstall`.

[Unreleased]: https://github.com/ema987/g95nc-ddc-app/compare/v1.2.0...HEAD
[1.2.0]: https://github.com/ema987/g95nc-ddc-app/compare/v1.1.1...v1.2.0
[1.1.1]: https://github.com/ema987/g95nc-ddc-app/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/ema987/g95nc-ddc-app/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/ema987/g95nc-ddc-app/releases/tag/v1.0.0
