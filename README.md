# Cloudstreamque

Repository provider CloudStream.

## Provider

- **OtakuDesu Digital** — https://otakudesu.digital/
- **AnimeKU** — https://animeku.tv/

## Fitur

- Katalog dan pencarian anime.
- Kategori Movie AnimeKU menggunakan rute `/type-anime/movie/`.
- Poster, sinopsis, genre, dan metadata.
- Daftar episode berdasarkan tautan episode yang tersedia pada halaman anime.
- Penerusan tautan player/embed publik melalui extractor CloudStream. Tidak melakukan bypass DRM atau proteksi akses.

## Build

Memerlukan JDK 17 dan Android SDK.

```bash
gradle :OtakuDesuDigital:make
gradle :AnimeKU:make
gradle make makePluginsJson
```

Paket `.cs3` dipublikasikan melalui GitHub Actions setelah proses build berhasil.
