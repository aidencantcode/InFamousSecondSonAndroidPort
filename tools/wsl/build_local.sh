#!/usr/bin/env bash
# Local APK build in a dedicated WSL distro (the same steps as .github/workflows/android.yml).
#
#   wsl -d issport -u root -- bash /mnt/c/.../port/tools/wsl/build_local.sh [--setup] [--jobs N]
#
# --setup installs the toolchain once (apt packages, JDK 17, Android SDK/NDK r29, micromamba env).
# Everything lives in the distro's own disk under $ISS_HOME (default /root/iss): the SDK, the conda
# environment, the dependency cache and an ext4 clone of the repository (building on /mnt/c is
# several times slower). Each build fetches the Windows checkout's current HEAD into that clone,
# so commit first (uncommitted changes are not built). The APK is copied next to the Windows
# checkout in ../builds/local-<sha>/.
#
# Signing: the development key stays in the clone (.local-deps/android/dev.keystore), so local
# builds install over each other; a CI build has a different key (uninstall once when switching,
# or use the same key for both through the ISS_KEYSTORE_B64/ISS_KEY_PASSWORD secrets).
set -euo pipefail

setup=0
jobs=$(nproc)
while [[ $# -gt 0 ]]; do
  case "$1" in
    --setup) setup=1 ;;
    --jobs) jobs=$2; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done

windows_repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
ISS_HOME=${ISS_HOME:-/root/iss}
sdk=$ISS_HOME/android-sdk
ndk_version=29.0.14206865
mamba=$ISS_HOME/bin/micromamba
env_prefix=$ISS_HOME/env
src=$ISS_HOME/port
cache=$ISS_HOME/cache
sotc_apk=Shadow-of-the-Colossus-Daedalus-AOT-0.2.0.apk
sotc_url=https://github.com/erickmendes22/ShadowOfTheColossus-Android-Aot/releases/download/v0.2.0-android-aot/$sotc_apk
mkdir -p "$ISS_HOME/bin" "$cache"

step() { printf '\n==== %s (%s)\n' "$1" "$(date +%T)"; }

if [[ $setup == 1 ]]; then
  step "apt packages"
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq
  apt-get install -y --no-install-recommends ca-certificates curl git unzip zip xz-utils zstd bzip2 \
    build-essential clang lld llvm cmake ninja-build pkg-config patchelf bison flex \
    python3 python3-venv python3-pip openjdk-17-jdk-headless
  git config --global --add safe.directory '*'

  step "Android SDK, build-tools 35, NDK r29"
  if [[ ! -x $sdk/cmdline-tools/latest/bin/sdkmanager ]]; then
    curl -fsSL -o "$cache/cmdline-tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    rm -rf "$sdk/cmdline-tools" && mkdir -p "$sdk/cmdline-tools"
    unzip -q "$cache/cmdline-tools.zip" -d "$sdk/cmdline-tools"
    mv "$sdk/cmdline-tools/cmdline-tools" "$sdk/cmdline-tools/latest"
  fi
  yes | "$sdk/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$sdk" --licenses >/dev/null || true
  "$sdk/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$sdk" \
    "platform-tools" "platforms;android-35" "build-tools;35.0.0" "ndk;$ndk_version"

  step "micromamba environment (ci/environment.yml)"
  if [[ ! -x $mamba ]]; then
    curl -fsSL https://micro.mamba.pm/api/micromamba/linux-64/latest | tar -xj -C "$ISS_HOME" bin/micromamba
  fi
  MAMBA_ROOT_PREFIX=$ISS_HOME/mamba "$mamba" create -y -p "$env_prefix" -c conda-forge --override-channels \
    -f "$windows_repo/ci/environment.yml"
fi

for need in "$sdk/ndk/$ndk_version" "$env_prefix/bin" "$mamba"; do
  [[ -e $need ]] || { echo "missing $need: run once with --setup" >&2; exit 1; }
done

step "source: Windows checkout HEAD -> $src"
if [[ ! -d $src/.git ]]; then
  git clone -q "$windows_repo" "$src"
fi
git -C "$src" fetch -q "$windows_repo" HEAD
git -C "$src" checkout -q --force FETCH_HEAD
git -C "$src" submodule sync -q --recursive
git -C "$src" submodule update -q --init --recursive --jobs 8
sha=$(git -C "$src" rev-parse HEAD)
echo "building $sha"

eval "$(MAMBA_ROOT_PREFIX=$ISS_HOME/mamba "$mamba" shell hook -s bash)"
micromamba activate "$env_prefix"
export ANDROID_HOME=$sdk ANDROID_SDK_ROOT=$sdk
export ISS_NDK=$sdk/ndk/$ndk_version ISS_BIONIC_HEADERS=$CONDA_PREFIX
export ISS_JOBS=$jobs ISS_APP_ID=io.github.aidencantcode.issandroidport ISS_RELEASE_BUILD=0
export PATH=$sdk/platform-tools:$PATH
cd "$src"
rm -rf out

step "launcher Java compiles"
mkdir -p out/android-bionic-classes
javac -encoding UTF-8 -source 8 -target 8 -nowarn -cp "$sdk/platforms/android-35/android.jar" \
  -d out/android-bionic-classes android/app/src/ro/cobrabm/fexdroid/*.java

step "phone motion C unit test"
/usr/bin/cc -std=gnu11 -O2 -Wall -Wextra -Werror -Iport/src port/tests/test_phone_motion.c -lm -o out/test_phone_motion
./out/test_phone_motion

step "host headers (robin-map, Zydis, Vulkan-Headers)"
if [[ ! -f $CONDA_PREFIX/.iss-setup-deps ]]; then
  bash ci/setup-deps.sh "$CONDA_PREFIX"
  touch "$CONDA_PREFIX/.iss-setup-deps"
fi

step "PKG extractor"
bash tools/android/bionic/build_pkg.sh

step "Turnip drivers"
python3 tools/android/bionic/stage_driver.py --output out/bionic/drivers/gen8
python3 tools/android/bionic/stage_driver.py --manifest tools/android/bionic/driver-gen7.json --output out/bionic/drivers/gen7

step "Android dependency prefix (cached in .local-deps)"
bash tools/android/bionic/build_deps.sh

step "game loader preflight, renderer configure"
bash tools/android/bionic/build_native_runtime.sh --compile-only
bash tools/android/bionic/build_gpu.sh --configure-only

step "FEX CPU and Vulkan/HLE renderer"
bash tools/android/bionic/build_cpu.sh
bash tools/android/bionic/build_gpu.sh

step "native ARM64 AOT CPU and recompiler"
mkdir -p out/bionic/lib/fex
cp out/bionic/lib/libisscpu.so out/bionic/lib/fex/libisscpu.so
bb=$cache/bb-source
if [[ ! -d $bb/.git ]]; then git init -q "$bb"; fi
git -C "$bb" fetch -q --depth=1 https://github.com/ducvd89/Bloodborne-Android.git b6d4cfb6972c84d4029f54765406ec143df3c30e
git -C "$bb" checkout -q --force FETCH_HEAD
git -C "$bb" clean -qfdx
ISS_AOT_UPSTREAM="$bb" bash tools/android/aot/build_native_cpu.sh
[[ -s $cache/$sotc_apk ]] || curl -fL -o "$cache/$sotc_apk" "$sotc_url"
python3 tools/android/aot/stage_compiler.py "$cache/$sotc_apk"

step "game loader and JNI bridge"
bash tools/android/bionic/build_native_runtime.sh

step "Android Python"
bash tools/android/bionic/build_python.sh

step "validate"
python3 tools/android/bionic/verify_bionic.py --ndk "$ISS_NDK" --root out/bionic --complete

step "assemble, sign, verify APK"
bash tools/android/bionic/build_apk.sh

dest="$windows_repo/../builds/local-${sha:0:7}"
mkdir -p "$dest"
cp out/release/*.apk out/release/*.apk.sha256 "$dest/" 2>/dev/null || cp out/release/*.apk "$dest/"
step "done"
ls -l "$dest"
