# Cloudstreamque

Repository provider CloudStream.

## Provider

- **OtakuDesu Digital** — https://otakudesu.digital/

## Fitur

- Katalog update terbaru, trending, ongoing, completed, movie, dan semua anime.
- Pencarian judul.
- Poster, sinopsis, genre, dan metadata.
- Daftar episode berdasarkan tautan episode yang tersedia pada halaman anime.
- Penerusan tautan player/embed publik melalui extractor CloudStream. Tidak melakukan bypass DRM atau proteksi akses.

## Build

Memerlukan JDK 17 dan Android SDK.

```bash
gradle :OtakuDesuDigital:make
gradle make makePluginsJson
```

Paket `.cs3` dipublikasikan melalui GitHub Actions setelah proses build berhasil.
