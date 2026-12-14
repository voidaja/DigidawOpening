# DigidawOpening

Plugin Paper untuk opening pengenalan member dengan perintah `/play`.
Tidak butuh Denizen, Citizens, maupun plugin lain.

## Kebutuhan server
- Paper 26.1 atau lebih baru (Java 25)

## Cara membuat file plugin (.jar)

### Cara 1: lewat GitHub (tanpa install apa pun)
1. Buat repositori baru di GitHub, lalu unggah seluruh isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions**, pilih workflow **Build**, tunggu sampai hijau.
3. Buka hasil run itu, unduh artifact **DigidawOpening**. Di dalamnya ada file `.jar`.

### Cara 2: di komputer sendiri
Pasang JDK 25 dan Maven, lalu jalankan `mvn package`. Hasilnya ada di `target/`.

## Pasang di server
1. Hapus script Denizen lama (`opening_play.dsc`) kalau sudah terpasang, supaya perintah `/play` tidak bentrok.
2. Taruh file `.jar` di folder `plugins/`, lalu restart server.
3. Bangun aula. Kamera berada di sisi SELATAN panggung. Sisakan ruang kosong: 12 blok ke selatan, 12 blok ke utara
   (tempat kerumunan masuk), 8 blok ke kiri dan kanan, dan 16 blok ke atas. Sarankan lantai emas 4x4 di tengah panggung.
4. Berdiri di tengah panggung (kaki di lantai), ketik `/play panggung`.
5. Tes singkat dengan 3 member pertama: `/play tes 3`. Kalau sudah cocok, putar semuanya dengan `/play`.

## Member diambil otomatis
Semua pemain yang pernah masuk ke server menjadi member, dari member 1 sampai member terakhir.
- Nomor member = urutan pertama kali masuk ke server (1 = yang paling awal).
- Kartu nama menampilkan "MEMBER n OF jumlah-semua-member".
- Teks di bawah nama diisi otomatis "Bergabung sejak [tanggal]". Bisa diganti per pemain dengan
  `/play kutipan [nama] [teks]`.
- Pemain yang diblokir (ban) dilewati. Pemain tertentu bisa disembunyikan dengan `/play kecualikan [nama]`.
- Skin tiap pemain disimpan otomatis saat dia masuk server. Untuk pemain lama yang belum tersimpan,
  jalankan `/play sinkron` (mengambil dari Mojang pelan-pelan, hanya untuk akun premium).
  Plugin juga menjalankannya sendiri 10 detik setelah server menyala.

## Perintah
| Perintah | Fungsi |
|---|---|
| `/play` | putar intro untuk dirimu (semua member) |
| `/play stop` | hentikan intro |
| `/play tes [jumlah]` | putar hanya beberapa member pertama untuk mencoba (OP) |
| `/play daftar` | lihat jumlah dan daftar member (OP) |
| `/play kutipan [nama] [teks]` | ganti teks di bawah nama; tanpa teks = kembali ke bawaan (OP) |
| `/play kecualikan [nama]` | sembunyikan atau tampilkan lagi seorang pemain (OP) |
| `/play sinkron` | ambil skin member yang belum tersimpan (OP) |
| `/play panggung` | simpan lokasimu sebagai tengah panggung (OP) |
| `/play reload` | muat ulang config (OP) |
| `/play reset` | hentikan semua sesi intro (OP) |

Izin: `digidaw.opening.play` (default semua pemain), `digidaw.opening.admin` (default OP).

## Pengaturan
Semua durasi, jarak, nama server, urutan, dan batas jumlah member ada di
`plugins/DigidawOpening/config.yml`.
- `urutan`: `bergabung` (default), `nama`, atau `acak`. Nomor member tetap mengikuti urutan bergabung.
- `maksimal`: batasi jumlah member yang ditampilkan (0 = semua).

Satu member memakai sekitar 6,6 detik, jadi 48 member sekitar 5 menit 20 detik.

## Adegan akhir: semua berkumpul
Setelah member terakhir, semua member berjalan masuk dari utara panggung dan berkumpul seperti kerumunan.
Kamera mulai rendah di depan, lalu naik memperlihatkan kerumunan dari atas, nama server muncul besar,
enam lampu sorot menyapu, ledakan kembang api dan konfeti turun. Jumlah yang ikut dibatasi `maks-kerumunan`
(default 48, kalau member lebih banyak diambil secara merata).

## Item di tangan
Setiap karakter memegang item bergantian: pedang berlian dengan perisai, beliung berlian, kapak besi dengan perisai,
pedang besi, beliung berlian dengan perisai, dan kapak berlian. Ayunan tangan saat emote memperlihatkan item itu
diayunkan. Daftarnya ada di `Intro.java` (`MAIN` dan `SHIELD`) kalau mau diganti.

## Efek
- Saat tiba di tempat emote muncul gelombang debu dan kilau di lantai.
- Dua lampu sorot (kerucut cahaya dari atas) menyinari karakter selama bergaya.
- Setiap pose diiringi ledakan kembang api warna-warni (bola atau cincin, dua warna acak) dengan suara
  kembang api Minecraft. Ledakan terus muncul selama pose, dan puncaknya di akhir pose.
- NPC, partikel, dan ledakan hanya terlihat oleh pemain yang sedang menonton, jadi beberapa pemain
  bisa menonton di saat yang sama.

## Catatan teknis
- NPC memakai entitas Mannequin bawaan Minecraft, jadi skin tampil penuh tanpa plugin NPC.
- Posisi pemain dan gamemode disimpan lebih dulu dan dipulihkan saat intro selesai, dihentikan, atau pemain
  masuk kembali setelah keluar di tengah intro.
