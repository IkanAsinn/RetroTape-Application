# RetroTape

Kamera video retro untuk Android. Terinspirasi dari aplikasi camcorder VHS klasik, tapi dengan tujuh format yang bisa dipilih.

| Format | Era | Resolusi sumber | Ciri khas |
|---|---|---|---|
| VHS | 1988 | 640x480, 30/60 fps | warna meleber, garis tracking, dropout, head switching |
| Hi8 | 1994 | 640x480, 30/60 fps | pita yang lebih bersih dan dingin |
| MiniDV | 2001 | 720x540, 30/60 fps | tepi tajam, interlace, blok rusak |
| 3GP Phone | 2004 | 176x144, 15 fps | kompresi DCT 8x8 sungguhan, suara 8 kHz |
| CCD Digicam | 2003 | 640x480, 30/60 fps | warna CCD, smear vertikal, cap tanggal oranye |
| Super 8 | 1974 | 720x540, 18 fps | grain, halation, debu, light leak, suara proyektor |
| CCTV | 1996 | 480x360, 10 fps | monokrom, bayangan tabung, dengung |

Frame rate bisa diturunkan per format (24, 18, 15, 12, 8, 5 fps) di MENU > VIDEO. Tombol PHOTO menyimpan frame yang sedang tampil sebagai JPEG di `Pictures/RetroTape`, juga saat merekam. Suara jepretannya bisa dimatikan di MENU > SUARA.

Fitur lain: titler (ketuk untuk menyalakan/mematikan, tahan untuk mengedit huruf, warna, animasi; geser langsung di viewfinder), tanggal bisa diatur, glitch sentuh dan guncang, menu gambar per format, impor video, suara retro, jeda, 4:3 dan 16:9, selfie, lampu, tombol volume sebagai zoom.

## Zoom

- `ZoomMotor` meniru motor zoom servo: selama tombol ditahan kecepatannya naik perlahan, lalu melambat saat dilepas dan menjelang batas.
- **Satu lensa** (bawaan): zoom dilakukan di GPU dari stream sensor sampai lebar 2600 px. Karena format retro hanya 144-540 baris, zoom awal tidak kehilangan detail, dan lensa tidak pernah berpindah.
- **Semua lensa**: `LensPlan` meminta lensa berikutnya sebelum dibutuhkan. Tiap frame diskalakan dengan `zoom total / zoom hardware frame itu`, jadi ukuran gambar tidak melompat kapan pun HP mengganti lensa. `LensAligner` mengukur selisih posisi dan warna antar lensa, lalu selisih itu dihilangkan perlahan bersama dissolve 0,2 detik.

## Build

Butuh JDK 17+ dan Android SDK 36. Minimum Android 10 (API 29).

```bash
./gradlew :app:assembleRelease
```

```bash
./gradlew :app:testDebugUnitTest
```

```bash
./gradlew :app:connectedDebugAndroidTest
```

Build release lokal memakai kunci debug, kecuali `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, dan `KEY_ALIAS` diisi di environment.

## Rilis

Naikkan `versionCode` dan `versionName` di `app/build.gradle.kts`, merge ke `main`, lalu buka Actions > Release > Run workflow. Tag `v<versionName>` dibuat otomatis. Push tag itu sendiri atau membuat rilis di halaman GitHub Releases juga bisa. Workflow `Release` membuat APK dan AAB bertanda tangan dan menerbitkannya di GitHub Releases. Secret yang dibutuhkan: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`.

## Struktur

- `app/src/main/assets/shaders` - efek tiap format (GLSL ES 3.0)
- `gl/` - EGL, pipeline efek, mesin render; `camera/` - Camera2 dan zoom; `record/` - encoder, audio retro, impor; `ui/` - badan kamera, menu, galeri
- `tools/bake_assets.py` - me-render semua tombol, material, dan kaset ke `res/drawable-nodpi`

Font: VT323, Silkscreen, Share Tech Mono, Barlow Condensed (SIL Open Font License 1.1, lihat `licenses/`).
