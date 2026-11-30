# Rencana optimasi lanjutan SB3Utage (setelah 1.0.7)

Disusun 2026-11-30 dari:
- riset CPU dan GPU semalam: `D:\basara_scratch\research_cpu\report.md` dan `research_gpu\report.md`, plus skrip dan putaran agy di folder yang sama;
- log tester hari ini: Redmi Note 10 Pro dan Galaxy A72 (Adreno 618), OPPO A16 (PowerVR GE8320).

Semua angka penghematan adalah **perkiraan**: belum ada profil 1.0.7 dari HP. Fase 0 menentukan urutan
sebenarnya.

---

## 1. Kondisi sekarang

| HP | SoC / GPU | Battle | Thread game per frame | GPU per frame | Batasnya |
|---|---|---|---|---|---|
| Poco X6 | 7s Gen 2 / Adreno 710 | 56–59 fps (1.5x) | median 13,6 ms | 11–14 ms | hampir pas 60 |
| Redmi Note 10 Pro | SD732G / Adreno 618 | 44–53 fps (1x) | **20–28 ms** | 2–5 ms (Turnip 1,3 ms) | **CPU** |
| Galaxy A72 | SD720G / Adreno 618 | 49–56 fps, lalu GPU hang | – | – | driver GPU (DEVICE_LOST) |
| itel A665L | SC9863A / PowerVR GE8322 | 10–23 fps (kunci 30) | median 47 ms | sebagian terbatas GPU | CPU + GPU |

60 fps berarti **16,7 ms per frame**. Untuk Redmi, thread game harus **25–40% lebih ringan**.

### Ke mana waktu CPU pergi (profil Poco, thread game, battle)
- **47–54%**: `sRender` begin. Daftar perintah gambar frame sebelumnya dijalankan lewat GX (`func_8071BAC4`).
  **35–45% dari itu** ada di satu fungsi, `func_8060B510` (dispatcher perintah gambar MT).
- 13–14%: `sUnit::move` (gerak/AI unit).
- 8–11%: fase gambar.
- ~5%: callback audio.

Di HP A53/A55 (A54, 1.0.6) thread GX menyumbang beban besar: decode vertex 27%, FIFO 21,5%,
pipeline/bind 14%, hash 9%.

Catatan **Kunci 30 FPS**: logika game **tidak** jalan di 60. `sMain` meng-update sekali per frame yang
tampil (`mDeltaTime=2`), jadi kerja CPU per detik turun separuh. Untuk HP lemah ini tuas paling efektif
yang sudah ada.

---

## 2. Fase 0 — Ukur dulu (1–2 hari) — wajib sebelum yang lain

| Langkah | Alat | Hasil |
|---|---|---|
| Profil call-graph battle 1.0.7 di Poco (USB) dan satu HP A55 | `tools/u_bench_record.sh --profile` atau `simpleperf record --call-graph fp` | fungsi terpanas 1.0.7, persentase per fase |
| `simpleperf stat` per thread | cycles, instructions, miss L1i/iTLB/dTLB | game vs GX vs frame worker |
| Run tester dengan `BASARA_LOG_FPS=1` | env.txt | timeline per frame |
| itel A665L di setelan tampilan bawaan | Jarak Kamera 1.0, Widescreen 3D off | memisahkan efek FOV dari CPU |
| Counter: jumlah native call per frame, baris `axfx` | log | dasar untuk Q2 dan B2 |
| Catat profil PGO yang dipakai build rilis | log build | build lokal masih menunjuk `libmain_20261124.profdata` |

Protokol A/B: `tools/u_bench.md` (build sama, env.txt untuk toggle, HP dingin, status charging sama).

**Gerbang keputusan:**
- Bila `func_8060B510` masih ≥30% → Fase 3 / B1 layak.
- Bila thread GX atau worker yang menunggu → Q1, M3, M4 didahulukan.

---

## 3. Fase 1 — CPU murah, risiko rendah (~1 minggu)

| # | Apa | Di mana | Perkiraan | Risiko | Verifikasi |
|---|---|---|---|---|---|
| Q1 | **Penempatan core**: thread GX di cluster thread game; frame worker di cluster cepat pada SoC 4+4 satu jenis core | `cpu boost` di runtime (`[runtime] cpu boost:`) | 0..+15% fps di HP tertentu; worker itel ~1,5x lebih cepat | rendah | log core per thread, A/B fps |
| Q2 | **Leaf-native fast path**: panggilan langsung tanpa guard/TLS untuk ~30 native HLE terpanas | translator + `KnownLeafNativeCpuCall` | thread game −3..−7% | rendah–sedang | selftest dispatch, A/B, PGO ulang |
| Q3 | **Guardrail HP lemah** untuk Jarak Kamera dan Widescreen 3D (itel: 14–31 → 37–75 ms dengan kamera 2x + Hor+) | AppSettings / DeviceProfile + teks pengaturan | besar di praktik | rendah | log tester |
| Q4 | r2/r13 sebagai konstanta translator (store SDA lewati cek MMIO) | translator | −0,5..−1,5% | rendah | translate ulang penuh |
| Q5 | Thread GX: buang thread-local per draw, cek staging cepat | `gx_*` | GX −2..−4% | rendah | A/B |
| Q6 | ADPF: log alasan gagal, coba lagi setelah battle pertama, tambah worker | runtime | kemungkinan 0 | rendah | log |
| Q7 | Kebersihan: translate ulang penuh (36 native basi) + satu refresh PGO | `tools/u-translate.ps1`, laptop | hindari kerugian 1–3% | rendah | — |

**Target Fase 1:** +3–6 fps battle di HP menengah (Redmi 45–50 → ~50–53).

---

## 4. Fase 2 — Translator: FP dan math (2–3 minggu)

| # | Apa | Perkiraan | Risiko | Catatan |
|---|---|---|---|---|
| M1 | **Dataflow single-precision exact**: buang cek exactness per operand di fungsi FP panas (−8,8% instruksi di 12 fungsi) | −2..−5% (A55), −1..−3% (menengah) | rendah–sedang | Perbaikan NaN-lane (−1,8%) hanya untuk bit-identik PC↔Android (netplay lockstep): **butuh keputusan pemilik** |
| M2 | **Kernel math native exact**: MTX 4x4, `PSMTXConcat(Array)`, quaternion, skeleton `8074FFFC`, plus memcpy/memset/pow guest lewat leaf path | −1,5..−3% | rendah | uji bit-exact per kernel |
| M5 | Selesaikan residensi register ABI (statis −27% sync panggilan) | −1..−2% | sedang | validasi lockstep; lihat memori ABI residency |

Gabungan Q2+Q4+M1+M2+M5 (dikalikan): **−12..−20% thread game di A55**. Di Redmi kira-kira
45–50 → **~52–57 fps**.

---

## 5. Fase 3 — Proyek besar (setelah Fase 0 membuktikan)

| # | Apa | Perkiraan | Usaha | Risiko |
|---|---|---|---|---|
| B1 | **Native `func_8060B510`** (dispatcher perintah gambar MT): opcode teratas dulu, sisanya fallback translated; versi penuh menulis paket aurora langsung tanpa encode FIFO | −3..−7%; −6..−12% (+ GX −15..−20%) bila menulis paket langsung | 1–2 mgg (opcode utama), 3–6 mgg penuh | tinggi |
| M3 | **Cache thread GX**: display list statis + vertex ter-decode (invalidasi lewat DC flush) | GX −20..−35% | 1–2 mgg | sedang |
| M4 | **Frame worker**: lebih sedikit panggilan Vulkan per draw (dedup state) | worker −10..−25% | 1–2 mgg | sedang |
| B2 | **Audio native** AX/SYN/MIX + HLE API, keluar dari thread game (AX callback ~50–70 ms/detik setelah reverb native) | −2..−6% | 2–4 mgg | sedang–tinggi |
| B3 | Eksekusi render list di thread guest kedua | sampai −15..−25% bila bisa | hanya riset | sangat tinggi |

Hanya B1 (plus Fase 1–2) yang realistis membawa battle berat ke **60 stabil** di kelas SD720G/732G.

---

## 6. Jalur GPU (paralel)

| # | Apa | Untuk | Perkiraan | Usaha | Status |
|---|---|---|---|---|---|
| G1 | **Penjaga darurat Adreno driver bawaan**: jeda present pertama ≥300 ms (bukan build shader) → render ke minimum + Kurangi Efek; kedua → Kunci 30 FPS | Adreno 618 (A72 sempat 333 → 347 → 691 ms lalu DEVICE_LOST) | cegah crash | ~1 hari | usulan |
| G2 | **Default per kelas perangkat**: Adreno 6xx driver bawaan → render 0,75x + Jarak Kamera Bawaan di start pertama | Adreno 610–619 | cegah crash | ½ hari | usulan |
| G3 | Tangga GPU-lost: render → Kurangi Efek → Jarak Kamera → Kunci 30 FPS → saran Turnip | Adreno 618 | — | — | **selesai** (d99c72a, test10) |
| G4 | **Pass hints tier-0** (render area, liveness depth EFB), lewat `AURORA_EFB_PASS_HINTS=1/2/3` | Adreno 6xx, PowerVR | 0–3 ms di frame efek 17-pass | 1–2 hari setelah pass log | prototipe d5e6339 (`research/gpu-1.0.8`) |
| G5 | **Kompaksi uniform per draw** (matriks pasca-tekstur yang dipakai saja) | semua | UBO median 2.080 → 1.216 B; 0,2–1 ms | ½–1½ hari | prototipe 6920196; cache shader dibangun ulang |
| G6 | Batasi baris render di baris layar kecuali supersampling diminta | Mali-G76, itel (720 baris ke permukaan 480) | sampai 2,25x piksel terbuang | ½ hari | usulan |
| G7 | Persempit barrier "transfer/compute → ALL" setelah copy gambar | semua | 0–1 ms | ½ hari | usulan |
| G8 | Load-op PowerVR A/B: `AURORA_VK_PVR_LOADOP=clear/dontcare`, default yang bersih | PowerVR | load sampai −50% | ½ hari, tanpa build | usulan |
| G9 | **Vertex loader CPU default** di Adreno/Mali (`AURORA_VERTEX_LOADER=1`) | Adreno/Mali | pipeline 2.756 → 784; prewarm 618 111 s → ~35–55 s; biaya 3–6% fps bila CPU-bound | 2–3 hari | bisa diuji env sekarang |
| G10 | Format tekstur ringkas (R8/RG8 + swizzle untuk I4/I8/IA4/IA8, R5G6B5 native) | RAM | 2–4x lebih kecil | 3–5 hari | usulan |
| G11 | RelaxedPrecision pada math warna TEV fragment | fragment-bound | 0–4 ms | 1–1½ mgg | gate dengan probe 1-px |

Ditunda:
- pemulihan DEVICE_LOST (2–3 mgg, risiko tinggi);
- hybrid ubershader (Dolphin mendapati lambat di Adreno/PowerVR);
- merekam Vulkan dari command list tersegel;
- pass warna-saja;
- salinan efek tanpa skala;
- paket HD ASTC/KTX2.

Dibuang:
- mengirim blob VkPipelineCache;
- GLES sebagai default;
- perubahan FSR;
- memecah submit sebagai obat hang (submit 25–30 ms vs batas KGSL 2.000 ms);
- dedup pipeline saja;
- membuang store-check lewat decoding SIGSEGV;
- devirtualisasi bctrl;
- `-mno-outline-atomics`;
- `-mtune=cortex-a55` (uji host: tanpa perubahan penjadwalan, +3,9% instruksi).

---

## 7. Aturan untuk setiap perubahan

1. **Toggle env** untuk setiap optimasi baru (pola `BASARA_*` / `AURORA_*`), sehingga tester bisa
   mematikannya tanpa build baru.
2. **Bit-exact**: kernel math dan jalur FP diuji terhadap versi translated (uji host miliaran nilai,
   lalu uji di HP seperti R1 di Poco).
3. **A/B dengan `tools/u_bench.md`**: build sama, satu variabel, HP dingin, battle dan save yang sama.
4. **Sebelum rilis**: refresh PGO di laptop, lalu translate ulang penuh bila nama shard berubah.
5. **HP acuan**:
   - Poco X6 (Adreno 710, via USB);
   - satu HP A55/PowerVR (itel A665L atau OPPO A16);
   - satu Adreno 618 (Redmi Note 10 Pro / Galaxy A72).

---

## 8. Urutan yang disarankan

| Minggu | Isi | Target |
|---|---|---|
| 1 | Fase 0 (ukur) + G1 + G2 + G9 A/B lewat env | data 1.0.7 dari HP; Adreno 618 tidak crash lagi |
| 2 | Fase 1: Q1, Q2, Q3, Q4, Q7 + PGO | +3–6 fps battle di HP menengah |
| 3–4 | Fase 2: M1, M2, M5; G4, G5 dari prototipe | thread game −12..−20% |
| 5+ | Fase 3: B1 (bila Fase 0 membuktikan), M3/M4 bila GX atau worker jadi batas | 60 stabil di HP menengah |

## 9. Keputusan yang dibutuhkan dari pemilik

1. **M1 NaN-lane**: boleh melepas bit-identik PC↔Android (dampak ke netplay lockstep) demi −1,8% instruksi?
2. **Q3/G2**: boleh mengubah default pengaturan otomatis di HP lemah (Jarak Kamera, Widescreen 3D,
   render 0,75x)? Pemain tetap bisa menaikkannya lagi.
3. **B1**: mulai proyek besar `func_8060B510` setelah Fase 0, atau tunda sampai versi berikut?
