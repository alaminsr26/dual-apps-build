# Dual Merchant — Sunmi V3 Plus

Aplikasi dual app untuk **GrabMerchant**, **GoFood Merchant** (dulu GoBiz) dan **Shopee Partner**
di Sunmi V3 Plus, memakai **Work Profile** bawaan Android (bukan aplikasi clone/virtual).

- Aplikasi di akun kedua adalah aplikasi asli dari Play Store, tanpa modifikasi.
- Izin notifikasi diberikan otomatis, layanan Sunmi (printer, suara) diaktifkan di akun kedua.
- Ada penjaga otomatis: kalau akun kedua mati, muncul notifikasi "Akun kedua mati, ketuk untuk nyalakan".
- Maksimal 2 akun per aplikasi (batas Android: satu Work Profile per perangkat).

## Unduh APK

Setiap push ke `main` otomatis di-build oleh GitHub Actions.

- Tab **Releases** → rilis terbaru → **DualMerchant.apk**
- atau tab **Actions** → run terakhir → **Artifacts**

Repo ini private, jadi login GitHub dulu di HP/Sunmi sebelum mengunduh.

## Cara pakai

1. Pastikan GrabMerchant, GoFood Merchant dan Shopee Partner sudah terpasang di Sunmi.
2. Instal **DualMerchant.apk**, buka, ketuk **Buat akun kedua** dan ikuti layar Android.
3. Ketiga aplikasi otomatis digandakan (ikon dengan logo koper). Login akun kedua di sana.
4. Ketuk **Perbaiki semua**, lalu selesaikan yang masih bertanda **Atur**
   (tanpa optimasi baterai & suara sama dengan akun utama — Android mewajibkan satu ketukan dari pengguna).
5. Ketuk **Tes bunyi** untuk memastikan kedua akun bunyi.

Kalau muncul "Firmware perangkat ini tidak mengizinkan Work Profile", berarti firmware Sunmi
mematikan fitur ini dan dual app tidak bisa dibuat dengan cara apa pun tanpa root.

## Update

APK baru ditandatangani dengan kunci yang sama (`signing/`), jadi cukup instal di atas versi lama —
akun kedua tidak hilang. **Jangan uninstall** Dual Merchant: menghapusnya juga menghapus akun kedua.
