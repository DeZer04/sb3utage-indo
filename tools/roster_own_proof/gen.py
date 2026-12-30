"""Proof of utage_roster_own.inc without the game: the real source against the instructions in main.dol.
  python gen.py <worktree>                 takes the pieces of utage_roster.cpp it needs into pieces.inc (current folder)
  clang++ -std=gnu++20 -O2 -I. -I<worktree>/runtime/src/hle -I<xxhash> proof.cpp -o proof
  ./proof <main.dol> [requests a pair]     exit code 1 when anything differs
1. Without a pair, and for every other number with one, the eleven native functions leave the same memory and result as the
   game's. 2. A general and an extra character, both ways round, and two extra ones: requests from every row of the table, at
   random depths, against a model of who owns what; a save and the end write the general's own record, nothing else changes.
4. The last guard (utage_roster_guard.inc): it lets a character's own progress through and stops everything else, a real fault of
   2026-12-25 put back among it (player 2 leaves, his records come into the place of player 1, who plays the general himself).
3. The number a co-op session compares for the two's records changes with every bit of them.
records.py makes the save of the pair runs and says what a run changed in it."""
import re,sys
W=sys.argv[1]
s=open(W+'/runtime/src/hle/utage_roster.cpp',encoding='utf8').read().replace('\r\n','\n')
def block(start,end='\n}\n'):
    assert start in s,start
    a=s.index(start); b=s.index(end,a)+len(end); return s[a:b]
o=[]
o.append(block('struct Record {\n','constexpr uint32_t kFlagWords'))
o[-1]=o[-1][:o[-1].rindex('constexpr uint32_t kFlagWords')]
o.append(block('constexpr uint32_t kFlagWords','{28, 142, 12}};\n'))
o.append(block('struct StackBytes {\n','\n};\n'))
o.append(block('uint32_t Guest32(uint32_t addr) {'))
o.append(re.search(r'uint8_t Guest8\(.*\n',s)[0]); o.append(re.search(r'uint16_t Guest16\(.*\n',s)[0])
o.append(block('uint32_t Call(CpuContext* ctx, uint32_t fn, std::initializer_list<uint32_t> args) {'))
o.append(block('int PairBase() {'))
o.append(block('constexpr int kPlaysBase','\n'))
o.append(block('struct Stash {\n','\n};\n'))
for f in ('size_t RecordBytes() {','size_t BitCount() {','void ReadPlace(','void WritePlace(','void Pack('): o.append(block(f))
unpack=block('bool Unpack(')
swap='\n'.join(block(f) for f in ('void SwapIn(','void SwapOutAll(','void StashAtSave('))
order=o[2:7]
out='\n'.join([o[3],o[4],o[5],o[6],o[2],o[0],o[1],o[8],o[7],o[9]]+o[10:14]+['typedef std::map<std::string,std::vector<uint8_t>> Entries; Entries g_side; std::string SideKey(int n);\n',o[14],unpack])
open('pieces_swap.inc','w',encoding='utf8').write(swap)
open('pieces.inc','w',encoding='utf8').write(out)
# together.cpp: the side file and the game's save take their places together
o=[block('std::unique_ptr<RosterSide::Entries> g_sidePending;','bool g_sideNewIn = false;'),block('bool g_sideUnread = false;','\n'),block('std::vector<fs::path> SideCopies('),
   block('RosterSide::Found MendSide('),block('void LoadSide(int tries = 5) {'),block('bool SideGood(')]
o+=[block('bool g_sideCopyDue = false;','\n'),block('void KeepSideCopy('),block('bool SideFileWritten('),block('void MirrorSide() {'),block('void WriteSide() {'),
    block('void SideAtSave() {'),block('constexpr uint32_t kSideWaits','\n'),block('void SideNotSaved() {'),block('void SidePendingFrame() {'),block('bool IsSaveFile('),
    block('bool UtageRosterSaveFileReady('),block('void UtageRosterSaveFileDone('),block('int UtageRosterRepairSave(const std::filesystem::path& share) {'),
    block('void UtageRosterMendSave('),block('bool UtageRosterMayReplace(')]
open('pieces_side.inc','w',encoding='utf8').write('\n'.join(o))
# limits.cpp: the save states' look at the file table
s=open(W+'/runtime/src/hle/savestate.cpp',encoding='utf8').read().replace('\r\n','\n')
open('pieces_state.inc','w',encoding='utf8').write(block('bool OtherGameFiles(const State& s) {'))
# and the number of it that a room compares
s=open(W+'/runtime/src/netplay/netplay_compat.cpp',encoding='utf8').read().replace('\r\n','\n')
open('pieces_files.inc','w',encoding='utf8').write(block('uint64_t CompatFileTable() {'))
# bounds.cpp: every address the source names (return addresses, functions, tables)
import glob
names=set()
for f in ['utage_roster.cpp']+[x.replace('\\','/').rsplit('/',1)[1] for x in glob.glob(W+'/runtime/src/hle/utage_roster_*.inc')]:
    names|=set(int(x,16) for x in re.findall(r'\b0x(80[0-8][0-9A-Fa-f]{5})u?\b',open(W+'/runtime/src/hle/'+f,encoding='utf8').read()))
open('places.inc','w').write('constexpr uint32_t kPlaces[] = {'+', '.join('0x%08Xu'%x for x in sorted(names) if x<0x80840000 and x%4==0)+'};\n')
