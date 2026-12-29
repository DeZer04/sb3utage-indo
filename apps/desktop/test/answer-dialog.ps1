# Answers a Windows dialog the app opened, for test/e2e.mjs (UI Automation finds it, window messages fill it):
#   powershell -NoProfile -File answer-dialog.ps1 -AppPid <the app's main process> -Folder <path>  showDirectoryPicker(),
#                                                                                                 showOpenFilePicker()
#   powershell -NoProfile -File answer-dialog.ps1 -AppPid <the app's main process> -SaveIn <dir>   a download's Save As
# Only a dialog (#32770) of that process is touched, never another program's, and nothing depends on keyboard focus:
# the folder (or <dir>\<the suggested file name>) goes into the name box, then the OK button (control 1) is clicked.
# Prints "picked <path>" / "saved <path>" or an error; exit code 0 on success.
param([Parameter(Mandatory = $true)][int]$AppPid, [string]$Folder = '', [string]$SaveIn = '', [int]$Timeout = 30)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
Add-Type -Namespace W -Name U -MemberDefinition @'
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr SendMessage(IntPtr h, uint m, IntPtr w, string l);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr SendMessage(IntPtr h, uint m, IntPtr w, System.Text.StringBuilder l);
// a control's text in another process (WM_GETTEXT; GetWindowText only reads captions there)
public static string Text(IntPtr h) { var sb = new System.Text.StringBuilder(1024); SendMessage(h, 0x000D, (IntPtr)1024, sb); return sb.ToString(); }
[DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
[DllImport("user32.dll")] public static extern bool IsWindow(IntPtr h);
[DllImport("user32.dll")] static extern int GetDlgCtrlID(IntPtr h);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, System.Text.StringBuilder s, int n);
delegate bool EnumProc(IntPtr h, IntPtr l);
[DllImport("user32.dll")] static extern bool EnumChildWindows(IntPtr p, EnumProc f, IntPtr l);
// a child window (any depth) of the dialog with this control id and window class
public static IntPtr Child(IntPtr dlg, int id, string cls) {
  IntPtr found = IntPtr.Zero;
  EnumChildWindows(dlg, (h, l) => {
    var sb = new System.Text.StringBuilder(64); GetClassName(h, sb, 64);
    if (GetDlgCtrlID(h) == id && sb.ToString() == cls) { found = h; return false; }
    return true;
  }, IntPtr.Zero);
  return found;
}
'@
$A = [System.Windows.Automation.AutomationElement]
$T = [System.Windows.Automation.TreeScope]
$isApp = New-Object System.Windows.Automation.PropertyCondition($A::ProcessIdProperty, $AppPid)
$isDlg = New-Object System.Windows.Automation.PropertyCondition($A::ClassNameProperty, '#32770')
$deadline = (Get-Date).AddSeconds($Timeout)
$dlg = $null
while (-not $dlg -and (Get-Date) -lt $deadline) {
  # the dialog is a child of the app's window (search only the app's top-level windows: the whole desktop is slow)
  foreach ($w in $A::RootElement.FindAll($T::Children, $isApp)) {
    if ($w.Current.ClassName -eq '#32770') { $dlg = $w; break }
    $d = $w.FindFirst($T::Children, $isDlg)
    if ($d) { $dlg = $d; break }
  }
  if (-not $dlg) { Start-Sleep -Milliseconds 300 }
}
if (-not $dlg) { Write-Output 'no dialog'; exit 1 }
Start-Sleep -Milliseconds 600
$hDlg = [IntPtr]$dlg.Current.NativeWindowHandle
$box = [W.U]::Child($hDlg, 1152, 'Edit')                       # the folder picker's "Folder:" box
if ($box -eq [IntPtr]::Zero) { $box = [W.U]::Child($hDlg, 1148, 'Edit') }   # Open: "File name:"
if ($box -eq [IntPtr]::Zero) { $box = [W.U]::Child($hDlg, 1001, 'Edit') }   # Save As: "File name:"
$ok = [W.U]::Child($hDlg, 1, 'Button')
if ($box -eq [IntPtr]::Zero -or $ok -eq [IntPtr]::Zero) { Write-Output 'no name box or OK button'; exit 1 }
$WM_SETTEXT = 0x000C; $BM_CLICK = 0x00F5
if ($SaveIn) { $target = Join-Path $SaveIn (Split-Path -Leaf ([W.U]::Text($box))); $verb = 'saved' } else { $target = $Folder; $verb = 'picked' }
[void][W.U]::SendMessage($box, $WM_SETTEXT, [IntPtr]::Zero, $target)
[void][W.U]::PostMessage($ok, $BM_CLICK, [IntPtr]::Zero, [IntPtr]::Zero)
# a folder typed as a path may only navigate into it: then OK again picks the folder now shown. On a busy computer the
# dialog can also miss the first text: then the path is typed again. A dialog that stays open is said, not called picked.
for ($i = 0; $i -lt 10; $i++) {
  for ($k = 0; $k -lt 8 -and [W.U]::IsWindow($ok); $k++) { Start-Sleep -Milliseconds 200 }
  if (-not [W.U]::IsWindow($ok)) { break }
  if ($SaveIn) { continue }
  [void][W.U]::SendMessage($box, $WM_SETTEXT, [IntPtr]::Zero, $(if ($i % 2) { $target } else { '' }))
  [void][W.U]::PostMessage($ok, $BM_CLICK, [IntPtr]::Zero, [IntPtr]::Zero)
}
if ([W.U]::IsWindow($ok)) { Write-Output "still open: $target"; exit 1 }
Write-Output "$verb $target"
exit 0
