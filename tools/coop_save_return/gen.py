"""gen.py <worktree>: what netplay_start.cpp calls in utage_roster.cpp, for coop_save_return.cpp (pieces.inc in the current folder)."""
import sys
s=open(sys.argv[1]+'/runtime/src/hle/utage_roster.cpp',encoding='utf8').read().replace('\r\n','\n')
def block(start,end='\n}\n'):
    a=s.index('\n'+start)+1; return s[a:s.index(end,a)+len(end)]
open('pieces.inc','w',encoding='utf8').write('namespace UtageRoster {\n'+block('RosterSide::Found MendSide(')+'}\n'+block('int UtageRosterRepairSave(const std::filesystem::path& share) {')
    +block('void UtageRosterMendSave(')+block('bool UtageRosterMayReplace('))
