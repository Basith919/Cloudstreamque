# Multi-source Anime CloudStream Provider

Plugin Kotlin dengan empat provider katalog: KuramaAnime, AnimeInWeb, Samehadaku, dan Anichin (modul terpisah).

> Batas implementasi: proyek ini tidak mengekstrak atau mengagregasi stream dari host pihak ketiga. `loadLinks()` sengaja mengembalikan `false`. Integrasi pemutaran, multi-server, dan subtitle memerlukan API atau sumber media yang secara eksplisit dimiliki atau diizinkan untuk didistribusikan.

## Provider

- **KuramaAnime** — `https://v10.kuramanime.blog`
- **AnimeInWeb** — `https://animeinweb.com`
- **Samehadaku** — `https://samehadaku.casa`
- **Anichin** — `https://anichin.moe` (modul mandiri di folder `Anichin/`)

AnimeInWeb tidak dapat diverifikasi secara langsung saat integrasi dilakukan; situs terindeks sebagai halaman pemeliharaan. Provider ditambahkan sebagai integrasi katalog awal dengan selector HTML generik. Search, kategori, dan detail perlu diuji kembali ketika situs menyajikan halaman normal. Tidak ada API proxy privat atau secret tidak terdokumentasi yang digunakan.

## Fitur dan status

- Provider CloudStream 3 berbahasa Indonesia.
- Katalog beranda dan kategori (selector awal; perlu validasi DOM).
- Search dengan deteksi form HTML (bergantung pada struktur situs).
- Pagination generik melalui parameter `page`.
- Metadata halaman detail dan daftar episode pada Samehadaku.
- Belum tersedia: pemutaran video, multi-server, dan subtitle.
- Semua kategori situs belum dijamin terpetakan; rute kategori harus diverifikasi terhadap situs aktual.

## Struktur

```text
.
├── .github/workflows/build.yml
├── KuramaAnime/
│   ├── build.gradle.kts
│   └── src/main/kotlin/com/kuramaanime/\n│       ├── KuramaAnime.kt\n│       └── AnimeInWeb.kt
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

## Build lokal

Prasyarat: JDK 17, Android SDK, dan Gradle yang kompatibel dengan CloudStream Gradle plugin.

```bash
gradle :KuramaAnime:make
gradle :Anichin:make
```

File plugin `.cs3` dihasilkan oleh task plugin CloudStream jika konfigurasi dan dependency berhasil diselesaikan. Periksa tab **Actions** untuk hasil CI.

## GitHub Actions

Workflow **Build CloudStream plugin** berjalan pada push ke `main` dan dapat dijalankan manual. Workflow mengunggah artifact build bila file `.cs3` berhasil dibuat.

## Catatan pemeliharaan

Situs dapat mengubah HTML, endpoint, dan pagination sewaktu-waktu. Selector pada provider merupakan fallback awal dan wajib diuji. Jangan menambahkan bypass DRM, login berbayar, paywall, anti-bot, atau token proteksi. Gunakan hanya metadata dan media yang boleh diakses serta didistribusikan.

Sumber proyek: https://github.com/recloudstream/cloudstream
