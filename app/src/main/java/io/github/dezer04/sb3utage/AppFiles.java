package io.github.dezer04.sb3utage;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Where the game's files live on the phone.
 *
 * <ul>
 * <li>Runtime files (DSP ROM, pipeline cache, Wii bootstrap NAND, CA bundle) travel in the APK's
 * assets/runtime and are unpacked to internal storage once per install or update; the native side
 * finds them through WIICOMPILED_RUNTIME_DIR.</li>
 * <li>User data (Config.toml, NAND with the saves, caches, logs) and the player's game data
 * (game/files, game/sys) live in the app's external files directory,
 * Android/data/io.github.dezer04.sb3utage/files, which a PC can reach over USB; WIICOMPILED_DATA_DIR.</li>
 * </ul>
 */
final class AppFiles {
    private AppFiles() {}

    static File dataDir(Context context) {
        final File external = context.getExternalFilesDir(null);
        final File dir = external != null ? external : new File(context.getFilesDir(), "data");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /**
     * Whether dataDir can be written. A cleaner app (Phone Master on itel and Infinix phones) or a file
     * manager can delete Android/data/io.github.dezer04.sb3utage while the app stays installed, and on
     * Android 11 and later the app cannot make that folder again itself: only the system does, when
     * asked for the app's external folders. An itel P661N (Android 13, 2026-11-27) failed every write
     * there and the game stopped at once with "Unable to create managed NAND root".
     */
    static boolean dataDirUsable(Context context) {
        File dir = dataDir(context);
        if (!dir.isDirectory()) {
            context.getExternalFilesDirs(null);
            context.getExternalCacheDir();
            dir = dataDir(context);
        }
        if (!dir.isDirectory()) return false;
        final File probe = new File(dir, ".write-check");
        try (FileOutputStream out = new FileOutputStream(probe)) {
            out.write(0);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
        }
    }

    /** The app's folder on the phone's storage, spelled exactly so (homeDir fixes another case). */
    static final String HOME = "SB3Utage";
    /** The folder's older names, moved to HOME at the first start: SB3UtageINDO up to 1.0.6 (shortened in
     *  1.0.7), Basara3Utage up to 0.4.9 (app com.dezer04.basara3utage). */
    private static final String[] OLD_HOMES = {"SB3UtageINDO", "Basara3Utage"};

    /**
     * /sdcard/SB3Utage: everything of the game a player handles, which
     * every file manager can open, unlike Android/data on many phones. Logs/<start time>/log and
     * /crash per game start, Saves/ for save backups, Textures/ and HD-Cache/, README.txt. Needs "All files
     * access"; without it, null (the log stays in dataDir/Logs).
     */
    static File homeDir() {
        // Android 10: the legacy storage permission; without it the folder below can't be written.
        if (android.os.Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) return null;
        final File storage = android.os.Environment.getExternalStorageDirectory();
        final File dir = new File(storage, HOME);
        for (String name : OLD_HOMES) {
            final File old = new File(storage, name);
            if (dir.exists() || !old.isDirectory()) continue;
            //noinspection ResultOfMethodCallIgnored
            old.renameTo(dir);  // logs, save backups, patches, texture mods and skins come along
        }
        fixCase(storage, dir);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        // 1.1 and older kept an ISO/ folder for the game file; gone when empty (a dump in it stays).
        //noinspection ResultOfMethodCallIgnored
        new File(dir, "ISO").delete();
        if (!dir.isDirectory() || !dir.canWrite()) return null;
        if (!readmeWritten) {
            readmeWritten = true;
            writeIfChanged(new File(dir, "README.txt"), HOME_README);
        }
        return dir;
    }

    private static volatile boolean readmeWritten;

    /** Writes `text` (CRLF, so Windows Notepad shows the lines) unless the file already holds as much. */
    private static void writeIfChanged(File file, String text) {
        final byte[] bytes = text.replace("\n", "\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (file.length() == bytes.length) return;
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
            out.write(bytes);
        } catch (java.io.IOException ignored) {
            // Only a help file.
        }
    }

    /** Keeps the phone's gallery out of a folder of textures. True when the marker was made just now. */
    private static boolean noMedia(File dir) {
        final File marker = new File(dir, ".nomedia");
        if (marker.exists()) return false;
        try {
            return marker.createNewFile();
        } catch (java.io.IOException ignored) {
            return false;  // the gallery shows them; nothing breaks
        }
    }

    /**
     * Keeps the gallery out of the whole home folder. Textures also sit in installed patches
     * (Riivolution/<id>/Textures: Full Indo + Sin-Nohara Textures' 677 PNGs showed in the gallery),
     * not only in Textures/ and HD-Cache/; recordings go to Movies/, outside it. When the marker is
     * new, the folder is scanned again so the images the gallery already listed drop out.
     */
    static void hideFromGallery(Context context) {
        final File home = homeDir();
        if (home == null || !noMedia(home)) return;
        android.media.MediaScannerConnection.scanFile(context.getApplicationContext(),
                new String[] {home.getPath()}, null, null);
    }

    private static final String HOME_README =
            "SB3Utage (Sengoku Basara 3 Utage): what each folder is for\n"
            + "\n"
            + "Textures/  Texture mods, one folder per mod. How: Textures/README.txt.\n"
            + "Mods/      Mods (.sb3umod) installed in the app's Mods tab. Its .layer folder is made by the app.\n"
            + "TouchSkins/ Your own pictures for the touch controls, one folder per skin. How: TouchSkins/README.txt.\n"
            + "HD-Cache/  Textures made sharper by HD Textures. Safe to delete: made again while playing.\n"
            + "Saves/     Save backups (game menu > Save Data).\n"
            + "Logs/      A log of each game run, for bug reports (game menu > System > Share Log).\n"
            + "\n"
            + "Your ISO or RVZ can stay anywhere (Download is fine). It is read once, the first time,\n"
            + "and can be deleted afterwards.\n"
            + "\n"
            + "--- Bahasa Indonesia ---\n"
            + "\n"
            + "Textures/  Mod tekstur, satu folder per mod. Caranya: Textures/README.txt.\n"
            + "Mods/      Mod (.sb3umod) yang dipasang di tab Mod aplikasi. Folder .layer di dalamnya dibuat aplikasi.\n"
            + "TouchSkins/ Gambar buatanmu untuk kontrol sentuh, satu folder per skin. Caranya: TouchSkins/README.txt.\n"
            + "HD-Cache/  Tekstur yang dipertajam HD Textures. Aman dihapus: dibuat lagi saat bermain.\n"
            + "Saves/     Cadangan save (menu game > Save Data).\n"
            + "Logs/      Log tiap kali game dijalankan, untuk lapor bug (menu game > System > Share Log).\n"
            + "\n"
            + "ISO atau RVZ milikmu boleh disimpan di mana saja (misalnya Download). File itu hanya dibaca\n"
            + "sekali, saat pertama kali, dan boleh dihapus sesudahnya.\n";

    private static final String TEXTURES_README =
            "Texture mods\n"
            + "\n"
            + "1. Put each mod in its own folder here, for example Textures/My Mod/ (folders inside it are fine).\n"
            + "2. Files are named the Dolphin way:\n"
            + "     tex1_<width>x<height>_<hash>_<format>.png  (or .dds)\n"
            + "     tex1_<width>x<height>_<hash>_<palette hash>_<format>.png  for palette textures;\n"
            + "     $ in place of the palette hash matches every palette.\n"
            + "   More mip levels: the same name with _mip1, _mip2 ... at the end (without them the game makes\n"
            + "   the levels itself for textures it draws with mipmaps). Dolphin's _m and _arb in names are fine.\n"
            + "   Dolphin packs for S3HJ08 (Sengoku Basara 3 Utage, Japan) are made on the Japanese game. A\n"
            + "   translation patch redraws many menu and text textures, so their names change: a pack's menu\n"
            + "   textures made on the Japanese game don't show on the patch (character skins still do), and the\n"
            + "   mod's row says \"for the Japanese game\". Use a version of the pack made for the patch.\n"
            + "3. Game menu > Textures: turn on Custom Textures, tick the mods to use and order them with\n"
            + "   the arrows (the higher one wins when two mods change the same texture), then restart.\n"
            + "   Your mods win over the textures that come with the patch in use (shown as the last row).\n"
            + "   Each mod shows how many of its files have a valid name: 0 means the names are wrong.\n"
            + "\n"
            + "Making a mod: turn on Dump Textures and play. Every texture shown is saved to Textures/Dump\n"
            + "under the name its replacement needs. Edit a copy, put it in your mod's folder, and turn\n"
            + "Dump Textures off when done. Files left directly in Textures/ show as \"Loose files\".\n"
            + "Mod Tools > Session Folders gives each game start its own Dump/Session_<date-time> folder,\n"
            + "holding only what that session showed. A mod shared as a .zip: Mods > Import Mod (.zip).\n"
            + "\n"
            + "How to make a hero skin\n"
            + "1. Game menu > Textures: turn on Custom Textures (and restart once).\n"
            + "2. Start a Free Battle with the hero. Pause on a scene that shows the hero.\n"
            + "3. Game menu > Textures > Save On-Screen Textures. The menu closes and every texture on screen\n"
            + "   is saved to Textures/Dump/Snapshot_<date-time>. Its index.txt lists each file with its size,\n"
            + "   format and how many draws used it, most used first.\n"
            + "4. Find the body, face and weapon files: near the top of index.txt and large (256x256 and up).\n"
            + "   Open the PNGs to be sure.\n"
            + "5. Edit copies of them. Keep the same shape (aspect); any multiple of the size works (2x, 4x).\n"
            + "   Keep each file's name exactly as it is.\n"
            + "6. Put them in your own folder, for example Textures/My Skin/, and tick it in Game menu > Textures.\n"
            + "7. Game menu > Textures > Reload Textures: the hero shows your PNGs, no restart needed.\n"
            + "   Mod Tools > Texture Creator Mode reloads by itself a moment after you save a file.\n"
            + "8. Share the folder as a .zip.\n"
            + "Big textures (4x and up) take RAM: Texture Size (Game menu > Textures) shrinks them as they load,\n"
            + "so a skin made at 4x still runs on a weak phone.\n"
            + "\n"
            + "--- Bahasa Indonesia ---\n"
            + "\n"
            + "1. Taruh tiap mod di foldernya sendiri di sini, misalnya Textures/Mod Saya/ (boleh ada subfolder).\n"
            + "2. Nama file mengikuti Dolphin:\n"
            + "     tex1_<lebar>x<tinggi>_<hash>_<format>.png  (atau .dds)\n"
            + "     tex1_<lebar>x<tinggi>_<hash>_<hash palette>_<format>.png  untuk tekstur palette;\n"
            + "     $ di posisi hash palette cocok untuk semua palette.\n"
            + "   Level mip tambahan: nama yang sama diakhiri _mip1, _mip2 ... (tanpa itu game membuat sendiri\n"
            + "   level mip untuk tekstur yang digambar dengan mipmap). _m dan _arb ala Dolphin di nama boleh.\n"
            + "   Paket Dolphin untuk S3HJ08 (Sengoku Basara 3 Utage, Jepang) dibuat di game Jepang. Patch\n"
            + "   terjemahan menggambar ulang banyak tekstur menu dan teks, jadi namanya berubah: tekstur menu\n"
            + "   dari paket buatan game Jepang tidak tampil di patch (skin karakter tetap tampil), dan baris\n"
            + "   mod-nya bertuliskan \"untuk game Jepang\". Pakai versi paket yang dibuat untuk patch.\n"
            + "3. Menu game > Textures: nyalakan Custom Textures, centang mod yang dipakai dan urutkan dengan\n"
            + "   panah (yang di atas menang bila dua mod mengganti tekstur yang sama), lalu restart.\n"
            + "   Mod-mu menang atas tekstur bawaan patch yang dipakai (tampil sebagai baris terakhir).\n"
            + "   Tiap mod menampilkan jumlah file yang namanya benar: 0 berarti namanya salah.\n"
            + "\n"
            + "Membuat mod: nyalakan Dump Textures lalu main. Tiap tekstur yang tampil disimpan ke Textures/Dump\n"
            + "dengan nama yang dibutuhkan penggantinya. Edit salinannya, taruh di folder mod-mu, lalu matikan\n"
            + "Dump Textures. File yang ditaruh langsung di Textures/ tampil sebagai \"Loose files\".\n"
            + "Alat Mod > Folder per Sesi memberi tiap kali game dibuka folder Dump/Session_<tanggal-jam> sendiri,\n"
            + "berisi hanya yang tampil di sesi itu. Mod yang dibagikan sebagai .zip: Mod > Impor Mod (.zip).\n"
            + "\n"
            + "Cara membuat skin hero\n"
            + "1. Menu game > Tekstur: nyalakan Tekstur Custom (lalu restart sekali).\n"
            + "2. Mulai Free Battle dengan hero itu. Jeda di adegan yang menampilkan hero.\n"
            + "3. Menu game > Tekstur > Simpan Tekstur di Layar. Menu tertutup dan semua tekstur di layar\n"
            + "   disimpan ke Textures/Dump/Snapshot_<tanggal-jam>. index.txt di sana mencantumkan tiap file\n"
            + "   dengan ukuran, format, dan berapa kali dipakai menggambar, yang paling sering di atas.\n"
            + "4. Cari file badan, wajah, dan senjata: dekat bagian atas index.txt dan berukuran besar\n"
            + "   (256x256 ke atas). Buka PNG-nya untuk memastikan.\n"
            + "5. Edit salinannya. Pertahankan bentuknya (rasio); ukuran kelipatan berapa pun boleh (2x, 4x).\n"
            + "   Nama tiap file jangan diubah.\n"
            + "6. Taruh di folder milikmu, misalnya Textures/Skin Saya/, lalu centang di Menu game > Tekstur.\n"
            + "7. Menu game > Tekstur > Muat Ulang Tekstur: hero tampil dengan PNG-mu, tanpa restart.\n"
            + "   Alat Mod > Mode Pembuat Tekstur memuat ulang sendiri sesaat setelah file disimpan.\n"
            + "8. Bagikan foldernya sebagai .zip.\n"
            + "Tekstur besar (4x ke atas) butuh RAM: Ukuran Tekstur (Menu game > Tekstur) mengecilkannya saat\n"
            + "dimuat, jadi skin buatan 4x tetap jalan di HP lemah.\n";

    /** TouchSkins/README.txt: every id TouchSkins.IDS has, in the order the controls sit on screen. */
    private static final String TOUCH_SKINS_README =
            "Touch skins: your own pictures for the touch controls\n"
            + "\n"
            + "1. Make a folder here for your skin, for example TouchSkins/My Skin/.\n"
            + "2. Put one picture per control in it, named by the control's id below (a.png, stick_knob.png ...).\n"
            + "   PNG or WebP with a transparent background; JPG works too, without transparency.\n"
            + "   A control without a picture keeps its default look, so a skin can change only the stick.\n"
            + "3. Game menu > Controls > Button Skin: choose your skin. It shows at once.\n"
            + "   A .zip of the pictures (at its root or in one folder inside) can be imported there too, and a skin shared.\n"
            + "\n"
            + "Ids (the file name without .png):\n"
            + "  a            right face button (circle, BASARA)\n"
            + "  b            bottom face button (cross, Jump)\n"
            + "  x            top face button (triangle, Skill)\n"
            + "  y            left face button (square, Attack)\n"
            + "  lx           the small L1+triangle button up and left of them (Skill 4)\n"
            + "  lb           the small L1+cross button down and left of them (Switch character)\n"
            + "  l, zl        L1 (Guard) and L2 (Boost / Drive), top left\n"
            + "  r, zr        R1 (Skill 3) and R2 (Ougi), top right\n"
            + "  minus, plus  SELECT and START, bottom centre\n"
            + "  menu         the gear between them (game menu)\n"
            + "  zoom         camera zoom, right of START\n"
            + "  lock         lock target (only shown with Lock Target on)\n"
            + "  dpad         the whole D-pad\n"
            + "  dpad_up, dpad_down, dpad_left, dpad_right\n"
            + "               one arrow each, in a 3x3 grid over the D-pad (drawn over dpad, or alone)\n"
            + "  stick_base, stick_knob     both sticks\n"
            + "  lstick_base, lstick_knob   left stick only (used before stick_base / stick_knob)\n"
            + "  rstick_base, rstick_knob   right stick only (used before stick_base / stick_knob)\n"
            + "  record       the REC badge while the built-in recorder runs: a wide strip, about 3.4 : 1;\n"
            + "               the time is written over its right part, so keep that part plain\n"
            + "  kai, ougi_switch           roster characters from mods only: Skill Kai and Next Ougi, left of\n"
            + "                             the face buttons (shown while you play a character that has them)\n"
            + "  page_back, page_next       the character select's page buttons, top centre (only on a select with\n"
            + "                             mod characters' pages)\n"
            + "\n"
            + "Held look: <id>_pressed.png (for example a_pressed.png) shows while the control is held (a stick\n"
            + "while it is held, lock while the lock is on). Without one, the picture darkens and shrinks a little.\n"
            + "\n"
            + "Size: square pictures, 256 x 256 px is plenty (larger ones are shrunk to 512 px as they load);\n"
            + "D-pad arrows 128 x 128, record 340 x 100. The knob is drawn at 40% of the stick's width. Each\n"
            + "picture is fitted into its control keeping its shape, so the sizes and places you set in the\n"
            + "layout editor still apply, and so does Touch Control Opacity.\n"
            + "\n"
            + "One picture at a time: Back > Layout, tap a control, Change image. Those go into TouchSkins/Custom.\n"
            + "\n"
            + "--- Bahasa Indonesia ---\n"
            + "\n"
            + "1. Buat folder untuk skin-mu di sini, misalnya TouchSkins/Skin Saya/.\n"
            + "2. Taruh satu gambar per kontrol di dalamnya, dinamai dengan id kontrol di bawah (a.png, stick_knob.png ...).\n"
            + "   PNG atau WebP dengan latar transparan; JPG juga bisa, tapi tanpa transparansi.\n"
            + "   Kontrol tanpa gambar tetap memakai tampilan bawaan, jadi skin boleh hanya mengganti stik.\n"
            + "3. Menu game > Kontrol > Skin Tombol: pilih skin-mu. Langsung tampil.\n"
            + "   File .zip berisi gambar-gambarnya (di akar .zip atau di satu folder di dalamnya) juga bisa diimpor di sana, dan skin dibagikan.\n"
            + "\n"
            + "Id (nama file tanpa .png):\n"
            + "  a            tombol wajah kanan (lingkaran, BASARA)\n"
            + "  b            tombol wajah bawah (silang, Lompat)\n"
            + "  x            tombol wajah atas (segitiga, Skill)\n"
            + "  y            tombol wajah kiri (kotak, Serang)\n"
            + "  lx           tombol kecil L1+segitiga di kiri atasnya (Skill 4)\n"
            + "  lb           tombol kecil L1+silang di kiri bawahnya (Ganti karakter)\n"
            + "  l, zl        L1 (Guard) dan L2 (Boost / Drive), kiri atas\n"
            + "  r, zr        R1 (Skill 3) dan R2 (Ougi), kanan atas\n"
            + "  minus, plus  SELECT dan START, tengah bawah\n"
            + "  menu         roda gigi di antaranya (menu game)\n"
            + "  zoom         zoom kamera, kanan START\n"
            + "  lock         kunci target (hanya tampil bila Lock Target aktif)\n"
            + "  dpad         seluruh D-pad\n"
            + "  dpad_up, dpad_down, dpad_left, dpad_right\n"
            + "               satu panah masing-masing, di grid 3x3 di atas D-pad (di atas dpad, atau sendiri)\n"
            + "  stick_base, stick_knob     kedua stik\n"
            + "  lstick_base, lstick_knob   hanya stik kiri (didahulukan dari stick_base / stick_knob)\n"
            + "  rstick_base, rstick_knob   hanya stik kanan (didahulukan dari stick_base / stick_knob)\n"
            + "  record       lencana REC saat perekam bawaan berjalan: strip lebar, sekitar 3,4 : 1;\n"
            + "               durasinya ditulis di bagian kanannya, jadi biarkan bagian itu polos\n"
            + "  kai, ougi_switch           hanya untuk karakter roster dari mod: Skill Kai dan Ganti Ougi, di kiri\n"
            + "                             tombol wajah (tampil saat memainkan karakter yang punya gerakan itu)\n"
            + "  page_back, page_next       tombol halaman di layar pilih karakter, tengah atas (hanya bila ada\n"
            + "                             halaman karakter mod)\n"
            + "\n"
            + "Tampilan ditekan: <id>_pressed.png (misalnya a_pressed.png) tampil selama kontrol ditekan (stik\n"
            + "selama dipegang, lock selama kunci aktif). Tanpa itu, gambar sedikit digelapkan dan dikecilkan.\n"
            + "\n"
            + "Ukuran: gambar persegi, 256 x 256 px sudah cukup (yang lebih besar dikecilkan ke 512 px saat dimuat);\n"
            + "panah D-pad 128 x 128, record 340 x 100. Kenop digambar 40% dari lebar stik. Tiap gambar\n"
            + "dimuat pas ke kontrolnya dengan bentuk tetap, jadi ukuran dan posisi dari editor tata letak tetap\n"
            + "berlaku, begitu juga Transparansi Kontrol Sentuh.\n"
            + "\n"
            + "Satu gambar saja: Kembali > Tata Letak, ketuk kontrol, Ganti gambar. Gambarnya masuk ke TouchSkins/Custom.\n";

    /**
     * Shared storage ignores case, so an older "sb3utageindo" (or "hd-cache") would be used as is and
     * keep its spelling: rename it (through a temporary name, a case-only rename does nothing) to `dir`.
     */
    private static void fixCase(File storage, File dir) {
        final String[] names = storage.list();
        if (names == null) return;
        final String want = dir.getName();
        for (String name : names) {
            if (!name.equalsIgnoreCase(want) || name.equals(want)) continue;
            final File old = new File(storage, name);
            final File temp = new File(storage, want + ".renaming");
            if (old.renameTo(temp) && !temp.renameTo(dir)) {
                //noinspection ResultOfMethodCallIgnored
                temp.renameTo(old);
            }
            return;
        }
    }

    /** Logs/ under homeDir: one folder per game start, named by its start time. */
    static File logsRoot() {
        return homeSub("Logs");
    }

    private static final int KEEP_RUNS = 20;

    /** The run folder newRunLogDir made in this process, or null. */
    static volatile File currentRun;

    /**
     * In the :game process: makes Logs/<yyyy-MM-dd_HH-mm-ss>/ with log/ (console.log and other
     * files the game writes while running) and crash/ (crash reports), keeps the newest KEEP_RUNS
     * runs, and moves the files the old flat layout left at the top of homeDir into Logs/old.
     * Returns the run's log/ folder, or null without "All files access".
     */
    static File newRunLogDir() {
        final File root = logsRoot();
        if (root == null) return null;
        moveOldFlatLogs(root);
        final String stamp = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
                .format(new java.util.Date());
        File run = new File(root, stamp);
        for (int i = 2; run.exists(); i++) run = new File(root, stamp + "_" + i);
        final File log = new File(run, "log");
        //noinspection ResultOfMethodCallIgnored
        log.mkdirs();
        pruneRuns(root);
        if (!log.isDirectory()) return null;
        currentRun = run;
        return log;
    }

    /** The newest run folder under Logs/, or null. Run names sort by time. */
    static File newestRunDir() {
        final File root = logsRoot();
        final File[] runs = root == null ? null : root.listFiles(AppFiles::isRunDir);
        if (runs == null || runs.length == 0) return null;
        java.util.Arrays.sort(runs);
        return runs[runs.length - 1];
    }

    /**
     * The run of the game process `pid`, from the "[runtime] pid=" line at the top of its console.log, among
     * the newest few; null when none has it (the game ended before the runtime opened its log).
     */
    static File runDirOfPid(int pid) {
        final File root = logsRoot();
        final File[] runs = root == null || pid <= 0 ? null : root.listFiles(AppFiles::isRunDir);
        if (runs == null) return null;
        java.util.Arrays.sort(runs);
        final String want = "[runtime] pid=" + pid;
        for (int i = runs.length - 1; i >= Math.max(0, runs.length - 6); --i) {
            final byte[] head = new byte[1024];
            int n = 0;
            try (InputStream in = new FileInputStream(new File(new File(runs[i], "log"), "console.log"))) {
                for (int got; n < head.length && (got = in.read(head, n, head.length - n)) > 0; ) n += got;
            } catch (IOException e) {
                continue;
            }
            for (String line : new String(head, 0, n, StandardCharsets.UTF_8).split("\n")) {
                if (line.trim().equals(want)) return runs[i];
            }
        }
        return null;
    }

    static boolean isRunDir(File f) {
        return f.isDirectory() && f.getName().matches("\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}(_\\d+)?");
    }

    private static void pruneRuns(File root) {
        final File[] runs = root.listFiles(AppFiles::isRunDir);
        if (runs == null || runs.length <= KEEP_RUNS) return;
        java.util.Arrays.sort(runs);
        for (int i = 0; i < runs.length - KEEP_RUNS; i++) deleteRecursively(runs[i]);
    }

    private static void moveOldFlatLogs(File root) {
        final File home = root.getParentFile();
        final File[] files = home == null ? null : home.listFiles(f -> f.isFile() && isOldLogName(f.getName()));
        if (files == null || files.length == 0) return;
        final File old = new File(root, "old");
        //noinspection ResultOfMethodCallIgnored
        old.mkdirs();
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.renameTo(new File(old, f.getName()));
        }
    }

    private static boolean isOldLogName(String name) {
        return name.equals("console.log") || name.startsWith("last_crash") || name.startsWith("crash_")
                || name.startsWith("mem1.bin") || name.startsWith("profile-stacks");
    }

    /** A folder under homeDir (made when missing), or null without "All files access". */
    static File homeSub(String name) {
        final File home = homeDir();
        if (home == null) return null;
        final File dir = new File(home, name);
        fixCase(home, dir);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir.isDirectory() ? dir : null;
    }

    /** Texture mods: <homeDir>/Textures (1.1: textures; dumps in its Dump/ folder), or null without "All files access". */
    static File textureDir() {
        final File dir = homeSub("Textures");
        if (dir == null) return null;
        fixCase(dir, new File(dir, "Dump"));  // 1.1: textures/dump
        noMedia(dir);
        // Dumps get their own marker too: some gallery apps look into a folder whatever its parents say.
        final File dump = new File(dir, "Dump");
        if (dump.isDirectory() || dump.mkdirs()) noMedia(dump);
        writeIfChanged(new File(dir, "README.txt"), TEXTURES_README);
        return dir;
    }

    /** Touch skins (TouchSkins): <homeDir>/TouchSkins with its README.txt, or null without "All files access". */
    static File touchSkinDir() {
        final File dir = homeSub("TouchSkins");
        if (dir == null) return null;
        noMedia(dir);
        writeIfChanged(new File(dir, "README.txt"), TOUCH_SKINS_README);
        return dir;
    }

    /** HD Textures' upscaled textures: <homeDir>/HD-Cache (1.1: hd-cache, renamed), or null without "All files access". */
    static File hdCacheDir() {
        final File dir = homeSub("HD-Cache");
        if (dir != null) noMedia(dir);
        return dir;
    }

    /** Bytes in a folder and everything under it. */
    static long folderSize(File dir) {
        final File[] children = dir == null ? null : dir.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (File child : children) total += child.isDirectory() ? folderSize(child) : child.length();
        return total;
    }

    static File gameDir(Context context) { return new File(dataDir(context), "game"); }

    static File runtimeDir(Context context) { return new File(context.getFilesDir(), "runtime"); }

    /**
     * The phone's folders are readable and writable: "All files access" on Android 11 and later, the
     * legacy storage permission (with requestLegacyExternalStorage) on Android 10.
     */
    static boolean hasFileAccess(Context context) {
        if (android.os.Build.VERSION.SDK_INT >= 30) return android.os.Environment.isExternalStorageManager();
        return context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** The step that tells the player how to give file access on this Android version. */
    static String fileAccessStep() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            return Tr.t("Turn on \"Allow access to manage all files\" for this app.");
        }
        return Tr.t("Allow access to files (storage) for this app.");
    }

    /**
     * Android 10 only: asks for the storage permission, or opens the app's settings once the player has
     * refused it for good (the dialog no longer shows). The activity resumes afterwards, so the callers'
     * "back from Settings" checks in onResume run the same way.
     */
    static void requestLegacyFileAccess(android.app.Activity activity) {
        final android.content.SharedPreferences prefs =
                activity.getSharedPreferences("file_access", Context.MODE_PRIVATE);
        final boolean askedBefore = prefs.getBoolean("asked", false);
        if (askedBefore && !activity.shouldShowRequestPermissionRationale(
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            try {
                activity.startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + activity.getPackageName())));
                return;
            } catch (android.content.ActivityNotFoundException ignored) {
                // fall through to the dialog
            }
        }
        prefs.edit().putBoolean("asked", true).apply();
        activity.requestPermissions(new String[] {android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 0x5A);
    }

    /** An extracted disc: sys/main.dol and the files/ tree. */
    static boolean isGameRoot(File dir) {
        return new File(dir, "sys/main.dol").isFile() && new File(dir, "files").isDirectory();
    }

    /** A game to play: unpacked into gameDir, or a game file read in place (gameSource). */
    static boolean hasGameData(Context context) { return gameSource(context) != null || isGameRoot(gameDir(context)); }

    /** Imported, and the one game and revision this port runs. */
    static boolean gameReady(Context context) {
        return hasGameData(context) && gameProblem(context) == null;
    }

    // --- Read mode: the player's ISO or RVZ, played where it is ---------------------------------

    private static SharedPreferences sourcePrefs(Context context) {
        return context.getSharedPreferences("game_source", Context.MODE_PRIVATE);
    }

    /**
     * Read mode's game file (a file:// URI from the app's browser, or the system picker's content://
     * URI with a kept grant), or null when the game is unpacked. GameActivity opens it for the game.
     */
    static Uri gameSource(Context context) {
        final String uri = sourcePrefs(context).getString("uri", null);
        return uri != null ? Uri.parse(uri) : null;
    }

    /** The game file gameStamp looked at last, and its stamp. */
    private static String stampedSource, stamp;

    /**
     * The game file's size and date (of the unpacked game: its file table's), or "" when they can't be told. It tells another
     * file under the same name from the one before. Looked up once while the app runs: the pages ask at every drawing.
     */
    static synchronized String gameStamp(Context context) {
        final Uri source = gameSource(context);
        final File table = new File(gameDir(context), "sys/fst.bin");
        final String of = source != null ? source.toString() : table.getPath();
        if (of.equals(stampedSource)) return stamp;
        String found = "";
        if (source == null) {
            if (table.isFile()) found = table.length() + " " + table.lastModified() / 1000;
        } else {
            try (ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(source, "r")) {
                final android.system.StructStat stat = file == null ? null : android.system.Os.fstat(file.getFileDescriptor());
                if (stat != null && android.system.OsConstants.S_ISREG(stat.st_mode)) {
                    // Dated this very moment: just copied, or an app that gives the file without a date of its own. Asked again then.
                    if (Math.abs(System.currentTimeMillis() / 1000 - stat.st_mtime) < 10) return "";
                    found = stat.st_size + " " + stat.st_mtime;
                }
            } catch (Exception ignored) {
                return "";  // asked again the next time: the start of the game says why it can't be opened
            }
        }
        stampedSource = of;
        stamp = found;
        return found;
    }

    /** Another game file, or the same one unpacked anew. */
    private static synchronized void forgetGameStamp() { stampedSource = null; }

    /** Read mode from now on. */
    static void setGameSource(Context context, Uri uri) {
        sourcePrefs(context).edit().putString("uri", uri.toString()).commit();
        checkedSource = null;
        forgetGameStamp();
    }

    /** Back to the unpacked game: the old file's grant is given back. */
    static void clearGameSource(Context context) {
        final Uri old = gameSource(context);
        sourcePrefs(context).edit().clear().commit();
        checkedSource = null;
        forgetGameStamp();
        if (old != null && "content".equals(old.getScheme())) {
            try {
                context.getContentResolver().releasePersistableUriPermission(old,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** The game file checked last and what was wrong with it: opening it again on every refresh costs. */
    private static String checkedSource;
    private static String checkedProblem;

    /** Why the game can't be played, or null when it can: the unpacked game, or Read mode's file. */
    static String gameProblem(Context context) {
        final Uri source = gameSource(context);
        if (source == null) return gameProblem(gameDir(context));
        if (source.toString().equals(checkedSource)) return checkedProblem;
        String problem;
        try (ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(source, "r")) {
            problem = file == null ? Tr.t("Couldn't open that file.") : headerProblem(DiscImport.readHeader(file.getFd()));
        } catch (Exception e) {
            problem = Tr.t("The game file can't be opened: it was moved, renamed or deleted. Choose it again.");
        }
        checkedSource = source.toString();
        checkedProblem = problem;
        return problem;
    }

    /** Why the extracted game at `root` can't be played, or null when it can. */
    static String gameProblem(File root) {
        // These follow "The game can't be played." on the start screen and in "Couldn't load the game".
        if (!isGameRoot(root)) {
            return Tr.t("Its files are incomplete. Choose your ISO or RVZ again.");
        }
        final byte[] header = new byte[8];
        try (InputStream in = new FileInputStream(new File(root, "sys/boot.bin"))) {
            if (readFully(in, header) < header.length) {
                return Tr.t("Its sys/boot.bin is too short, so the game can't be identified.");
            }
        } catch (IOException e) {
            return Tr.t("It has no sys/boot.bin, so the game can't be identified.");
        }
        return headerProblem(header);
    }

    /**
     * The first 8 bytes of sys/boot.bin name the game (6 characters) and its revision (byte 7).
     * This port runs only the Japanese disc (S3HJ08): another one puts the game's code elsewhere.
     */
    static String headerProblem(byte[] header) {
        final String id = new String(header, 0, 6, StandardCharsets.US_ASCII);
        if (!id.equals("S3HJ08")) {
            return String.format(Locale.ROOT, Tr.t("That is %s, not Sengoku Basara 3 Utage (S3HJ08). "
                    + "This port runs only the Japanese disc."), id.trim());
        }
        return null;
    }

    static int readFully(InputStream in, byte[] buffer) throws IOException {
        int total = 0;
        while (total < buffer.length) {
            final int read = in.read(buffer, total, buffer.length - total);
            if (read <= 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    /** Unpacks assets/runtime when this APK has not done it yet. */
    static void prepareRuntime(Context context) throws IOException {
        final File dir = runtimeDir(context);
        final File stampFile = new File(dir, ".apk-stamp");
        final String stamp = apkStamp(context);
        if (stamp.equals(readText(stampFile))) {
            return;
        }
        deleteRecursively(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create " + dir);
        }
        copyAssetTree(context.getAssets(), "runtime", dir);
        writeText(stampFile, stamp);
    }

    /**
     * Writes Config.toml from the settings before every start. The runtime reads it once at boot;
     * changes made while playing go through JNI as well and are saved here the next time.
     */
    /**
     * The translation patch: SB3Utage/Riivolution, laid out as Dolphin's Load/Riivolution
     * (riivolution/S3HJ08.xml beside the folders its XML names, S3HJ08/nativeWii). The runtime lays it
     * over the player's own dump as a Riivolution overlay (Config.toml [paths] overlay_roots; runtime
     * riivolution.cpp and dvd.cpp), read straight from the ISO/RVZ or unpacked. Null without file access.
     */
    static File patchDir() {
        final File home = homeDir();
        return home != null ? new File(home, "Riivolution") : null;
    }

    /**
     * Mods (.sb3umod): SB3Utage/Mods, one folder per installed mod (Mods), or null without file access. The
     * merged files the game plays are in its .layer folder (modLayerDir).
     */
    static File modsDir() {
        final File dir = homeSub("Mods");
        if (dir != null) noMedia(dir);  // their texture packs
        return dir;
    }

    /** SB3Utage/Mods/.layer: the mods' merged files, one Riivolution root per mod list (ModLayer), or null. */
    static File modLayerDir() {
        final File mods = modsDir();
        return mods != null ? new File(mods, ".layer") : null;
    }

    /** The name of the patch at `root` (its XML's first section), or null when no Riivolution XML is there. */
    static String patchName(File root) {
        final File[] xmls = root == null ? null : new File(root, "riivolution").listFiles(
                (d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".xml"));
        if (xmls == null || xmls.length == 0) return null;
        java.util.Arrays.sort(xmls);
        try {
            final String text = new String(java.nio.file.Files.readAllBytes(xmls[0].toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            final java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("<section\\s+name=\"([^\"]+)\"").matcher(text);
            return m.find() ? m.group(1) : xmls[0].getName();
        } catch (IOException | RuntimeException e) {
            return xmls[0].getName();
        }
    }

    static void writeConfig(Context context, AppSettings settings) throws IOException {
        final File config = new File(dataDir(context), "Config.toml");
        final String game = gameDir(context).getAbsolutePath().replace('\\', '/');
        final String active = settings.activePatch();
        final File patch = !active.isEmpty() && GamePatch.installed(active) != null ? GamePatch.root(active) : null;
        // The mods' layer goes first: the runtime's first overlay root wins (dvd.cpp scans them in reverse).
        final File mods = Mods.overlayRoot(context, settings);
        final StringBuilder roots = new StringBuilder();
        for (File root : new File[] {mods, patch}) {
            if (root == null) continue;
            roots.append(roots.length() == 0 ? "" : ", ").append('\'').append(root.getAbsolutePath().replace('\\', '/')).append('\'');
        }
        final String text = "# Written by the app before every start; change settings in the game menu.\n"
                + "\n[video]\n"
                + "aspect_mode = " + settings.aspectMode() + "\n"
                + "real_widescreen = " + settings.realWidescreen() + "\n"
                + "fill_2d = " + settings.proportionalHud() + "\n"
                + "gpu_compat = " + settings.gpuCompat() + "\n"
                + "frameskip = " + settings.frameskipCode() + "\n"
                + "render_frameskip = " + settings.renderFrameskip() + "\n"
                + "cutscene_60 = " + settings.cutscene60() + "\n"
                + "hide_talk_2p = " + settings.hideTalk2p() + "\n"
                + "own_ougi = " + settings.ownOugi() + "\n"
                + "own_ougi_chosen = " + settings.ownOugiChosen() + "\n"
                + (CoopSettings.TWO_PLAYER_60 ? "two_player_60 = " + settings.twoPlayer60() + "\n" : "")
                + "fsr = " + settings.fsr() + "\n"
                + "texture_filter = " + settings.textureFilter() + "\n"
                + "resolution_multiplier = " + String.format(Locale.ROOT, "%.2f", settings.resolutionScale()) + "\n"
                + "frame_interpolation_fps = 0\n"
                + "graphics_api = \"auto\"\n"
                + "skip_unready_pipelines = true\n"
                + "disable_copy_filter = true\n"
                + "show_fps = " + settings.showFps() + "\n"
                + "spinning_coins = " + settings.spinningCoins() + "\n"
                + "gx_thread = " + settings.gxThreadAtStart() + "\n"
                + "dynamic_resolution = " + settings.dynamicResolution() + "\n"
                + "thermal_control = " + settings.thermalControl() + "\n"
                + "frame_graph = " + settings.frameGraph() + "\n"
                + "overlay_items = " + settings.overlayFlags() + "\n"
                + "vsync = " + settings.vsync() + "\n"
                + "texture_replacements = " + (settings.customTextures() || GamePatch.textures(active) != null
                        || !Mods.texturePacks(context, settings).isEmpty()) + "\n"
                + "texture_dumps = " + (settings.customTextures() && settings.dumpTextures()) + "\n"
                + "hd_textures = " + settings.hdTextures() + "\n"
                + "hd_cache_mb = " + settings.hdCacheMb() + "\n"
                + "texture_key_report = " + settings.textureKeyReport() + "\n"
                + (hasTable(config, "audio") ? "" : "\n[audio]\n"
                + "volume = 1.0\n"
                + "muted = false\n"
                + "attenuate_music_when_media_plays = false\n"
                + "mix_worker = true\n")
                + "\n[cheats]\n"
                + "money = " + settings.cheatMoney() + "\n"
                + "money_amount = " + settings.cheatMoneyAmount() + "\n"
                + "money_once_seq = " + settings.cheatMoneySeq() + "\n"
                + "infinite_hp = " + settings.cheatInfiniteHp() + "\n"
                + "infinite_basara = " + settings.cheatInfiniteBasara() + "\n"
                + "infinite_boost = " + settings.cheatInfiniteBoost() + "\n"
                + "unlock_all = " + settings.cheatUnlockAll() + "\n"
                + "camera_distance = " + String.format(java.util.Locale.ROOT, "%.2f", settings.cameraDistanceFactor()) + "\n"
                + "\n[input]\n"
                + "gamepad_map = \"" + settings.gamepadMapInUse() + "\"\n"
                + KeyboardKeys.toml(settings.keyboardKeys())
                + "\n[network]\nenabled = false\n"
                + "\n[discord]\nenabled = false\n"
                + "\n[paths]\n"
                + "dvd_root = '" + game + "'\n"
                + (roots.length() > 0 ? "overlay_roots = [" + roots + "]\n" : "");
        writeReplacing(config, text + keptSections(config));
    }

    /**
     * Writes `file` through a temporary file renamed over it. A Config.toml copied in from a PC or a
     * file manager can belong to another owner: the app reads it but cannot open it for writing (itel
     * P661N, 2026-11-09: no setting reached the game, texture mods stayed off). Replacing the entry
     * only needs the folder, which is the app's own; if the rename is refused, the old file goes first.
     */
    static void writeReplacing(File file, String text) throws IOException {
        final File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        writeText(temp, text);
        if (temp.renameTo(file)) return;
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        if (temp.renameTo(file)) return;
        //noinspection ResultOfMethodCallIgnored
        temp.delete();
        writeText(file, text);  // throws with the system's reason
    }

    /** The tables the app writes; the others of the old Config.toml are the game's own and stay (keptSections). */
    private static final java.util.Set<String> APP_TABLES =
            new java.util.HashSet<>(java.util.Arrays.asList("video", "cheats", "input", "keyboard", "network", "discord", "paths"));

    /** Whether the old Config.toml has [name]: the game's Audio settings live in [audio], so an
     *  existing one is kept (keptSections) rather than reset to the defaults. */
    private static boolean hasTable(File config, String name) {
        if (!config.isFile()) return false;
        try {
            for (String line : java.nio.file.Files.readAllLines(config.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                if (line.trim().equals("[" + name + "]")) return true;
            }
        } catch (IOException e) {
            android.util.Log.w("Basara", "could not read the old Config.toml", e);
        }
        return false;
    }

    private static String keptSections(File config) {
        if (!config.isFile()) return "";
        final StringBuilder kept = new StringBuilder();
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(config), java.nio.charset.StandardCharsets.UTF_8))) {
            boolean keep = false;
            String line;
            while ((line = in.readLine()) != null) {
                final String trimmed = line.trim();
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    final String name = trimmed.substring(1, trimmed.length() - 1).trim();
                    keep = !APP_TABLES.contains(name);
                    if (keep) kept.append('\n');
                }
                if (keep) kept.append(line).append('\n');
            }
        } catch (IOException e) {
            android.util.Log.w("Basara", "could not read the old Config.toml", e);
        }
        return kept.toString();
    }

    private static String apkStamp(Context context) {
        try {
            final PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.getLongVersionCode() + ":" + info.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return "unknown";
        }
    }

    /** Copies an asset directory recursively. AssetManager.list() is empty for a file. */
    /**
     * Check Game Files: the app's own files, unpacked from this APK, against the APK's. When one is missing or differs, all
     * are unpacked again at the next start of the game (prepareRuntime). Not the shader list and not what the game keeps
     * for its console (wii_bootstrap): those only have to be there.
     */
    static void repairRuntime(Context context) {
        try {
            final File dir = runtimeDir(context), stamp = new File(dir, ".apk-stamp");
            if (!apkStamp(context).equals(readText(stamp)) || sameAssetTree(context.getAssets(), "runtime", dir)) return;
            android.util.Log.w("Basara", "the app's own files are unpacked again");
            //noinspection ResultOfMethodCallIgnored
            stamp.delete();
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Basara", "the app's own files", e);
        }
    }

    private static boolean sameAssetTree(AssetManager assets, String path, File target) throws IOException {
        final String[] children = assets.list(path);
        if (children != null && children.length > 0) {
            for (String child : children) if (!sameAssetTree(assets, path + "/" + child, new File(target, child))) return false;
            return true;
        }
        if (!target.isFile()) return false;
        if (path.endsWith(".db") || path.contains("/wii_bootstrap/")) return true;
        try (InputStream want = assets.open(path); InputStream have = new FileInputStream(target)) {
            final byte[] a = new byte[1 << 16], b = new byte[1 << 16];
            while (true) {
                final int n = readFully(want, a);
                if (n != readFully(have, b) || !java.util.Arrays.equals(a, b)) return false;
                if (n < a.length) return true;
            }
        }
    }

    private static void copyAssetTree(AssetManager assets, String path, File target) throws IOException {
        final String[] children = assets.list(path);
        if (children == null || children.length == 0) {
            try (InputStream in = assets.open(path); OutputStream out = new FileOutputStream(target)) {
                copy(in, out);
            }
            return;
        }
        if (!target.mkdirs() && !target.isDirectory()) {
            throw new IOException("cannot create " + target);
        }
        for (String child : children) {
            copyAssetTree(assets, path + "/" + child, new File(target, child));
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[1 << 16];
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
        }
    }

    static void deleteRecursively(File file) {
        final File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static String readText(File file) {
        if (!file.isFile()) {
            return "";
        }
        try (InputStream in = new FileInputStream(file)) {
            final byte[] bytes = new byte[(int) Math.min(file.length(), 4096)];
            final int read = in.read(bytes);
            return read > 0 ? new String(bytes, 0, read, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    static void writeText(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
