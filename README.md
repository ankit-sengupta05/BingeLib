# BingLib

A modern Android anime, series, and movie streaming & offline-first library app with an **Apple Liquid Glass** UI, **Netflix-style** discovery & season browsing, and a **multi-thread chunked download engine**.

## Key Features
- **Apple Liquid Glass UI**: Floating translucent bottom dock (`NavigationPill`) with circular universal search, frosted glass cards, and adaptive portrait/landscape layouts.
- **Netflix-Style Home & Discover**: Auto-advancing hero wallpaper slider, Trending Now (`#1..#N`), New Releases, Popular Series, Movies & Specials, per-extension catalogs, and **See More** grids.
- **Multi-Package & Multi-Thread Chunked Downloader**: Concurrent package downloads (`1–8`), HTTP `Range` (`1–16` threads per episode) writing to `.part` via `FileChannel`, atomic `.chunks.json` crash/restart persistence, HTML error-page rejection, and automatic per-chunk repair.
- **Individual Pause / Resume / Try Again**: Per-item controls with live `KB/s` / `MB/s` speed tracking.
- **Dedicated Downloads & Storage Overview**: Offline-ready series/seasons with individual season wallpapers, automatic random-frame episode thumbnails (`thumb.jpg`), per-episode & bulk-series delete, and SAF `UniFile` storage breakdown with Donut Pie Chart.
- **Portable Metadata (`series.json`)**: Relative-path metadata stored alongside downloaded media for seamless cross-device portability.

## Credits & License
- Highly inspired by [Animiru](https://github.com/animiruorg/Animiru) and compatible with Animiru extensions.
- Licensed under **GPL-3.0** (see [LICENSE](LICENSE)).
