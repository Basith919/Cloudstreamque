# Multi-source Anime CloudStream Provider

Kumpulan provider katalog anime CloudStream: KuramaAnime, AnimeInWeb, Samehadaku, dan Anichin. Samehadaku dan Anichin tersedia sebagai modul terpisah.

> Batas implementasi: proyek ini tidak mengekstrak atau mengagregasi stream dari host pihak ketiga. `loadLinks()` sengaja mengembalikan `false`. Integrasi pemutaran memerlukan API atau sumber media yang secara eksplisit dimiliki atau diizinkan untuk didistribusikan.

## Provider

- **KuramaAnime** — `https://v10.kuramanime.blog`
- **AnimeInWeb** — `https://animeinweb.com`
- **Samehadaku** — `https://samehadaku.casa` (modul mandiri di folder `Samehadaku/`)
- **Anichin** — `https://anichin.moe` (modul mandiri di folder `Anichin/`)

## Fitur dan status

- Provider CloudStream 3 berbahasa Indonesia.
- Katalog publik, pencarian, poster, metadata detail, dan daftar episode jika tersedia pada struktur HTML situs.
- Selector HTML bersifat adaptif awal dan perlu diuji terhadap perubahan situs.
- Belum tersedia: pemutaran video, ekstraksi multi-server, dan subtitle.
- Tidak menggunakan API privat, token proteksi, atau bypass DRM.

## Struktur

```text
.
├── .github/workflows/build.yml
├── KuramaAnime/
├── Anichin/
├── Samehadaku/
├── build.gradle.kts
└── settings.gradle.kts
```

## Build lokal

Prasyarat: JDK 17, Android SDK, dan Gradle yang kompatibel dengan CloudStream Gradle plugin.

```bash
gradle :KuramaAnime:make
gradle :Anichin:make
gradle :Samehadaku:make
```

File plugin `.cs3` dihasilkan oleh task plugin CloudStream jika konfigurasi dan dependency berhasil diselesaikan. Periksa tab **Actions** untuk hasil CI.

## GitHub Actions

Workflow build berjalan pada push ke `main` dan dapat dijalankan manual. Workflow mengunggah artifact build bila file `.cs3` berhasil dibuat.

## Catatan pemeliharaan

Situs dapat mengubah HTML, endpoint, dan pagination sewaktu-waktu. Selector pada provider wajib diuji. Gunakan hanya metadata dan media yang boleh diakses serta didistribusikan.

Sumber proyek: https://github.com/recloudstream/cloudstream
