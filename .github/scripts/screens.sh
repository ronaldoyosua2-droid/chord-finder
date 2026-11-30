#!/bin/bash
# Ambil SS aplikasi di emulator. Hasil: shots/*.png
set -x
PKG=com.ronald.chordfinder
mkdir -p shots
adb root; sleep 3
adb wait-for-device
adb install -r out/app.apk
adb shell settings put system screen_off_timeout 600000
adb shell input keyevent 82

shot() { sleep "${2:-3}"; adb exec-out screencap -p > "shots/$1.png"; }

tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys
t=sys.argv[1]; x=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    tm=re.search(r'text="([^"]*)"', n)
    import html
    v = html.unescape(tm.group(1)).lower() if tm else ''
    if tm and (v.startswith(t.lower()) or (len(t) > 4 and t.lower() in v)):
        a=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2, (a[1]+a[3])//2); break
PY
)
  [ -n "$b" ] && adb shell input tap $b
}

# Ketuk tombol yang teksnya cocok penuh dengan regex (mis. tombol "Do = D", bukan isi lagu)
tap_re() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys,html
t=sys.argv[1]; x=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    tm=re.search(r'text="([^"]*)"', n)
    if tm and re.fullmatch(t, html.unescape(tm.group(1)).strip()):
        a=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2, (a[1]+a[3])//2); break
PY
)
  [ -n "$b" ] && adb shell input tap $b
}

# Tekan lama tombol yang teksnya cocok penuh dengan regex
lp_re() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys,html
t=sys.argv[1]; x=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    tm=re.search(r'text="([^"]*)"', n)
    if tm and re.fullmatch(t, html.unescape(tm.group(1)).strip()):
        a=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2, (a[1]+a[3])//2); break
PY
)
  [ -n "$b" ] && adb shell input swipe $b $b 1200
}

# Buka menu samping (garis kuning di tepi kiri, content-desc "Buka menu") lalu pilih halaman
open_menu() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  b=$(python3 - <<'PY'
import re
x=open('ui.xml',encoding='utf-8').read()
m=re.search(r'content-desc="Buka menu"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
if m:
    a=list(map(int,m.groups())); print((a[0]+a[2])//2, (a[1]+a[3])//2)
PY
)
  [ -n "$b" ] && adb shell input tap $b
  sleep 1
}
# Item menu: cocok persis, ambil yang TERAKHIR (judul halaman juga bisa bertuliskan "📚 Koleksi")
go_page() {
  open_menu
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys,html
t=sys.argv[1]; x=open('ui.xml',encoding='utf-8').read(); last=None
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    tm=re.search(r'text="([^"]*)"', n)
    if tm and re.fullmatch(r'.{1,3}'+re.escape(t), html.unescape(tm.group(1)).strip()):
        a=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]*)"',n).group(1))))
        last=((a[0]+a[2])//2, (a[1]+a[3])//2)
if last: print(*last)
PY
)
  [ -n "$b" ] && adb shell input tap $b
  sleep 1
}

# 1. Layar awal + panduan layar utama (pemasangan baru, tema AMOLED bawaan)
adb shell am start -W -n $PKG/.MainActivity
shot 01-awal 4
tap_re "Lanjut"; shot 01b-panduan-2 1.5
tap_re "Lanjut"; shot 01c-panduan-3 1.5
tap_re "Lanjut"; shot 01d-panduan-4 1.5
tap_re "Selesai"; sleep 1

# 2. Pencarian Google (diutamakan JRChord & PsalmNote)
adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "'https://www.google.com/search?hl=id&q=chord+Ajaib+Kau+Tuhan+(site:jrchord.com+OR+site:psalmnote.com)'" \
  -n $PKG/.MainActivity
shot 02-cari 10

# 3. Buka halaman JRChord -> chord diambil otomatis
adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "https://www.jrchord.com/ajaib-kau-tuhan-jpcc-worship" \
  -n $PKG/.MainActivity
shot 03-jrchord 14
# Panduan layar lagu: coba tombol Do (pilihan a), lalu lanjut
tap_re "Do = [A-G][b#]?"
shot 03b-coba-do 2
adb shell input keyevent 4
shot 03c-panduan-tekan-lama 2.5
tap_re "Lanjut"; shot 03d-panduan-youtube 1.5
tap_re "Lanjut"; shot 03e-panduan-metronom 1.5
tap_re "Lanjut"; shot 03f-panduan-simpan 1.5
tap_re "Selesai"; sleep 1

# 4. PsalmNote
adb shell input keyevent 4; sleep 1
adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "https://www.psalmnote.com/" \
  -n $PKG/.MainActivity
shot 04-psalmnote 10

# 5. Lagu contoh (lirik buatan): tanda M/m + modulasi
adb shell input keyevent 4; sleep 1
SONG="$(cat .github/scripts/contoh.txt)"
adb shell "am start -W -n $PKG/.SongActivity --es title 'Lagu Contoh' --es query 'Ajaib Kau Tuhan JPCC Worship' --es text '$SONG'"
shot 05-angka-mm 8
# Tombol Scroll: ikon saja, membesar saat menggulir
tap_re "⇣"
shot 05b-scroll-aktif 1.5
tap_re "❚❚ Jeda"; sleep 1
adb shell input swipe 540 900 540 2200 300; sleep 1
adb shell input swipe 540 1700 540 900 400
shot 06-modulasi 2

# 6b. Jembatan chord: tekan lama baris "D(2M) G(5)"
adb shell input swipe 540 2400 540 900 300; sleep 1
adb shell input swipe 540 900 540 2200 300; sleep 1
adb shell input swipe 200 1096 200 1096 1000
shot 10-menu-baris 2
tap_text "✎"
sleep 1
adb shell input text "G/B%sC#dim"
shot 11-jembatan-dialog 2
tap_text "Simpan"
shot 12-jembatan 2

# 6c. Metronom
tap_text "♩"
shot 13-metronom-panel 2
tap_text "▶ Mulai"
shot 14-hitungan 1.2
sleep 5
shot 15-metronom-jalan 0.5
adb shell input tap 956 566
shot 16-setelah-stop 1.5

# 7. Putar YouTube
tap_re "▶"
shot 07-youtube 12

# 8. Pilih video lain
tap_text "Ganti video"
shot 08-pilih-video 8
adb shell input keyevent 4; sleep 1

# 9. Simpan + bintang, lalu buka Koleksi
tap_text "✕"; sleep 1
tap_text "Simpan"; sleep 1
tap_text "☆"; sleep 1
adb shell input keyevent 4; sleep 2
open_menu
shot 09b-menu-samping 1.5
adb shell input keyevent 4; sleep 1
go_page "Koleksi"
shot 09-koleksi 3

# 17+. Daftar ibadah (data contoh)
adb shell am force-stop $PKG
mkdir -p seed && python3 .github/scripts/seed.py seed
D=/data/data/$PKG/files
adb shell mkdir -p $D
adb push seed/songs.json $D/songs.json
adb push seed/setlists.json $D/setlists.json
U=$(adb shell stat -c %u /data/data/$PKG | tr -d '\r')
adb shell chown $U:$U $D/songs.json $D/setlists.json
adb shell rm -f /data/data/$PKG/shared_prefs/prefs.xml
adb shell restorecon -R $D || true
adb shell am start -W -n $PKG/.MainActivity
# Pengguna lama: tanpa panduan, hanya kartu "Diperbarui"
shot 26-diperbarui 3
tap_re "OK"; sleep 1
go_page "Daftar ibadah"
shot 17-daftar-ibadah 2
tap_text "Minggu,"
shot 18-isi-daftar 2
tap_text "▶ Mulai"
shot 19-lagu-di-daftar 4
tap_text "3 ›"; sleep 1
tap_text "2 ›"
shot 20-lagu-3-kunci-daftar 4
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
adb shell am start -W -n $PKG/.MainActivity
sleep 1
tap_text "⋮"
shot 21-menu-ekspor 1.5
adb shell input keyevent 4

# 22+. Tombol Do (main di kunci) + menu update
go_page "Koleksi"
tap_text "Gloria Contoh"
shot 22-gloria-migrasi 3
adb shell input tap 380 2091
shot 23-main-di-kunci 2
adb shell input keyevent 4; sleep 1
# + Daftar
tap_text "+ Daftar"
shot 40-plus-daftar 1.5
adb shell input keyevent 4; sleep 1
# Layar penuh + Chord saja
tap_text "⛶"; sleep 2
# Android menampilkan pesan "Viewing full screen" sekali; tutup dulu
tap_re "Got it|Mengerti|OK"; sleep 1
shot 37-layar-penuh 1
adb shell input tap 540 1000
shot 38-bar-kecil 0.8
tap_text "Chord saja"
shot 39-chord-saja 1.5
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
tap_text "⋮"
shot 24-menu-update 1.5
tap_text "Apa yang baru"
shot 25-apa-yang-baru 2
adb shell input keyevent 4; sleep 1

# Tentang (daftar fitur eksperimental)
tap_text "⋮"; sleep 1
tap_text "Tentang"
shot 27-tentang 1.5
adb shell input keyevent 4; sleep 1

# Tema: AMOLED -> Biasa -> AMOLED
tap_text "⋮"; sleep 1
tap_text "Tema:"
shot 28-tema-pilih 1.5
tap_text "Biasa"
shot 29-tema-biasa 3
tap_text "⋮"; sleep 1
tap_text "Tema:"; sleep 1
tap_text "AMOLED"; sleep 3

# Ulang panduan
tap_text "⋮"; sleep 1
tap_text "Panduan"
shot 30-ulang-panduan 2

# 31+. AI tempo: suara metronom diambil langsung dari HP.
# Saat metronom jalan, uiautomator tidak bisa membaca layar (animasi terus), jadi posisi tombol dicatat dulu saat diam.
xy_re() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml ui.xml >/dev/null
  python3 - "$1" <<'PY'
import re,sys,html
t=sys.argv[1]; x=open('ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    tm=re.search(r'text="([^"]*)"', n)
    if tm and re.search(t, html.unescape(tm.group(1)).strip()):
        a=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]*)"',n).group(1))))
        print((a[0]+a[2])//2, (a[1]+a[3])//2); break
PY
}
adb shell pm grant $PKG android.permission.RECORD_AUDIO || true
tap_text "Lewati panduan"; sleep 1
go_page "Koleksi"
tap_text "Lagu Contoh"; sleep 3
tap_text "Lewati panduan"; sleep 1
# Buka video (di emulator YouTube menolak diputar: tutup pesan kesalahannya)
tap_re "▶"; sleep 12
adb shell input keyevent 4; sleep 1
M=$(xy_re "^(♩ ?[0-9]+|♩ Metronom)$"); echo "metro $M"
adb shell input tap $M; sleep 2
D=$(xy_re "Deteksi$"); G=$(xy_re "^▶ Mulai$"); echo "deteksi $D mulai $G"
adb shell input tap $D; sleep 2
L=$(xy_re "^📱 Langsung dari HP$"); S=$(xy_re "^(Mulai|MULAI)$"); echo "langsung $L ok $S"
adb shell input keyevent 4; sleep 1
adb shell input tap $G; sleep 4
adb shell input swipe $M $M 1200; sleep 2
adb shell input tap $D; sleep 2
shot 31-pilih-sumber 0.5
adb shell input tap $L; sleep 1
adb shell input tap $S; sleep 3
shot 32-izin-android 0.5
P=$(xy_re "^(Start|Start now|Mulai|Mulai sekarang)$"); echo "izin $P"
# Tombol START dialog Android (posisi tetap di emulator 1080x2400 bila layar tidak terbaca)
[ -n "$P" ] && adb shell input tap $P || adb shell input tap 875 1667
shot 33-memutar-video 3
shot 33b-mendengar 9
sleep 16
shot 34-hasil-ai 4
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
adb shell input tap $M; sleep 1
adb shell input keyevent 4; sleep 1

# 35. Log aplikasi
adb shell am start -W -n $PKG/.MainActivity; sleep 1
adb shell input keyevent 4; sleep 1
adb shell am start -W -n $PKG/.MainActivity; sleep 2
tap_text "⋮"; sleep 1
tap_text "Log aplikasi"
shot 35-log 2
tap_text "AI tempo"
shot 36-log-ai 1.5

adb logcat -d -t 300 > shots/logcat.txt
ls -la shots
