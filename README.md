# Cloudstreamque

Repository ekstensi CloudStream untuk anime dan donghua dengan subtitle Indonesia.

## Daftar provider

| Provider | Konten |
|---|---|
| AnimeKU | Anime / Movie (dipertahankan) |
| Alqanime | Anime / Donghua |
| Anichin | Donghua |
| Animasu | Anime / Donghua |
| Animein | Anime (API) |
| AnimeSail | Anime / Donghua |
| Animexin | Donghua |
| AnoBoy | Anime |
| Donghub | Donghua |
| Dubbindo | Anime / Movie / Series |
| Kuramanime | Anime |
| Kuronime | Anime |
| Nimegami | Anime |
| NontonAnimeID | Anime |
| OtakuDesu | Anime |
| Samehadaku | Anime |
| Winbu | Anime / Donghua / Movie / Series |

**NekoPoi tidak disertakan.** Sebanyak 16 provider dari AnimeX ditambahkan; AnimeKU yang sudah ada tetap dipertahankan.

## Instalasi

Tambahkan repository ini di CloudStream:

`https://raw.githubusercontent.com/Basith919/Cloudstreamque/builds/repo.json`

## Build

Gunakan JDK 21 dan Gradle. Jalankan `gradle make makePluginsJson` dari root repository. GitHub Actions membangun seluruh 17 modul pada Pull Request; hasil `.cs3` dan `plugins.json` diterbitkan ke branch `builds` setelah perubahan masuk ke `main`.

## Lisensi dan atribusi

Provider yang diimpor berasal dari [HatsuneMikuUwU/AnimeX](https://github.com/HatsuneMikuUwU/AnimeX). README upstream menyatakan GNU GPL versi 3 atau versi lebih baru (GPL-3.0-or-later). Header sumber dan atribusi penulis pada modul upstream dipertahankan. Lihat `LICENSE` dan `NOTICE.md`.

AnimeKU adalah modul yang telah ada di Cloudstreamque dan tetap dipertahankan.