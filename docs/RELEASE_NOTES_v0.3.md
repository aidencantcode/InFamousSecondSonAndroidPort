# InFamousSecondSonAndroidPort v0.3 (test build)

First build of the rebranded Android port. Installs next to Daedalus v0.2 (different package),
so both can be compared on the same device.

- **Caught up with the PC port**: merges HayatoG/iss_pc as of 2026-12-06 (431 commits newer than the
  Daedalus fork point): runtime memory fixes, pad thread, gameplay/camera fixes, readback and
  pipeline-cache improvements. Desktop-only features (benchmark tooling, PC temporal AA hook,
  controller speaker routing) stay desktop-only.
- **Daedalus features kept**: Turnip-tuned Vulkan paths, hybrid mapped readbacks, native store
  merge, AHardwareBuffer presentation, touch controls, FSR 3.1.
- Visual defaults unchanged from the PC port (real occlusion queries, texture quality cap).

Needs your own dump: CUSA00223 (US) with update 1.07.
