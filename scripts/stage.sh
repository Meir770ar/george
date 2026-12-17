#!/bin/zsh -l
# Builds George and leaves it waiting. The running app then shows "Restart to update",
# which swaps the new build in and reopens with every chat as it was.
set -e
cd "$(dirname "$0")/.."
built=src-tauri/target/release/bundle/macos/George.app
update="$HOME/Library/Application Support/George/update"
[ "$1" = "--no-build" ] || pnpm tauri build --bundles app
# The same signature every build: macOS ties permissions such as Accessibility and the
# microphone to it, and without one each build looks like a new app and has to be allowed
# again. Set GEORGE_SIGN to the name of a code signing certificate in your keychain. The
# README says how to make one.
if [ -n "$GEORGE_SIGN" ]; then
  codesign --force --deep -s "$GEORGE_SIGN" -i app.george.desktop --entitlements src-tauri/entitlements.plist "$built"
else
  codesign --force --deep -s - -i app.george.desktop --entitlements src-tauri/entitlements.plist "$built"
  echo "GEORGE_SIGN isn't set: macOS will ask for George's permissions again after this update."
fi
mkdir -p "$update"
rm -rf "$update/.incoming.app" "$update/George.app" "$update/update.json"
ditto "$built" "$update/.incoming.app"
mv "$update/.incoming.app" "$update/George.app"
# Copies made on the way aren't George to the Mac: only the one in Applications is.
for copy in "$built" "$update/George.app"; do /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u "$copy" 2>/dev/null || true; done
echo "Ready: George will offer the restart."
