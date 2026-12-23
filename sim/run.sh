#!/usr/bin/env bash
# Simulasi lengkap Dual Merchant di emulator. Semua langkah lewat ketukan tombol sungguhan.
set -u
OUT=sim-out
mkdir -p "$OUT"
PKG=id.alamin.dualmerchant
FAKES="com.grab.merchant com.gojek.resto com.shopeepay.merchant.id"
REPORT="$OUT/laporan.txt"
RESULT="$OUT/hasil.txt"
UI="python3 sim/ui.py"
# Tombol layar pembuatan profil kerja Android. "Cancel/Batal" sengaja tidak ada.
PROV_RX='(accept( (&|and) continue)?|agree|i agree|next|continue|set up|setup|start|ok|done|got it|setuju|lanjut(kan)?|berikutnya|selesai|terima( (&|dan) lanjutkan)?|mulai|oke)'

: > "$REPORT"; : > "$RESULT"
log() { echo "$*" | tee -a "$REPORT"; }
pass() { echo "LULUS  $*" | tee -a "$RESULT" "$REPORT"; }
fail() { echo "GAGAL  $*" | tee -a "$RESULT" "$REPORT"; }
shot() { sleep "${2:-3}"; adb exec-out screencap -p > "$OUT/$1.png"; log "[screenshot] $1.png"; }
sh() { adb shell "$@" | tr -d '\r'; }

open_app() { sh am force-stop --user 0 $PKG; sh am start --user 0 -W -n $PKG/.MainActivity > /dev/null; sleep "${1:-6}"; }
profile_id() { sh pm list users | grep -v "{0:" | grep -o "{[0-9]*:" | tr -d '{:' | head -1; }
owner_ok() { sh dumpsys device_policy | grep -q "admin=ComponentInfo{$PKG/"; }
focus() { sh dumpsys window | grep -m1 -E "mCurrentFocus" ; }
remove_profiles() {
  for u in $(sh pm list users | grep -v "{0:" | grep -o "{[0-9]*:" | tr -d '{:'); do sh pm remove-user "$u" > /dev/null; done
  sleep 3
}
clones_in() { # $1 = user id -> jumlah aplikasi merchant yang ada di akun kedua
  local n=0
  for p in $FAKES; do sh pm list packages --user "$1" | grep -qx "package:$p" && n=$((n+1)); done
  echo $n
}

# Alur pembuatan profil kerja Android sampai selesai.
drive_provisioning() { # $1 = label
  local owner_seen=0
  for i in $(seq 1 30); do
    owner_ok && owner_seen=1
    local f; f=$(focus)
    log "  [$1 #$i] $($UI texts | cut -c1-160)"
    if [ $owner_seen = 1 ] && echo "$f" | grep -q "$PKG"; then return 0; fi
    [ $i -eq 2 ] && shot "$1-layar-android" 0
    $UI tap "$PROV_RX" 2 > /dev/null || true
    sleep 4
  done
  owner_ok
}

# Konfirmasi "Instal" Android untuk tiap aplikasi yang digandakan (termasuk izin sumber tidak dikenal).
drive_install() { # $1 = label, $2 = jumlah target
  local target="${2:-3}" idle=0 shotted=0
  for i in $(seq 1 40); do
    local U; U=$(profile_id); local n=0
    [ -n "$U" ] && n=$(clones_in "$U")
    local t; t=$($UI texts)
    log "  [$1 #$i] tergandakan=$n :: $(echo "$t" | cut -c1-160)"
    [ "$n" -ge "$target" ] && return 0
    if echo "$t" | grep -qiE "allow from this source|izinkan dari sumber ini"; then
      [ $shotted = 0 ] && { shot "$1-izin-sumber" 0; shotted=1; }
      $UI tap "(allow from this source|izinkan dari sumber ini)" 0 > /dev/null; sleep 2
      sh input keyevent KEYCODE_BACK; sleep 3; idle=0; continue
    fi
    if $UI tap "(install|instal|pasang|update|settings|setelan|pengaturan|lanjutkan|buka izin)" 0 > /dev/null; then
      [ $shotted -lt 2 ] && { shot "$1-konfirmasi-instal" 0; shotted=2; }
      sleep 6; idle=0; continue
    fi
    idle=$((idle+1)); [ $idle -ge 8 ] && return 1
    sleep 4
  done
  return 1
}

check_profile_ready() { # $1 = label skenario
  local U; U=$(profile_id)
  if [ -z "$U" ]; then fail "$1: akun kedua tidak ada"; return 1; fi
  if ! owner_ok; then fail "$1: akun kedua bukan milik Dual Merchant"; return 1; fi
  local n; n=$(clones_in "$U")
  if [ "$n" = "3" ]; then pass "$1: akun kedua siap, 3 aplikasi tergandakan"; return 0; fi
  fail "$1: hanya $n dari 3 aplikasi tergandakan"; return 1
}

# ------------------------------------------------------------------
log "== Perangkat: $(sh getprop ro.product.model), Android $(sh getprop ro.build.version.release) (API $(sh getprop ro.build.version.sdk))"
log "== Fitur managed_users: $(sh pm list features | grep -c managed_users)"
sh input keyevent 82
sh settings put global package_verifier_enable 0
adb install -r -g app/build/outputs/apk/release/app-release.apk 2>&1 | tail -1 | tee -a "$REPORT"
for f in sim/fakemerchant/build/outputs/apk/*/debug/*.apk; do
  case "$f" in */printer/*) continue;; esac   # printer tiruan dipasang di Skenario 8
  adb install -r -g "$f" 2>&1 | tail -1 | tee -a "$REPORT"
done
adb logcat -c; adb logcat -b crash -c

# ---- Skenario 1: akun kedua lama dari aplikasi lain -> Ganti lewat Pengaturan -> Buat ulang ----
log ""; log "### Skenario 1: akun kedua lama dari aplikasi lain"
remove_profiles
log "  buat profil lama: $(sh pm create-user --profileOf 0 --managed ProfilLama)"
open_app 8
shot 1a-profil-lama
if $UI has "Akun kedua lama perlu diganti"; then
  pass "S1: aplikasi mendeteksi akun kedua lama dan menampilkan tombol Hapus akun kedua"
  $UI tap "Hapus akun kedua" 2 > /dev/null; sleep 2
  $UI tap "Hapus" 0 > /dev/null; sleep 5
  shot 1b-pengaturan-akun 1
  $UI tap "(work|kerja)" 0 > /dev/null; sleep 3
  if $UI tap "(remove work profile|delete work profile|hapus profil kerja|uninstall work profile)" 5 > /dev/null; then
    sleep 3; shot 1c-konfirmasi-hapus 0
    $UI tap "(delete|remove|hapus|ok)" 0 > /dev/null; sleep 10
  else
    log "  tombol hapus profil kerja tidak ketemu: $($UI texts | cut -c1-300)"
  fi
  [ "$(sh pm list users | grep -c ProfilLama)" = "0" ] && pass "S1: akun kedua lama terhapus lewat Pengaturan" || fail "S1: akun kedua lama tidak bisa dihapus lewat Pengaturan"
  open_app 6
  shot 1d-kembali-ke-app
  if $UI tap "Buat akun kedua" 1 > /dev/null; then
    sleep 4; drive_provisioning 1e
    drive_install 1f 3
    open_app 8
    shot 1g-hasil-ganti
    check_profile_ready "S1 ganti akun kedua"
  else
    fail "S1: setelah hapus, tombol Buat akun kedua tidak muncul ($($UI texts | cut -c1-200))"
  fi
else
  fail "S1: kartu akun kedua lama tidak muncul ($($UI texts | cut -c1-200))"
fi

# ---- Skenario 2: belum ada akun kedua -> Buat akun kedua ----
log ""; log "### Skenario 2: buat akun kedua dari nol"
remove_profiles
open_app 6
shot 2a-belum-ada
if $UI tap "Buat akun kedua" 1 > /dev/null; then
  pass "S2: tombol Buat akun kedua tersedia"
  sleep 4
  drive_provisioning 2b
  drive_install 2c 3
  open_app 8
  shot 2d-akun-kedua-aktif
  check_profile_ready "S2 buat akun kedua"
else
  fail "S2: tombol Buat akun kedua tidak ada ($($UI texts | cut -c1-200))"
fi

# ---- Skenario 3: tombol Gandakan manual ----
log ""; log "### Skenario 3: tombol Gandakan"
U=$(profile_id)
if [ -n "$U" ] && owner_ok; then
  sh pm uninstall --user "$U" com.shopeepay.merchant.id > /dev/null
  open_app 8
  shot 3a-shopee-belum
  if $UI tap "Gandakan" 3 > /dev/null; then
    drive_install 3b 3
    if sh pm list packages --user "$U" | grep -qx "package:com.shopeepay.merchant.id"; then
      pass "S3: tombol Gandakan memasang Shopee Partner ke akun kedua"
    else
      fail "S3: tombol Gandakan diketuk tapi aplikasi tidak terpasang di akun kedua"
    fi
    open_app 6; shot 3c-setelah-gandakan
  else
    fail "S3: tombol Gandakan tidak ditemukan"
  fi
else
  fail "S3: dilewati, akun kedua tidak siap"
fi

# ---- Skenario 4: Tes bunyi ----
log ""; log "### Skenario 4: tes bunyi"
open_app 6
if $UI tap "Akun kedua" 4 > /dev/null; then
  sleep 8
  if sh dumpsys notification --noredact | grep -q "Tes bunyi — Akun kedua"; then
    pass "S4: notifikasi tes bunyi muncul dari akun kedua"
  else
    fail "S4: notifikasi tes bunyi akun kedua tidak muncul ($($UI texts | cut -c1-150))"
  fi
  sh cmd statusbar expand-notifications; shot 4a-notifikasi 2; sh cmd statusbar collapse
else
  fail "S4: tombol tes bunyi Akun kedua tidak ditemukan"
fi
open_app 6
if $UI tap "Akun utama" 4 > /dev/null; then
  sleep 3
  sh dumpsys notification --noredact | grep -q "Tes bunyi — Akun utama" && pass "S4: notifikasi tes bunyi akun utama muncul" || fail "S4: notifikasi tes bunyi akun utama tidak muncul"
fi

# ---- Skenario 5: izin notifikasi di akun kedua ----
log ""; log "### Skenario 5: izin notifikasi"
U=$(profile_id)
ok=0
for p in $FAKES; do
  g=$(sh dumpsys package "$p" | awk -v u="User $U:" '$0 ~ u {f=1} f && /POST_NOTIFICATIONS/ {print; exit}')
  log "  $p: ${g:-tidak ditemukan}"
  echo "$g" | grep -q "granted=true" && ok=$((ok+1))
done
[ $ok -eq 3 ] && pass "S5: izin notifikasi diberikan otomatis ke 3 aplikasi di akun kedua" || fail "S5: izin notifikasi hanya $ok dari 3"
open_app 6; adb shell input swipe 540 1700 540 600 400; shot 5a-checklist

# ---- Skenario 8: paket printer Sunmi terdeteksi & terpasang di akun kedua ----
log ""; log "### Skenario 8: layanan printer ke akun kedua"
PRN=com.sunmi.printerservice.sim
adb install -r -g sim/fakemerchant/build/outputs/apk/printer/debug/*.apk 2>&1 | tail -1 | tee -a "$REPORT"
U=$(profile_id)
open_app 6
if $UI has "Paket printer terdeteksi: .*printerservice\.sim.*" || { adb shell input swipe 540 1700 540 600 400; sleep 2; $UI has "Paket printer terdeteksi: .*printerservice\.sim.*"; } || { adb shell input swipe 540 1700 540 600 400; sleep 2; $UI has "Paket printer terdeteksi: .*printerservice\.sim.*"; }; then
  pass "S8: paket printer Sunmi terdeteksi di akun utama"
else
  fail "S8: paket printer tidak terdeteksi ($($UI texts | grep -o 'Paket printer[^|]*' | head -1))"
fi
if $UI tap "Cetak: kedua" 6 > /dev/null; then
  for i in $(seq 1 25); do
    sh pm list packages --user "$U" | grep -qx "package:$PRN" && break
    t=$($UI texts)
    if echo "$t" | grep -qiE "allow from this source|izinkan dari sumber ini"; then
      $UI tap "(allow from this source|izinkan dari sumber ini)" 0 > /dev/null; sleep 2; sh input keyevent KEYCODE_BACK; sleep 3; continue
    fi
    $UI tap "(install|instal|pasang|settings|setelan|pengaturan|lanjutkan)" 0 > /dev/null && { sleep 5; continue; }
    sleep 4
  done
  shot 8a-printer-akun-kedua 0
  if sh pm list packages --user "$U" | grep -qx "package:$PRN"; then
    pass "S8: layanan printer ikut terpasang di akun kedua lewat Cetak: kedua"
  else
    fail "S8: layanan printer tidak terpasang di akun kedua"
  fi
  # Aplikasi merchant memanggil layanan printer dari akunnya sendiri
  adb logcat -c
  sh am start --user 0 -n com.grab.merchant/id.sim.fakemerchant.PrintTestActivity > /dev/null; sleep 4
  sh am start --user "$U" -n com.grab.merchant/id.sim.fakemerchant.PrintTestActivity > /dev/null; sleep 6
  L=$(adb logcat -d -s SIM_BIND:I SIM_PRINT:I | tr -d '\r')
  log "$L"
  echo "$L" | grep -q "SIM_BIND: ok user=0 " && pass "S8: GrabMerchant akun utama bisa memanggil layanan printer" || fail "S8: GrabMerchant akun utama tidak bisa memanggil layanan printer"
  echo "$L" | grep -q "SIM_BIND: ok user=$U " && pass "S8: GrabMerchant akun kedua bisa memanggil layanan printer" || fail "S8: GrabMerchant akun kedua TIDAK bisa memanggil layanan printer"
else
  fail "S8: tombol Cetak: kedua tidak ditemukan"
fi

# ---- Skenario 6: akun kedua buatan versi lama (seperti di Sunmi) ----
log ""; log "### Skenario 6: akun kedua dari versi lama (tanpa data aplikasi)"
remove_profiles
CREATE=$(sh pm create-user --profileOf 0 --managed "Akun Kedua"); log "  $CREATE"
U=$(echo "$CREATE" | grep -o '[0-9]\+$')
sh pm install-existing --user "$U" $PKG > /dev/null
sh dpm set-profile-owner --user "$U" $PKG/.AdminReceiver | tee -a "$REPORT"
sh am start-user -w "$U" > /dev/null
open_app 6
$UI tap "Gandakan" 3 > /dev/null
drive_install 6a 3
n=$(clones_in "$U")
if [ "$n" = "3" ]; then
  pass "S6: akun kedua versi lama tetap bisa menggandakan 3 aplikasi"
else
  sleep 60
  shot 6b-setelah-menunggu 0
  if $UI has "Akun kedua perlu dibuat ulang"; then
    pass "S6: akun kedua versi lama terdeteksi, pengguna diarahkan Hapus akun kedua"
  else
    fail "S6: akun kedua versi lama: $n tergandakan dan tidak ada petunjuk ganti ($($UI texts | cut -c1-200))"
  fi
fi

# ---- Skenario 6b: tombol pintas Hapus akun kedua ----
log ""; log "### Skenario 6b: tombol Hapus akun kedua"
open_app 6
if $UI tap "Hapus akun kedua" 6 > /dev/null; then
  sleep 2; $UI tap "Hapus" 0 > /dev/null; sleep 15
  if [ -z "$(profile_id)" ]; then pass "S6b: tombol Hapus akun kedua menghapus akun kedua"; else fail "S6b: akun kedua masih ada setelah Hapus"; fi
  open_app 6; shot 6c-setelah-hapus
  $UI has "Buat akun kedua" && pass "S6b: setelah hapus, tombol Buat akun kedua muncul lagi" || fail "S6b: tombol Buat akun kedua tidak muncul setelah hapus"
else
  fail "S6b: tombol Hapus akun kedua tidak ditemukan"
fi

# ---- Skenario 7: crash ----
log ""; log "### Skenario 7: crash"
CR=$(adb logcat -b crash -d | grep -A15 "FATAL EXCEPTION" | head -80)
if [ -z "$CR" ]; then pass "S7: tidak ada crash sepanjang simulasi"; else fail "S7: ada crash"; echo "$CR" | tee -a "$REPORT"; fi

log ""; log "== Log Dual Merchant"
adb logcat -d -s DualMerchant:I | grep -v "^\s*at \|^--------" | tail -120 | tee -a "$REPORT" > /dev/null

log ""; log "===== HASIL ====="
cat "$RESULT" | tee -a "$REPORT"
grep -q "^GAGAL" "$RESULT" && exit 1
exit 0
