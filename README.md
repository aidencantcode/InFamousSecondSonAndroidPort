# InFamousSecondSonAndroidPort

A native **Android (arm64)** port of *inFAMOUS Second Son* (PS4, CUSA00223), built on the
[iss_pc](https://github.com/HayatoG/iss_pc) PC port and the abandoned
[iss_android](https://github.com/erickmendes22/iss_android) "Daedalus" Android port.

**You need your own game dump** (CUSA00223 US, update 1.07). No game files, firmware or keys are
included or will ever be provided.

> Status: in development. Primary test device: AYN **Odin 3** (Snapdragon 8 Elite, Adreno 830)
> with the bundled Turnip driver.

## Goals

1. **Stay current with the PC port.** iss_pc is updated almost daily; this port tracks it.
2. **Smooth 60 fps on flagship Snapdragon, with no visual sacrifice.** The work goes into stutter,
   frame pacing, shader compilation, GPU readback stalls, input latency and CPU emulation cost,
   never into lowering resolution or effects. Resolution and shadow patches remain available as
   opt-in toggles only.
3. **A new Android-first UI** for the launcher and in-game menus.
4. **DualShock 4 motion on the phone's own sensors.** Turn the device sideways to hold the spray can,
   shake it to rattle the can, and aim with the gyro, instead of mapping these to buttons.

## Performance

Measured on an Odin 3, open-world gameplay, Turnip driver.

| Build | FPS | Notes |
|---|---|---|
| Daedalus v0.2 (baseline) | 20–31 | playable, but stutters ("laggy, not smooth") |
| InFamousSecondSonAndroidPort v0.3 | *testing* | first merged build |

Reports with screenshots and logs go in [`docs/perf/`](docs/perf/) as each build is tested. Only
measured numbers are published here.

## How it works

- The game's x86-64 code is recompiled to native ARM64 **ahead of time on the device** (from the
  player's own eboot, US 1.07) by `bb-recomp`, and runs without x86 memory-ordering emulation.
  **FEX** (JIT, `cpu/`, with a persistent code cache) is the fallback engine. The PC port's HLE
  runtime (`port/src/`) stands in for the PS4 system libraries.
- The GPU side is the PC port's shadPS4-based Vulkan renderer (`port/gpu/`), with Android paths for
  Turnip/Adreno: AHardwareBuffer presentation, mapped readbacks on unified memory, scoped barriers.
- `tools/android/bionic/` builds everything with NDK r29; CI: [`.github/workflows/android.yml`](.github/workflows/android.yml).

## Building

GitHub Actions builds the APK on every push to `main` (artifact: `InFamousSecondSonAndroidPort-<sha>`).
To build locally on Linux, follow the steps in `android.yml` (Android SDK 35, NDK 29.0.14206865,
micromamba with `ci/environment.yml`).

## Credits

This port exists because of their work:

- **HayatoG** and the iss_pc contributors: the native PC port, its HLE runtime, renderer and fixes
  ([iss_pc](https://github.com/HayatoG/iss_pc)).
- **erickmendes22**: the Daedalus Android port. FEX/Bionic runtime, Turnip tuning, touch
  controls, FSR3 on Android ([iss_android](https://github.com/erickmendes22/iss_android)).
- **Castlesea** ([infamous-second-son-pc-port](https://github.com/Castlesea/infamous-second-son-pc-port))
  and **weshayoub92** ([shadPS4-perf](https://github.com/weshayoub92/shadPS4-perf)): renderer v2 work.
- **ducvd89**: [Bloodborne-Android](https://github.com/ducvd89/Bloodborne-Android) (the native
  ARM64 AOT CPU runtime, GPL-2.0) and the
  [Bloodborne Android Rebuild Tool](https://github.com/ducvd89/Bloodborne-android-rebuild-tool)
  (`bb-recomp`, GPL-3.0-or-later, used unmodified from the public Shadow of the Colossus Daedalus
  AOT release by erickmendes22).
- The [shadPS4](https://github.com/shadps4-emu/shadPS4), [FEX](https://github.com/FEX-Emu/FEX)
  and [Mesa/Turnip](https://gitlab.freedesktop.org/mesa/mesa) projects.
- **aidencantcode** (this fork): Android catch-up merge, optimization, UI and motion controls.

The original PC port README is kept at [`docs/README.iss_pc.md`](docs/README.iss_pc.md).

## License

GPL-2.0-or-later, as the projects it is built on (see [`LICENSE`](LICENSE) and the licenses of
third-party components in their directories). *inFAMOUS* is a trademark of Sony Interactive
Entertainment; this is an unofficial fan project, not affiliated with or endorsed by Sony or
Sucker Punch.
