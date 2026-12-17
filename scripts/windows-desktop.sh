#!/bin/zsh
# Runs a command on the test machine's desktop, as the user who's signed in there, waits for
# it and shows what it printed. What's started over SSH alone has no screen to work with.
# Usage: scripts/windows-desktop.sh <seconds> '<command>'
vm="$HOME/Virtual Machines.localized/George-Test.vmwarevm"
run="run-$RANDOM$RANDOM"
body="chcp 65001 >nul
cd /d %USERPROFILE%
$2 > $run.txt 2>&1
echo exit %errorlevel% > $run.done"
file=$(mktemp)
print -r -- "$body" | sed $'s/$/\r/' > "$file"
scp -q -F "$vm/ssh_config" "$file" "george-test:$run.cmd"
rm "$file"
ssh -q -F "$vm/ssh_config" george-test "schtasks /create /f /tn $run /sc once /st 00:00 /it /rl limited /tr \"cmd /c start /min cmd /c %USERPROFILE%\\$run.cmd\" >nul 2>&1 & schtasks /run /tn $run >nul & powershell -NoProfile -Command \"for (\$i = 0; \$i -lt $1 * 4 -and -not (Test-Path $run.done); \$i++) { Start-Sleep -Milliseconds 250 }\" & type $run.txt & type $run.done & schtasks /delete /f /tn $run >nul 2>&1 & del $run.* 2>nul"
