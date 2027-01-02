# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | **Bahasa Indonesia** | [Türkçe](README.tr.md) | [Español](README.es.md)

Vector Broadcast Guard adalah modul libxposed headless (tanpa antarmuka) untuk Vector resmi. Modul ini tidak memiliki ikon peluncur maupun UI aplikasi; berjalan di latar belakang untuk membersihkan pendaftaran broadcast receiver yang sudah terputus dan menjaga APK modul tetap terlihat oleh daemon Vector setelah pemasangan inkremental ADB. Vector sendiri tidak diubah.

## Fitur utama

- **Pembersihan receiver** — saat receiver Vector terputus, Guard menghapus pendaftaran lamanya di Android agar tidak memicu pengecualian di proses sistem ketika Android mengirim siaran ke receiver yang terputus saat pemasangan atau pembaruan aplikasi.
- **Pencerminan dan verifikasi APK** — pemantau di sisi sistem memberi tahu Guard saat aplikasi dipasang atau diperbarui. Jika pemasangan inkremental ADB membuat APK modul tak terlihat oleh daemon Vector, Guard menggunakan akses root untuk mencerminkan APK ke mount namespace daemon dan memverifikasi salinannya terhadap berkas asli.
- **Pemeliharaan dan pembersihan cermin** — Guard mempertahankan cermin melewati soft reboot selama daemon tetap aktif, serta menghapus salinan usang pada pembaruan penuh normal atau saat modul dihapus sepenuhnya.
- **Dukungan muat ulang panas (Hot reload)** — pembaruan Vector Broadcast Guard sendiri dapat menerapkan ulang hook secara aman melalui hot reload Vector.

Apakah suatu modul dapat langsung hot reload setelah pembaruan juga bergantung pada dukungan modul tersebut.

## Persyaratan

- Android 17 (API 37) atau lebih baru pada `arm64-v8a` (`minSdk = 37`, `targetSdk = 37`)
- Vector resmi (libxposed API 102)
- Cakupan diatur ke kerangka sistem (`system`)
- Akses root diperlukan untuk mencerminkan APK setelah pemasangan inkremental.

## Pemasangan

1. Pasang APK rilis bertanda tangan dari [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases).
2. Aktifkan **Vector Broadcast Guard** di daftar modul Vector dan terapkan ke kerangka sistem (`system`).
3. Lakukan soft reboot agar kerangka sistem memuat modul.
4. Berikan akses root kepada **Vector Broadcast Guard** di KernelSU atau pengelola root lainnya.

Karena modul ini bersifat headless, tidak ada ikon aplikasi pengaturan yang muncul di layar utama setelah pemasangan.

## Bahasa yang didukung

Vector Broadcast Guard adalah modul headless tanpa UI aplikasi, tetapi dokumentasi README tersedia dalam **10 bahasa**:

- Jepang, Inggris, Korea, Tionghoa Sederhana, Tionghoa Tradisional, Rusia, Portugis (Brasil), Indonesia, Turki, dan Spanyol

Gunakan bilah pemilih bahasa di bagian atas halaman untuk membaca dokumentasi dalam bahasa pilihan Anda.

## Kompatibilitas dan perlindungan bootloop

**Analisis DexKit per fitur** — Guard memeriksa struktur metode target untuk tiap fitur dan hanya mengaktifkan fitur yang lolos pemeriksaan, tanpa batasan model perangkat atau nomor build tertentu. Startup normal memakai ulang cache permanen dan hanya menganalisis ulang ketika cache tidak valid lagi (misalnya setelah pembaruan OS, firmware, atau modul).

**Perlindungan bootloop** — `SystemServerCrashGuard` menyimpan status startup `system_server` dan menandainya sehat 50 detik setelah mulai. Jika berhenti sebelum waktu tersebut tiga kali berturut-turut dengan tiap jeda mulai ulang dalam 600 detik, Guard otomatis melewati pendaftaran hook mulai startup berikutnya. Pendaftaran hook aktif kembali otomatis saat versi modul, `Build.FINGERPRINT` OS, atau penghitung reset (`resetEpoch`) berubah.

## Build

Build rilis memakai R8 untuk mengecilkan kode DEX dan sumber daya serta hanya menyertakan pustaka native `arm64-v8a`, sehingga memperkecil ukuran APK dan penggunaan memori DEX residen di proses sistem.

Jalankan pengujian unit dan lint, lalu bangun APK rilis tanpa tanda tangan:

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

Untuk membangun, menandatangani dengan kunci lokal, dan memverifikasi APK, jalankan:

```sh
tools/build-release.sh
```

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
