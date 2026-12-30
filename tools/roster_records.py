#!/usr/bin/env python3
"""Whose record? Writes and checks runtime/src/hle/utage_roster_records.inc against the game's code.

  python -I tools/roster_records.py DISASSEMBLY FUNCTIONS [--write] [--touched LOG...] [--list]

DISASSEMBLY  main.dol as text, "ADDRESS  mnemonic operands" (stays outside the repo)
FUNCTIONS    generated/u/utage_functions.txt (the translator's function starts)
--write      writes the table
--touched    logs of test runs ("roster: record row ADDRESS"): lists the rows no run has used yet
--list       prints every row

With a general and an extra character of his number in one battle, the number alone does not say whose record is meant
(utage_roster.cpp, "own records"). The table names the player slot for every place that asks for a general's record or for
one of his flag bits. The tool finds the places, the functions they go through and every writer by itself.

Only the player slot whose number it is says who owns a record. The index of an outfit (0xE0 each, two per equipment record)
does not: with a Tag Mode partner player slot 1 uses outfit 0 (0x800ECDF8), and the result screen of a story battle writes
both outfits of one player (0x804DE4E4).

A row is "found" when the number comes from sMediator's getter in the same function, "class" when an object holds number and
slot side by side (CLASSES; the tool follows the evidence, the range of functions is by hand), "hand" when a person read it
(ROWS). Class and hand rows carry the address where the slot was read from. It ends with 1 when a place has no row, a hand
row has no place, evidence does not hold, a register is gone when the record is asked for, a new way to a record's address
turns up, or the table in the repo differs."""
import bisect, collections, re, sys
from pathlib import Path

GETTER = 0x800ECBB4                      # sMediator: the number player slot r4 plays
SAVE = (0x80109800, 0x8010E800)          # sSave's own code
GPRSAVE = (0x8081CE00, 0x8081CF00)       # _savegpr / _restgpr: change nothing
SAVEGPR14 = 0x8081CE3C                   # _savegpr_14, _15 ... four bytes each
STORE = re.compile(r'^stw (r\d+), (0x[0-9a-f]+|\d+)\((r\d+)\)$')
PRIMS = {  # the only ways to a general's canonical records and to their places in the working copy: (kind, what, r4 = id)
    0x8010D8C4: ('Player', 'ptr'), 0x8010D978: ('Player', 'get'), 0x8010D990: ('Player', 'set'),
    0x8010D8D8: ('Equipment', 'ptr'), 0x8010D9A8: ('Equipment', 'get'), 0x8010D9C0: ('Equipment', 'set'),
    0x8010D8F8: ('Tenka', 'ptr'), 0x8010DF18: ('Tenka', 'get'), 0x8010DF30: ('Tenka', 'set'),
    0x8010D934: ('Versus', 'ptr'), 0x8010DFAC: ('Versus', 'get'), 0x8010DFC4: ('Versus', 'set')}
SHAPE = {'Player': (0x60, 0xE3C, 0x80108A20, 0xA3AC), 'Equipment': (0x2D0, 0x197C, 0x80108AEC, 0xAEEC),  # size, place, copier, working
         'Tenka': (0xE0, 0x6DDC, 0x80108C94, 0x1034C), 'Versus': (0x20, 0x91D4, 0x80108F9C, 0x12744)}
FLAGS = {0x8010A41C: 'get', 0x8010A564: 'set', 0x8010A6A4: 'clear'}
FLAG_PER = {0: 7, 1: 9, 2: 1, 3: 1, 20: 66, 28: 12}  # groups with bits per general (28: the clears of his runs)
# Where the record arrays' addresses are formed (canonical from the save object, and from a SaveData_H object).
OFFSETS = {0xE3C, 0x197C, 0x6DDC, -0x6E2C, 0xE18, 0x1958, 0x6DB8, -0x6E50}
WORKING = {-0x5C54: 'Player', -0x5114: 'Equipment'}  # the same in the working copy, from the save object + 0x10000
THROUGH = {0x800DA42C: 4}  # its number (r4, 0 when over 0x1D) stands in r22 where it asks: 800DA440, 800DA460
ENTRY = 0x800DA158                       # asks for the record of the number in a weapon entry (+9): whoever asks it owns that
# Not a record, but asked for a number the same way: {function: its parameter with the number}
#   804A6514 the table of a general's moves with the levels they are learned at, 8010B5C0 the element of a weapon,
#   8010B538 how much his Basara gauge holds
TABLES = {0x804A6514: 3, 0x8010B538: 4, 0x8010B5C0: 4}
STATS = {0x8010AC80: 0x8010ACF4, 0x8010AEE0: 0x8010AF44, 0x8010B18C: 0x8010B1F0, 0x8010B430: 0x8010B494}
#   health, attack and the like of the number r4: they read the working copy as whoever was there last left it, right after the
#   place that asks for the general's parameters: {function: that place}
# Places inside such functions that load a file by the number: {place: function}: a weapon's data, the parameters of the
# status panel, the element of a weapon, the size of the Basara gauge, the parameters of STATS, the highest health, attack and defence of the number r4 (the
# panels ask for them)
ASKS = {0x800DA4A0: 0x800DA42C, 0x802AE644: 0x802AE5B8, 0x8010B658: 0x8010B5C0, 0x8010B58C: 0x8010B538,
        0x8010AE8C: 0x8010AE38, 0x8010B11C: 0x8010B0C8, 0x8010B3C0: 0x8010B36C, **{p: f for f, p in STATS.items()}}
ACTOR = {0x800ECA28, 0x800F6EE0}         # sMediator: the fighter of player slot r4; his number is +0x1488
MEDIATOR = (0x800EC000, 0x800FB000)      # sMediator's own methods: r3 is the object
TABLE = 'runtime/src/hle/utage_roster_records.inc'

# Objects that hold a number and, beside it, the player slot it belongs to:
# (first function, end, offset of the number, slot: an offset or '#n', evidence, what it is)
CLASSES = [
    (0x8016F0E8, 0x80172000, 0x4C, 0x50, 0x8016F118, 'level-up page'),
    (0x80172244, 0x801729F0, 0x30, 0x2C, 0x80174A2C, 'preparation: partner page'),
    (0x801729F0, 0x80173D80, 0x40, 0x3C, 0x801724F8, 'preparation: partner list'),
    (0x80173D80, 0x80174400, 0x30, 0x2C, 0x80174A90, 'preparation: costume or voice page'),
    (0x801748A0, 0x80176BA4, 0x38, 0x34, 0x80174EF4, 'preparation'),
    (0x801748A0, 0x80176BA4, 0x40, '#1', 0x80174BB8, 'preparation: the Tag Mode partner, who is put into slot 1'),
    (0x80176BA4, 0x80178AF8, 0x3C, 0x38, 0x801749A0, 'preparation: weapons'),
    (0x80178AF8, 0x801794F8, 0x44, 0x40, 0x80177D48, 'preparation: weapon details'),
    (0x801794F8, 0x80179E70, 0x34, 0x30, 0x80174A04, 'preparation: moves'),
    (0x80179E70, 0x8017A8EC, 0x40, 0x3C, 0x80179AB8, 'preparation: move list'),
    (0x8017A8EC, 0x8017B470, 0x34, 0x30, 0x8017493C, 'preparation: equipment'),
    (0x8017B470, 0x8017C338, 0x40, 0x3C, 0x8017AB88, 'preparation: equipment list'),
    (0x8029F800, 0x802A3000, 0x1BC, 0x1B8, 0x8029F824, 'panel of the player'),
    (0x802B6E24, 0x802C1000, 0x184, 0x180, 0x802BE480, 'panels of the preparation'),
    (0x802FF900, 0x80301000, 0xA8, '#0', 0x802FF958, 'status page'),
    (0x802FF900, 0x80301000, 0xAC, '#1', 0x802FF958, 'status page'),
    (0x8031E588, 0x8031F800, 0x9C, '#0', 0x8031E12C, 'end of a story'),
    (0x80329A50, 0x8032A200, 0x94, 0x90, 0x802BB15C, 'weapon list panel'),
]
# Places a person read: {place: (who, evidence, why)}. who: '#n', 'rN', '[rN+off]', '[rN+off]|[rN+off]' (one of them is 0),
# 'base' = nobody's in particular: the original's own (all generals in a row, gallery, import),
# 'pick' = the select screen, before anybody has a place of his own, 'open' = not known: read the save, never write.
ROWS = {
    0x800130A4: ('r24', 0x80013094, 'the number was put into this slot at 0x80013044'),
    0x800F5F28: ('pick', 0x800F5F18, 'the numbers of a list'), 0x800F5F3C: ('pick', 0x800F5F18, 'the numbers of a list'),
    0x800F5F88: ('pick', 0x800F5F18, 'the numbers of a list'),
    0x8010ADEC: ('base', 0x8010ADE0, "the game's own slip: slot and number change places, general 0 or 1 is asked"),
    0x8010B074: ('base', 0x8010B068, 'the same'), 0x8010B320: ('base', 0x8010B314, 'the same'),
    0x801758B0: ('r28', 0x80175868, 'number and slot are chosen together'),
    0x80175460: ('[r30+0x34]|[r30+0x3c]', 0x801753CC, 'the partner (slot 1) when +0x3C is 1'),
    0x8017A604: ('[r31+0x3c]', 0x80179AB8, 'move list'), 0x8017A63C: ('[r31+0x3c]', 0x80179AB8, 'move list'),
    0x802B92B4: ('[r26+0x180]', 0x802BE480, 'panels of the preparation'),
    0x802BEF60: ('[r30+0x180]', 0x802BEBA0, 'the number in a weapon entry of this slot'),
    0x802BEC9C: ('[r30+0x180]', 0x802BEBA0, 'the same'),
    0x802B0BD4: ('[r30+0x110]', 0x802B1470, "a weapon by its item number (1000 + 7 * general + type), its element: the box's slot, as 0x802B2704"),
    0x80531870: ('base', 0x80531898, 'goes over all generals'), 0x8053188C: ('base', 0x80531898, 'the same'),
    0x804A7104: ('[r31+0x1144]', 0x804A7140, 'a fighter: +0x1144 is his slot, -1 for one no player plays'),
    0x802B2704: ('[r30+0x110]', 0x802B1470, 'the slot of this field'),
    0x802AE5A0: ('[r31+0x110]', 0x802B1470, 'its caller passes the slot of this field'),
    0x80300650: ('#1', 0x80174BB8, "the partner's number: slot 1"),
    0x80522664: ('#1', 0x80522650, 'the number was put into slot 1'), 0x8052268C: ('#1', 0x80522650, 'the same'),
    0x805226B0: ('#1', 0x80522650, 'the same'), 0x805226C8: ('#1', 0x80522650, 'the same'),
    0x8030525C: ('r30', 0x804E197C, 'result screen, message 0xD: its +4 is the page, the slot 0x804E1960 took the number from; the four '
                                    'other senders only hide the page (0x804D9AA0, 0x804D9AC0, 0x804DB438, 0x804DB458)'),
    0x80305318: ('r30', 0x804E197C, 'the same'), 0x8030533C: ('r30', 0x804E197C, 'the same'),
    0x804DE564: ('[r24+0x354]', 0x804DE4D4, 'a 固有奥義 just learned is worn at once by one who wore none: for two players with one number '
                                            'the game writes slot 0 and slot 1, each its set of the one record; here the page is of one of the two'),
    0x804DE58C: ('[r24+0x354]', 0x804DE4D4, 'the same'),
}
# A translated function writes a register back before a call only when the called one can read it, so the register a row names may
# hold anybody's leftover when a function in between doesn't keep it (tools/roster_registers.py finds such rows in the translated
# code; 34 on 2026-12-26). These rows take the player from somewhere else:
# 'arg' = the argument the called function was given; it keeps it in a register of its own: {function: (argument, that register)}.
#   0x800D9350 only hands it on to 0x8010C1D4 (0 = kept nowhere in between).
ARGS = {0x800DB0AC: (5, 30), 0x800DAFB0: (5, 30), 0x800DB1A8: (5, 30), 0x800DB380: (5, 30), 0x8010C000: (5, 30), 0x80109D70: (5, 30),
        0x8010C1D4: (6, 29), 0x800D9350: (7, 0)}
# '{sp+N}+M' = the object whose method the place is in: its caller had it in a register that the method keeps in its frame at N (the
#   place's own frame, or the one below), M: the player's field. {first place, end: (the calls down to the place's function, the
#   outermost first; the object's register in the outermost caller)}.
CALLERS = {(0x804DDE20, 0x804DEAA8): ((0x804DA2A4,), 30), (0x804E27D8, 0x804E30BC): ((0x804DA2A4, 0x804DE0F4), 30),
           (0x802B8FB0, 0x802B923C): ((0x802BBBD8,), 31)}
CURES = {a: 'arg' for a in (0x80011018, 0x800121A0, 0x800130A4, 0x800DAD44, 0x800DAD80, 0x8010BE1C, 0x8010BE58, 0x8010BE80, 0x8010BEB4,
                            0x80171D00, 0x802BA304, 0x802BA31C, 0x80533F90, 0x8054392C, 0x805439A0, 0x805439B8, 0x805439DC)}
CURES |= {a: '{sp+0x78}+0x354' for a in (0x804DE0A8, 0x804DE2A8, 0x804DE48C, 0x804DE4C0, 0x804DE4EC, 0x804DE564, 0x804DE58C, 0x804DE5B8, 0x804DE5E4)}
CURES |= {a: '{sp+0x16e8}+0x354' for a in (0x804E2EB8, 0x804E2ED4, 0x804E2EF0, 0x804E2F0C)}
CURES |= {a: '{sp+0x4c}+0x180' for a in (0x802B9050, 0x802B90F4, 0x802B91B4)}
CURES[0x802FAC6C] = 'open'  # which skills are learned, in a text; the player is nowhere but in the lost register: the general's are shown
# Where the argument isn't the row's own register: {place: why it is the same player}
SAME = {0x800121A0: 'r23 is player 1 for a partner of Tag Mode, else r26', 0x800DAD44: 'the lists at 8(r1) and 0x10(r1) differ only for a partner of Tag Mode',
        0x800DAD80: 'the same'}

# Pictures asked for by a general's number (face, name, crest, army label, weapon), for a player whose slot is known there:
# {place that asks: (who, evidence, why)}. The place is the call of the helper 0x80158ECC(view, name, pane, kind), which keeps
# r30 and r31 in its frame, or the resource request itself (bctrl, or LOAD). utage_roster.cpp asks for them (OwnUiRequest and
# MenuRequest: a player's own menu files, which are asked for by the general's number as well).
PANE = 0x80158ECC
LOAD = 0x800D0FB4
PICTURES = {
    0x8029F848: ('[r30+0x1b8]', 0x8029F818, 'panel of the player: his face'), 0x8029F86C: ('[r30+0x1b8]', 0x8029F818, 'name'),
    0x8029F89C: ('[r30+0x1b8]', 0x8029F818, 'army'), 0x8029F9E8: ('r29', 0x8029F97C, 'the other player beside it'),
    0x802A1DF8: ('#0', 0x802A1DD4, 'the panel again: +0x1BC is the first player'), 0x802A1E2C: ('#1', 0x802A1DDC, '+0x1C0 the second'),
    0x802A1EDC: ('#0', 0x802A1DD4, 'name'), 0x802A1F0C: ('#0', 0x802A1DD4, 'army'),
    0x802A28A4: ('#0', 0x802A287C, 'the panel turned to the player in r28 (2: a partner)'), 0x802A28E8: ('#1', 0x802A287C, 'the same'),
    0x802A2A34: ('r28', 0x802A287C, 'the same'), 0x802A2A58: ('#0', 0x802A287C, 'the same'),
    0x802A2ABC: ('r28', 0x802A287C, 'name'), 0x802A2AE8: ('r28', 0x802A287C, 'army'),
    0x802B6968: ('[r27+0x180]', 0x802BE480, 'panels of the preparation: weapon'), 0x802B0BA8: ('[r30+0x110]', 0x802B1470, 'its box'),
    0x802F9BF0: ('r28', 0x802F9B40, 'the number is of this slot'), 0x802F9C14: ('r28', 0x802F9B40, 'the same'),
    0x802F9D20: ('r30', 0x802F9C70, 'the other slot'), 0x802F9D44: ('r30', 0x802F9C70, 'the same'),
    0x802FFAEC: ('#0', 0x802FF958, 'status page'), 0x80300004: ('#0', 0x802FF958, 'status page'), 0x80300038: ('#0', 0x802FF958, 'status page'),
    0x802CAF60: ('#0', 0x802C8F74, "the battle's own side is player 1's: faces of his men"), 0x802CAFA8: ('#0', 0x802C8F74, 'their names'),
    0x802CAFE4: ('#0', 0x802C8F74, 'their crest'), 0x802CB198: ('#0', 0x802C8F74, 'the same'),
    0x802B8E50: ('[r31+0x180]', 0x802B8E14, 'panels of the preparation: a move'), 0x802B8EAC: ('[r31+0x180]', 0x802B8E14, 'the same'),
    0x802B8EE0: ('[r31+0x180]', 0x802B8E14, 'the same'), 0x802B949C: ('[r30+0x180]', 0x802BE480, 'the same'),
    0x802BF8C4: ('[r28+0x180]', 0x802BE480, 'the picture of a move'),
    0x802FABDC: ('r21', 0x802FAB90, 'pause page: a move'), 0x802FACD0: ('r21', 0x802FAC50, 'the same'),
    0x802FAFE0: ('r31', 0x802FADD0, 'the same'),
    0x80176648: ('[r30+0x34]', 0x80176610, 'preparation: pictures of the moves'),
    0x80351064: ('[r31+0x1b8]', 0x8034FE74, 'pause page: its files'), 0x803510DC: ('[r31+0x1b8]', 0x8034FE74, 'the same'),
    0x80351174: ('[r31+0x1b8]', 0x8034FE74, 'the same'), 0x8035120C: ('[r31+0x1b8]', 0x8034FE74, 'the same'),
    0x8035128C: ('[r31+0x1b8]', 0x8034FE74, 'the same'), 0x80351D70: ('[r25+0x1b8]', 0x8034FE74, 'the same'),
    0x805326F4: ('[r30+0x198]', 0x805326A8, 'preparation: names of the moves'), 0x80532908: ('[r30+0x198]', 0x805326A8, 'the same'),
    0x8001AE14: ('#0', 0x8001ADD0, 'files of the result page: pictures of the moves'), 0x8001AE9C: ('#1', 0x8001AE58, 'the same'),
    0x8001AFD0: ('#0', 0x8001AF8C, 'files of the result page'), 0x8001B058: ('#1', 0x8001B014, 'the same'),
    0x804D93CC: ('#0', 0x804D9374, 'result page: parameters'), 0x804D9434: ('#1', 0x804D93E4, 'the same'),
    0x804D94F8: ('#0', 0x804D94A0, 'result page'), 0x804D9550: ('#0', 0x804D9500, 'the same'),
    0x804D95B4: ('#1', 0x804D9568, 'the same'), 0x804D960C: ('#1', 0x804D95BC, 'the same'),
    0x804D9674: ('#0', 0x804D9618, 'the same'), 0x804D96DC: ('#1', 0x804D968C, 'the same'),
    0x804D9740: ('#0', 0x804D96E8, 'the same'), 0x804D97A4: ('#1', 0x804D9758, 'the same'),
    0x8030354C: ('#0', 0x803034FC, 'result page, its view'), 0x803035B4: ('#1', 0x80303568, 'the same'),
    0x80303624: ('#0', 0x803035D4, 'the same'), 0x803036B8: ('#1', 0x80303668, 'the same'),
    0x802EF6EC: ('#0', 0x802EF658, 'faces of the two sides'), 0x802EF794: ('#0', 0x802EF72C, 'the same'),
    0x802EF7F8: ('#1', 0x802EF7A0, 'the same'), 0x802EFD80: ('#0', 0x802EF658, 'the same: the first player'),
    0x802FF9A4: ('r25', 0x802FF94C, 'status page'),
    0x802B0A00: ('base', 0x802B0940, 'a companion: the general himself'), 0x802B0E8C: ('base', 0x802B0DBC, 'the same'),
    0x802BFB40: ('base', 0x802BF9D4, 'the same'), 0x802BFD68: ('base', 0x802BF9D4, 'the same'),
    0x802FA1B4: ('base', 0x802F9E48, 'the same'), 0x802FA258: ('base', 0x802F9E48, 'the same'),
    0x802CB4D0: ('#0', 0x802C8F74, 'their second voice: face'), 0x802CB51C: ('#0', 0x802C8F74, 'name'), 0x802CB568: ('#0', 0x802C8F74, 'crest'),
}
PICTURE_INNER = {0x80158F34: PANE, 0x80158F60: PANE, 0x80307AEC: 0x80307A6C, 0x804DFAE8: 0x804DFA84}
PICTURE_CALLS = {0x8030532C: ('r30', 0x804E197C, 'result screen, message 0xD: weapon')}  # calls of such an inner function
GROUPS = [  # whole functions: (function, who, evidence, why)
    (0x800F40D0, 'base', 0x800F4A98, 'goes over all generals'), (0x8010EB44, 'base', 0x8010EC4C, 'Basara 3 import'),
    (0x8010F274, 'base', 0x8010F2E4, 'Basara 3 import'), (0x80109854, 'base', 0x801099CC, 'new game'),
    (0x8017CEE4, 'base', 0x8017CF78, 'goes over all generals'), (0x802B94B4, 'base', 0x802B9530, 'goes over all generals'),
    (0x802696A8, 'base', 0x80269740, 'gallery list'), (0x8026A91C, 'base', 0x8026A9A4, 'gallery'),
    (0x802C127C, 'base', 0x802C12FC, 'goes over all generals'),
    (0x80195814, 'pick', 0x80196314, 'select screen'), (0x8019A8EC, 'pick', 0x8019AAD0, 'select screen'),
    (0x802A6264, 'pick', 0x802A6288, 'panel of the select screen'), (0x802A7084, 'pick', 0x802A71A4, 'the same'),
    (0x802A8918, 'pick', 0x802A8934, 'the same'), (0x802A9DF4, 'pick', 0x802A9E0C, 'the same'),
]
TAILS = {  # record functions entered with "b": {branch: the calls that lead there, or None}
    0x800F2E88: None, 0x800F2EC4: None,     # flag group 11: no general
    0x802AA444: None,                       # panel of the select screen, a virtual function: reads the save
    0x802B3150: {0x802AE424: ('[r29+0x110]', 0x802B1470, 'its number is +0x118, the slot +0x110')},
    0x804E3384: {0x804DE0A8: ('[r24+0x354]', 0x804DDE3C, 'the number in r25 is of this slot')},
}
BYSLOT = {0x804E1DA0: 4, 0x804DFA84: 4, 0x804E3C9C: 4}  # result screen: get the slot as an argument and forget it: ask the caller
OURS = {  # where the port itself touches records (uses of their offsets and functions, comments left out)
    'cheats_extra.cpp': 3,   # level and weapon cheats: all generals in the save
    'utage_roster_own.inc': 11,  # the eleven functions by name, for the check of the return address
    'utage_roster_item.inc': 8,  # native copies of the stock's functions: the calls they make, from the game's own return addresses and
                                 # with its stack frames, so that the rows of 0x800D99E0-0x800D9CA8 hold as before
    'utage_roster.cpp': 20}  # the extra characters' own records (kRecords), status of the select screen, log lines; the native
                             # copies of the eight record and three flag functions (utage_roster_own.inc) and of two that rows go through (0x800D9A4C, 0x800D9CA8)
KNOWN_ADDRESS = {  # function: why it is no new way
    0x8010526C: 'constructor', 0x80108054: 'property list', 0x80108474: 'copy of the whole object',
    0x80108648: 'destructor', 0x80109454: 'constructor of sSave', 0x80109854: 'new game',
    0x80109BE8: 'accessor, a working object given by its caller', 0x80109D70: 'the same', 0x80109DF4: 'the same',
    0x8010DFDC: 'save: canonical to working', 0x8010E1A8: 'load: working to canonical', 0x8010EB44: 'Basara 3 import',
    **{p: 'primitive' for p in PRIMS}}


def load(dis, functions):
    starts = {int(l.split()[0], 16) for l in Path(functions).read_text().splitlines() if l.strip()}
    text, calls = {}, collections.defaultdict(list)
    for l in open(dis, encoding='latin1'):
        try:
            a = int(l[:8], 16)
        except ValueError:
            continue
        ins = l[10:].split(';', 1)[0].strip()
        text[a] = ins
        if ins.startswith('bl 0x'):
            t = int(ins[3:], 16)
            calls[t].append(a)
            starts.add(t)
    # functions only a virtual table knows: a prologue right behind the end of the one before
    for a, ins in text.items():
        if ins.startswith(('stwu r1, -', 'clrlwi r11, r1, ')) and text.get(a - 4, 'blr').split(' ')[0] in ('blr', 'b', 'bctr', 'nop', '.long'):
            starts.add(a)
    return text, sorted(starts), calls


class Code:
    def __init__(self, dis, functions):
        self.text, self.starts, self.calls = load(dis, functions)
        self.cache = {}

    def fn(self, a):
        return self.starts[bisect.bisect_right(self.starts, a) - 1]

    def body(self, f):
        i = bisect.bisect_right(self.starts, f)
        end = self.starts[i] if i < len(self.starts) else f + 0x4000
        out, a = [], f
        while a < end and a in self.text:
            out.append(a)
            a += 4
        return out

    def states(self, f):
        """state before every instruction of f: {register: value}, 's<offset>' = a word of its frame"""
        if f not in self.cache:
            self.cache[f] = self.flow(f)
        return self.cache[f]

    def flow(self, f):
        body = self.body(f)
        inside = set(body)
        jump = re.compile(r'^(b\w*)\s+(?:cr\d, )?0x([0-9a-f]+)$')
        leaders = {f}
        for a in body:
            ins = self.text[a]
            m = jump.match(ins)
            if m and m.group(1) != 'bl':
                leaders.add(int(m.group(2), 16))
                leaders.add(a + 4)
            elif ins.split(' ')[0] in ('blr', 'bctr'):
                leaders.add(a + 4)
        leaders &= inside
        first = {f'r{i}': ('param', i) for i in range(32)}
        # what every way into a block brings; where the ways differ the value is ('phi', block, register)
        entry, ways, visits, out, todo = {f: first}, {f: {0: first}}, collections.Counter(), {}, [f]

        def flow_to(t, st, way):
            if t not in inside or ways.setdefault(t, {}).get(way) == st:
                return
            ways[t][way] = dict(st)
            visits[t] += 1
            old, new, each = entry.get(t), {}, list(ways[t].values())
            for k in each[0]:
                phi = ('phi', t, k)
                vs = [w.get(k) for w in each]
                rest = {v for v in vs if v != phi}  # a loop that leaves it alone brings the block's own value back
                fixed = visits[t] > 40 and old and old.get(k) == phi
                new[k] = rest.pop() if len(rest) == 1 and not fixed else phi
            if new != old:
                entry[t] = new
                if t not in todo:
                    todo.append(t)
        tables = {}
        while todo or tables:
            if not todo:  # code only a jump table reaches
                rest = [l for l in leaders if l not in entry]
                if not rest:
                    break
                for at, st in tables.items():  # the first one alone: what follows it reaches most of the others by itself
                    flow_to(min(rest), st, at)
                continue
            a = todo.pop()
            st = dict(entry[a])
            while a in inside:
                out[a] = dict(st)
                ins = self.text[a]
                op = ins.split(' ', 1)[0]
                m = jump.match(ins)
                if m and m.group(1) != 'bl':
                    flow_to(int(m.group(2), 16), st, a)
                    if m.group(1) == 'b':
                        break
                    flow_to(a + 4, st, a + 1)
                    break
                if op == 'blr':
                    break
                if op == 'bctr':
                    tables[a] = dict(st)
                    break
                self.step(a, ins, st)
                a += 4
                if a in leaders:
                    flow_to(a, st, a + 1)
                    break
        return out

    @staticmethod
    def step(a, ins, st):
        op, _, rest = ins.partition(' ')
        p = [x.strip() for x in rest.split(',')]
        if op in ('bl', 'bctrl', 'blrl'):
            t = int(p[0], 16) if op == 'bl' else 0
            if GPRSAVE[0] <= t < GPRSAVE[1]:
                return
            r3 = ('getter', st.get('r4')) if t == GETTER else ('actor', st.get('r4')) if t in ACTOR else ('ret', t, a)
            for i in [0] + list(range(3, 13)):
                st[f'r{i}'] = ('lost', a)
            st['r3'] = r3
            return
        d = p[0]
        if op.startswith('st'):
            m = re.match(r'^(-?0x[0-9a-f]+|-?\d+)\(r1\)$', p[-1])
            if m and op in ('stw', 'stmw'):
                off = int(m.group(1), 0)
                if op == 'stw':
                    st[f's{off}'] = st.get(d)
                else:
                    for i in range(int(d[1:]), 32):
                        st[f's{off + 4 * (i - int(d[1:]))}'] = st.get(f'r{i}')
            return
        if not re.match(r'^r\d+$', d) or op.startswith(('cmp', 'mt', 'psq_st', 'dcb')):
            return
        val = lambda r: st.get(r, ('lost', a))
        new = ('op', a)
        if op == 'mr':
            new = val(p[1])
        elif op == 'li':
            new = ('const', int(p[1], 0))
        elif op == 'lis':
            new = ('const', (int(p[1], 0) << 16) & 0xFFFFFFFF)
        elif op == 'clrlwi' and int(p[2], 0) <= 24:
            new = val(p[1])
        elif op in ('extsb', 'extsh'):
            new = val(p[1])
        elif op == 'addi':
            b = val(p[1])
            new = ('const', (b[1] + int(p[2], 0)) & 0xFFFFFFFF) if b and b[0] == 'const' else ('sum', b, ('const', int(p[2], 0)))
        elif op == 'mulli':
            new = ('mul', val(p[1]), int(p[2], 0))
        elif op == 'addis':
            new = ('sum', val(p[1]), ('const', (int(p[2], 0) << 16) & 0xFFFFFFFF))
        elif op == 'slwi':
            new = ('mul', val(p[1]), 1 << int(p[2], 0))
        elif op == 'add':
            new = ('sum', val(p[1]), val(p[2]))
        elif op in ('lwz', 'lbz', 'lhz', 'lha'):
            m = re.match(r'^(-?0x[0-9a-f]+|-?\d+)\((r\d+)\)$', p[1])
            if m:
                off, b = int(m.group(1), 0), m.group(2)
                new = st.get(f's{off}', ('op', a)) if b == 'r1' else ('load', val(b) if b != 'r13' else ('sda',), off)
        elif op == 'lmw':
            for i in range(int(d[1:]), 32):
                st[f'r{i}'] = ('op', a)
            return
        st[d] = new if depth(new) <= 5 else ('op', a)


def inlined(v, f=0):
    """sMediator's number of a slot read without the getter: *(mediator + 0x238 + 4 * slot), or of a slot's fighter"""
    if v and v[0] == 'load' and v[2] == 0x1488 and v[1][0] == 'actor' and v[1][1]:
        return 'getter', v[1][1]
    if v and v[0] == 'load' and v[2] in (0x238, 0x23C):
        b = v[1]
        if b[0] == 'sum' and b[2][0] == 'mul' and b[2][2] == 4 and v[2] == 0x238:
            return 'getter', b[2][1]
        if b == ('load', ('sda',), -0x7088) or (b == ('param', 3) and MEDIATOR[0] <= f < MEDIATOR[1]):
            return 'getter', ('const', (v[2] - 0x238) // 4)
    return v


def general_of(v, per):
    """the general's number in a flag's bit number"""
    if per == 1:
        return v
    if v and v[0] == 'mul' and v[2] == per:
        return v[1]
    if v and v[0] == 'sum':
        return general_of(v[1], per) or general_of(v[2], per)
    return None


def depth(v):
    return 1 + max((depth(x) for x in v if isinstance(x, tuple)), default=0) if isinstance(v, tuple) else 0


class Finder:
    def __init__(self, code):
        self.c = code
        self.idarg = {p: 4 for p in PRIMS}  # function -> parameter that is the general's number
        self.kinds = {p: {k[0]} for p, k in PRIMS.items()}
        self.writes = {p for p, k in PRIMS.items() if k[1] == 'set'}
        self.idarg[ENTRY], self.kinds[ENTRY] = 0, {'Equipment'}
        for f, arg in TABLES.items():
            self.idarg[f], self.kinds[f] = arg, {'Table'}
        for f in STATS:
            self.idarg[f], self.kinds[f] = 4, {'Player'}
        self.find()

    def find(self):
        todo = [*PRIMS, *STATS, *TABLES, ENTRY]
        self.sites, self.through = {}, {}
        while todo:
            t = todo.pop()
            for a in self.c.calls.get(t, []):
                f = self.c.fn(a)
                st = self.c.states(f).get(a)
                v = st.get(f'r{self.idarg[t]}') if st else ('unreached',)
                if f in THROUGH:
                    v = ('param', THROUGH[f])
                if f == ENTRY or (t == ENTRY and f in self.idarg):
                    continue
                if f in BYSLOT:
                    self.through[a] = (t, f)
                    self.kinds[f] = self.kinds.get(f, set()) | self.kinds[t]
                    if t in self.writes:
                        self.writes.add(f)
                    for b in self.c.calls[f]:
                        self.sites[b] = (f, None)
                    continue
                if v and v[0] == 'param' and 3 <= v[1] <= 10 and self.c.calls.get(f):
                    kinds, w = self.kinds.get(f, set()) | self.kinds[t], f in self.writes or t in self.writes
                    if f not in self.idarg or kinds != self.kinds[f] or w != (f in self.writes):
                        self.idarg.setdefault(f, v[1])
                        self.kinds[f] = kinds
                        if w:
                            self.writes.add(f)
                        todo.append(f)
                    continue
                self.sites[a] = (t, v)
        # a pass-through function's own calls are no places: its callers are
        for t in self.idarg:
            for a in self.c.calls.get(t, []):
                f = self.c.fn(a)
                if a not in self.through and f in self.idarg and f not in PRIMS and f not in TABLES and a in self.c.states(f) and (
                        f in THROUGH or ENTRY in (f, t) or self.c.states(f)[a].get(f'r{self.idarg[t]}') == ('param', self.idarg[f])):
                    self.through[a] = (t, f)
        self.sites = {a: x for a, x in self.sites.items() if a not in self.through}

    def flags(self):
        """places that touch a flag bit of a general: {address: (function, number, group)}; others: group or number unclear"""
        out, unclear = {}, {}
        for t in FLAGS:
            for a in self.c.calls.get(t, []):
                st = self.c.states(self.c.fn(a)).get(a)
                g = st.get('r4') if st else None
                if not g or g[0] != 'const':
                    unclear[a] = (t, g)
                elif g[1] in FLAG_PER:
                    out[a] = (t, general_of(st.get('r5'), FLAG_PER[g[1]]), g[1], st.get('r5'))
        return out, unclear

    def where(self, st, v, deep):
        """a value of the player slot as an expression a program can read when the record is asked for: a constant, a register,
        or a word of an object a register points to. deep: functions lie between, so only what they keep is still there"""
        if v is None:
            return None
        if v[0] == 'const':
            return f'#{v[1]}' if v[1] in (0, 1) else None
        kept = list(range(14, 32)) + ([] if deep else list(range(4, 13)))
        for i in kept:
            if st.get(f'r{i}') == v:
                return f'r{i}'
        if v[0] == 'load' and v[1] != ('sda',):
            for i in kept:
                if st.get(f'r{i}') == v[1]:
                    return f'[r{i}{v[2]:+#x}]'
        return None

    def row(self, a, t, v):
        """(who, evidence, how) for the place a that calls t with the number v, or (None, why, '')"""
        f = self.c.fn(a)
        st = self.c.states(f).get(a)
        if a in ROWS:
            return (*ROWS[a][:2], 'hand')
        for g, who, ev, _ in GROUPS:
            if f == g:
                return who, ev, 'hand'
        if st is None:
            return None, 'code no branch reaches', ''
        deep = t not in PRIMS and t not in FLAGS and t not in TABLES
        if t == ENTRY:  # the slot by the class the asking object is of
            for lo, hi, _, slot, ev, _ in CLASSES:
                w = self.where(st, ('load', ('param', 3), slot), deep) if lo <= f < hi and not isinstance(slot, str) else None
                if w:
                    return w, ev, 'class'
            return None, 'weapon entry', ''
        v = ('getter', st.get(f'r{BYSLOT[t]}')) if t in BYSLOT else inlined(v, f)
        if v and v[0] == 'getter':
            w = self.where(st, v[1], deep)
            return (w, a, 'found') if w else (None, f'slot of the getter is gone {v[1]}', '')
        if v and v[0] == 'load':
            obj = v[1]
            if v[2] == 0x1488:  # a fighter: +0x1144 is his slot, -1 for one no player plays
                w = self.where(st, ('load', obj, 0x1144), deep)
                return (w, 0x804A7168, 'class') if w else (None, 'fighter is gone', '')
            for lo, hi, no, slot, ev, _ in CLASSES:
                if lo <= f < hi and v[2] == no and obj == ('param', 3):
                    w = slot if isinstance(slot, str) else self.where(st, ('load', obj, slot), deep)
                    return (w, ev, 'class') if w else (None, 'object is gone', '')
        return None, str(v)[:110], ''

    def holds(self, cls):
        """does the evidence of a class show that its number is the number of its slot?"""
        lo, hi, no, slot, ev, _ = cls
        f = self.c.fn(ev)
        st = self.c.states(f)[ev]
        ins = self.c.text[ev]
        same = lambda x: any(m and int(m.group(2), 0) == slot and s.get(m.group(3)) == ('param', 3) and s.get(m.group(1)) == x
                             for m, s in self.stores(f))
        m = STORE.match(ins)
        if m:  # the number is stored right behind the getter
            v, obj = st.get(m.group(1)), st.get(m.group(3))
            if not v or v[0] != 'getter':
                return False
            if isinstance(slot, str):  # an array: one word per slot, stored by a loop
                n = int(slot[1:])
                return obj[0] == 'sum' and obj[1] == ('param', 3) and int(m.group(2), 0) + 4 * n == no and v[1][0] == 'phi'
            return int(m.group(2), 0) == no and (v[1] == ('load', obj, slot) or same(v[1]))
        if not ins.startswith('bl 0x'):
            return False
        t = int(ins[3:], 16)
        put = {}  # what the called function keeps in its object
        for m, s in self.stores(t):
            v = s.get(m.group(1))
            if v and v[0] == 'param' and s.get(m.group(3)) == ('param', 3):
                put.setdefault(int(m.group(2), 0), st.get(f'r{v[1]}'))
        if t == 0x800ECBC4:  # sMediator: slot r4 plays number r5
            return st.get('r4') == ('const', int(slot[1:])) and st.get('r5') == ('load', ('param', 3), no)
        number = put.get(no)
        if isinstance(slot, str):
            return number == ('getter', ('const', int(slot[1:])))
        s = put.get(slot)
        if not number or not s:
            return False
        if number == ('getter', s):
            return True
        return any(a <= f < b and number == ('load', ('param', 3), n) and s == ('load', ('param', 3), x) and e != ev
                   for a, b, n, x, e, _ in CLASSES)

    def stores(self, f):
        for a, s in self.c.states(f).items():
            m = STORE.match(self.c.text[a])
            if m and m.group(3) != 'r1':
                yield m, s

    def frame(self, f):
        """how f keeps its caller's registers: (size of its frame, first kept register, its place in the frame)"""
        kept, size = {}, 0
        for a in self.c.body(f)[:24]:
            ins = self.c.text[a]
            m = re.match(r'^stwu r1, -(0x[0-9a-f]+|\d+)\(r1\)$', ins)
            if m:
                size = int(m.group(1), 0)
            m = re.match(r'^(stmw|stw) r(\d+), (0x[0-9a-f]+|\d+)\(r1\)$', ins)
            st = self.c.states(f).get(a, {})
            if m and int(m.group(2)) >= 14 and (m.group(1) == 'stmw' or st.get(f'r{m.group(2)}') == ('param', int(m.group(2)))):
                n, off = int(m.group(2)), int(m.group(3), 0)
                for i in range(n, 32 if m.group(1) == 'stmw' else n + 1):
                    kept[i] = off + 4 * (i - n)
            if ins.startswith('bl 0x') and SAVEGPR14 <= int(ins[3:], 16) <= SAVEGPR14 + 17 * 4:
                n = 14 + (int(ins[3:], 16) - SAVEGPR14) // 4  # keeps rN.. below r11, here the top of the frame less what r11 leaves
                r11 = st.get('r11')
                if r11 and r11[0] == 'sum' and r11[2][0] == 'const':
                    for i in range(n, 32):
                        kept[i] = r11[2][1] - 4 * (32 - i)
        first = min(kept, default=32)
        if not size or any(kept.get(i) != kept.get(first, 0) + 4 * (i - first) for i in range(first, 32)):
            return None
        return size, first, kept.get(first, 0)


WHO = re.compile(r'^(?:(run|base|pick|open|arg)|#([01])|r(\d+)|\[r(\d+)([+-]0x[0-9a-f]+)\](?:\|\[r\4([+-]0x[0-9a-f]+)\])?|\{sp\+(0x[0-9a-f]+)\}\+(0x[0-9a-f]+))$')


def cure(who):
    m = WHO.match(who)
    return f'kFrame, {int(m.group(8), 16):#x}, {int(m.group(7), 16):#x}' if m.group(7) else f'k{m.group(1).capitalize()}, 0, 0'


def cell(who):
    m = WHO.match(who)
    if m.group(1):
        return f'k{m.group(1).capitalize()}, 0, 0, 0'
    if m.group(2):
        return f'kSlot, {m.group(2)}, 0, 0'
    if m.group(3):
        return f'kReg, {m.group(3)}, 0, 0'
    return f'kField, {m.group(4)}, {int(m.group(5), 16):#x}, {int(m.group(6) or m.group(5), 16):#x}'


def at(a):
    return f'G({a & 0xFFFFFF:06X})'


def main():
    c = Code(sys.argv[1], sys.argv[2])
    F = Finder(c)
    wrong = []
    rows = {}   # place: (group or -1, function called, W/r, who, evidence, how)
    seen = set()
    for a, (t, v) in F.sites.items():
        if F.kinds[t] <= {'Tenka', 'Versus'}:
            w, ev, how = 'run', a, 'found'  # a run's record is player 1's, in the original too
        else:
            w, ev, how = F.row(a, t, v)
        if not w:
            wrong.append(f'{a:08X} in {c.fn(a):08X} -> {t:08X}: no row ({ev})')
            continue
        rows[a] = (-1, t, 'W' if t in F.writes else 'r', w, ev, how)
    flags, unclear = F.flags()
    inner = {a: f for a, (t, f) in F.through.items()} | ASKS
    for a, (t, v, g, bit) in flags.items():
        f = c.fn(a)
        if f in F.idarg and v == ('param', F.idarg[f]):
            inner[a] = f
            continue
        w, ev, how = ('run', a, 'found') if g == 28 else F.row(a, t, v)
        if not w:
            wrong.append(f'{a:08X} in {f:08X}, {FLAGS[t]} flag of group {g}: no row ({ev}; bit {str(bit)[:80]})')
            continue
        rows[a] = (g, t, 'r' if FLAGS[t] == 'get' else 'W', w, ev, how)
    for a, (t, g) in unclear.items():
        w, ev, how = F.row(a, t, None)
        if w:
            rows[a] = (255, t, 'r' if FLAGS[t] == 'get' else 'W', w, ev, how)
        else:
            wrong.append(f'{a:08X} in {c.fn(a):08X}, {FLAGS[t]} flag, group not a constant: no row')
    for a, (w, ev, _) in [*PICTURES.items(), *PICTURE_CALLS.items()]:
        ins = c.text.get(a, '')
        if not (ins in ('bctrl', f'bl 0x{PANE:08x}', f'bl 0x{LOAD:08x}') if a in PICTURES else ins[:3] == 'bl ' and int(ins[3:], 16) in PICTURE_INNER.values()):
            wrong.append(f'{a:08X}: asks for no picture')
        if a in rows:
            wrong.append(f'{a:08X}: a picture and a record')
        rows[a] = (-1, PANE, 'r', w, ev, 'hand')
    for a, f in PICTURE_INNER.items():
        if c.fn(a) != f or not c.text[a].startswith('b'):
            wrong.append(f'{a:08X}: not a call inside {f:08X}')
        inner[a] = f
    want = set(F.idarg) | set(FLAGS)
    for a, ins in c.text.items():
        if ins.startswith('b 0x') and int(ins[2:], 16) in want and not c.fn(a) <= int(ins[2:], 16) < c.fn(a) + 4 * len(c.body(c.fn(a))):
            if a not in TAILS:
                wrong.append(f'{a:08X}: goes to {ins[4:]} with "b" and is not in TAILS')
            t = int(ins[2:], 16)
            for p, (w, ev, _) in (TAILS.get(a) or {}).items():
                if int(c.text[p][3:], 16) > a or c.fn(a) != int(c.text[p][3:], 16):
                    wrong.append(f'{p:08X} does not lead to {a:08X}')
                rows[p] = (1 if t in FLAGS else -1, t, 'W' if t in F.writes or FLAGS.get(t, 'get') != 'get' else 'r', w, ev, 'hand')
    for a in ROWS:
        if a not in rows:
            wrong.append(f'{a:08X}: hand row without a place')
    for cl in CLASSES:
        if not F.holds(cl):
            wrong.append(f'class {cl[0]:08X} [{cl[2]:#x}]: evidence {cl[4]:08X} does not hold')
    # the rows whose register isn't written back
    for a, new in CURES.items():
        if a not in rows:
            wrong.append(f'{a:08X}: a cure without a row')
            continue
        g, t, rw, w, ev, how = rows[a]
        old, st = WHO.match(w), c.states(c.fn(a)).get(a, {})
        if not old or not (old.group(3) or old.group(4)):
            wrong.append(f'{a:08X}: {w} needs no cure')
        elif new == 'arg':
            callee = int(c.text[a][3:], 16)
            par, keeps = ARGS.get(callee, (0, 0))
            body = [c.text[x] for x in c.body(callee)[:24]]
            if not par or (keeps and f'mr r{keeps}, r{par}' not in body) or (not keeps and 'mr r6, r7' not in body):
                wrong.append(f'{a:08X}: {callee:08X} does not keep r{par} in r{keeps}')
            is_field, reg = old.group(4) is not None, 'r' + (old.group(3) or old.group(4))
            given = next((x for x in (c.text[b] for b in reversed([b for b in c.body(c.fn(a)) if a - 0x30 <= b < a])) if re.match(rf'^(mr|lwz|li) r{par},', x)), '')
            want = f'lwz r{par}, {int(old.group(5), 16):#x}({reg})' if is_field else f'mr r{par}, {reg}'
            if given.replace(' 0(', ' 0x0(') != want.replace(' 0(', ' 0x0(') and a not in SAME:
                wrong.append(f'{a:08X}: is given "{given}", the row says {w}')
        elif new.startswith('{'):
            m = WHO.match(new)
            f = c.fn(a)
            chain, reg = next((v for (lo, hi), v in CALLERS.items() if lo <= a < hi), ((), 0))
            offset = int(m.group(7), 16)
            first = [c.text[x] for x in c.body(f)[:24]]
            if not chain or f'mr r{old.group(4)}, r3' not in first or old.group(5) != '+' + m.group(8) or int(c.text[chain[-1]][3:], 16) != f:
                wrong.append(f'{a:08X}: the caller of {f:08X} is not the one of the cure')
                continue
            if any(c.calls.get(int(c.text[x][3:], 16), []) != [x] for x in chain):
                wrong.append(f'{a:08X}: more than one way into {f:08X}')
            for x in chain[1:]:
                size = F.frame(int(c.text[x][3:], 16))[0]
                offset -= size
            size, kept, place = F.frame(int(c.text[chain[0]][3:], 16))
            if offset != place + 4 * (reg - kept) or c.text[chain[0] - 4] != f'mr r3, r{reg}' and not any(c.text[chain[0] - 4 * i] == f'mr r3, r{reg}' for i in range(1, 6)):
                wrong.append(f'{a:08X}: {new} is not r{reg} of the caller')
    # a row's register has to be there: in the hand rows too
    for a, (g, t, rw, w, ev, how) in rows.items():
        m = WHO.match(w)
        if not m:
            wrong.append(f'{a:08X}: cannot read "{w}"')
        elif (m.group(3) or m.group(4)) and int(m.group(3) or m.group(4)) < 14 and t not in PRIMS and t not in FLAGS and t not in TABLES:
            wrong.append(f'{a:08X}: {w} is gone when the record is asked for')
        if ev not in c.text:
            wrong.append(f'{a:08X}: no evidence')
    frames = {}
    for f in sorted(set(inner.values())):
        frames[f] = F.frame(f)
        if not frames[f]:
            wrong.append(f'{f:08X}: how it keeps registers is not understood')
    for a, ins in c.text.items():  # other ways to an address
        m = re.match(r'^(addi|addis|subi) r\d+, r(\d+), (-?0x[0-9a-f]+)$', ins)
        if m and int(m.group(3), 16) in OFFSETS and m.group(2) != '1' and 0x80100000 <= a < 0x80600000:
            st = c.states(c.fn(a)).get(a, {})
            if c.fn(a) not in KNOWN_ADDRESS and st.get('r' + m.group(2), ('', 0))[0] != 'const':
                wrong.append(f'NEW WAY to a record address: {a:08X} in {c.fn(a):08X}: {ins}')

    # the native copies (utage_roster_own.inc) do what these functions do
    for p, (k, w) in PRIMS.items():
        size, off, copier, ptr = SHAPE[k]
        body = [c.text[p + 4 * i] for i in range(7)]
        end = next((i for i, x in enumerate(body) if x == 'blr' or x.startswith('b ')), 6)
        mul = next((int(x.split(', ')[-1], 0) for x in body[:end] if x.startswith('mulli')), None) or next(
            (1 << int(x.split(', ')[-1], 0) for x in body[:end] if x.startswith('slwi')), None)
        add = sum(int(x.split(', ')[-1], 16) << (16 if x.startswith('addis') else 0) for x in body[:end] if x.startswith(('addi ', 'addis ')))
        if mul != size or add != (ptr if w == 'ptr' else off) or (w != 'ptr' and body[end] != f'b 0x{copier:08x}'):
            wrong.append(f'{p:08X}: is not the {w} of a {k} record')
    # and all eleven are native: the translator reads the macro with the address as text (GeneratedMarkers.cs)
    cpp = (Path(__file__).resolve().parent.parent / 'runtime/src/hle/utage_roster.cpp').read_text(encoding='utf-8')
    for p in [p for p, (k, w) in PRIMS.items() if w != 'ptr'] + list(FLAGS):
        if not re.search(rf'PPC_NATIVE_OVERRIDE_VOID\({p:08X}, ', cpp):
            wrong.append(f'{p:08X}: has no native copy the translator can see')
    # every use of the working copy asks for the record first; only STATS do without
    get = {k: p for p, (k, w) in PRIMS.items() if w == 'get'}
    working = [(a, k) for p, (k, w) in PRIMS.items() if w == 'ptr' and k in ('Player', 'Equipment') for a in c.calls.get(p, [])]
    for a, ins in c.text.items():
        m = re.match(r'^addic?\.? r\d+, (r\d+), (-0x[0-9a-f]+)$', ins)
        if m and int(m.group(2), 16) in WORKING and 0x80100000 <= a < 0x80600000 and 'const\', 65536' in str(c.states(c.fn(a)).get(a, {}).get(m.group(1))):
            working.append((a, WORKING[int(m.group(2), 16)]))
    for a, k in working:
        f = c.fn(a)
        nxt = next((int(c.text[b][3:], 16) for b in c.body(f) if b > a and c.text[b].startswith('bl 0x')), None)
        if nxt != get[k] and f not in STATS and f not in KNOWN_ADDRESS:
            wrong.append(f'{a:08X} in {f:08X}: uses the working copy of a {k} record without asking for the record first')
    print(f'{len(working)} uses of the working copy, {sum(c.fn(a) in STATS for a, _ in working)} of them without asking for the record')

    ours = collections.Counter()
    names = {f'{x:X}' for x in set(PRIMS) | set(FLAGS) | set(frames) | {0xE3C, 0x197C, 0x6DDC, 0x91D4}}
    root = Path(__file__).resolve().parent.parent
    for p in (root / 'runtime/src').rglob('*'):
        if p.suffix in ('.cpp', '.h', '.inc') and p.name != Path(TABLE).name:
            for l in p.read_text(encoding='utf8', errors='replace').splitlines():
                ours[p.name] += sum(x.upper() in names for x in re.findall(r'\b(?:0x)?([0-9A-Fa-f]{3,8})u?\b', l.split('//')[0])
                                    if 'x' + x in l or len(x) == 8)
    for f in set(ours) | set(OURS):
        if ours[f] != OURS.get(f, 0):
            wrong.append(f'{f}: touches records in {ours[f]} places, {OURS.get(f, 0)} are known')

    out = ['// Whose record? Written by tools/roster_records.py --write; do not edit, change the tables in the tool.',
           '// {place (address of the bl), group of the flag or -1 for a record or 255 for any, writes, who, register, offset,',
           '//  other offset, evidence (where the slot was read from), 1 = found by the tool, 2 = class, 3 = read by hand}',
           '// G(4DE134) is 0x804DE134: written out, tools/u_remap.py would take one that is also an address of Mario Kart Wii for',
           '// that and change it.',
           '#define G(x) (0x80##x##u)',
           'enum RecordWho : uint8_t { kRun, kBase, kPick, kOpen, kSlot, kReg, kField, kArg, kFrame };',
           'struct RecordRow { uint32_t place; int16_t group; uint8_t writes; RecordWho who; uint8_t reg; int32_t offset, other;'
           ' uint32_t evidence; uint8_t how; };',
           'struct RecordCure { uint32_t place; RecordWho who; int32_t field, frame; };',
           'struct RecordInner { uint32_t place, function; uint8_t arg; };',
           'struct RecordFrame { uint32_t function; uint16_t size; uint8_t first; uint16_t at; };',
           'static constexpr RecordRow kRecordRows[] = {']
    for a, (g, t, rw, w, ev, how) in sorted(rows.items()):
        out.append(f"    {{{at(a)}, {g}, {int(rw == 'W')}, {cell(w)}, {at(ev)}, {('found', 'class', 'hand').index(how) + 1}}},")
    out += ['};', '// Rows whose register the translated code does not write back (tools/roster_registers.py): {place, who, field, frame}. kArg: the',
            '// argument the called function was given (RecordInner::arg: the register it keeps it in). kFrame: the object whose address is',
            '// at "frame" from the stack pointer of the place, its "field". kOpen: nowhere to be found.',
            'static constexpr RecordCure kRecordCures[] = {']
    out += [f'    {{{at(a)}, {cure(w)}}},' for a, w in sorted(CURES.items())]
    out += ['};', '// Calls inside the functions a number only goes through: {place, function, the register that keeps the player it was given or 0}.',
            '// The row is that of the function\'s caller.',
            'static constexpr RecordInner kRecordInner[] = {']
    out += [f'    {{{at(a)}, {at(f)}, {ARGS.get(f, (0, 0))[1]}}},' for a, f in sorted(inner.items())]
    out += ['};', '// How those functions keep their caller\'s registers: {function, size of the frame, first register, its place}.',
            'static constexpr RecordFrame kRecordFrames[] = {']
    out += [f'    {{{at(f)}, 0x{x[0]:X}, {x[1]}, 0x{x[2]:X}}},' for f, x in frames.items() if x]
    out += ['};', '// Functions that go on in a record or flag function with "b": whoever calls them has the return address.',
            'static constexpr uint32_t kRecordTails[] = {']
    out += [f'    {at(f)},' for f in sorted({c.fn(a) for a in TAILS})]
    out += ['};', '#undef G']
    text = '\n'.join(out) + '\n'
    path = root / TABLE
    if '--write' in sys.argv and not wrong:
        path.write_text(text, encoding='utf8', newline='\n')
        print('written:', TABLE)
    elif not path.exists() or path.read_text(encoding='utf8') != text:
        wrong.append(f'{TABLE} differs; run with --write')

    if '--list' in sys.argv:
        for a, (g, t, rw, w, ev, how) in sorted(rows.items()):
            print(f'{a:08X} in {c.fn(a):08X} -> {t:08X} {rw} {"record" if g < 0 else f"flag {g}"} {w} {how} {ev:08X}')
    n = collections.Counter((how, 'W' if rw == 'W' else 'r', 'flag' if g >= 0 else 'record') for g, _, rw, _, _, how in rows.values())
    who = collections.Counter(w if WHO.match(w).group(1) else 'a player' for _, _, _, w, _, _ in rows.values())
    print(f'{len(rows)} places; functions a number goes through: {len(frames)}, calls inside them: {len(inner)}')
    for k in sorted(n):
        print('  ', *k, n[k])
    print('   whose:', dict(who))
    if '--touched' in sys.argv:
        used = set()
        for p in sys.argv[sys.argv.index('--touched') + 1:]:
            if not p.startswith('--'):
                used |= {int(x, 16) for x in re.findall(r'record row ([0-9A-Fa-f]{8})', Path(p).read_text(errors='replace'))}
        left = [a for a in sorted(rows) if a not in used]
        print(f'{len(left)} of {len(rows)} rows no run has used:')
        for a in left:
            print(f'   {a:08X} {rows[a][3]} {rows[a][5]} evidence {rows[a][4]:08X}{" WRITES" if rows[a][2] == "W" else ""}')
        for a in sorted(used - set(rows)):
            wrong.append(f'{a:08X}: used in a run, not in the table')
    for w in wrong:
        print('WRONG:', w)
    return 1 if wrong else 0


if __name__ == '__main__':
    sys.exit(main())
