# .sb3umod v1: mod packages for Sengoku Basara 3 Utage (S3HJ08)

Status: draft 3 (2026-12-19). One format for every tool that makes mods (Mod Studio in the browser,
the Python reference in `tools/sb3umod/`) and every place that plays them (SB3Utage Android 1.0.8.1+,
the PC build, the web "Mods → Riivolution" page for Dolphin and Wii).
Draft 2 = draft 1 with the points the Android app settled and the Mod Studio's texture rules in one copy;
`textures_base` is a list of base tags. Draft 3 adds extra playable characters (`characters`, section
"Extra characters") and copies of disc files at new paths (`from`); a package that uses either is
`format_version` 2. `former_ids` (section "A new id") makes it `format_version` 3, a skin that carries only its difference ("What a skin carries") 4, a piece of the game that is named and not carried (`copy`, "members[]") 5.
`lang` (section "Languages", app 1.0.9) needs no new number: an app that doesn't know it plays the normal list.

## Principles
- **No game data in a package.** A package carries only differences against the ORIGINAL Japanese disc
  (VCDIFF), plus content the modder made. Every applier rebuilds files from the player's own game.
- **Member level, not file level.** Game files are MT ARC v7 containers. A mod changes members; the
  applier merges those members into whatever base the player runs (JP disc, Full Patch Indo, Full Indo +
  Sin-Nohara, a future patch). The translation changes other members of the same ARCs (e.g. `cp_name_*`
  textures in `plNNN.arc`/`plNNN_def.arc`), and both survive.
- **Checked or refused.** Every op names the SHA-1 of its source and result. A mismatch refuses the whole
  mod; nothing is half-applied.

## Container
A zip (stored or deflate), extension `.sb3umod`:

```
mod.json                 manifest (UTF-8)
payload/NNNN.vcdiff      VCDIFF (RFC 3284, xdelta3 -e -9 -S none -A: no secondary compression, no app header)
payload/NNNN.bin         whole new content
textures/...             optional Dolphin-format texture pack (tex1_..._N.png, tex1_..._N_mipK.png), played like a texture mod
preview.jpg              optional, ≤ 512 KB, shown in mod lists
discs.json, discs/...    optional: how its changes are made on a disc that has our translation in it ("Translated discs")
```

## mod.json
```json
{
  "format": "sb3umod",
  "format_version": 1,
  "game": "S3HJ08",
  "id": "fuma-sayap-k2",              // [a-z0-9_-]{1,40}, unique
  "name": "Sayap Fuma (Kostum 2)",
  "version": "1.1",                    // compared like app versions (1.10 > 1.9)
  "author": "DeZer04",
  "description": "…",
  "license": "…",                      // optional
  "app_min": "1.0.8.1",                // optional: oldest SB3Utage that can play it
  "bases": {"any": true, "tested": ["jp", "full@1.4.0", "full-sn@1.4.0"]},
  "textures_base": ["jp"],             // with textures/: the bases its names were computed for, e.g. ["jp", "full-sn@1.4.0"]
  "requires": [],                      // ids of mods that must be active (and earlier in the order)
  "conflicts": [],                     // ids that must not be active together with this one
  "former_ids": ["azai-local"],        // optional, with characters: the ids they had before, the oldest first ("A new id")
  "files": [ … ]
}
```
The ids `azai`, `hanbei`, `katsuie` and `ashikaga` are the project's own characters. A released app and launcher take a mod with one
of them (or with one in `former_ids`) from the Mod Library only, and only signed ("Signed packages"); test builds take it from a file
too. The app keeps them, and every merged layer with one of them, in its own storage (`files/Mods`) and not in `SB3Utage/Mods`; a
folder with such an id that is put into `SB3Utage/Mods` by hand is not used. From 1.1.0 on:
- The ids of the characters still to come are the project's too (`ModPackage.RESERVED`, `ModPackage.Reserved`: one list, twice).
- A package that a key of the project signed is the project's whatever its id, so a character that isn't in the list needs no new app.
- A player's own mod that was installed under such an id before stays where it is and plays on.
- Mod Studio's characters never have such an id: it adds a hyphen and four characters by chance to the name.

### files[]
```json
{
  "path": "nativeWii/rom/player/pl008/pl008_def.arc",   // disc path below files/, forward slashes
  "kind": "arc",                                         // "arc" | "file"
  "orig_size": 1044077,                                  // size of the ORIGINAL JP file (only told; the members' checksums decide)
  "members": [ … ]                                       // kind "arc"
  // kind "file": "op": "patch"|"replace"|"add", "src_sha1", "dst_size", "dst_sha1", "payload"
}
```
**`from` (draft 3, format_version 2).** A file entry may name `"from": "nativeWii/…"`: the file at `path` is NEW (the
disc must not have it) and starts as a copy of the `from` file, as the active base has it (the translation's
version when it has one); its member ops are checked against the ORIGINAL disc's `from` file and applied on top.
`orig_size` is then the `from` file's. Only paths below `nativeWii/roster/` may use `from`. Copies never get the
"Copies of shared resources" ops (an extra character's model must not change the enemy copies of its base).

### Languages (`lang`)
Text a mod brings (an extra character's talk files above all) replaces the translation's. A file entry may carry a list
of its own for a language, which then stands for the entry's normal ops:

```json
{ "path": "nativeWii/roster/azai/azai/rom/jpn/id/msg_m001_pl016.arc", "kind": "arc", "from": "…",
  "members": [ … ],                      // the normal list: every language without one of its own, and every app before 1.0.9
  "lang": {"en": {"members": [ … ]}, "ja": {"members": [ … ]}} }
{ "path": "nativeWii/roster/azai/azai/rom/jpn/brief/id_brief_b030.arc", "kind": "file", "op": "add", "dst_size": …,
  "lang": {"en": {"op": "add", "dst_size": …, "dst_sha1": "…", "payload": "…"}} }
```
- Languages: `id`, `en`, `ja`. Readers pass over any other; the Mod Library refuses it.
- A list is whole: nothing is taken over from the normal one. `path`, `kind`, `from` and `orig_size` are the entry's.
- **The language in use** is the one the game talks on the active base, the same for every mod of a layer: `ja` without a
  patch, or with one that has no `nativeWii/rom/jpn/id/msg_m001_pl000.arc` (it leaves the talk alone, as `desc` does);
  `en` for a patch with `en` as a part of its id between `-` or `_` (`full-en`); `id` for every other patch, one copied in
  by hand (`manual`) too. It follows from the patch, so the layer key needs nothing more, and in co-op both phones have
  the same one: player 2 plays player 1's patch.
- A skin's file has no `lang`. A skin's `patch` of a member that differs between the languages fits one of them only.

### members[] (kind "arc")
```json
{
  "member": "motion\\pl008\\pl008",   // ARC member name exactly as stored (backslashes)
  "type": "76820d81",                 // type hash, 8 lowercase hex: identity = (member, type)
  "flags": 2,                         // ARC entry flags for the result (low 3 bits of the size word)
  "op": "patch",                      // "patch" | "replace" | "add" | "remove"
  "src_size": 666768, "src_sha1": "…",// the ORIGINAL JP member, decompressed (patch, replace, remove)
  "dst_size": 717448, "dst_sha1": "…",// the result, decompressed (patch, replace, add)
  "payload": "payload/0002.vcdiff",   // patch: VCDIFF against the original member; replace/add: .bin
  "after": "model\\game\\pl008\\pl008_2p_face_MM:241f5deb"   // add only: insert after this member (else at the end)
}
```
**`copy` (format_version 5).** Some of what a mod adds is a member the game has already, under another name or in another file. An
`add` then names it instead of carrying it:

```json
{ "member": "effect\\mod\\iwa\\iwa00", "type": "58a15856", "flags": 2, "op": "add", "dst_size": 19328, "dst_sha1": "…",
  "copy": {"path": "nativeWii/rom/demo/evm/evm016_03.arc", "member": "effect\\mod\\iwa\\iwa00", "type": "58a15856"} }   // and no payload
```
- The applier reads the member from the player's **disc** (never from the active patch), checks `dst_size` and `dst_sha1`, and goes on as
  with a payload: the files it makes are the same, byte for byte.
- No such file, no such member or another content: the whole mod is refused, as for any other change that doesn't find its original
  ("Checked or refused"). `discs.json` has no way round it: who makes a package takes the piece from where all our released discs have
  the same (`tools/sb3umod/copies.py make PKG --out NEW` does, and `discs.py check` looks again).
- Only an `add` into an ARC may have it, a skin's too. `path`: a disc path as in `files[]`, not below `nativeWii/roster/`; `member` and `type` as above.
- A reader from before refuses the package by its number, before anything is installed.

SHA-1 is always over **decompressed** member bytes: each platform's deflate output differs, so compressed
streams are never compared.

## Applying (every applier does exactly this)
Inputs: the original disc (read-only), the active patch's files (or none), the ordered list of active
mods (lowest priority first).

For each target path, in a stable order:
1. **Base file** = the active patch's file at that path if it has one, else the disc file.
2. Read the base ARC (member order, names, types, flags, streams).
3. For each active mod touching the path, lowest priority first, for each op:
   - `patch`: read the member from the **original disc** file, check `src_size`/`src_sha1`, apply the
     VCDIFF, check `dst_size`/`dst_sha1`, put the result in place of the base member (same position).
   - `replace`: check the original member's sha1, put the payload in place.
   - `add`: insert after `after` (or append). Already present → treat as replace by that mod.
   - `remove`: drop the member.
   A failed check refuses the mod: skip all its ops on every path and report it.
4. Rebuild the ARC: keep the base's member order; reuse the base's compressed stream for every member
   not touched; deflate touched members; entry flags from the op; ARC version from the base. No padding.
   The game reads any zlib stream, but co-op compares the files' sizes: two phones must pack a member to the same
   bytes, whatever their Android version. The app therefore packs with its own code (ArcDeflate.java = zlib level 6,
   byte for byte), never with the system's zlib.
5. `kind: "file"` targets work the same with the whole file as the one "member".

### Priority and conflicts
- Two mods on the same member: the later (higher priority) one wins the whole member. Mod lists show
  "partly overridden by X".
- A mod member the active translation patch also changed: the mod wins; lists show a warning.
- `requires` / `conflicts` are checked before merging; a broken rule keeps the mod off with a reason.
  Of two conflicting mods the higher one in the order stays on. A required mod must be lower in the order
  (applied earlier) than the mod that requires it.
- `bases.any: false`: the mod plays only on a base whose tag (`full@1.4.0`) or bare id (`full`, `jp`) is in
  `bases.tested`.

### Texture packs (`textures/`)
- `textures/` plays ahead of the player's own texture mods and of the patch's textures (the order the game gets:
  .sb3umod mods top first, the ticked texture mods, the active patch's `Textures/`, the HD cache).
- Names follow Dolphin. Dolphin names a texture after the bytes the game loads, so a texture the base patch
  changes (most menu / HUD textures of a translation) has another name on that base: a pack made on `jp` matches
  only the untouched textures on `full@1.4.0`, and the other way round.
- `textures_base` is a **list of base tags** (the same tags as `bases.tested`: `"jp"`, `"<patch id>@<version>"`),
  the bases whose texture files the names of `textures/` were computed from: `["jp"]`, or `["jp", "full-sn@1.4.0"]`
  for a pack carrying the names of both (two copies of a picture where the names differ). Readers also accept a
  single string as a list of one. Writers set it whenever there is a `textures/` pack (the Mod Studio always
  does); a writer that knows the pack fits only some bases also sets `bases.any: false` with those bases in
  `bases.tested`.
- The app warns when none of the listed bases is the base in use (Full Indo + Sin-Nohara counts as Full Indo)
  and the pack's names differ between the bases (assets/texture_bases maps, tools/u_texture_basemap.py).
  Without the field the app judges by the names alone.
- `_m` in a name only when the game samples the texture with a mip filter (model materials whose layer min
  filter is a mip mode; never the 2D layouts, although many of their TEX0 carry mips). `_mip1` .. `_mipN` are
  the custom levels, each exactly half the size of the one before.

### Other rules
- A `patch`/`replace` target member missing from the base (the patch removed it) is inserted after its
  neighbour from the original ARC.
- Every `path` must start with `nativeWii/` (the layer maps `/sb3umods` onto `/nativeWii`); readers refuse
  other paths.

### The order that counts
Most mods have nothing to do with each other: then every order of them gives the same files. An app puts the ticked mods into one
order that stands for all of those before it makes the key and merges, so that moving such a mod makes nothing anew:
- Two mods stay as the player has them when they change the same file, both bring extra characters, both are skins, one is named in
  the other's `requires` or `conflicts`, one is a skin of the other's character, or they are one mod under two ids (`former_ids`).
- With a skin of a character's former id beside that character, all stay as the player has them (the skin moves, see `former_ids`).
- Otherwise, from the lowest priority up, the next one is always the mod with the smallest id among those with nothing below them left.
- Texture packs are no part of the layer and play in the player's order.
- In a co-op session a phone tells its mods in this order, and takes the other one's list as it is told.

### Layer key
`key = sha1("sb3umod-merge-3" + base id + "@" + base version (or "jp") + for each active mod in the order above:
id + "@" + version + ":" + sha256 of the package)`. The merged files are rebuilt only when the key changes.
Save states get the tag `+m:<first 8 hex of key>` so a state made with other mods is recognised.

### Copies of shared resources
MT resources are shared by path, and the game keeps byte-identical copies of some members in other ARCs:
costume-1 player models and `wpNNN_21..23` weapons in `rom/enemy/mNNN.arc` (story enemies) and in demo
ARCs. A mod that changes such a member must list an op for every ARC holding the same original member
(same name, type and `src_sha1`). Tools find them with a disc-wide member index; appliers just apply.

### Translated discs (`discs.json`)
Our translations also come as patches for the ISO. On such a disc the ORIGINAL a change is checked against isn't there: the
translation changed the member, or took it away. An applier tells by the SHA-1 of what the disc has, never by a size or a name:

1. it is the op's `src_sha1`: as always;
2. it is the op's `dst_sha1` (for a `remove`: there is no such member): the result is there already;
3. `discs.json` in the package has a way from it: the result is made that way, and checked against `dst_sha1` as always;
4. else the whole mod is refused. When the disc's own talk (`rom/jpn/id/msg_m001_pl000.arc`) is Indonesian or English, the
   player is told that the mod needs the original game file.

So the files are the same, byte for byte, as with the original disc and the same translation as an in-app patch, and so is the
layer key. The language that picks a `lang` list is the in-app patch's, and without one that brings the talk the disc's own.

```json
{ "format": 1, "discs": ["en-1.0", "id-1.4.1"],                 // the discs it was made for, only told
  "ways": [ { "src_sha1": "…", "src_size": 33056, "dst_sha1": "…", "payload": "discs/….vcdiff" },   // from this member
            { "dst_sha1": "…", "payload": "discs/….bin" },                                        // the disc has no such member
            { "src_sha1": "…", "src_size": 416, "orig_sha1": "…" } ],                              // a remove, by its src_sha1
  "order": { "nativeWii/rom/…": ["name:type", …] } }                                               // disc path (a copy's `from`)
```

- A way belongs to what it starts from and what it makes, not to a file: whatever change of the mod wants that result from that
  member uses it. `.vcdiff`: a difference from the disc's member. `.bin`: the result whole; it may be a `payload/` entry too.
- `order`: the original disc's members of an ARC that a translated one lacks some of (names only), so that "after its neighbour
  in the original" (below) finds the same place.
- Limits: 4 MB of JSON, 20,000 ways, 2,000 orders with 200,000 names in all. Every `dst_sha1` (`orig_sha1`) is the one of an op
  of this mod, every order is of a file it changes, every payload is in the package; else `discs.json` is damaged and the mod
  refused. It is read only when an op needs a way, so the original disc never asks for it. A `format` above 1: as if it weren't
  there. An app from before 1.0.9 doesn't know the entry and plays the mod on the original disc as ever.
- No member of the game's goes into it, only the mod's own results and differences to them. `tools/sb3umod/discs.py add PKG` makes it
  for all our released discs, as the last step before a package is signed; `check` makes every way and compares.

## Extra characters (draft 3)
An extra playable character plays with a BASE character's moveset (Utage's ids 0..29: the class uPlNNN, motions,
attack data, AI, voice and sound effects stay the base's; the game keeps the base's id everywhere) and brings its own
model, weapons, portrait, name card and progress. Only SB3Utage (Android, PC) can show them; the Wii and Dolphin have no
runtime hooks.

```json
"characters": [
  {
    "id": "azai",                         // [a-z0-9_]{1,24}, unique in the mod; its key is "<mod id>/<id>"
    "base": 16,                           // the base character's id, 0..29
    "costume": 1,                         // the base's costume slot its model rides: 1 = the _2p files (default), 0 = costume 1
    "names": {"en": "Azai Nagamasa", "id": "Azai Nagamasa", "ja": "浅井長政"},   // en required, ≤ 40 characters each
    "voice": "base",                      // only "base" for now
    "unlock": "always",                   // "always" | "with_base" (selectable when the base is)
    "group": "b4s",                       // optional: its select page group (below); default "mod"
    "element": "light",                   // optional: fire | lightning | dark | light | ice | wind | quake; default the base's
    "stats": {"hp": 30000, "attack": 330, "defense": 230},   // optional: its level-1 stats (below); default the base's
    "own_names": true                     // optional (draft 4): its battle files carry resource names of their own
  }
]
```
**Select page groups** (`group`): the select grid's page 0 is the game's own 30 generals; the extra characters
follow one game per group, each group from a new page, up to 30 a page (at most 8 extra pages, 240 characters), in
this order: `b4s` (Basara 4 Sumeragi), `b2h` (Basara 2 Heroes), `yd` (Sanada Yukimura-den), `npc` (Utage's own
non-playable generals), `mod` (any other character). A package without `group`, an older one included, is `mod`.
In game a player turns its page with R1 / L1 (a pad's R1 / L1 are the Classic ZR / ZL; Classic R / L work too), with
wrap-around; each page shows its group's title and its number ("Basara 4 Sumeragi  2/6").
**Element and stats**: the select screen's status panel and the status header of the screens after it (the stage
list) show the character's own element icon and HP / attack / defense in place of its base's when it brings them:
best as its own rPlParam record in `portrait.arc` (`roster\<tag>\param`, below: element, the 100-level HP table,
attack and defense powers exactly as the game reads them), else as `element` / `stats` (optional): `stats` are
Utage's level-1 values (the record's mDefaultHp, mAttackPower, mDefensePower: e.g. Tachibana Muneshige 32000 / 350 /
220, Date Masamune 27000 / 260 / 140; at a higher level HP follows its base's HP table scaled by hp / the base's).
`element` also overrides the record's. The level and the equipment count as for any general. `quake` (揺) is element
7, Basara 4 Sumeragi's 7th, which Utage lacks: its own icon (`nativeWii/roster/element7.arc`, written by the applier
below) and, for a character whose battle record carries it, its own proc (camera shake, the character's own hit effect
and area hits from its `moveset.toml` `[element7]` section; runtime `utage_element7.cpp`). (Shown on these screens:
in battle the base's record counts until the character's battle set brings its own.)
Its files are below `nativeWii/roster/<mod id>/<id>/`:
- `rom/...` copies (`from`) of its BASE's disc files at the same relative paths, e.g.
  `rom/player/pl016/pl016_model_2p.arc` (`from` `nativeWii/rom/player/pl016/pl016_model_2p.arc`), its weapons
  `pl016_wepNN_2p.arc`, cutscene close-ups `pl016_ev_face_2p.arc` / `pl016_ev_hand_2p.arc`, and the per-id menu files
  (`rom/jpn/result/pl016.arc`, `rom/jpn/id/friend_016.arc`, `rom/jpn/pause/friend_016.arc`,
  `rom/jpn/common/pl_face/pl016.arc`, `rom/quest/id/idPackPl016.arc` …). Player files must be the base's (`plNNN`).
  While the character is picked the runtime lays these over its base's files.
- **Own names** (`own_names: true`, draft 4): its battle files (everything in `rom/player/plNNN/` except `plNNN_id.arc`
  and the event face/hand files) are NOT laid over. Their members are renamed in place, the token `plNNN` (any case)
  -> `name_tag` and `wpNNN` -> `w` + `name_tag[1:]`, in member names and in resource paths inside members whose renamed
  path is a member of the set (same length, so offsets stay valid). The runtime loads them from the character's folder
  and maps only the character's own requests (its actor's init and states, its player slot's preload) by the same
  rule, so a non-player or other player's base in the same battle keeps the game's files and names.
  `name_tag` = `r` + the last 4 base-36 digits of the 10-hex ui tag's value (a leading `p` becomes `q`).
  The converter does this renaming. A package may also leave every name as the disc has it (Mod Studio's "Buat Karakter"): from the
  app after 1.0.9 on, the runtime itself gives its models, textures and effects the character's name while it reads the files,
  so the character and his general keep their own looks in one battle; in 1.0.9 the file read first gives its look to both.
  All or nothing: one name with `name_tag` in it, and the runtime renames nothing. In a co-op session with a 1.0.9 it doesn't
  either. Names with the number but without `pl`/`wp` before it (`cp_face_msg_NNN`) stay shared.
- `ui.arc` (kind `file`, op `add`): its select-grid face, one TEX member `roster\<tag>\face` (72x72).
- `moveset.toml` (optional, kind `file`, op `add`): its own moves for the roster player class (command rows, native
  states, 固有技・改, the 固有奥義 switch, ...; the runtime reads it from the character's folder with the roster
  definitions). Without it the character plays its base's moves.
- `portrait.arc` (optional, kind `file`, op `add`): `roster\<tag>\cg` (512x512, laid out like the game's
  charasele_01 portrait: the select screen shows it in nine pieces, the eight border pieces fading out towards the
  frame's edges as the game's own portraits do) and `roster\<tag>\name` (512x64, like charasele_02); optionally
  `roster\<tag>\army` (128x32, like army_NNN: the army label above the name, e.g. 浅井軍) and `roster\<tag>\kamon`
  (256x256, like kamon_NNN: the crest behind the name); without them the select screen shows its base's. While the
  character plays, the briefing's army label, the 天下統一 screens' army label and army crest, and its personal crest
  (drama, cards, battle HUD) show these too. Optionally `roster\<tag>\param` (type `0b52347d`): its own rPlParam
  record, an XFS v8 file like game.arc's `actorParam\plNNN\plNNN` (element and stats above). Optionally its battle
  dialog name plate `roster\<tag>\cp_name_pl` (128x64) and face `roster\<tag>\cp_face_msg` (128x64), its HUD
  face `roster\<tag>\cp_face` (128x128) and its small name `roster\<tag>\name128` (128x64, the stage list header,
  results), like cp_name_pl_NNN / cp_face_msg_NNN / cp_face_NNN / name_NNN: shown in place of its base's on every
  screen but the select while it plays (決戦 and versus too, where the base's are resident from the menus), unless its
  base plays too. Optionally its army's soldier names `roster\<tag>\cp_name_army` (256x128, like
  cp_name_army_NNN_a: its base army's atlas with the first two names, 武将 and 兵士, written for its own army): the
  battle HUD's own-army messages.
- `<tag>` = the first 10 hex digits of sha1(`"<mod id>/<id>"`), so names never clash between mods. TEX members are the
  game's layout (Mod Studio's writer): any GX format the game reads; RGB5A3 or C8 + palette keep soft edges.

**Applying.** After merging, the applier writes `nativeWii/roster/roster.toml` into the layer (and sets `create`):
```toml
format = 1
base_title = "Basara 3 Utage"  # page 0's title
[[group]]                      # the select page groups in page order (all five, as listed above)
id = "b4s"
title = "Basara 4 Sumeragi"
# ... b2h "Basara 2 Heroes", yd "Sanada Yukimura-den", npc "Utage NPC Generals", mod "Mods"
[[character]]                  # one per character of the applied mods, lowest priority first = slot order
key = "azai-mod/azai"
mod_version = "1.0"
base = 16
costume = 1
name_en = "Azai Nagamasa"
name_id = "Azai Nagamasa"
name_ja = "浅井長政"
unlock = "always"
group = "b4s"                  # "mod" when the package names none
element = "light"              # only when the package names one
stats = [30000, 330.0, 230.0]  # only when the package names them: hp, attack, defense
ui_tag = "0123456789"
name_tag = "r1abc"             # only with own_names
dir = "/nativeWii/roster/azai-mod/azai"
files = ["portrait.arc", "rom/player/pl016/pl016_model_2p.arc", "ui.arc"]   # below dir
```
Beside it the applier writes `nativeWii/roster/select.arc`: the page title canvas, one TEX member
`roster\select\title` (512x64 RGB5A3, all clear) that the runtime draws each page's title into; the same 315 bytes in
every applier (sha1 a99ef745b15faa9d33ea27571ba6b1bb2063dede; tools/sb3umod/modpkg.py `SELECT_ARC_B64`). Without it
(an older applier) the pages work and show no title.
And `nativeWii/roster/element7.arc`: element 7's (quake, 揺) icon, one TEX member `roster\element7\icon` (128x128
RGB5A3 laid out like the game's element atlas, the icon in cell 0), the same 1272 bytes in every applier (sha1
16fc49f466cc3867ddf86d6dae965779fe55072e; modpkg.py `ELEMENT7_ARC_B64`). Without it element 7's icon panes stay hidden.
No mod may ship `roster.toml`, `select.arc` or `element7.arc` itself. Progress is kept per `key` in a side file beside the save
(`share/roster_h.bin`); save_h.bin is never changed by a character.

**Roster options** (SB3Utage only): a package may add `nativeWii/rosteropt/<option>.toml` (kind `file`, op `add`; outside
`nativeWii/roster/`, which belongs to characters). The runtime reads it once a run. Known: `maxlevel.toml` (`format = 1`,
`level = 1..100`): while the package is active every extra character plays at that level (its HP, attack and defence
follow its own record's row for it, and everything its moveset unlocks by level is open); its real level and
experience stay in the side file, so turning the package off gives its real progress back; the game's own characters
and save_h.bin are not affected. Reference package: `roster-maxlevel-test` ("Roster: Level MAX (tes)").

**Skins (a mod that changes another mod's character).** A file entry below `nativeWii/roster/<other mod>/<character>/`
is allowed when `<other mod>` is in the mod's `requires`: `kind` `arc`, a path that ends in `.arc`, no `from`, no
`orig_size`, and every member op is `add` or `patch` (below): members put into that character's ARC as the mods below left it (a
member that is there is replaced in place, else it goes after `after` or last). Nothing is measured against the disc.
Such a mod uses format_version 2, or 4 with a `patch`. An applier refuses the mod when `<other mod>` as installed doesn't ship that path (made
for another version of it), and `requires` keeps it off while the character is off or above it in the order. The
character's own work isn't reported as "overridden" by its skin. Member names of a character with `own_names` hold its
name tag, which comes from `<mod id>/<character id>`: a skin fits one mod id, and the ones that name it in `former_ids`.

**What a skin carries (format_version 4).** Only its difference from the character, so that a shared skin isn't a copy of
somebody's character and does nothing without it. The difference is counted at three levels:
- **Members.** A member the skin leaves as it is isn't in the package. One the character doesn't have is an `add`. One it has is a
  `patch`: a VCDIFF as for disc members, with `src_size` / `src_sha1` of *the character's own member*: what the character's package
  makes from the original disc, never what a translation or another skin made of it. Of two skins on one member the higher wins.
- **Points (vertices).** A tool that edits a model keeps the order of its arrays and display lists: a point that moved gets its new row
  in its old place, or after the last row when an unmoved point shares it. The patch then writes the moved rows and takes the rest from the character.
- **Weights.** A repainted point changes its matrix number, the blend it uses and the matrix loads of its batch; the other batches stay.
A patch that has to renumber a model (triangles removed, a part drawn in another number format, another model put in) is as valid
but bigger. `sb3umod.py verify` says per member how much a skin writes itself; a writer uses `patch` for every member the
character has. Readers still take an `add` there (skins made before this rule).

`made_for` (optional): `{"<other mod>": "<version>"}`, the version of the character the skin was made with. It decides nothing: a
patch fits as long as the character's member is the same, whatever the version says. When it isn't, the applier refuses the skin and
uses `made_for` to say which is the older one: the character installed is newer (the skin needs an update from its maker), it is
older (update the character), or, without `made_for`, only that the skin is for another version of it. The character stays on.

**A new id (`former_ids`, format_version 3).** A mod with `characters` may name 1 to 4 other ids they had before, the
oldest first (none of them in `requires` or `conflicts`). Every applier then does exactly this:
- **Names stay.** The ui tag and the name tag are made from `<oldest id>/<character id>`, so no member, texture or sound file
  of the package is renamed when the id changes. Only the folder (`nativeWii/roster/<id>/…`) and `key` in roster.toml follow the id.
- **Never both.** Two mods that share an id, present or former, clash like `conflicts`: the higher one stays on.
- **Skins move along.** With the old id's package off, a skin made for a former id is merged as if it named the present one, in its
  paths and in `requires`. A mod that is nothing but such a skin, when it is below the character, is merged right above it;
  several keep their order. The package itself isn't changed, and the layer key is made from the list before the move.
- **Nothing else.** A former id doesn't satisfy `requires` of a mod that has no skin file for it, and it works forward only: a
  skin made for the new id stays off on the old package. Progress doesn't follow this field: the game keeps it per `key`, where
  `<x>-local` counts as `<x>`.
- The mod library refuses a former id that is, or was, the id of another account's mod. A package installed by hand has no such check.
A skin kit made from such a package (tools/sb3umod/skinkit.py) lists them as `skin_kit_former`, so Mod Studio opens a skin made
for the old id on it and exports it for the new one.

**Signed packages.** The project's own characters (the ids above) carry a signature. It is the comment of the zip, 160 ASCII bytes,
so a signed package is read, checked and served like any other:
`SB3UMOD-SIGN 1 <signer> <signature>` with
- `<signer>` = the first 16 hex digits of the SHA-256 of the public key (X.509 SubjectPublicKeyInfo),
- `<signature>` = ECDSA on P-256 with SHA-256, r and s as 64 lower-case hex digits each, over the whole file but its last 160 bytes
  (the zip's last record with the comment's length, 160, is part of what is signed).

The app and the launcher carry the public keys and look at the package when it is installed and when they build a layer from it (a layer
with such a character that was made by another rule, by a test build or with other keys, is built anew):
- A reserved id without a signature is refused; a test build takes it. One that was changed, or signed with a key they don't know, is
  refused by both. A refused package leaves what was installed before as it was.
- Any other mod is taken with or without a signature, whoever made that. Only one that says a key of theirs signed it must be
  as it was signed.
- Without a key in the app nothing is checked.

It is the last step of making a package (`tools/sign`): anything that writes the zip anew drops it, also the site when it raises a
version number or changes an id. It says who made a package; it doesn't keep its content from being packed again under another id.

**Riivolution / Dolphin export:** files below `nativeWii/roster/` and `roster.toml` are left out (they would do
nothing there); the page lists the characters as "SB3Utage only".

**What a later app has (from 1.1.0 on).** An app that meets something in a character that only a later one knows plays him without it
and tells the player so, instead of calling the package damaged:
- an unknown `group`: the page Mods; an unknown `element`: the base's; an unknown `unlock`: `always`;
- a word in `moveset.toml` that isn't in `assets/roster_words.txt` (made from the game's source by `tools/roster_words.py`, which also
  says which words of a move file are not on it: `--file`): the game passes over it and logs it, a line at the mod says that some of
  his moves need a newer version;
- a `format` at the top of `moveset.toml` higher than the game takes: the mod stays off.

`app_min` comes before all of it: a package that can't be read and names a later app is said to need that app. A layer from which an
app left a mod out, or in which it didn't know something, is made anew by another version of the app. Apps up to 1.0.9 do none of
this: for them `app_min` stays the only guard, so a package that needs any of it names it.

**Validation rules (mod library and every reader):**
1. `format_version` 2 when `characters`, `from` or a skin is used, 3 with `former_ids`, 4 with a `patch` in a skin, 5 with a `copy`; readers that know only a lower one refuse it.
2. Character ids `[a-z0-9_]{1,24}`, unique in the mod; `base` 0..29; `costume` 0 or 1; `names.en` non-empty, every
   name ≤ 40 characters; `voice` "base"; `unlock` "always" or "with_base"; `group` (optional) one of `b4s`, `b2h`,
   `yd`, `npc`, `mod`; `element` (optional) one of `fire`, `lightning`, `dark`, `light`, `ice`, `wind`, `quake`; `stats`
   (optional) exactly `hp` 1000..99999, `attack` 0..2000, `defense` 0..2000.
3. Every character has at least one file below its folder; every file below `nativeWii/roster/` belongs to a character of
   the mod, or is a skin's (above; the mod library takes none for now); files there are `ui.arc`, `portrait.arc`, or `rom/...` copies with `from`.
4. A `from` file: its path is new (not on the disc), below `nativeWii/roster/`, and its `from` exists on the disc;
   player files (`rom/player/...`) are the character's base's (`plNNN` = base).
5. `ui.arc` holds exactly `roster\<tag>\face` (TEX, 72x72); `portrait.arc` holds `roster\<tag>\cg` (512x512) and
   `roster\<tag>\name` (512x64), optionally `roster\<tag>\army` (128x32), `roster\<tag>\kamon` (256x256),
   `roster\<tag>\cp_name_pl` (128x64), `roster\<tag>\cp_face_msg` (128x64), `roster\<tag>\cp_face` (128x128),
   `roster\<tag>\name128` (128x64), `roster\<tag>\cp_name_army` (256x128) and
   `roster\<tag>\param` (type `0b52347d`, an XFS v8 rPlParam);
   `<tag>` as above (with `former_ids`, the oldest id's). Sizes and formats are checked by decoding the TEX header.
6. The model files of a character keep the base's joint names and count ≤ the base's (the base's motions drive
   them); the library tool reports a model whose joint count grew (extra joints have no motion) as a warning.
7. No game data: every member of a `from` copy that equals another game's or the disc's data byte for byte is fine
   only as an unchanged member (it is rebuilt from the player's disc); new members are the modder's content, or named with `copy`.
8. A library page shows the base character, the costume slot and "SB3Utage only (Android/PC)".

## Outputs
- **SB3Utage Android / PC:** merged files in `SB3Utage/Mods/.layer/<key>/`, laid out as a Riivolution
  root (`riivolution/S3HJ08_mods.xml` with one folder patch `/sb3umods` → `/nativeWii`, plus
  `sb3umods/...`). Config: `overlay_roots = [layer, patch]` (the runtime's first root wins).
  The folder patch carries `create="true"` only when a mod adds a file the disc doesn't have, else
  `create="false"`; both behave the same for existing files.
- **Dolphin / Wii (web page):** the same layout zipped, built in the browser from the player's own
  ISO/RVZ (+ their translation `.patch` if they use one). XML name `zz_sb3umods.xml` so it sorts after
  `S3HJ08.xml` (Dolphin and SB3Utage apply XMLs in name order; the later one wins per file).

## Versioning
`format_version` 1 = draft 2 of this document; 2 = draft 3 (`from`, `characters`); 3 = `former_ids`; 4 = `patch` in a skin; 5 = `copy` in an `add`. Readers refuse a higher major
version. Unknown manifest fields are ignored. Planned: an `lmt_tracks` op so two mods can animate different joints in
the same LMT member; own voice banks for extra characters.
