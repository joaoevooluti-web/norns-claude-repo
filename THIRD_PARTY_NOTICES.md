# Third-party notices

## SuperCollider

The native server and UGen plugin binaries in this project are built from or supplied for the SuperCollider 3.14.1 code line. SuperCollider is distributed under the GNU General Public License, version 2 or (at your option) any later version. See the upstream `COPYING` file and https://github.com/supercollider/supercollider for the complete license and corresponding source.

The file `tools/scsynth/SC_ExternalDriver.cpp` is an Android host-pumped backend based on the design published by scsynth-rs (https://github.com/mitchmindtree/scsynth-rs), adapted for the SuperCollider 3.14.1 driver API. Preserve the upstream license notices when redistributing modified sources and binaries.

The 23 `.so` plugin assets were provided in the user-supplied `scsynth-android-arm64-probe.zip`; their binary metadata was checked for ARM64 Android ABI and SuperCollider plugin entry points. They should be rebuilt from the matching upstream source with `tools/build-scsynth-android.sh` before release distribution.

## Android NDK / AAudio

The app uses Android NDK AAudio APIs supplied by the Android platform. No Oboe library is vendored in this revision.


## Mutable Instruments mi-UGens (MiRings / MiClouds)

The Stratum native engine uses the SuperCollider UGens from `v7b1/mi-UGens`, pinned to commit `10f6824f68ad63475f67dfe3fe5016e2d2634f84`. The UGen wrapper sources declare GPL version 3 or later; the embedded Mutable Instruments DSP components retain their upstream MIT notices. The Android build applies the reproducible lifecycle/allocation patch in `tools/patch-mi-ugens-android.py` and compiles only `MiRings.so` and `MiClouds.so` from source. Corresponding source is available from the pinned upstream revision together with the project patch and build script.

The SuperCollider class definitions used by CI to compile `NornsStratum.scsyndef` are preserved in `tools/mi-ugens-classes/`. They are derived from the same pinned mi-UGens revision.

## Stratum compatibility fixtures

CI fetches the upstream Stratum Lua script and `Engine_Stratum.sc` from `mrmattallison/stratum` at commit `8c7ca83e0b4ff8f3b20f170a68d7b782cf98ba74` for syntax and command-contract tests. The upstream repository does not include a license file; these fixtures are fetched into the CI workspace only and are not bundled in the APK. Users must obtain and import the script under its upstream terms.

## monome/norns Lua libraries (GPL-3.0)

`app/src/main/assets/lua/lib/` bundles unmodified copies (byte for byte) of the following libraries from `lua/lib/` of monome norns, https://github.com/monome/norns, at commit `227aa0442181e3eab3fc189ee6b5342648ce7300`: `ui`, `musicutil`, `lfo`, `voice`, `beatclock`, `lattice`, `sequins`, `pattern_time`, `filters`, `graph` and `envgraph`. Each file keeps its upstream header and author notes (`graph` and `envgraph` are by Mark Eats). The repository is licensed under the GNU General Public License version 3; the full text is in `tools/engine-lab/sources/norns/LICENSE.txt`. The corresponding source is that upstream revision. Builds that include these files must be redistributed in compliance with GPL-3.0 (license notice and corresponding source). The other files in that folder (`util`, `controlspec`, `paramset`, `formatters`, `tabutil`, `fileselect`, `cjson` and the `nornsmobile_*` modules) are this project's own implementations of the norns APIs.

From the same commit, also unmodified: `er`, `filtergraph`, `intonation`, `listselect`, `reflection`, `textentry_kbd`, `timeline` and `container/*`. `textentry` has one marked change (a local `utf8.char` fallback, because LuaJ has no `utf8`). `tab.save`/`tab.load` in `tabutil.lua` follow the upstream file format.

## Passersby compatibility fixtures

CI fetches the upstream Passersby script (`passersby.lua` and `lib/passersby_engine.lua`) from `markwheeler/passersby` at commit `0869e1473774c0acbcdcac5920bd362145e07a8d` (GPL-3.0, the same revision as the Engine Lab source below) and runs it in the unit tests on top of the app's Lua runtime. These files are fetched into the CI workspace only and are not bundled in the APK; users import the script from upstream under its own terms.

## Engine Lab engines (norns community engines)

`tools/engine-lab/sources/` holds unmodified copies of third-party SuperCollider engine sources, each with its upstream license file and a `SOURCE.txt` that pins the upstream commit (for `norns/` only the two files the project derives from: `LICENSE.txt` and `Engine_PolySub.sc`). CI (Engine Lab) uses them to compile SynthDefs and to record the OSC traffic the original engines produce. Glut and awake-rings (KarplusRings), whose repositories carry no license, are fetched in CI at a pinned commit and are not stored in this repository.

### MollyThePoly (GPL-3.0)

`app/src/main/assets/scsynth/synthdefs/MollyThePoly.scsyndef` (the SynthDefs of `Engine_MollyThePoly.sc` compiled by sclang and renamed with the `molly_` prefix by `tools/engine-lab/export_synthdefs.py`) and `app/src/main/assets/lua/lib/nornsmobile_engines/molly.lua` (a Lua port of the engine's control logic) are derived from MollyThePoly by Mark Eats, https://github.com/markwheeler/molly_the_poly at commit `76cd4dc86f043546e3525c58e09eba688696172c`, licensed under the GNU General Public License version 3. The full text is in `tools/engine-lab/sources/molly-the-poly/LICENSE.md`. The corresponding source is that upstream revision together with the files above and the tools in `tools/engine-lab/`. Builds that include these files must be redistributed in compliance with GPL-3.0 (license notice and corresponding source).

### PolySub (GPL-3.0)

`app/src/main/assets/scsynth/synthdefs/PolySub.scsyndef` (the SynthDef of `Engine_PolySub.sc` compiled by sclang and renamed with the `polysub_` prefix by `tools/engine-lab/export_synthdefs.py`) and `app/src/main/assets/lua/lib/nornsmobile_engines/polysub.lua` (a Lua port of the engine's control logic) are derived from the PolySub engine of monome norns, https://github.com/monome/norns, `sc/engines/Engine_PolySub.sc` at commit `227aa0442181e3eab3fc189ee6b5342648ce7300` (the file names no individual author). The repository's license is the GNU General Public License version 3; the full text is in `tools/engine-lab/sources/norns/LICENSE.txt` and an unmodified copy of the engine source is in `tools/engine-lab/sources/norns/Engine_PolySub.sc`. The corresponding source is that upstream revision together with the files above and the tools in `tools/engine-lab/`. Builds that include these files must be redistributed in compliance with GPL-3.0 (license notice and corresponding source).

### Passersby (GPL-3.0)

`app/src/main/assets/scsynth/synthdefs/Passersby.scsyndef` (the three SynthDefs of `Engine_Passersby.sc` compiled by sclang and renamed with the `passersby_` prefix by `tools/engine-lab/export_synthdefs.py`) and `app/src/main/assets/lua/lib/nornsmobile_engines/passersby.lua` (a Lua port of the engine's control logic) are derived from Passersby v1.2.0 by Mark Eats, https://github.com/markwheeler/passersby at commit `0869e1473774c0acbcdcac5920bd362145e07a8d`, licensed under the GNU General Public License version 3. The full text is in `tools/engine-lab/sources/passersby/LICENSE.md`. The SynthDefs are compiled from that source with one change, kept in `tools/engine-lab/patches/Engine_Passersby.sed`: the `SendReply.kr` call of the `\lfos` SynthDef (modulation values for the script's UI polls) is removed. The corresponding source is that upstream revision together with the patch, the files above and the tools in `tools/engine-lab/`. Builds that include these files must be redistributed in compliance with GPL-3.0 (license notice and corresponding source).

### Sawed (MIT)

`app/src/main/assets/scsynth/synthdefs/Sawed.scsyndef` and `app/src/main/assets/lua/lib/nornsmobile_engines/sawed.lua` are derived from `Engine_Sawed.sc` of melocoi's `_awed` script at commit `5ad85d90cca4422c25c1449b0a1692d9a8a09ecd`. License (MIT) and source are in `tools/engine-lab/sources/awed/`.

### Pixelbangs (MIT; thebangs is public domain)

`app/src/main/assets/scsynth/synthdefs/Pixelbangs.scsyndef`, `app/src/main/assets/lua/lib/nornsmobile_engines/pixelbangs.lua` and `tools/engine-lab/ports/pixelbangs/` are derived from the Pixelbangs engine of distropolis/pixels at commit `eb211ede0ee531c216ca5ded9ab62b7aa03d26ec` (MIT, Copyright (c) 2020 Arman Bohn; full text in `tools/engine-lab/sources/pixels/LICENSE`), itself derived from catfact's `thebangs` (Unlicense; `tools/engine-lab/sources/thebangs/LICENSE`).

### TimeRhythm (no upstream license)

`app/src/main/assets/scsynth/synthdefs/TimeRhythm.scsyndef`, `app/src/main/assets/lua/lib/nornsmobile_engines/timerhythm.lua` and `tools/engine-lab/ports/timerhythm/` reimplement `Engine_TimeRhythm.sc` of emanuelep/time-rhythm at commit `7e60c4efd0c9522484f7cdcb0b244f05f6ad101a` (two lagged pulse oscillators). That repository has no license file, so no redistribution permission has been granted: ask the author or remove these files before distributing builds beyond personal testing.
