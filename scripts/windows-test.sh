#!/bin/zsh
# Builds George for Windows on this Mac and runs its tests in the test machine (VMware).
# Usage: scripts/windows-test.sh [name of a test]
set -e
cd "$(dirname "$0")/../src-tauri"
export PATH="/opt/homebrew/opt/llvm@18/bin:$PATH" XWIN_ACCEPT_LICENSE=1
vm="$HOME/Virtual Machines.localized/George-Test.vmwarevm"
exe=$(cargo xwin test --target aarch64-pc-windows-msvc --lib --no-run --message-format=json 2>/dev/null | python3 -c "
import sys,json
for l in sys.stdin:
    try: m=json.loads(l)
    except ValueError: continue
    if m.get('reason')=='compiler-artifact' and m.get('executable') and m['target']['name']=='george_lib': print(m['executable'])" | tail -1)
[ -n "$exe" ] || { cargo xwin test --target aarch64-pc-windows-msvc --lib --no-run; exit 1; }
scp -q -F "$vm/ssh_config" "$exe" george-test:george-tests.exe
ssh -q -F "$vm/ssh_config" george-test "${GEORGE_TEST_ENV:+set $GEORGE_TEST_ENV&} george-tests.exe $*"
