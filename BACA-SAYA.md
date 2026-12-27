# Kamp untuk Android

Pemutar musik bergaya klasik. Folder musik cukup dipilih **sekali**, lalu diingat permanen.
Lagu dibaca langsung dari HP, **tidak disalin**, dan tidak perlu dipilih ulang setiap kali aplikasi dibuka.

## Cara pakai setelah terpasang

**Cara termudah:** buka **File → Add all music on this phone** (atau Pengaturan → *Read all music on this phone automatically*) lalu ketuk **Izinkan**. Kamp membaca semua lagu di HP, baik memori internal maupun kartu SD, tanpa batas jumlah, dan lagu baru otomatis ikut masuk. Nada dering dan rekaman suara tidak ikut.

Atau pilih folder tertentu:

1. Buka Kamp, ketuk **+ Folder**, lalu pilih folder musik Anda (misalnya `Music` atau `Download`). Ketuk **Gunakan folder ini** → **Izinkan**.
2. Semua lagu di folder itu, termasuk subfolder, langsung masuk playlist.
3. Tutup aplikasinya. Saat dibuka lagi, lagu sudah siap tanpa memilih ulang. Lagu baru yang Anda taruh di folder itu juga otomatis ikut masuk.

Tips:
- **+ Lagu** untuk memilih file satu per satu (juga diingat permanen).
- Lagu yang dihapus dari playlist tidak akan muncul lagi saat aplikasi dibuka. Pilih ulang foldernya kalau ingin mengembalikan.
- Musik tetap berjalan di latar belakang. Kontrol ⏮ ⏯ ⏭ ✕ ada di notifikasi, layar kunci, dan tombol headset.
- Izinkan **notifikasi** saat diminta. Di HP Xiaomi/Oppo/Vivo/Samsung, atur baterai Kamp ke **Tanpa batasan** supaya musik tidak dihentikan sistem.
- **Layar penuh**: tombol ⛶ di title bar Kamp (atau Pengaturan / Opsi) menyembunyikan bilah status dan navigasi. Geser dari tepi layar untuk memunculkannya sebentar.
- **Edit lagu** (jendela Album Art → Edit lagu…): ubah judul, artis, album, tahun, genre, deskripsi, dan cover dari galeri. Untuk file **MP3**, perubahan langsung ditulis ke file musiknya. Kalau muncul pesan *tidak ada izin tulis*, tambahkan lagi foldernya lewat **File → Tambah folder** (sekali saja) supaya Kamp mendapat izin menulis.
- Bahasa aplikasi: **English** (bawaan) atau **Bahasa Indonesia**, di Pengaturan.
- Untuk koleksi besar, tambahkan lagu lewat **File → Tambah folder**, bukan satu per satu: Android hanya mengingat izin untuk sekitar 128–512 file yang dipilih satu per satu.
- Tombol **Kembali** di HP tidak menghentikan musik; aplikasi hanya pindah ke belakang. Menggeser Kamp dari daftar aplikasi terbaru akan menghentikan musik.

## Cara membuat APK

### Pilihan A: langsung di HP (aplikasi AndroidIDE)
1. Pasang **AndroidIDE** (gratis, dari GitHub/F-Droid) atau turunannya seperti **Android Code Studio**.
2. Ekstrak file zip proyek ini ke penyimpanan HP.
3. Di AndroidIDE: **Open project** → pilih folder `Kamp-Android-java8`.
4. Tunggu proses sinkronisasi (butuh internet saat pertama kali), lalu ketuk **Build** (ikon palu / Run) → pilih **debug**.
5. APK ada di `app/build/outputs/apk/debug/app-debug.apk`. Buka file itu untuk memasang.

### Pilihan B: GitHub (otomatis, tanpa memasang apa pun)
1. Buat repositori baru di GitHub, lalu unggah seluruh isi folder ini (lebih mudah dari browser komputer).
2. Buka tab **Actions** → workflow **Build Kamp APK** berjalan otomatis (atau ketuk **Run workflow**).
3. Setelah selesai (± 3–5 menit), unduh **Kamp-apk** di bagian *Artifacts*, ekstrak, lalu pasang `app-debug.apk` di HP.

### Pilihan C: Android Studio di komputer
Buka folder ini di Android Studio → **Build → Build APK(s)**.

Saat memasang, Android mungkin meminta izin **"Instal aplikasi tidak dikenal"** untuk aplikasi yang membuka APK (file manager/browser). Itu normal untuk APK buatan sendiri.

## Isi proyek
- `app/src/main/assets/index.html`: tampilan dan pemutar Kamp (sama dengan versi web).
- `app/src/main/java/com/kamp/player/MainActivity.java`: jembatan ke Android, yaitu izin folder permanen (Storage Access Framework) dan pemutaran langsung dari file.
- Tidak butuh izin internet dan tidak butuh izin penyimpanan luas; akses hanya ke folder/file yang Anda pilih.

Lisensi pihak ketiga: font piksel dari 98.css (MIT) dan jsmediatags (BSD), lihat file LICENSE di `assets`.

## Fitur baru

- **Jeda otomatis** saat headset dicabut atau Bluetooth terputus.
- Saat ada telepon atau aplikasi lain memutar suara, WebView Android sendiri yang menjeda musik.
- **Baca semua lagu di HP**: kalau izin "Musik dan audio" pernah ditolak permanen, Kamp membuka halaman pengaturan aplikasi; izinkan di sana lalu kembali ke Kamp.
- **Widget layar utama** (tekan lama layar utama → Widget → Kamp): judul lagu + tombol ⏮ ⏯ ⏭.
- **Sleep timer** (menu Play), **kecepatan putar** 0,75×–1,5×, **crossfade** 3/5/8 detik (Pengaturan).
- **Lirik**: menu View → Lyrics. Dibaca dari tag MP3 atau file `.lrc` bernama sama di folder lagu; bisa juga memuat `.lrc` manual. Lirik `.lrc` bertanda waktu ikut bergulir.
- **Jelajahi artis & album**, **ekspor/impor playlist .m3u**, **preset EQ sendiri**, **mode mini**.
- Posisi lagu terakhir disimpan dan dilanjutkan saat aplikasi dibuka lagi.
