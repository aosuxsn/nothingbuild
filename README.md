# ZyyrLauX

Launcher Android (Kotlin + Jetpack Compose) untuk mengimpor game **APK / XAPK / APKS / APKM**,
menganalisis kompatibilitas 32-bit/64-bit, mengimpor **data/OBB**, dan memilih **profil spesifikasi**.

## Build
1. Buka folder ini di Android Studio (Koala+), tunggu Gradle sync (wrapper dibuat otomatis).
2. Run ke perangkat, atau `Build > Build APK(s)`.

## Cara pakai
1. Pasang ZyyrLauX, beri izin "Akses semua file".
2. Taruh data/OBB game di `/storage/emulated/0/ZyyrLauX/Android/data&obb/`:
   - `<package>/obb/*.obb` dan `<package>/data/...` (disarankan), atau
   - `<package>/` berisi file langsung (`.obb` -> OBB, lainnya -> data), atau
   - file loose `main.<versi>.<package>.obb`.
3. Tekan **Impor APK/XAPK**, pilih berkas game. Data/OBB otomatis ikut diimpor bila foldernya ada
   (atau tekan **Impor Data/OBB** kapan saja).
4. Pilih **Profil** (Otomatis / Minimum / Menengah / Tinggi), lalu **Pasang** dan **Jalankan**.

## Struktur
| File | Fungsi |
|---|---|
| `GameImporter.kt` | Ekstrak APK/XAPK/APKS (aman dari zip-slip), baca package, label, ABI |
| `Compat.kt` | Deteksi ABI, verdict 32/64-bit, profil spesifikasi + pemilihan otomatis |
| `Storage.kt` | Folder `ZyyrLauX/Android/data&obb`, izin, impor data/OBB |
| `Engine.kt` | `SystemInstallEngine` (nyata) dan `VirtualEngine` (titik sambung) |
| `MainActivity.kt` | UI |

## BATASAN PENTING (baca)
- **Kode ini belum dikompilasi/diuji di perangkat** (tidak ada Android SDK di lingkungan pembuatan).
  Kemungkinan perlu perbaikan kecil saat pertama kali build.
- Aplikasi biasa **tidak bisa** membuat game 64-bit berjalan di CPU 32-bit, atau game 32-bit di
  CPU 64-bit-only. Itu butuh container/virtualisasi (mis. berbasis VirtualApp) plus runtime
  32-bit atau penerjemah ARM. `VirtualEngine` adalah tempat menyambungkannya; saat ini
  `isAvailable() = false`. Game yang ABI-nya cocok dengan CPU berjalan lewat `SystemInstallEngine`.
- Profil spesifikasi (RAM/core/resolusi/FPS) ditulis ke `<game>/profile.json`. Efek nyatanya
  baru ada bila engine virtual memakainya (spoof `Build.*`, resolusi, dsb). Pada mode pemasangan
  sistem profil hanya dicatat.
- Android 13+ memblokir penulisan ke `Android/obb` & `Android/data` oleh aplikasi biasa. Data/OBB
  tetap disalin ke penyimpanan ZyyrLauX (sandbox), tapi tidak ke folder sistem. Di Android 10
  akses file lebih terbatas.
