# NERO AI Studio — Aplikasi Android

Aplikasi pemantau limit 10 akun Muse, tersambung ke resepsionis
Cloudflare Worker NERO AI Studio.

Resepsionis: `https://nero-ai-studio.arizalfirmansyah04.workers.dev`

## Fitur

- Daftar 10 slot akun dengan avatar inisial berwarna, nama, status
  online/offline, persentase sisa dan terpakai, serta bar sisa limit
  hijau, kuning, atau merah.
- Keterangan "Limit habis" dan waktu reset dalam zona Asia/Jakarta (WIB).
- Panel "Pakai berikutnya": rekomendasi akun dengan sisa limit terbesar.
- Pengingat "VPN Belum aktif" saat aplikasi dibuka.
- Saran region video generator berlabel "Belum terverifikasi".
- Tombol Segarkan dan penanda kapan data terakhir diambil.
- Data terakhir tetap ditampilkan bila resepsionis tidak terjangkau.
- Pesan kesalahan bahasa Indonesia yang jelas bila kunci belum diisi,
  kunci ditolak, atau resepsionis tidak terjangkau.

## Keamanan kunci admin

- Kunci admin **tidak** ditanam di kode aplikasi dan tidak ada di proyek ini.
- Saat pertama dibuka, buka **Pengaturan**, tempel kunci admin sekali,
  lalu ketuk **Simpan kunci**.
- Kunci disimpan terenkripsi AES-GCM dengan Android Keystore di ponsel.
- Kunci tidak pernah ditampilkan lagi setelah disimpan.
- Di Pengaturan juga ada tombol **Hapus kunci** untuk menghapusnya
  dari ponsel.
- Jangan membagikan kunci admin ke siapa pun dan jangan menempelnya
  di chat.

## Cara membuka proyek di Android Studio

1. Pasang Android Studio di laptop atau komputer dari
   `https://developer.android.com/studio`.
2. Ekstrak paket zip proyek ini.
3. Di Android Studio pilih **Open**, lalu pilih folder `android`
   hasil ekstrak.
4. Tunggu Android Studio mengunduh Gradle dan SDK yang dibutuhkan
   (butuh internet pada kali pertama).
5. Jika Android Studio menawarkan membuat Gradle wrapper, terima saja.

Catatan: paket ini menyertakan `gradle/wrapper/gradle-wrapper.properties`,
tetapi file biner `gradle-wrapper.jar` dan skrip `gradlew` dibuat oleh
Android Studio saat proyek dibuka, karena lingkungan pembuat proyek ini
tidak memiliki Java maupun Android SDK.

## Cara membangun APK

Di Android Studio:

1. Menu **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
2. Tunggu proses selesai, lalu ketuk **locate** pada pemberitahuan.
3. File APK debug ada di
   `app/build/outputs/apk/debug/app-debug.apk`.

APK debug ini cukup untuk dipasang di ponsel sendiri. Untuk dibagikan
ke orang lain atau diunggah ke Play Store, buat APK/AAB release yang
ditandatangani kunci milikmu sendiri lewat
**Build → Generate Signed App Bundle / APK**.

## Cara memasang APK di ponsel

1. Kirim file `app-debug.apk` ke ponsel, misalnya lewat kabel USB,
   Google Drive, atau aplikasi pesan ke diri sendiri.
2. Ketuk file APK di ponsel.
3. Android akan meminta izin memasang aplikasi dari sumber ini,
   karena APK tidak berasal dari Play Store. Izinkan hanya untuk
   aplikasi pengelola file atau browser yang kamu pakai membuka APK.
4. Ketuk **Pasang**, lalu buka **NERO AI Studio**.
5. Buka **Pengaturan**, tempel kunci admin, ketuk **Simpan kunci**.
6. Kembali ke layar utama dan ketuk **Segarkan**. Pekerja terdaftar
   seperti Nero dan Momo akan tampil otomatis.

## Batasan jujur

- APK belum dibangun di lingkungan pembuat proyek ini karena tidak ada
  Java dan Android SDK di sana. Proyek sudah diperiksa strukturnya,
  tetapi bukti akhir adalah build pertama di Android Studio.
- Aplikasi hanya memantau. Ia tidak menyimpan sesi login Muse, tidak
  berpindah akun, dan tidak menjalankan video generator.
- Persentase limit bergantung pada laporan tiap pekerja ke resepsionis.
  Pekerja yang belum melaporkan limit tampil "belum diketahui".
- Status VPN di ponsel tidak bisa dibuktikan aplikasi ini, jadi
  pengingat VPN hanya pengingat, bukan pemeriksaan.
- Saran region belum terverifikasi sampai daftar resminya dipastikan.
- Setiap pembaruan aplikasi dipasang ulang manual dari APK baru,
  kecuali nanti diterbitkan lewat Play Store.
