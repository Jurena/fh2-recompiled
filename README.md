<div align="center">

# FH2 Recompiled — AYN Thor Edition

**An AYN Thor–focused fork of [FH2 Recompiled](https://github.com/Gabrick75/fh2-recompiled) by [Gabrick75](https://github.com/Gabrick75) — an unofficial static recompilation of Forza Horizon 2 (Xbox 360) for Android and Linux**

[Upstream (Gabrick75/fh2-recompiled)](https://github.com/Gabrick75/fh2-recompiled) · [Upstream Português](README.pt-BR.md) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [License: GPL-3.0](LICENSE)

[![Upstream Discord](https://img.shields.io/badge/Upstream%20Discord-Join%20the%20server-5865F2?logo=discord&logoColor=white)](https://discord.gg/tpwfAyYy3Q)

</div>

> [!IMPORTANT]
> **Massive credit where it is due!** This fork would **not exist** without the incredible engineering and hard work of **[Gabrick75](https://github.com/Gabrick75)** (creator and maintainer of **[FH2 Recompiled](https://github.com/Gabrick75/fh2-recompiled)**) and every single developer and open-source project they built upon — **Tom Clay** ([ReXGlue SDK](https://github.com/rexglue/rexglue-sdk)), **Ben Vanik and the [Xenia](https://xenia.jp) contributors**, **madelrandel-blip** ([NFSMW Recompiled](https://github.com/madelrandel-blip/NFSMW-Recompiled)), **StevensND** ([nfsmw-nx](https://github.com/StevensND/nfsmw-nx)), **codepdbh** ([nfsmw-android](https://github.com/codepdbh/nfsmw-android) and [NFS-CARBON-360-ANDROID-RECOMP](https://github.com/codepdbh/NFS-CARBON-360-ANDROID-RECOMP)), **hedge-dev** ([XenosRecomp](https://github.com/hedge-dev/XenosRecomp)), **victorgbd** ([NFSMW-Recompiled-Mobile](https://github.com/victorgbd/NFSMW-Recompiled-Mobile)), **arcanite24 and the [Pinyon Shift](https://github.com/arcanite24/pinyon-shift) / [ShiftGlue SDK](https://github.com/arcanite24/shiftglue-sdk) contributors**, **Billy Laws** ([libadrenotools](https://github.com/bylaws/libadrenotools)), and **hy300leosquizz and the [ZeroFG](https://github.com/ZeroFGLabs/ZeroFG) contributors**. See the full [Credits](#credits) section and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

> [!NOTE]
> This repository is a **non-commercial fan fork** for interoperability and preservation research. It is **not** affiliated with, endorsed by, or sponsored by Microsoft, Xbox Game Studios, Playground Games, Turn 10 Studios, AYN, or any other rights holder. **This repository contains no game files, no game code, and no prebuilt shader libraries (`fh2_shaders.nfsp`). The APKs in Releases contain no game data and do nothing without files extracted from your own legally obtained copy of the game.** See [Legal](#legal).

## Table of contents

- [What this AYN Thor fork adds](#what-this-ayn-thor-fork-adds)
- [Overview](#overview)
- [How it works](#how-it-works)
- [Project status](#project-status)
- [Requirements](#requirements)
- [Building from source](#building-from-source)
- [Running on Android](#running-on-android)
- [Repository layout](#repository-layout)
- [Contributing](#contributing)
- [Credits](#credits)
- [Legal](#legal)
- [License](#license)

## What this AYN Thor fork adds

This fork is built on top of **[Gabrick75/fh2-recompiled](https://github.com/Gabrick75/fh2-recompiled) `v0.4.5.1`** (`ff06249`) with quality-of-life, dual-screen, frame-generation, and Adreno 7xx / AYN Thor Pro improvements:

- **Dedicated AYN Thor secondary OLED companion screen (`SecondScreenPresentation`)**: Pure `#000000` AMOLED dashboard on the bottom 1080×1240 display with live FPS/telemetry, a 120-frame frametime sparkline (`FrametimeGraphView`), and a D-pad/touch-friendly quick menu (`InGameMenuOverlay`), keeping the top 1920×1080 gameplay screen completely unobstructed.
- **Unified in-game Quick Menu & overlay modes**: Toggle between `Off`, `FPS`, `Graph` (120-frame sparkline with 30/60 FPS reference lines), and full `Perf` overlays from either the second screen or the top-screen Back overlay.
- **ZeroFG 1.3 (ReallyZero) multi-frame generation**: Integrated as the default Vulkan 1.3 frame generation backend (`2x` / `3x` / `4x` multiplier selectable in the launcher), with automatic clean fallback to FH2's legacy frame generation engine if unavailable or set to `legacy`.
- **Isolated `:game` process**: Runs `GameActivity` in its own `:game` process so exiting cleanly releases 100% of RAM, Vulkan state, and guest threads while passing quick-menu changes back to the launcher.
- **Side-by-side install & safe one-way migration**: Uses its own package ID (`com.forzahorizon2.android.thor`) and app label (`FH2 Recompiled (Thor Edition)`) so it can live alongside upstream `com.forzahorizon2.android`. Includes a non-destructive importer (`LegacyImporter`) to copy saves/settings from the upstream app without deleting source files.
- **Flexible in-place storage & ROM discovery**: Pick an extracted folder, console folder, or SD-card ROMs root (`GameFolderDiscovery`) with zero copying, explicit `fh2_shaders.nfsp` path override, custom save/cache/log locations (`AppPaths`), and safe background storage migration (`AppStorageMover`).
- **Performance & Adreno 7xx / Turnip improvements**:
  - ADPF slip boost in `android_rendimiento.cpp` so clocks don't drop during GPU-bound races, plus quieter OS thread-affinity reset logging.
  - Refresh-rate hints on Android 11+ / Game State hints on Android 13+ so 30/60 Hz cadence stays steady on 120 Hz panels.
  - Automatic Adreno 7xx / Turnip recommendation notes and dynamic pipeline state toggle (`vkCmdSet*`, auto-enabled on Adreno 7xx / Turnip to reduce unique pipelines and draw CPU overhead).
  - Automatic Vulkan pipeline/shader cache clearing when switching GPU drivers.
  - ReXGlue SDK v0.15.0 graphics fast-path backports (PR #757 `shared_memory` valid-page fast path, PR #762 `TextureCache` targeted recheck + stack arrays, PR #763 bulk `WriteRegistersFromMem` while keeping `RB_SURFACE_INFO` per-register for FH2's MSAA cap).
  - Native renderer fixes: skip dead `IM_LOAD` version tracking in FH2, per-texture exclusion on C3 hash sampling miss instead of disabling sampling globally, and per-draw bounds check on C6 zero-base vertex optimization (including cached buffers).

## Overview

FH2 Recompiled translates the PowerPC code of the Xbox 360 executable of Forza Horizon 2 into C++ ahead of time
and compiles it into a native program for ARM64 Android phones and x86-64 Linux. It is built on the
[ReXGlue SDK](https://github.com/rexglue/rexglue-sdk), which provides the Xbox 360 kernel, the runtime and the
emulation of the console's Xenos GPU on Vulkan. An experimental native renderer, which draws the game's GPU
commands straight in Vulkan with translated shaders, is also available.

The Android application includes a launcher with graphics and performance settings, the game read straight from
its disc image (.iso), custom Vulkan drivers, an achievements page, touch controls with an editor, gamepad support
and an in-game performance overlay.

## How it works

| Part | How it runs |
|---|---|
| Game code (CPU) | Recompiled ahead of time: the PowerPC instructions of `default.xex` become C++, built into a native library. There is no interpreter or JIT for the game code. |
| Xbox 360 kernel and system libraries | Reimplemented by the ReXGlue SDK (derived from the Xenia project). |
| GPU (Xenos), emulated | The default. The GPU command stream is interpreted, the EDRAM is reproduced with Vulkan render targets and the shaders are translated to SPIR-V while the game runs. |
| GPU, native (experimental) | Adapted from [nfsmw-nx](https://github.com/StevensND/nfsmw-nx): reads the same command stream and draws it straight in Vulkan with shaders translated ahead of time (XenosRecomp) into a library, `fh2_shaders.nfsp`, built from your own game files. Much faster, with some image errors left. |
| Audio, input, video | ReXGlue SDK, SDL3 and FFmpeg. |

When you build from source, the code generated from the game is produced on your own machine from your own copy
of the game; it is excluded from this repository by `.gitignore`.

## Project status

Work in progress. The game boots, plays its menus and races, but it is far from the original console's frame
rate on phones.

What this project adds on top of the SDK:

- An Android launcher: emulated or native renderer, render resolution in percent, MSAA/FXAA, anisotropic
  filtering, shadow quality (native), world detail (grass, objects, reflections, shadow distance and crowd from
  0.25x to 4x of the Xbox 360's, all but objects also off; grass, and shadows and crowd off, with the native
  renderer), FPS limit (30 to unlimited), frame generation (a frame between every two the game makes, 30 to 60
  on the screen), present mode, thread pinning, game and app language, an overlay with frame rate, GPU, CPU and RAM use, save import/export and backups.
- A keyboard and a mouse as a controller, found on their own like a gamepad: the game reads them as an Xbox 360
  pad, with a racing layout, the mouse turning the camera and every key rebindable in game.
- The game played straight from its disc image (.iso): no extraction needed.
- Custom Vulkan drivers (Turnip, Qualcomm packages) loaded through libadrenotools, with a Vulkan test before use.
- An achievements page that lists the game's achievements, unlocked ones in color with their date, and a small
  unlock notification in game.
- The native renderer for FH2: grass and foliage, particles, the headlights at night and the sun's shadow cascades.
- Performance work on the emulated GPU path: the predicated tiling of the scene played in a single pass, render
  resolution below 1x, an MSAA cap, a futex wait for the command ring, thread affinity, adaptive vblank.
- Fixes: real memory barriers in the code generator on ARM, a busy-waiting SDL event loop on Android, pipeline
  cache reuse on Android.
- Measurement tools: GPU timestamps per kind of work, per-frame logs of resolves and texture loads, a
  sampling profiler and scripted test runs.

Known issues:

- Low frame rate on phones, limited by the GPU emulation (command processing on fast phones, resolves and
  texture reloads on slower ones).
- Cars collide with the world and with each other, but collision is not perfect yet: on Android the car still
  passes through some objects now and then; under investigation.
- In the paint shop, the car picture on the Designs card is stretched.
- The native renderer still has image errors in some places; the emulated renderer is the faithful one.
- Some menu options are not implemented yet (they are marked as such in the launcher).

## Requirements

**To play on Android**

- Android 8.0 or later, ARM64 processor.
- A GPU with Vulkan 1.1 or later.
- 4 GB of RAM or more (6 GB or more recommended).
- About 8 GB of free storage for the game files.
- Your own copy of **Forza Horizon 2 for Xbox 360**, USA edition (Title ID `4D530AA4`), dumped from your own
  disc.

**To build**

- Linux x86-64 (the build was developed on Ubuntu/Pop!_OS), Clang 20, CMake 3.25 or later, Ninja, Python 3.8 or
  later, Git.
- For Android: Java 17 or later, the Android SDK with NDK 28.2.13676358 and CMake 3.30.5.
- About 20 GB of free disk space and 12 GB of RAM or more (the generated code is large).

## Building from source

1. **Fetch the third-party sources** of the SDK (they are not stored in this repository):

   ```sh
   python3 tools/fetch_thirdparty.py
   ```

2. **Extract your own disc image** into `assets/game_root` (the folder is ignored by Git):

   ```sh
   python3 tools/fase1_extraer.py /path/to/your/ForzaHorizon2.iso -o assets/game_root
   ```

3. **Build for Linux.** The first build runs the code generator on `assets/game_root/default.xex` and writes the
   C++ into `app/generated` (ignored by Git); it takes a while.

   ```sh
   cmake -S app -B app/out/linux -G Ninja -DCMAKE_BUILD_TYPE=Release \
         -DCMAKE_C_COMPILER=clang-20 -DCMAKE_CXX_COMPILER=clang++-20 -DREXSDK_DIR="$PWD/sdk"
   cmake --build app/out/linux
   tools/rodar_pc.sh
   ```

   **Regenerate the code after pulling changes to `app/overrides.toml`** (or any other `app/*.toml`). The
   generated code is not in Git. This Linux build regenerates it when those files change, but the Android build
   (step 4) cannot run the code generator, so if you only build the APK a fix made there does not reach it. For
   example, the paint shop crash fix only declares the guest `setjmp` and `longjmp` in `app/overrides.toml`;
   without regenerating, the game still closes when entering the paint shop. Run this step's build again, or the
   generator alone:

   ```sh
   REXGLUE=$PWD/sdk/out/linux-amd64/rexglue tools/codegen.sh app
   ```

4. **Build the Android APK** (after step 3, which produced the generated code):

   ```sh
   ./build_android.sh
   ```

   The APK is written to `android/app/build/outputs/apk/release/app-release.apk`. It is signed with your release
   key if `~/.android-keys/fh2-recompiled/keystore.properties` (or the file named by `FH2_KEYSTORE_PROPERTIES`)
   exists, with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`; otherwise with the debug key.

## Running on Android

1. Download the APK from [Releases](../../releases) and install it, or install your own build with
   `adb install -r android/app/build/outputs/apk/release/app-release.apk`. Builds signed with different keys
   (Releases and your own) cannot update each other: uninstall one before installing the other.
2. Give the launcher the game: either choose your disc image (.iso) in **Game and saves**, which is read in place,
   or copy the extracted game files to `Internal storage/jogos/ForzaHorizon2`, for example with
   `adb push assets/game_root /sdcard/jogos/ForzaHorizon2`.
3. Grant the file access the launcher asks for and tap **Play**.

Starting points for the settings: render resolution 50 % or lower, anti-aliasing off, FIFO present mode.

**Native renderer.** It needs the translated shader library, which is made from the game's own files and is
therefore not in the APK. Build it on the PC with `tools/xenos/biblioteca.sh` (after step 2 of
[Building from source](#building-from-source)) and copy `app/out/shaders_fh2/fh2_shaders.nfsp` next to the game
files on the phone (or next to the .iso), for example with `tools/enviar_biblioteca_android.sh`. Then choose
**Native** in **Graphics**.

**GPU drivers.** **Performance > GPU driver** imports an adrenotools driver package (.zip) and tests it with
Vulkan before it can be chosen. On Adreno 6xx and 7xx a Mesa Turnip build is often faster than the phone's own
driver.

**Keyboard and mouse.** A Bluetooth or USB keyboard and mouse are found on their own, the way a gamepad is:
there is nothing to turn on. The game reads them as an Xbox 360 pad, together with any pad that is connected,
in a racing layout: A/D steer, W throttle, S brake, Space handbrake (A), the mouse and the arrows turn the
camera, IJKL is the d-pad, Enter is Start, Esc and Tab are Back, C is B, X is X and Z is Y. The mouse takes the
pointer the first time it moves. Any key can be changed in game with **F4** (the game's own settings window,
category *Input/Keybinds/Controller*). The on-screen pad gets out of the way when a keyboard or a mouse is
connected or used, and comes back when they are gone or on the first touch.

## Tutorials

- [Tutorial — Build do Android e biblioteca de shaders (português)](TUTORIAL_SHADERS_PT-BR.md): clone, codegen, biblioteca `fh2_shaders.nfsp`, APK, instalação no Moto G9 Play (Adreno 610) e configuração do renderizador nativo com fallback sem descriptor indexing (método A), sem Turnip.
- [Tutorial — Android build and native shader library (English)](TUTORIAL_SHADERS_EN.md): same guide in English.

## Repository layout

| Path | Contents |
|---|---|
| `app/` | The game's application: hooks and fixes (`app/src`), code generation manifest and configuration |
| `android/` | The Android application: launcher, game activity, touch controls, native glue |
| `sdk/` | The ReXGlue SDK with this project's changes |
| `tools/` | Extraction, measurement, profiling and test scripts |
| `docs/` | Notes about the game's disc and formats |

## Contributing

Bug reports and pull requests are welcome. Please:

- never attach or link game files, dumps, generated code, or builds other than the official Releases;
- do not ask for game files or builds: such issues are closed;
- describe your device (model, GPU, Android version) and attach the diagnostics file from the launcher when
  reporting a problem.

## Credits

This AYN Thor Edition fork is a small layer built on the shoulders of giants. It would **never** have been possible without the extraordinary work of the original **FH2 Recompiled** developer and every single developer and open-source project they credited:

### Upstream FH2 Recompiled

- **[FH2 Recompiled](https://github.com/Gabrick75/fh2-recompiled)** by **[Gabrick75](https://github.com/Gabrick75)**: The heart of this entire project — the Forza Horizon 2 Xbox 360 static recompilation, Android launcher, ISO loader, native renderer port, performance work, fixes, documentation, and ongoing maintenance. Please visit and support the upstream repository!

### Projects & developers credited by FH2 Recompiled

- **[ReXGlue SDK](https://github.com/rexglue/rexglue-sdk)** by **Tom Clay**: The Xbox 360 PowerPC-to-C++ recompiler, kernel, runtime, and Vulkan backend that everything here is built on (base v0.10.0, with graphics fast-path backports from v0.15.0).
- **[Xenia](https://xenia.jp)** by **Ben Vanik and the Xenia contributors**: The foundational Xbox 360 research that the SDK's kernel and GPU emulation derive from.
- **[NFSMW Recompiled](https://github.com/madelrandel-blip/NFSMW-Recompiled)** by **madelrandel-blip**: The recompilation project layout and tooling that FH2 Recompiled started from.
- **[nfsmw-nx](https://github.com/StevensND/nfsmw-nx)** by **StevensND**: SDK/tool changes, the native Vulkan renderer (inherited through nfsmw-android), and shader translator changes (`tools/xenos/recomp`).
- **[nfsmw-android](https://github.com/codepdbh/nfsmw-android)** and **[NFS-CARBON-360-ANDROID-RECOMP](https://github.com/codepdbh/NFS-CARBON-360-ANDROID-RECOMP)** by **codepdbh**: The Android application shell (launcher, SDL3 activity, touch controls, diagnostics), native renderer integration (`app/src/nativo`), and multi-game native renderer structure followed by `FH2_RECOMP`.
- **[XenosRecomp](https://github.com/hedge-dev/XenosRecomp)** by **hedge-dev and contributors**: The Xenos shader translator in `tools/xenos/recomp`.
- **[NFSMW-Recompiled-Mobile](https://github.com/victorgbd/NFSMW-Recompiled-Mobile)** by **victorgbd**: Mobile performance optimizations ported to FH2 Recompiled (MSAA cap, futex command-ring wait, FPS counter, launcher layout).
- **[ShiftGlue SDK](https://github.com/arcanite24/shiftglue-sdk)** / **[Pinyon Shift](https://github.com/arcanite24/pinyon-shift)** by **arcanite24 and the Pinyon Shift contributors**: The presenter HDR output implementation.
- **[libadrenotools](https://github.com/bylaws/libadrenotools)** by **Billy Laws** (with `linkernsbypass`): Custom Vulkan driver loading on Android.

### Additional credits for this AYN Thor fork

- **[ZeroFG](https://github.com/ZeroFGLabs/ZeroFG)** (v1.3.0, commit `02d0374`) by **hy300leosquizz and the ZeroFG contributors**: The ReallyZero Vulkan 1.3 multi-frame generation engine (`Apache-2.0`, see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)).
- **[ReXGlue SDK v0.15.0](https://github.com/rexglue/rexglue-sdk)** contributors: Reference implementations for the backported `shared_memory`, `TextureCache`, and `WriteRegistersFromMem` fast paths.
- **Mesa Turnip driver community builders** (including **Mr. Purple** and **StevenMXZ**): Their Adreno 7xx Turnip builds referenced in the launcher's driver recommendations.
- The authors of all libraries listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Legal

- **No game content in the repository.** This repository contains only original source code and open-source
  code under the licenses listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). It does not contain, and
  will never contain, the game's executable, data files, assets, audio, video, artwork, logos or the code
  generated from the game.
- **Releases.** The APKs published in Releases contain none of the game's data, assets, audio, video, artwork
  or logos, and they do nothing without the files the user extracts from their own copy. They are free of
  charge and are provided only for owners of the game.
- **Own copy required.** You must own a legitimate copy of the game and use your own dump of it. This project
  does not provide, and does not explain how to obtain, copies of the game: it works only from files the user
  extracts from a disc they own.
- **No Microsoft code.** This project does not include code from the Xbox development kit or any other
  proprietary Microsoft software.
- **Trademarks.** Forza, Forza Horizon, Xbox and Xbox 360 are trademarks of the Microsoft group of companies.
  All other trademarks belong to their respective owners. They are used here only to identify the game and
  platform this software is compatible with; no endorsement is implied.
- **Not for commercial use or piracy.** Do not sell this project or builds of it, and do not use it to
  distribute or play unauthorized copies of the game.
- **Takedown requests.** If you are a rights holder and believe something in this repository or its Releases
  infringes your rights, please open an issue or contact the maintainer, and it will be reviewed and removed
  promptly.
- **No warranty.** This software is provided "as is", without warranty of any kind, as stated in sections 15
  and 16 of the GPL-3.0. Use it at your own risk.

## License

FH2 Recompiled is free software, licensed under the
[GNU General Public License v3.0](LICENSE). The ReXGlue SDK in `sdk/`, and this project's changes to it, are
licensed under the [BSD-3-Clause license](sdk/LICENSE). Third-party components keep their own licenses, listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
