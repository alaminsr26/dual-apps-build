#!/usr/bin/env bash
# Menyalakan emulator Android 13 (sama dengan Sunmi V3 pengguna) dengan log lengkap.
# Mencoba beberapa konfigurasi sampai ada yang menyala.
set -u
mkdir -p sim-out
SDK="$ANDROID_HOME"
SDKM=$(ls "$SDK"/cmdline-tools/*/bin/sdkmanager | head -1)
AVDM="$(dirname "$SDKM")/avdmanager"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"

yes | "$SDKM" --licenses > /dev/null 2>&1 || true
"$SDKM" "emulator" "platform-tools" > sim-out/sdk.log 2>&1 || { tail -20 sim-out/sdk.log; exit 1; }
"$SDK/emulator/emulator" -accel-check 2>&1 | tail -2 | while IFS= read -r l; do echo "::notice::accel: $l"; done
adb start-server > /dev/null

try_boot() { # $1 = image, $2 = opsi grafis, $3 = label
  local IMG="$1" GPU="$2" LABEL="$3"
  echo "::group::Coba $LABEL"
  "$SDKM" "$IMG" >> sim-out/sdk.log 2>&1 || { echo "image $IMG gagal diunduh"; echo "::endgroup::"; return 1; }
  echo no | "$AVDM" create avd -n sim -k "$IMG" -d pixel_5 --force 2>&1 | tail -2
  local INI; INI=$(find "$HOME" -maxdepth 6 -name sim.ini -path "*avd*" 2>/dev/null | head -1)
  [ -z "$INI" ] && { echo "AVD tidak terbuat"; echo "::endgroup::"; return 1; }
  export ANDROID_AVD_HOME="$(dirname "$INI")"
  local AVDDIR; AVDDIR=$(grep "^path=" "$INI" | cut -d= -f2-)
  [ -d "$AVDDIR" ] || AVDDIR="$ANDROID_AVD_HOME/sim.avd"
  local CFG="$AVDDIR/config.ini"
  sed -i '/^hw.ramSize/d;/^hw.cpu.ncore/d;/^disk.dataPartition.size/d;/^hw.gpu/d' "$CFG"
  printf 'hw.ramSize=3072\nhw.cpu.ncore=2\ndisk.dataPartition.size=2G\nhw.keyboard=yes\n' >> "$CFG"

  # shellcheck disable=SC2086
  nohup "$SDK/emulator/emulator" -avd sim -no-window $GPU -no-snapshot -noaudio \
    -no-boot-anim -camera-back none -camera-front none -no-metrics > sim-out/emulator.log 2>&1 &
  echo $! > sim-out/emulator.pid
  local START; START=$(date +%s)
  for i in $(seq 1 90); do
    if ! kill -0 "$(cat sim-out/emulator.pid)" 2>/dev/null; then
      echo "::warning::$LABEL: emulator berhenti sendiri"
      grep -iE "error|fatal|abort|fail" sim-out/emulator.log | tail -5 | while IFS= read -r l; do echo "::warning::$l"; done
      echo "::endgroup::"
      return 1
    fi
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
      echo "::notice::$LABEL menyala dalam $(( $(date +%s) - START )) detik"
      echo "::endgroup::"
      return 0
    fi
    sleep 10
  done
  echo "::warning::$LABEL: tidak menyala dalam 15 menit"
  kill "$(cat sim-out/emulator.pid)" 2>/dev/null; sleep 5
  echo "::endgroup::"
  return 1
}

OK=0
try_boot "system-images;android-33;default;x86_64" "-gpu swiftshader_indirect -feature -Vulkan" "Android 13 (AOSP, swiftshader)" && OK=1
[ $OK = 0 ] && try_boot "system-images;android-33;google_apis;x86_64" "-gpu swiftshader_indirect -feature -Vulkan" "Android 13 (Google APIs, swiftshader)" && OK=1
[ $OK = 0 ] && try_boot "system-images;android-33;default;x86_64" "-gpu guest" "Android 13 (AOSP, gpu guest)" && OK=1
if [ $OK = 0 ]; then
  echo "::error::Emulator Android 13 tidak bisa dinyalakan"
  tail -30 sim-out/emulator.log | while IFS= read -r l; do echo "::error::$l"; done
  exit 1
fi

adb shell input keyevent 82 || true
for k in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global $k 0
done
adb shell svc power stayon true || true
adb shell settings put global hide_error_dialogs 1 || true
# Beri waktu sistem tenang setelah menyala (launcher, layanan latar)
sleep 60
python3 sim/ui.py texts > /dev/null || true
exit 0
