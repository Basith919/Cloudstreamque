# Anichin CloudStream Provider

Standalone CloudStream 3 module for the public catalogue at https://anichin.moe/.

## Included
- Beranda / episode terbaru
- Daftar donghua
- Update terbaru
- Search via public WordPress search URL
- Detail judul, poster, sinopsis, dan metadata
- Daftar episode yang ditampilkan pada halaman judul
- Pagination dasar

## Build
From repository root:

```bash
gradle :Anichin:make
```

The generated `.cs3` artifact is produced by the CloudStream Gradle plugin when dependency resolution and compilation succeed.

## Scope
This module parses public catalogue metadata only. It does not resolve third-party video hosts, bypass DRM, access private APIs, or extract protected playback tokens. Playback and subtitle callbacks are intentionally not implemented.

Selectors are based on the public Anichin pages and should be rechecked if the site's theme/HTML changes.
