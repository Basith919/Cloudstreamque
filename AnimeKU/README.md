# AnimeKU CloudStream Provider

Provider terpisah untuk https://animeku.im/

## Fitur
- Katalog beranda, semua anime, episode terbaru, ongoing, dan movie.
- Pencarian judul.
- Poster, judul, sinopsis, genre, dan detail anime.
- Daftar episode dari tautan episode yang dipublikasikan situs.
- Deteksi tautan iframe/video/player dan penerusan ke extractor CloudStream.

## Catatan
Website AnimeKU tidak dapat diinspeksi langsung dari lingkungan build saat pembuatan provider ini. Karena itu, selector dan pola URL dibuat dengan beberapa fallback umum untuk katalog Next.js/HTML dan perlu divalidasi lewat build serta pengujian aplikasi. Provider tidak melewati DRM, login, atau proteksi akses.
