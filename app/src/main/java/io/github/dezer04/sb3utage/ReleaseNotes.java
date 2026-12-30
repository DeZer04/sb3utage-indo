package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * What changed in each build: the versions in a strip across the top, the
 * chosen version's changes below. Opens once after an install or update (on the newest
 * version) and from the launcher's What's New tile. The newest entry is first and describes the
 * build installed; add one for every release, listing only what that build changed.
 */
final class ReleaseNotes {
    private static final class Entry {
        final String version, title, date;
        final String[] added, fixed, known;
        Entry(String version, String title, String date, String[] added, String[] fixed, String[] known) {
            this.version = version;
            this.title = title;
            this.date = date;
            this.added = added;
            this.fixed = fixed;
            this.known = known;
        }
    }

    private static final Entry[] ALL = {
        new Entry("1.1.0", "A new look, and fixes from players' reports", "2026-12-30",
                new String[] {
                    "Azai Nagamasa has a personal item of his own, Riso. Buy it in the shop after he has cleared Unification.",
                    "Extra characters can now be chosen in Versus mode, one against one, against the CPU or player 2. The CPU itself only plays the game's own generals. Not yet in team battles or in online rooms.",
                    "Each touch button's name shows for a moment in the first battles, and the letters L1, L2, R1 and R2 are larger. To keep the names there: Controls > Button Names.",
                    "Touch buttons can be switched off one by one: Controls > Controls Shown, or in the layout editor.",
                    "Button skins can be shared and imported, with your layout if you like: Controls > Button Skin.",
                    "Co-op Settings: everything that counts for two players in one place. Before you start, the room says what will make your phone stutter.",
                    "Co-op starts faster: choose the room on the Play page before the game opens. The last room is one tap away.",
                    "New versions of characters, mods and patches can be installed right from the Play page, Send Log is in More > Help, and the buttons in every window are larger.",
                    "Messages from the admins now reach the app: a bell on the first page, and a notification if you allow it. The switch is in More > Messages.",
                    "The Mod Library has pages now, and you can choose the order.",
                    "A mod's comments open from its page.",
                    "Characters with more than one Secret Art can now switch them in battle: hold L1 and press R2. It is on from the start and can be turned off in Settings > Controls.",
                    "Tag Mode: the partner can switch Secret Arts too.",
                    "Extra GPU drivers can be installed right from the Play page: the Custom Driver button.",
                    "The Light and Lightest presets now use the default camera. If your camera is set farther away, choose the preset once more.",
                    "Gamepads: the gamepad pressed first now becomes player 1.",
                    "Check Game Files, on the More page: makes sure the game, the patch and the mods are complete, and says what is damaged.",
                    "Two players on one device: Azai can be played together with Muneshige, and Hanbei with Kanbei, each with their own level and weapons.",
                    "Extra characters can now be Tag Mode partners too.",
                    "Gamepads: the touch controls now hide by themselves while a gamepad is in use, and come back when you touch the screen.",
                    "Quick save for gamepads (Experimental): hold SELECT and press R1 to save, hold SELECT and L1 to load. The buttons can be changed in Controls > Gamepad Buttons.",
                    "Report a Problem, in More > Help and in the game's menu: your words, the log and screenshots go straight to us, and you get a report number.",
                },
                new String[] {
                    "When the phone's storage is full, the game no longer stops on the saving page. The old save stays safe, and you can save again once there is room.",
                    "The Fast Dash cheat: the camera now keeps up, so your character no longer runs out of the picture.",
                    "Extra characters: the glow on weapon and body stays on while their power-up lasts, instead of going out with every attack.",
                    "The shop no longer offers Tachibana Muneshige's personal item to Azai Nagamasa.",
                    "Max All Levels: pressing it again no longer takes EXP away. Weapons an extra character wins afterwards are now saved.",
                    "Camera Distance and the Top-Down Camera now work for both players in split screen.",
                    "Some character mods with a model of their own could close the game in the middle of a battle: such models are now put right as they are loaded.",
                    "Downloads of mods, patches and updates that break off now go on by themselves.",
                    "The Secret Art display shows only the ones you have unlocked, and in Tag Mode it no longer covers the partner's health bar.",
                    "Kojuro and Tadakatsu can now use all their Secret Arts by switching.",
                    "Very short button presses are no longer missed when the FPS are low.",
                    "Extra characters: L1 + square now links out of moves and combos, as in Basara 4.",
                    "Extra characters: their hits now use the sounds of Basara 4.",
                    "Characters you made with a long name no longer hang at loading.",
                    "After an extra character's attack effect was gone, the app sometimes used memory that already belonged to other data. Usually you wouldn't notice, but now and then the game could freeze or close.",
                    "Enemies' health bars no longer disappear one by one when an extra character uses a skill with its own camera.",
                },
                new String[] {
                    "Co-op: on slower phones the sound can still break up now and then in a busy battle.",
                    "Co-op: both phones need SB3Utage 1.1.0. A phone with another version can't join the room.",
                    "In online rooms, Riso has no effect yet and is shown as Tachibana Muneshige's item. Alone, or with two players on one device, Riso works fully.",
                }),
        new Entry("1.0.9", "Two-player co-op, Mod Library, new first page", "2026-12-26",
                new String[] {
                    "Co-op (Beta): two players, each on their own phone, on the same Wi-Fi or over the internet with a room code. Player 1 taps Host a Room and their save is played; player 2's save is not changed. Each phone shows its own character on the whole screen instead of a split screen.",
                    "Co-op: when player 2 has another patch or other mods on, their phone can play player 1's for the session, as long as they are installed. The order of the mods no longer has to match, and player 2's own choice is back afterwards.",
                    "Rooms can be public (shown in a list) or private with a code, and player 1 can remove a player.",
                    "Mod Library: find, install and update mods inside the app. Every mod has a page of its own with pictures, likes and downloads, a Share button and its creator's donation link. A mod link from a friend opens right in the app.",
                    "Extra character mods: a new character has a place of its own on the character select screen and replaces nobody. Their progress is included when you back up your save.",
                    "A new first page with four places: Play, Patch, Mods and More. It works with a gamepad.",
                    "Recommended for This Phone: battle settings that suit your phone's class, with one tap, and an Undo.",
                    "The talk box is hidden in 2-player battles for a clearer view. Voices and mission announcements stay. To show it again: Settings > Display > Talk Box with 2 Players.",
                    "Azai Nagamasa, the first extra character: free for everybody in the Mod Library.",
                    "Extra characters can be used in Tag Mode, and they also run on an ISO patched with one of our patches (Indonesian 1.3.2 and 1.4.1, Deskripsi 1.0, English 1.0 and 1.0.1).",
                    "All Secret Arts in Battle (Experimental, off at first): the game's own characters carry every Secret Art they have learned. Press L1+R2 to pick the next one. It is in Settings > Controls.",
                    "Characters that are coming show in the Mod Library with the days left until they open to everybody. Members can install them earlier.",
                },
                new String[] {
                    "2-player battles on one phone (touch + gamepad) no longer run at half speed with Cutscene 60 FPS on.",
                    "Co-op: each player's R2 skill display now sits still beside their own health gauge.",
                    "When a hot phone closes its fastest CPU cores, the game moves to the middle ones: far smoother than a minute at 15 fps.",
                    "Lock-on works in 2-player battles.",
                    "In 2-player battles the app no longer asks the processor for more speed than it needs.",
                    "Unlock All opens Tag Mode too.",
                    "More Cheats: what Max All Levels, Max All Weapons and the 999 BASARA lottery draws change is now really kept in the save.",
                    "Max All Levels and Max All Weapons now count for extra characters too.",
                    "A mod download that had finished before the app was closed can now be installed.",
                    "On some phones with a PowerVR GPU (such as the TECNO BG7) the game could close right after opening.",
                    "Moving mods that have nothing to do with each other no longer prepares the mods' files again.",
                    "Gamepad: holding L2 or R2 about half-way is no longer read as pressing it again and again.",
                    "Importing a save twice in a row now keeps both backups.",
                    "The Big Character and High Jump cheats: when switched off, the character is as before again.",
                    "The 99 Hatena Boxes cheat stays at 99 when you find another box.",
                },
                new String[] {
                    "Co-op is still Beta. Both phones need the same version of the app and the same game file. Player 1's patch and mods must be installed on player 2's phone too, in the same versions.",
                    "Over the internet, buttons answer a little later than when you play alone; how much depends on both players' connection.",
                    "A save state from an earlier version may not load. Normal saves are not affected.",
                    "A save state made inside a battle with an extra character can't be loaded any more after that character is updated. Normal saves are not affected.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                    "Extra characters are kept inside the app. Removing the app removes them too; you can download them again from the Mod Library. Back up your save first.",
                }),
        new Entry("1.0.8.1", "Mods, faster ISO and RVZ reading, low-memory phones", "2026-12-13",
                new String[] {
                    "Mods on the first page: install mods made with the Mod Studio (.sb3umod files from the Download folder or SB3Utage/Mods), switch each on or off and set their order. They play over the translation patch in use, and Start Without Mods is there if one causes trouble.",
                    "Texture packs made for Dolphin look better from afar: their textures get mip levels (less shimmer), more kinds of DDS files are read, and a pack's textures come before the patch's. The app warns when a pack was made for another game version or patch.",
                    "Playing straight from an ISO or RVZ file reads the game file faster: in bigger pieces, several at once and ahead of time, with a larger cache on phones with more memory.",
                    "Opened from RecompLauncher, the app doesn't look for updates itself (at start or with Check for Updates): RecompLauncher installs each new version.",
                },
                new String[] {
                    "On phones with little memory (such as a vivo with a PowerVR GPU and 4 GB of RAM) the game could close in a battle when the GPU ran out of memory, as it could since 1.0.6: it now lets go of what it can build again and goes on, keeps fewer shaders and smaller caches there, and frees memory when Android asks. If it still runs out, the next start lowers Render Resolution a step, then turns HD Textures off.",
                    "HD texture packs keep at most a quarter of the phone's memory (256 MB on phones with 4.5 GB or less) instead of up to 4 GB, so big packs leave room for the game.",
                    "More Cheats: Max All Levels and Max All Weapons work again. Press Apply in the game's menu (Settings > Cheats) while playing, then let the game save; on the first page Apply now says so instead of doing nothing.",
                },
                new String[] {
                    "A save state may not load after an update of the app.",
                    "Cheats and Gecko codes change your save as soon as the game saves: back it up first (Settings > Save Data).",
                    "On Xiaomi phones (HyperOS) the system may keep the CPU at a low clock in battles, so they can run slower than the phone could.",
                    "A PS3 controller over Bluetooth can't connect to Android itself: use it with a cable, or another gamepad.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.8", "Save states, Top-Down Camera, cheats, FPS Limit", "2026-12-04",
                new String[] {
                    "Save State (Experimental) in the game's menu: keep the whole game at this moment in one of 5 slots and load it back later. Save and Load sit side by side on each slot, and ✎ gives a slot a name. Your normal save stays as it is; don't rely on states alone for your progress.",
                    "Top-Down Camera (Experimental) in Settings > Controls > Camera: battles seen from above (Low, Medium, High, or your own Angle and Distance), turning with the game's own camera. Roofs, gates and walls between the camera and your character are cut away.",
                    "Start Game Directly in Settings > Saves & System: the app icon opens the game straight away. A new app version or an update of your patch is still offered first, once each.",
                    "Reset and Clear is on the first page too (About tab), for a game that closes before its menu opens. After the game closed unexpectedly, the first page always shows once, and when it closed inside the phone's graphics driver, Clear shader cache is offered right there.",
                    "The settings are arranged anew: a Quick tab first with what you change most, sections in every tab, rarely needed settings under Advanced, and short descriptions with ⓘ for the whole text. Graphics Presets (Lightest to Ultra, ★ for this phone) no longer lock any setting.",
                    "Gecko Codes (Experimental) in Settings > Cheats: paste or import Wii cheat codes (a Dolphin S3HJ08.ini, a .txt list or a .gct). Codes that change the game's data run; codes that change the game's code (ASM, C2) can't run in this port and are marked so.",
                    "More Cheats in Settings > Cheats: ready-made versions of popular Wii cheats that a Gecko code can't run here, such as player 2 HP, koban, combo and kokudaka MAX, Boost and Drive that never end, attack and defense 9999, high jump, fast dash, Max All Levels and Max All Weapons.",
                    "Start New Save in Settings > Save Data: play the game from the beginning as on a new Wii. Your save is backed up first, and Undo Last Import brings it back.",
                    "Subtitles under battle cutscenes (generals' entrances and defeats, mission and story scenes) from the game's own caption system. They show with a translation patch that has them, which comes as a patch update.",
                    "Screen Orientation in Settings > Display: portrait, with the picture at the top and the touch controls below, or auto-rotate.",
                    "Screen Colours in Settings > Display: brightness, contrast, saturation and gamma, with presets, and Smooth Edges (FXAA).",
                    "Touch controls go down to 0% opacity: invisible but still working.",
                    "WBFS (.wbfs) and NKit (.nkit.iso) game files can be chosen, as well as ISO and RVZ.",
                    "Choose Another Game File on the Game tab changes the game file at any time.",
                    "Removing a patch shows its progress.",
                    "FPS Limit in place of the 30 FPS Lock: 60 (off), 50, 45, 40, 30, 20 or 15, evenly paced by the game itself.",
                },
                new String[] {
                    "Cutscenes with depth of field no longer turn blue in places, and their bloom glow is whole again.",
                    "Oda Nobunaga's ultimate no longer flickers on PowerVR GPUs (an OPPO A54, an OPPO A16): its dark streaks, drawn as lines, now go the same way as everything else there.",
                    "PowerVR phones build the game's shaders on the Preparing shaders screen again before playing, not behind the game, where their driver could crash.",
                    "The game could close while building shaders on PowerVR phones with a newer driver (a Xiaomi with a BXM-8-256 GPU): every PowerVR driver now builds one shader at a time.",
                    "PowerVR phones with a newer driver (BXM-8-256 on Vulkan 1.3, such as an Infinix X6851 or a Xiaomi) run battles faster again with the lighter shader math of 1.0.7, and effects left out after the shader crashes of 1.0.7.1 and 1.0.7.2 come back.",
                    "Battles need less CPU: the sound mix and some of the game's most-called functions run as native code, the game's clock is read once instead of three times, and Widescreen 3D's check of the screen's edges costs about half as much (in a battle on a Poco X6 the graphics thread went from 68% to 50% busy).",
                    "The game could close at every start on some phones (a Xiaomi with a Mali-G52 GPU) once its saved shader cache was damaged: after one such close the cache is now dropped and built anew, and it is no longer saved while shaders are being built into it, nor kept when it did not fully fit on the phone's storage.",
                    "The touchpad click of a PlayStation 4 or 5 controller is START, as Options is; before, Android passed it on as a tap on the screen.",
                    "Gamepads are noticed the moment they connect, instead of by a check every 3 seconds that could make the game stop responding (an OPPO A16).",
                    "Loading a save state and the camera zoom (the zoom button, L3 on a gamepad) no longer put a notice over the game: both show at once on screen.",
                    "After the app ended a game itself to start a new one, the first page could say the game had closed unexpectedly. Send Log now also picks a game the phone closed, and its report stays with that game's own log.",
                    "A damaged or not fully downloaded game file (ISO or RVZ), or a missing file of the unpacked game or of a patch, no longer freezes the game: it stops with a message that names the file and says what to do. The \"looks damaged\" message when you choose a game file or install a patch now says what to do too, in your language.",
                    "Installing a patch could stop with \"OutOfMemoryError\" at a movie file on phones with 4 GB of RAM (a TECNO KL4): big files are now rebuilt one at a time, and the app may use more memory.",
                    "The patch list keeps its place when it is filled again.",
                },
                new String[] {
                    "Since 1.0.7.2 Reduce Effects no longer turns itself on: if battles run slower than in 1.0.7.1, turn it on in Settings.",
                    "A save state may not load after an update of the app.",
                    "Cheats and Gecko codes change your save as soon as the game saves: back it up first (Settings > Save Data).",
                    "On Xiaomi phones (HyperOS) the system may keep the CPU at a low clock in battles, so they can run slower than the phone could.",
                    "A PS3 controller over Bluetooth can't connect to Android itself: use it with a cable, or another gamepad.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.7.2", "Gamepads named Keyboard or Consumer Control work", "2026-12-01",
                new String[] {
                },
                new String[] {
                    "Gamepads that Android names \"... Keyboard\" or \"... Consumer Control\" (an Infinix X6525's, an OPPO A16's) showed up in Gamepad Buttons but not in the game: they work now. Only the media-key part of a pad or earphones, which has no sticks, is still left out.",
                    "Reduce Effects no longer switches itself on when a slow phone lags, so the effects stay unless you turn it on. After the GPU really stopped, it still goes on at the next start.",
                    "Gamepads in Xbox mode and USB clip-on pads (such as GameSir X2/X3) are read through Android instead of SDL's own USB driver, which could leave them out of the game.",
                    "Gamepads Android hands over in a way SDL does not take (some Bluetooth pads, pads passed on by a phone's game mode) play player 1 through a stand-in gamepad, so their buttons reach the game.",
                    "Send Log to Telegram now attaches a run that ended with the game not responding (ANR): before, only the newest run went, without the one that closed.",
                },
                new String[] {
                    "On PowerVR GPUs the game is back to the shader math of 1.0.6 (the lighter one of 1.0.7 crashed some PowerVR drivers): some screens can be a little slower there than in 1.0.7.",
                    "Oda Nobunaga's ultimate can flicker on PowerVR GPUs (an OPPO A54). Still being looked into.",
                    "A PS3 controller over Bluetooth can't connect to Android itself: use it with a cable, or another gamepad.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.7.1", "PowerVR phones, gamepads and the status bar", "2026-12-01",
                new String[] {
                },
                new String[] {
                    "The game could close at the start or while loading on some PowerVR phones (an OPPO A16, an ADVAN S50): their GPU driver crashed while building the game's shaders. Every PowerVR GPU uses the shader math of 1.0.6 again, and a phone whose driver crashed no longer builds shaders in the background.",
                    "On PowerVR phones the game could close in a battle when Dynamic Resolution climbed to 90-100% (an OPPO A54's GPU ran out of memory): Dynamic Resolution now goes no higher than 80% there. A fixed resolution is left as you set it.",
                    "On an Adreno 618 (a Redmi Note 10 Pro) the GPU could stop at full resolution: Reduce Effects now turns on at the first very heavy scenes and at the next start, and the message suggests Camera Distance Default and the 30 FPS Lock before another driver.",
                    "Gamepads that could be set in Gamepad Buttons but did nothing in the game now work: pads Android lists as a keyboard, pads whose face buttons Android doesn't report, and pads whose L2/R2 are buttons instead of triggers. Mappings for many known gamepads (SDL_GameControllerDB) are included.",
                    "On some phones the status bar stayed on screen during play: the game no longer brings it back at the start, keeps it hidden, and hides it again two seconds after a swipe shows it.",
                    "A failed patch install or removal no longer leaves the patch page's buttons unresponsive.",
                    "An RVZ game file that is cut short (an unfinished download) is named incomplete when you choose it, not halfway through installing a patch.",
                    "Share Log lists every controller the phone sees, for gamepad reports.",
                    "Send Log to Telegram opens the chat with deoexp right away with the phone's details typed in, then hands over the log file, with deoexp at the top of Telegram's list: before, a player who had never written there couldn't find the chat.",
                },
                new String[] {
                    "On PowerVR GPUs the game is back to the shader math of 1.0.6 (the lighter one of 1.0.7 crashed some PowerVR drivers): some screens can be a little slower there than in 1.0.7.",
                    "A PS3 controller over Bluetooth can't connect to Android itself: use it with a cable, or another gamepad.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.7","Faster, sound in time, a picture that keeps its shape", "2026-11-28",
                new String[] {
                    "Busy battles take less CPU: the game's own code calls, its single-precision math and the graphics path were made lighter, and a new optimization profile covers the graphics code too.",
                    "The game's sound reverb runs as native code, bit for bit the same: less CPU on every phone (about 9% of the game thread on an OPPO A54).",
                    "Widescreen 3D in Settings › Display, under Fill Screen: the game's own 3D view is widened to the phone's screen instead of stretched, as in Dolphin; on by default except with the Low-End presets. Takes effect at the next start of the game.",
                    "Proportional HUD (Experimental) under Fill Screen, off by default: when on, the HUD, text, menus and movies keep their shape while bars, fades and screen effects reach the edges; some screens can still show strips at the sides. Off stretches all 2D to the screen as in Dolphin.",
                    "Cutscene 60 FPS in Settings › Performance, on by default: the game's 3D cutscenes are drawn at up to 60 FPS instead of the game's own 30, at the same speed and with the voices in time. Movies stay at 30.",
                    "Touch Skin in Settings › Controls: your own pictures for the touch buttons and sticks, from a folder or a .zip, or one at a time with Change image in the layout editor. TouchSkins/README.txt lists the names.",
                    "The REC badge of the recorder can be moved: long-press and drag it while recording, or place it in the layout editor like a button.",
                    "Texture tools for mod makers in the game's Textures menu: Save On-Screen Textures saves every texture of the scene with a list sorted by use, Reload Textures shows edited mod files without a restart (Texture Creator Mode does it by itself), dumps can go into a folder per session, and Import Mod (.zip) adds a mod. Textures/README.txt explains how to make a hero skin.",
                    "Frameskip in Settings › Performance works as in Dolphin: Off or 1 to 4, the game keeps moving every frame and draws one in 2 to 5. It replaces Frameskip Auto; the 30 FPS Lock stays.",
                    "Swap ○ and × for the touch controls, and a touch camera sensitivity.",
                    "A Switch Character button for the touch controls (L1 + ×), down and left of the face buttons; move or resize it in the layout editor.",
                    "Button Symbols for the touch controls in Settings › Controls: Default, PlayStation 3 (○ × △ □) or Xbox (A B X Y), each in its own colours.",
                    "Performance overlay: with Frameskip on, FPS shows the game's speed and the pictures drawn (30/15), and What the Numbers Mean explains CPU (80-100% is normal), GPU and the rest.",
                    "The app is now called SB3Utage, and so is its phone folder (Logs, Saves, Patch, Riivolution, Textures, TouchSkins): the SB3UtageINDO folder moves there by itself at the first start. New recordings go to Movies/SB3Utage.",
                    "Send Log to Telegram: an error message (a patch that didn't install, a game file that couldn't load, a game that closed) has a button that opens Telegram with the newest log, the app's error log and the phone's details; choose deoexp and send. Also in Settings › System, with Support on Telegram.",
                    "Credits: the start screen and a short splash when the game starts show who made the port and the translation, and the Credits list each part with its author.",
                    "The launcher turns with the phone: landscape as well as portrait.",
                    "A new start screen: the game's disc (downloaded once from GameTDB, as Dolphin does), Play, support on Saweria and the language on top, with the patches, the game file and About (credits, Telegram, What's New, the project page) in tabs. A new app icon, without the INDO badge.",
                    "An update's sheet lists what changed in each newer version before you update.",
                    "Testing Options in the start screen's About tab: paste a code the developer sends you (env.txt), see each option in words, or edit the file by hand. They apply at the next game start and turn off by themselves after three starts.",
                    "Cheats: Infinite Sengoku Boost, the ring around the portrait, full as soon as it grows.",
                },
                new String[] {
                    "The game could close a moment after starting (a Poco X6): the first picture was handed to the screen while the renderer was getting the next frame ready. Both now take turns.",
                    "After updating from 1.0.6, the game skipped Preparing shaders and built the new ones in the middle of play (stutter, effects missing for a moment): an update now prepares them at the first start, as a new install does.",
                    "Settings could go back to their defaults when the app and the game saved a setting at the same moment: the settings file is now written whole and then swapped in.",
                    "A native crash now leaves Android's own crash report and a short record with the build in Logs, so it can be traced, instead of ending the game without a trace; the large memory dumps at each crash are gone.",
                    "An env.txt is only read from the SB3Utage folder, not from any folder above it, and can no longer change the folders the app sets.",
                    "The sound was late behind the picture on every phone: the app asked Android for 32 kHz, which no phone gives its low-latency path. It now plays at the phone's own rate on that path, and one long frame (a load) no longer keeps the sound behind for many seconds after.",
                    "Fill Screen flickered at the left and right in ultimates, Basara mode and cutscenes, and brush strokes of a cutscene change stayed at the sides: backdrops reach the edges, and the colour wash of an ultimate or Basara mode now stays on the game's own 16:9 view instead of flickering at the sides.",
                    "Fill Screen: bands and bars across the screen reach its edges (the save screen, the help bar under the menus, the character select).",
                    "Widescreen 3D left the preparation screen, cutscenes and battles stretched wide (characters looked wider than in Dolphin): those cameras are now widened, so characters keep their shape. Round icons are round again.",
                    "Objects and effects could be missing for a moment when a cutscene or a battle starts, longest on slower phones: the game now waits a little longer for their shaders right then.",
                    "A voice line could keep repeating over the next ones on slower phones (a Helio G96, an OPPO A54) until another sound took its place: the game's sound thread now gets its turn on time, as on the Wii, and a line that still runs past its end stops there.",
                    "Two controllers connected at once were detected as one controller: each connected gamepad now gets a port of its own, so a Bluetooth and a wired gamepad no longer act as one player.",
                    "Dynamic Resolution steps down only when frames really come late, also at 60 FPS, and reacts within about two seconds at a battle start.",
                    "A sudden heavy scene drops Dynamic Resolution in one step to the size that fits, instead of one step every few seconds (an OPPO A54's main menu stayed at 14-20 FPS for about 18 seconds).",
                    "The main menu was slow on some phones (14 to 20 FPS on an OPPO A54 right after it opens): its colours are now blended with lighter math on every GPU, and a drawing pass whose result nothing used is skipped.",
                    "With the OpenGL ES renderer the screen could stay black after coming back from another app.",
                    "With OpenGL ES on Mali GPUs, the game could close when a draw needed a shader the GPU can't build that way; those draws now take another path.",
                    "On some Vulkan phones (a moto g57, Adreno 710) the game could close at boot when the GPU's work was checked before it had been handed over.",
                    "A message when the app's data folder was deleted (by a cleaner app, for example) instead of a game that fails to start.",
                    "A damaged or not fully downloaded game file now ends its message with a short code (like [D555 @0xC9EEFE2C]) that tells where in the file the damage is; Send Log to Telegram sends it with the log.",
                    "The textures of installed patches (Full Indo + Sin-Nohara Textures: 677 pictures) and texture dumps no longer show in the phone's Gallery.",
                    "Turning Rumble off now stops a gamepad's motor too, and Vibration off keeps the phone itself still even with Rumble on Controller and Phone.",
                    "Layout editor: its chips sit in one row that scrolls sideways, and Cancel and Save stay in view.",
                    "On PowerVR B-Series GPUs with a Vulkan 1.1 or 1.2 driver (an ADVAN S50), the game could close at every start while it rebuilt its shaders behind the game. The shaders there now build only when a scene first needs them, so a new scene can stutter briefly the first time.",
                    "On those PowerVR GPUs, a shader that made the driver crash before is not built again: the game skips the few draws that need it, so a scene can miss an effect instead of the game closing.",
                    "Installing a patch no longer stops at once when the phone's storage briefly can't find one of the patch's folders (\"open failed: ENOENT\"): each file is tried a few times.",
                    "Installing a patch could stop with \"The patch is damaged\" every time when a copy of that .patch, downloaded with a browser or a download manager, was in Download: the app installed that copy instead of downloading. A copy of the same version as the online one is now checked first, and downloaded again when it isn't that file.",
                    "Share Log now picks the newest run as well as the last crash: a game that froze and was closed by hand was left out when an older run had crashed, and a run without a crash report no longer says \"Closed normally\".",
                    "A patch update now downloads only the files that changed when there is a small update from the version you have (Full Patch Indo 1.3 to 1.3.1: 5.5 MB instead of 256 MB); otherwise the whole patch, as before.",
                    "On an ADVAN S50 the game could close at the title screen when Android caught a file handle being closed twice (fdsan). Android now only notes it in its log and the game goes on.",
                    "On PowerVR GPUs (an OPPO A54), ultimates and Basara mode flashed yellow on some frames. Those 2D glows are no longer drawn on PowerVR: the ultimate itself and the HUD, the full Sengoku Boost ring included, show as before.",
                },
                new String[] {
                    "With Widescreen 3D, enemies at the far left and right of a battle can appear a moment late: the game itself only looks at its own 16:9 view.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                    "On PowerVR GPUs, some effects can flicker orange or blue for a moment in battle (in the sky, near the player): turn on Reduce Effects in Settings › Performance to remove them.",
                }),
        new Entry("1.0.6.1", "Story cutscenes play to the end", "2026-11-26",
                new String[] {
                },
                new String[] {
                    "With Full Patch Indo or Full Indo + Sin-Nohara Textures 1.3, the screen stayed black after a subtitled story cutscene that was left to play to its end (Kojuro, Matsunaga and the other characters whose cutscenes have Indonesian subtitles); skipping it worked. Those cutscenes now end properly, with no new patch to download.",
                },
                new String[] {
                    "On PowerVR GPUs (an OPPO A54), the white glows of ultimates can flash yellow on some frames. Still being looked into.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.6", "Fewer crashes, kept in memory", "2026-11-26",
                new String[] {
                    "The game stays in memory while you use another app: Android no longer closes a paused game seconds after you open something else. A notification can show while the game runs; swiping the game out of Recents still closes it.",
                    "A notice when Android's Performance mode (Game Turbo, a game booster) is on for this game: on some phones it makes the game slower instead, with the CPU in the overlay staying red.",
                    "The performance presets set Texture Size too: the Low presets keep textures at the game's own size, the middle ones at 2x.",
                    "A button to support the project on Saweria, under Play and in the game's Credits.",
                },
                new String[] {
                    "On some phones (a Redmi Note 10 Pro, Adreno 618) the GPU could stop responding in effect-heavy scenes and the game closed. When the GPU falls far behind, Reduce Effects now goes on for the session, and after such a close the launcher turns Reduce Effects on instead of lowering a resolution that is already low.",
                    "On PowerVR GPUs (an ADVAN S50) the game could close while it built shaders in the background. Shaders are now built one at a time there, and one that was being built when the game closed is left out of the next start's background build.",
                    "After switching between the phone's own GPU driver and a custom one (Turnip), the game stuttered while its shaders were rebuilt: each driver now keeps its own shader cache.",
                    "On slower phones (a Helio G96) the game could close when you came back to it after a few minutes in another app.",
                    "Busy battles take a little less CPU: display lists and vertex arrays reach the GPU thread with less work on the game's own thread.",
                },
                new String[] {
                    "On PowerVR GPUs (an OPPO A54), the white glows of ultimates can flash yellow on some frames. Still being looked into.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.5", "Steadier sound on slow phones", "2026-11-25",
                new String[] {
                    "Texture Size in Settings › Textures: the textures of mods and of Full Indo + Sin-Nohara Textures can be shrunk as they load, to 2x or to the game's own size (1x), for less RAM and faster loading on a weak phone.",
                    "Full Indo + Sin-Nohara Textures 1.3 is lighter: its few textures at 4x to 16x are now 2x, and every image is compressed better.",
                },
                new String[] {
                    "On slow phones (an OPPO A54, Helio P35) the sound of movies and cutscenes wavered and cut out for an instant: the game's sound arrives there in lumps up to a quarter second apart, and each gap was taken for the game slowing down. It now plays at its own pace, a little further behind the picture on those phones only.",
                    "With the 30 FPS Lock, the sound of the story movies stuttered on every phone: the movie's sound came in up to twice as fast as it plays and was squeezed to keep up. It now comes in at its own speed.",
                },
                new String[] {
                    "On PowerVR GPUs (an OPPO A54), the white glows of ultimates can flash yellow on some frames. Still being looked into.",
                    "Right after an update a slow phone builds its shaders again for a few minutes: the game can stutter and a line of dialogue can repeat until Shaders reaches 100%.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.4", "Full Indo + Sin-Nohara Textures", "2026-11-25",
                new String[] {
                    "A new choice on the first page: Full Indo + Sin-Nohara Textures. It is Full Patch Indo with the Indonesian texture mod by Sin-Nohara fitted to it: Sin-Nohara's menus and titles show where they made one, Full Patch Indo's everywhere else, and all the text stays Full Patch Indo's. Its textures play by themselves while it is the patch in use, with Custom Textures on or off.",
                },
                new String[] {
                    "In Indonesian, a few labels lost the space before what follows them, as in \"update1.2 tersedia\" and \"Ada di HP:file\".",
                    "Download sizes are in MB as on the website and in the release notes: a 120.8 MB patch showed as 115 MB.",
                },
                new String[] {
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.3", "Real widescreen", "2026-11-24",
                new String[] {
                },
                new String[] {
                    "Aspect Ratio 16:9 (and Fill) squashed the picture: the game never learned the console was set to 16:9, drew its 4:3 picture and the app stretched it wide. The game now draws in 16:9 itself, so characters keep their shape. The setting is read when the game starts.",
                },
                new String[] {
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.2", "A lighter recorder", "2026-11-24",
                new String[] {
                    "A lighter recorder: about 0.4 ms of GPU time a frame on a Poco X6 instead of 1.2. Each recorded frame is a third lighter (the picture is read with hardware filtering), and it records at 720p 30 FPS at first, half as many frames as 60. 60 FPS and 1080p stay in Settings > System > Recording Quality.",
                },
                new String[] {
                    "The small REC badge at the screen's edge could miss a tap: its touch area is wider now.",
                },
                new String[] {
                    "Recording costs some GPU time: in busy battles on mid-range phones the game can drop a few more frames while it records.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.1", "Built-in recorder, PS3 button names", "2026-11-24",
                new String[] {
                    "Built-in recorder: Record at the bottom of the game's menu saves the game's own picture and sound (no touch buttons, no overlay) as an MP4 in Movies/SB3UtageINDO. It uses the phone's video encoder at the game's size, so it is lighter than a screen recording. A red REC badge shows the time; tap it to stop. Quality: Settings > System > Recording Quality (720p or 1080p, 30 or 60 FPS).",
                    "Buttons are named as on the PS3: □ attack, △ skill, ○ BASARA, × jump, L1 guard, L2 boost, R1 skill 3, R2 ougi, SELECT and START, on the touch buttons and in Gamepad Buttons.",
                    "Settings > System > Source Code & License: the GNU GPL v3 notice, the license and the third-party notices, with the link to each version's source code.",
                },
                new String[] {
                    "A translation patch did nothing when the game was played straight from the ISO or RVZ (Read from File): the patch was skipped at boot. It now applies as with the unpacked game.",
                },
                new String[] {
                    "A recording keeps what the game shows: moments that drop frames drop them in the video too.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("1.0.0", "Game Speed, no more Preparing shaders, Thermal Control", "2026-11-23",
                new String[] {
                    "Translation patches on the first page: choose No Patch, Full Patch Indo or Descriptions Only and install it from a .patch file (downloaded in the app or on the phone). It is made from your own game file, read or unpacked, and each patch keeps its own folder, so switching between Indonesian and the original Japanese is instant (also in Settings > System > Translation Patch, after Restart).",
                    "The app is in Indonesian from the start. Bahasa Indonesia or English can be picked on the first page (and in Settings > Display > Language).",
                    "The app now opens on a first page with the game's details (file, how it is loaded, the patch in use) and Play, instead of going straight into the game.",
                    "No more Preparing shaders screen: the game starts at once and builds its shaders in the background on the phone's small cores while you play. A small counter in the corner shows how far it is, and the buttons work the whole time. A shader that is not ready yet is left out for a moment instead of freezing the game.",
                    "Far fewer shaders to build: shaders that differed only in the fog style or the vertex precision are now one (the built-in list goes from 7683 to 2498, then 2850 with the shaders found while testing 1.0.0). On a Poco X6 the first build takes about 4.5 minutes in the background instead of over 9.",
                    "Built shaders are kept on the phone in a ready form and load only when a scene needs them: later starts are much quicker and the game uses less memory.",
                    "Thermal Control is back (Settings > Performance, off at first). On phones that report a temperature forecast (most on Android 12 and newer), the game draws at 30 FPS for at least a minute when the phone warms up while it keeps full speed; elsewhere it only lowers the resolution when the battery runs hot.",
                    "New touch button icons, one for each move: attack, skills, BASARA, jump, guard, Sengoku Boost, ougi and taunt. Credits now name this port.",
                    "Rumble (Settings > Controls): the game's own rumble on a gamepad, and in short pulses on the phone too with Controller and Phone.",
                    "Cheats for Utage (Settings > Cheats): Infinite HP, Infinite BASARA, money (Infinite or Once, up to 9,999,999) and Unlock All (generals, extra costumes, Japan game destinations, gallery). Back up your save first: what the game saves stays.",
                    "Two Players (Settings > Controls): the touch controls play player 1 and a Bluetooth gamepad player 2, for the game's two-player mode.",
                    "Game Speed (Settings > Performance): battles and menus at 110% up to 200% of normal. Cutscenes keep their speed and the music plays as usual; the phone has to hold the frame rate for a smooth result.",
                },
                new String[] {
                    "On a phone in landscape, the last sections of the game's Settings (Textures, System) were hidden below the list. Every section now fits.",
                    "The Upscaler could not be changed while a Preset was on. It is free now, as Render Resolution, and the GPU driver install shows what it needs (a driver .zip with a meta.json).",
                    "The Cheats tab was missing from the game's menu, so the cheats could not be turned on. It is there again (Settings > Cheats).",
                    "While shaders built in the background, menus and dialogs could ignore the buttons for up to 3 minutes.",
                    "Code left over from the Sengoku Basara 2 Heroes port is gone: unused parts and settings, a disc check that called every Utage dump changed, a camera value written to the wrong memory each frame, and Basara 2 addresses in the thread and sound setup.",
                    "Swiping the game out of Recents while the shaders built in the background threw away the ones already built. They are now saved when the game leaves the screen and every 30 seconds while they build, and the next start builds the rest instead of taking the half-done list for finished.",
                    "After a system update or a change of GPU driver, the shaders build again in the background instead of one by one in the middle of the game.",
                    "Reset and Clear and the HD texture cache's Clear did nothing from the in-game settings. They now go back to the start screen, close the game and then clear; start the game again from there.",
                    "With the Performance Overlay on, counting the draws cost the graphics thread about 5% of its time in busy battles. It is now nearly free.",
                    "Renderer > WebGPU 1.0 is gone: this app never carried the 1.0 renderer, so the choice ran the normal one. A phone set to it uses Auto.",
                    "Closing the game by swiping it out of Recents (HyperOS, MIUI) showed \"The game closed unexpectedly\" at the next start. Only real crashes are reported now.",
                },
                new String[] {
                    "The first start after this update builds the shaders again in the background (a few minutes): some effects can appear a moment late until it finishes. It happens once.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("0.5.9", "Lock target (experimental), shaders for every setting", "2026-11-23",
                new String[] {
                    "Lock Target is now an experimental setting (Settings > Display, off at first): turn it on for the LOCK button and R3. It locks only enemy generals and named officers, never plain soldiers or your own side, and the camera turns only when the target leaves the middle of the screen, calmer up close. Flick the right stick left or right to move to the next enemy on that side.",
                    "The built-in shader list grows to 7683 shaders: more story stages, the character select and the Unification map.",
                },
                new String[] {
                    "With Disable Fog on, Preparing shaders built thousands of shaders the game never draws and left the ones it needs for the middle of a battle. Phones whose GPU needs the vertex loader (PowerVR, some Mali on OpenGL ES) matched almost none of the list. The list now fits each player's settings and GPU.",
                    "Every start copied the whole built-in shader list into the phone's own again (about 30 MB of writing). It is now merged once per update, so starts are quicker.",
                    "Lock target spun the camera around when several named enemies were near, or when an enemy circled the player up close.",
                },
                new String[] {
                    "The first start after this update stays on Preparing shaders a little longer while the new shaders build. It happens once.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("0.5.8", "Lock target, faster battles, camera zoom, shaders ready sooner", "2026-11-23",
                new String[] {
                    "Lock target: R3 on a gamepad or the new LOCK button (up and left of the right stick) turns the camera toward the nearest enemy general, else the nearest enemy, and moves on to the next one when the target falls. Press again to let go; your own right stick always wins.",
                    "Faster battles: the game no longer naps 1 ms at a time while the GPU draws (about 6 ms of every battle frame on a Poco X6), and the graphics bookkeeping for each draw is lighter.",
                    "Camera zoom: Settings > Display > Camera Distance (Default, 1.25x, 1.5x, 2x) or the new zoom button right of + (L3 on a gamepad) shows more of the battlefield. Cutscenes keep their framing. Things at the edges of a wide view can appear a moment late.",
                    "The built-in shader list grows from 1212 to 7218 shaders, recorded while playing Free Battle and story stages: far fewer shaders build in the middle of a battle.",
                },
                new String[] {
                    "Preparing shaders ran at every start. It now runs only on the first start after a new install; later starts and updates go straight to the game and finish the shaders in the background.",
                    "After Graphics Compatibility was changed, the game could stop answering buttons for minutes while every shader rebuilt. Shader building now gives the game the CPU first.",
                },
                new String[] {
                    "The first start after a new install stays longer on Preparing shaders (3 to 4 minutes on a mid-range phone). It happens once.",
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("0.5.6", "Faster battles, GX Thread, fixes", "2026-11-22",
                new String[] {
                    "The game code is rebuilt from a profile of real battles (PGO and ThinLTO): less CPU work every frame.",
                    "GX Thread is on in every preset and on new installs: the graphics work leaves the game's own thread, the part that limits battles.",
                },
                new String[] {
                    "The game closed when HOME was pressed: the Wii HOME Menu is a part of the game this port cannot run. HOME is now ignored, and the touch HOME button is gone; the app's own menu replaces it.",
                    "With GX Thread on, the game could close right after the Preparing shaders screen (\"Final render pass must not have resolve target\").",
                    "Switching between presets no longer builds a second copy of every shader: presets leave Disable Fog as it is.",
                },
                new String[] {
                    "Busy battles may still drop below 30 FPS on slower phones.",
                }),
        new Entry("0.5.4", "Graphics presets", "2026-11-22",
                new String[] {
                    "Performance > Preset has five levels: Extreme Low, Low, Default, Medium and High (and Custom for your own settings). Each one keeps the game at full speed.",
                },
                new String[] {
                },
                new String[] {
                    "Busy battles run at about 20 to 30 FPS on mid-range phones: the game's own work on the CPU is the limit, and is being worked on.",
                }),
        new Entry("0.5.3", "Skill 4 button", "2026-11-22",
                new String[] {
                },
                new String[] {
                    "The Skill 4 button (L+X) often gave only a guard: it now holds guard a moment before X, as the game expects.",
                    "Button names match the game's own Classic Controller screen: R is Skill 3 (Y + X).",
                },
                new String[] {
                    "Busy battles run at about 20 to 30 FPS on mid-range phones: the game's own work on the CPU is the limit, and is being worked on.",
                }),
        new Entry("0.5.2", "Shaders ready from the start, no grey flash, Basara 3 buttons", "2026-11-22",
                new String[] {
                    "The app brings its own shader list: a new install prepares about 1,200 shaders once on the Preparing shaders screen, so battles and cutscenes no longer stop to build them.",
                    "Touch and gamepad buttons follow Sengoku Basara 3's layout: R is Skill 3, the L+X button is Skill 4, ZL is Boost / Drive, − is Taunt / Assist.",
                    "Gamepads: guard (L) and Skill 3 (R) are on the bumpers, Boost (ZL) and Ougi (ZR) on the triggers, as on the PS3. A layout you set yourself stays as it is.",
                },
                new String[] {
                    "A grey picture flashed before the Wii Remote strap screen at every start.",
                },
                new String[] {
                    "Busy battles run at about 20 to 30 FPS on mid-range phones: the game's own work on the CPU is the limit, and is being worked on.",
                }),
        new Entry("0.5.0", "SB3 UTAGE:INDO", "2026-11-22",
                new String[] {
                    "New name and look: SB3 UTAGE:INDO, with its own icon. It installs as a new app next to the old one: the save comes back by itself from Saves/Auto (with \"All files access\"); choose the game file once more.",
                    "Full game speed on slower phones: with Frameskip Auto the game moves by the real time each frame took, so battles and cutscenes no longer play in slow motion (down to about 15 FPS).",
                    "Far fewer shaders built while playing: the game's fades and dissolves no longer each need a shader of their own, so the list shrinks to about a sixth and the first start prepares them faster.",
                    "A clearer Preparing shaders screen at the first start: larger text, a count and a percentage.",
                    "The phone folder is now SB3UtageINDO (Logs, Saves, Textures); the old Basara3Utage folder is moved there by itself.",
                },
                new String[] {
                    "Back Up and Import Save work with this game's save (save_h.bin); they still looked for Sengoku Basara 2 Heroes' file.",
                    "Settings left over from Sengoku Basara 2 Heroes that did nothing here (Real Widescreen, Camera Distance, Thermal Control, Skip Boot, Tilt, Shake and the Cheats tab) are gone.",
                    "Yellow and white pre-battle cutscenes, invisible battle fields, exploding character models and cut-off dialogue text.",
                },
                new String[] {
                    "Busy battles run at about 20 to 28 FPS on mid-range phones: the game's own work on the CPU is the limit, and is being worked on.",
                }),
    };

    /** The first public release: what came before it (test builds) is not shown. */
    private static final String FIRST_RELEASE = "1.0.0";
    private static final Entry[] ENTRIES = releaseEntries();

    private static Entry[] releaseEntries() {
        for (int i = 0; i < ALL.length; ++i) {
            if (ALL[i].version.equals(FIRST_RELEASE)) return java.util.Arrays.copyOf(ALL, i + 1);
        }
        return ALL;
    }

    /** The build installed: its notes are shown once. */
    private static String build(Activity activity) {
        try {
            return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).getLongVersionCode()
                    + ":" + ENTRIES[0].title;
        } catch (Exception e) {
            return ENTRIES[0].title;
        }
    }

    /** After an install or update: the screen, on the newest version, once. */
    static void showIfNew(Activity activity, AppSettings settings) {
        final String build = build(activity);
        if (build.equals(settings.notesSeen())) return;
        settings.setNotesSeen(build);
        showAll(activity);
    }

    /** As above, with `after` run once it is closed. False (and `after` not run) when nothing is new. */
    static boolean showIfNew(Activity activity, AppSettings settings, Runnable after) {
        final String build = build(activity);
        if (build.equals(settings.notesSeen())) return false;
        settings.setNotesSeen(build);
        final ReleaseNotes notes = new ReleaseNotes(activity);
        notes.dialog.setOnDismissListener(d -> after.run());
        notes.dialog.show();
        return true;
    }

    /** The full screen, on the newest version. */
    static void showAll(Activity activity) {
        new ReleaseNotes(activity).dialog.show();
    }

    // --- the screen (same layout and look as SettingsMenu) ---------------------------------------

    private final Activity activity;
    private final Dialog dialog;
    private final LinearLayout nav;
    private final LinearLayout rows;
    private final ScrollView rowsScroll;

    private ReleaseNotes(Activity activity) {
        this.activity = activity;

        // Upright page: the title, a sideways strip of versions, the chosen version's notes, Done in view.
        final TextView title = text(Tr.t("What's New"), 24, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        final TextView installed = text(Tr.t("Installed: ") + LauncherActivity.APP + " " + Updater.displayVersion(activity), 12,
                LauncherActivity.MUTED);
        installed.setPadding(0, dp(2), 0, dp(10));
        nav = new LinearLayout(activity);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < ENTRIES.length; ++i) {
            final int index = i;
            final LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(14), dp(8), dp(14), dp(8));
            item.setClickable(true);
            item.setOnClickListener(v -> showEntry(index));
            final TextView name = text(ENTRIES[i].version, 15, Color.WHITE);
            name.setTypeface(LauncherActivity.MEDIUM);
            item.addView(name);
            item.addView(text(i == 0 ? Tr.t("this version") : ENTRIES[i].date, 11, LauncherActivity.MUTED));
            final LinearLayout.LayoutParams itemParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) itemParams.leftMargin = dp(6);
            nav.addView(item, itemParams);
        }
        final HorizontalScrollView navScroll = new HorizontalScrollView(activity);
        navScroll.setHorizontalScrollBarEnabled(false);
        navScroll.addView(nav);

        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(14), 0, 0);
        rowsScroll = new ScrollView(activity);
        rowsScroll.setVerticalScrollBarEnabled(false);
        rowsScroll.addView(rows);

        final TextView done = text(Tr.t("Done"), 17, Color.WHITE);
        done.setTypeface(Typeface.DEFAULT_BOLD);
        done.setGravity(Gravity.CENTER);
        done.setPadding(0, dp(12), 0, dp(12));
        done.setBackground(rounded(LauncherActivity.ACCENT, dp(24)));

        final LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(LauncherActivity.BACKGROUND);
        page.addView(title);
        page.addView(installed);
        page.addView(navScroll, matchWidth(0));
        page.addView(rowsScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(done, matchWidth(dp(10)));

        dialog = new PadDialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.setContentView(page);
        // Bars stay visible (like the launcher); the page keeps clear of them.
        SystemBars.edgeToEdge(dialog.getWindow());
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            final android.graphics.Insets bars = SystemBars.bars(insets, false);
            v.setPadding(dp(16) + bars.left, dp(16) + bars.top, dp(16) + bars.right, dp(16) + bars.bottom);
            return SystemBars.consumed(insets);
        });
        done.setOnClickListener(v -> dialog.dismiss());
        showEntry(0);
    }


    private void showEntry(int index) {
        for (int i = 0; i < ENTRIES.length; ++i) {
            nav.getChildAt(i).setBackground(i == index ? rounded(LauncherActivity.RAISED, dp(16)) : null);
        }
        rows.removeAllViews();
        final Entry e = ENTRIES[index];
        final TextView heading = text(e.version, 22, Color.WHITE);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        rows.addView(heading);
        final TextView about = text(Tr.t(e.title) + " · " + e.date, 13, LauncherActivity.MUTED);
        about.setPadding(0, dp(2), 0, 0);
        rows.addView(about);
        group(Tr.t("Added"), "+", LauncherActivity.ACCENT, e.added);
        group(Tr.t("Fixed"), "✓", LauncherActivity.GREEN, e.fixed);
        group(Tr.t("Known issues"), "!", Sheet.WARNING_TEXT, e.known);
        rowsScroll.scrollTo(0, 0);
    }

    /** A label, then one card per change, each with its mark on the left. */
    private void group(String label, String mark, int markColor, String[] lines) {
        if (lines.length == 0) return;
        final TextView title = text(label, 13, LauncherActivity.MUTED);
        title.setTypeface(LauncherActivity.MEDIUM);
        rows.addView(title, matchWidth(dp(18)));
        for (String line : lines) {
            final LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(18), dp(14), dp(14), dp(14));
            card.setBackground(rounded(LauncherActivity.SURFACE, dp(18)));
            final TextView markView = text(mark, 16, markColor);
            markView.setTypeface(Typeface.DEFAULT_BOLD);
            markView.setGravity(Gravity.CENTER);
            card.addView(markView, new LinearLayout.LayoutParams(dp(22), LinearLayout.LayoutParams.WRAP_CONTENT));
            final TextView words = text(Tr.t(line), 15, Color.WHITE);
            final LinearLayout.LayoutParams wordsParams =
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            wordsParams.leftMargin = dp(10);
            card.addView(words, wordsParams);
            rows.addView(card, matchWidth(dp(8)));
        }
    }

    private TextView text(String value, int sp, int color) {
        final TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        return view;
    }

    private static GradientDrawable rounded(int color, int radius) {
        final GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(radius);
        shape.setColor(color);
        return shape;
    }

    private static LinearLayout.LayoutParams matchWidth(int topMargin) {
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = topMargin;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
