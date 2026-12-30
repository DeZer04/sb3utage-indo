package io.github.dezer04.sb3utage;

import java.io.IOException;

/** What the app makes of a package that is for a later app (ModPackage, MoveWords, ModLayer.changed). Run by modlib_test.sh. */
public final class ModPackageTest {
    private static int all, bad;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    private static String json(String top, String character) {
        return "{\"format\": \"sb3umod\", \"format_version\": 3, \"game\": \"S3HJ08\", \"id\": \"kojiro\", \"name\": \"Kojiro\", \"version\": \"1.0\"" + top
                + ", \"characters\": [{\"id\": \"kojiro\", \"base\": 16, \"names\": {\"en\": \"Kojiro\"}" + character + "}], \"files\": []}";
    }

    /** What the player is told, or what the character got. */
    private static String said(String top, String character) {
        try {
            final ModPackage.Manifest m = ModPackage.parse(json(top, character));
            final ModPackage.ExtraCharacter c = m.characters.get(0);
            return c.group + " " + c.element + " " + c.unlock + (ModPackage.later(m).isEmpty() ? "" : " + " + ModPackage.later(m).size());
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        ModPackage.app = "1.1.0";
        // what this app knows
        is("mod null always", said("", ""), "nothing said: the page Mods, the base's element, open");
        is("b4s wind with_base", said("", ", \"group\": \"b4s\", \"element\": \"wind\", \"unlock\": \"with_base\""), "a page, an element and a rule of this app");
        // what only a later one knows
        is("mod null always + 1", said("", ", \"group\": \"kessen\""), "an unknown page: the page Mods, and it is said");
        is("mod null always + 1", said("", ", \"element\": \"water\""), "an unknown element: the base's, and it is said");
        is("mod null always", said("", ", \"unlock\": \"story\""), "an unknown rule: open from the start, as the game takes it");
        is("mod null always + 2", said("", ", \"group\": \"kessen\", \"element\": \"water\""), "both");
        is("The mod package is damaged. (mod.json: character element kojiro)", said("", ", \"element\": 7"), "an element that is no word is damage");
        try {
            for (String line : ModPackage.later(ModPackage.parse(json("", ", \"group\": \"kessen\", \"element\": \"water\"")))) System.out.println("     " + line);
        } catch (IOException e) {
            is("", e, "said");
        }
        // app_min is asked before "damaged"
        is("Needs SB3Utage 1.2.0 or newer.", said(", \"app_min\": \"1.2.0\"", ", \"base\": 44"), "a base this app doesn't have, for 1.2.0");
        is("Needs SB3Utage 1.2.0 or newer.", said(", \"app_min\": \"1.2.0\"", ", \"stats\": {\"hp\": 1}"), "stats of another shape, for 1.2.0");
        is("The mod package is damaged. (mod.json: character kojiro)", said(", \"app_min\": \"1.1.0\"", ", \"base\": 44"), "the same for this app is damage");
        is("The mod package is damaged. (mod.json: character kojiro)", said("", ", \"base\": 44"), "and when it says nothing");
        is("mod null always", said(", \"app_min\": \"1.2.0\"", ""), "one for 1.2.0 that can be read: read (it stays off by its app_min)");
        ModPackage.app = "";
        is("The mod package is damaged. (mod.json: character kojiro)", said(", \"app_min\": \"1.2.0\"", ", \"base\": 44"), "the app's version not known: as before");
        ModPackage.app = "1.1.0";
        try {
            ModPackage.parse("{\"format\": \"sb3umod\", \"app_min\": \"9");
            is("thrown", "taken", "half a file");
        } catch (IOException e) {
            is(true, e.getMessage().startsWith("The mod package is damaged."), "half a file is damage");
        }

        // the move file: its words and its format
        final MoveWords words = MoveWords.read(new java.io.ByteArrayInputStream(("# a list\nformat\nname\nrow\nrow/entries\nentries/lv\tsince 1.0.9\nstate\nstate/id\n"
                + "state/phase\nphase/fx\nfx/row\nmodes\nmodes/*\nmodes/speed\nmodes/look\nlook/spin\n").getBytes("UTF-8")));
        final String good = "format = 1\nname = \"x = 1\" # y = 2\n[[row]]\nentries = [{lv = 1}, {lv = 2}]\n[[state]]\nid = 'a'\n[[state.phase]]\nfx = [{row = 1}]\n"
                + "[modes.rage]\nspeed = 1.4\nlook = {spin = 3}\n[modes.\"Dark Rage\"]\nspeed = 2";
        is("[]", words.unknown(good), "words this app knows, names of the author's own among them");
        is("[phase/drag]", words.unknown(good.replace("fx = [{row = 1}]", "fx = [{row = 1}]\ndrag = 2\n  drag2.x = 1").replace("drag2.x = 1", "")), "a word in a table where it isn't known");
        is("[fx/lv, row/lv, lock, lock/id, lock/what, what/a]", words.unknown("[[state]]\n[[state.phase]]\nfx = [{lv = 1}]\n[[row]]\nlv = 2\n[[lock]]\nid = 3\nwhat = {a = 1}\n[[lock]]\nid = 4"), "each once, and those below an unknown one, as the game names them");
        final MoveWords item = MoveWords.read(new java.io.ByteArrayInputStream("*_item\nitem\nitem/name\nstate\nstate/rate\nstate/on\non/window\n".getBytes("UTF-8")));
        is("[]", item.unknown("[item]\nname = 'x'\n[[state]]\nrate = 1\nrate_item = 2\non = {window = 1, window_item = 2}\non_item = {window = 3, window_item = 4}"), "a word's value for his own item (_item), also a whole table's");
        is("[state/lock_item, state/window_item, _item]", item.unknown("_item = 1\n[[state]]\nlock_item = 1\nwindow_item = 2").toString().replace("[_item, state/lock_item, state/window_item]", "[state/lock_item, state/window_item, _item]"), "but not beside a word that isn't known there");
        is("[state/rate_item]", MoveWords.read(new java.io.ByteArrayInputStream("state\nstate/rate\n".getBytes("UTF-8"))).unknown("[[state]]\nrate_item = 1"), "a list without *_item");
        is("[modes/heat, look/turn]", words.unknown("[modes.rage]\nheat = 1\nspeed = 2\nlook = {turn = 1, spin = 2}"), "words below a name of the author's own");
        is("[]", MoveWords.read(new java.io.ByteArrayInputStream(new byte[0])).unknown("lock = 1"), "an app without a list says nothing");
        is("1 1 2 12", MoveWords.format("") + " " + MoveWords.format("format = 1") + " " + MoveWords.format("# format = 9\nformat = 2 # c\n[a]\nformat = 7") + " " + MoveWords.format("format=1_2"), "the format at the top");
        int crashed = 0;
        final java.util.Random random = new java.util.Random(3);
        for (int i = 0; i < 30000; ++i) {
            final StringBuilder s = new StringBuilder(good);
            for (int n = random.nextInt(4); n >= 0; --n) s.setCharAt(random.nextInt(s.length()), "[]{}\"'=.,#\n\\ a1".charAt(random.nextInt(15)));
            try {
                words.unknown(random.nextBoolean() ? s.toString() : s.substring(0, random.nextInt(s.length())));
                MoveWords.format(s.toString());
            } catch (RuntimeException e) {
                ++crashed;
            }
        }
        is(0, crashed, "30,000 broken move files: none crashes");
        final java.io.File pkg = java.io.File.createTempFile("words", ".sb3umod");
        for (String toml : new String[] {good, good + "\n[[lock]]\nx = 1", "format = 2\n" + good.substring(11)}) {
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(pkg))) {
                z.putNextEntry(new java.util.zip.ZipEntry("payload/1"));
                z.write(toml.getBytes("UTF-8"));
            }
            final String sha = ModLayer.hex(ModLayer.sha1(toml.getBytes("UTF-8")));
            final ModPackage.Manifest m = ModPackage.parse(json("", "").replace("\"files\": []", "\"files\": [{\"path\": \"nativeWii/roster/kojiro/kojiro/moveset.toml\", \"kind\": \"file\", "
                    + "\"op\": \"add\", \"dst_size\": " + toml.length() + ", \"dst_sha1\": \"" + sha + "\", \"payload\": \"payload/1\"}]"));
            final java.util.List<String> found = ModPackage.look(m, pkg, words);
            final java.util.Map<String, String> refused = ModLayer.precheck(java.util.Collections.singletonList(new ModLayer.Mod(m.id, m.version, "0", pkg, m)), "1.1.0", "jp");
            is(toml == good ? "[] [] {}" : toml.startsWith("format = 2") ? "[] [] {kojiro=This mod needs a newer SB3Utage.}"
                    : "[kojiro: lock, lock/x] [Some of its moves need a newer SB3Utage.] {}",
                    found + " " + ModPackage.later(m) + " " + refused, toml == good ? "a package this app knows whole" : toml.startsWith("format = 2") ? "a move file of a later format: the mod stays off" : "a word it doesn't know: he plays, and it is said");
        }
        //noinspection ResultOfMethodCallIgnored
        pkg.delete();

        // a layer that another version of the app made
        final ModLayer.Result made = new ModLayer.Result();
        made.extra.put("app", "1.0.9");
        final java.util.Map<String, String> now = java.util.Collections.singletonMap("app", "1.1.0");
        is("null", ModLayer.changed(made, now), "made by 1.0.9, nothing left out: it stays");
        made.refused.put("kojiro", "Needs SB3Utage 1.1.0 or newer.");
        is(true, ModLayer.changed(made, now) != null, "made by 1.0.9, which left a mod for 1.1.0 out: made again");
        is("null", ModLayer.changed(made, java.util.Collections.singletonMap("app", "1.0.9")), "the same app: it stays");
        made.refused.clear();
        made.extra.put(ModLayer.LATER, "yes");
        is(true, ModLayer.changed(made, now) != null, "a character without his page then: made again");
        is(true, PrepareReason.words(ModLayer.changed(made, now), s -> s, true).startsWith("Changed: the app."), "and the player is told that the app changed");

        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
