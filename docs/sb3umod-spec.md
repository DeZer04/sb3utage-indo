# .sb3umod v1: mod packages for Sengoku Basara 3 Utage (S3HJ08)

Status: draft 2 (2026-12-05). One format for every tool that makes mods (Mod Studio in the browser,
the Python reference in `tools/sb3umod/`) and every place that plays them (SB3Utage Android 1.0.8.1+,
the PC build, the web "Mods → Riivolution" page for Dolphin and Wii).
Draft 2 = draft 1 with the points the Android app settled and the Mod Studio's texture rules in one copy;
`textures_base` is a list of base tags.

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
  "files": [ … ]
}
```

### files[]
```json
{
  "path": "nativeWii/rom/player/pl008/pl008_def.arc",   // disc path below files/, forward slashes
  "kind": "arc",                                         // "arc" | "file"
  "orig_size": 1044077,                                  // size of the ORIGINAL JP file (sanity check)
  "members": [ … ]                                       // kind "arc"
  // kind "file": "op": "patch"|"replace"|"add", "src_sha1", "dst_size", "dst_sha1", "payload"
}
```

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
   not touched; deflate touched members (zlib, any level); entry flags from the op; ARC version from the base.
   No padding (file sizes are free; only emulator savestates care).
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

### Layer key
`key = sha1("sb3umod-merge-1" + base id + "@" + base version (or "jp") + for each active mod in order:
id + "@" + version + ":" + sha256 of the package)`. The merged files are rebuilt only when the key changes.
Save states get the tag `+m:<first 8 hex of key>` so a state made with other mods is recognised.

### Copies of shared resources
MT resources are shared by path, and the game keeps byte-identical copies of some members in other ARCs:
costume-1 player models and `wpNNN_21..23` weapons in `rom/enemy/mNNN.arc` (story enemies) and in demo
ARCs. A mod that changes such a member must list an op for every ARC holding the same original member
(same name, type and `src_sha1`). Tools find them with a disc-wide member index; appliers just apply.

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
`format_version` 1 = this document. Readers refuse a higher major version. Unknown manifest fields are
ignored. Planned v2: an `lmt_tracks` op so two mods can animate different joints in the same LMT member.
