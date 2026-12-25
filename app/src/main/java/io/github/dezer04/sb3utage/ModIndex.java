package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The .sb3umod files lying on the phone, for the Mods tab's "Available": which of them to offer. A big mod's mod.json is
 * a megabyte, and a Download folder can hold every version of several (29 packages on the user's POCO X6, 2026-12-22, read
 * in full at each return to the launcher). So each file's id and version are read once from its first bytes, and only the
 * newest package of an id that is newer than the installed one is read and checked in full, also once: what its row says is
 * kept beside its path, size and date in `store`. Plain Java: the PC test harness runs it as it is.
 */
final class ModIndex {
    /** A package to install: what its row and its install sheet say. */
    static final class Pack {
        final File file;
        private final long size, date;
        String id = "", name = "", version = "", author = "", description = "", appMin = "";
        double heavy;           // ModPackage.Manifest.heavy()
        private boolean whole;  // read and checked in full
        private boolean bad;    // not to be used: no package, damaged, for a newer app. Not kept in `store`: tried again next time

        private Pack(File file, long size, long date) {
            this.file = file;
            this.size = size;
            this.date = date;
        }

        /** The package at `file`, read already. */
        static Pack of(File file, ModPackage.Manifest m) {
            final Pack p = new Pack(file, file.length(), file.lastModified());
            p.take(m);
            return p;
        }

        private void take(ModPackage.Manifest m) {
            id = m.id;
            name = m.name;
            version = m.version;
            author = m.author;
            description = m.description;
            appMin = m.appMin;
            heavy = m.heavy();
            whole = true;
        }
    }

    private final File store;
    private final String app;
    private Map<String, Pack> known;  // by path

    /** The last offers(): the packages found, how many were looked into and how many read in full, and how long it took. */
    int found, looked, read;
    long millis;

    /** `store`: the file that keeps what was read; `app`: this version of the app (another one reads everything anew). */
    ModIndex(File store, String app) {
        this.store = store;
        this.app = app;
    }

    /** Of the packages `files`, the newest usable one of each id, when it is newer than `installed` (id -> version). */
    synchronized List<Pack> offers(List<File> files, Map<String, String> installed) {
        final long start = System.nanoTime();
        looked = read = 0;
        found = files.size();
        if (known == null) known = load();
        final Map<String, Pack> now = new LinkedHashMap<>();
        final Map<String, List<Pack>> byId = new LinkedHashMap<>();
        boolean changed = false;
        for (File file : files) {
            final long size = file.length(), date = file.lastModified();
            Pack p = known.get(file.getPath());
            if (p == null || p.size != size || p.date != date) {
                p = new Pack(file, size, date);
                try {
                    ++looked;
                    final String[] head = ModPackage.idAndVersion(file);
                    p.id = head[0];
                    p.version = head[1];
                    changed = true;
                } catch (IOException e) {
                    p.bad = true;  // not a package, or still downloading (then its size and date change)
                }
            }
            now.put(file.getPath(), p);
            if (!p.bad) byId.computeIfAbsent(p.id, k -> new ArrayList<>()).add(p);
        }
        changed |= known.size() != now.size();
        known = now;
        final List<Pack> offers = new ArrayList<>();
        for (Map.Entry<String, List<Pack>> e : byId.entrySet()) {
            final List<Pack> packs = e.getValue();
            // The newest first; of the same version the file that came last (a corrected one sent again).
            packs.sort((a, b) -> {
                final int byVersion = ModPackage.compareVersions(b.version, a.version);
                return byVersion != 0 ? byVersion : Long.compare(b.date, a.date);
            });
            final String have = installed.get(e.getKey());
            for (Pack p : packs) {
                if (have != null && ModPackage.compareVersions(p.version, have) <= 0) break;
                if (!p.whole) {
                    ++read;
                    try (ModPackage pkg = ModPackage.open(p.file)) {
                        p.take(pkg.manifest);
                        changed = true;
                    } catch (IOException damaged) {
                        p.bad = true;  // the next newest is offered
                        continue;
                    }
                }
                offers.add(p);
                break;
            }
        }
        if (changed) save();
        millis = (System.nanoTime() - start) / 1_000_000;
        return offers;
    }

    private Map<String, Pack> load() {
        final Map<String, Pack> out = new HashMap<>();
        try {
            if (!store.isFile() || store.length() > (4 << 20)) return out;
            final Object root = new ModPackage.Json(new String(Files.readAllBytes(store.toPath()), StandardCharsets.UTF_8)).document();
            if (!(root instanceof Map) || !app.equals(((Map<?, ?>) root).get("app"))) return out;
            final Object packs = ((Map<?, ?>) root).get("packs");
            if (!(packs instanceof List)) return out;
            for (Object o : (List<?>) packs) {
                final Map<?, ?> m = (Map<?, ?>) o;
                final Pack p = new Pack(new File((String) m.get("path")), (Long) m.get("size"), (Long) m.get("date"));
                p.id = (String) m.get("id");
                p.version = (String) m.get("version");
                if (Boolean.TRUE.equals(m.get("whole"))) {
                    p.name = (String) m.get("name");
                    p.author = (String) m.get("author");
                    p.description = (String) m.get("description");
                    p.appMin = (String) m.get("app_min");
                    p.heavy = ((Number) m.get("heavy")).doubleValue();
                    p.whole = true;
                }
                if (p.id == null || p.version == null || p.whole && (p.name == null || p.author == null || p.description == null
                        || p.appMin == null)) return new HashMap<>();
                out.put(p.file.getPath(), p);
            }
            return out;
        } catch (IOException | RuntimeException e) {
            return new HashMap<>();  // written by hand or cut short: everything is read again
        }
    }

    private void save() {
        final StringBuilder s = new StringBuilder("{\"app\": ").append(ModPackage.Json.quote(app)).append(", \"packs\": [");
        boolean first = true;
        for (Pack p : known.values()) {
            if (p.bad) continue;
            s.append(first ? "\n" : ",\n").append("{\"path\": ").append(ModPackage.Json.quote(p.file.getPath()))
                    .append(", \"size\": ").append(p.size).append(", \"date\": ").append(p.date)
                    .append(", \"id\": ").append(ModPackage.Json.quote(p.id)).append(", \"version\": ").append(ModPackage.Json.quote(p.version));
            if (p.whole) {
                s.append(", \"whole\": true, \"name\": ").append(ModPackage.Json.quote(p.name))
                        .append(", \"author\": ").append(ModPackage.Json.quote(p.author))
                        .append(", \"description\": ").append(ModPackage.Json.quote(p.description))
                        .append(", \"app_min\": ").append(ModPackage.Json.quote(p.appMin))
                        .append(", \"heavy\": ").append(String.format(Locale.ROOT, "%.3f", p.heavy));
            }
            s.append('}');
            first = false;
        }
        s.append("]}\n");
        final File part = new File(store.getPath() + ".part");
        try {
            Files.write(part.toPath(), s.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), store.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            // no room: read again next time
        }
    }
}
