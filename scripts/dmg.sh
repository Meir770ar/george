#!/bin/zsh -l
# Builds George for the Mac to hand out, one app for both Apple silicon and Intel: installers/George-<version>-Mac.dmg to install
# from, and George-<version>-Mac.tar.gz for those who have it to update from.
#
# It's signed with a certificate of its own, kept in ~/.george-release, that costs nothing.
# macOS doesn't know it, so the first time the user has to allow George in System Settings,
# Privacy & Security. But it's the same one every time, so what they allowed him stays
# allowed after an update. Without the certificate the build is for trying out only.
set -e
cd "$(dirname "$0")/.."
# What's handed out says nothing of where it was built, your user name included.
export RUSTFLAGS="--remap-path-prefix=$HOME=~"
# Other flags, so a folder of its own: the everyday build isn't thrown away.
export CARGO_TARGET_DIR="$PWD/src-tauri/target/handout"
version=$(node -p "require('./src-tauri/tauri.conf.json').version")
built=$CARGO_TARGET_DIR/universal-apple-darwin/release/bundle/macos/George.app
image="installers/George-$version-Mac.dmg"
# Intel Macs need this, once: rustup target add x86_64-apple-darwin
keys="$HOME/.george-release"
[ "$1" = "--no-build" ] || pnpm tauri build --target universal-apple-darwin --bundles app
# Both kinds of Mac, or it isn't handed out.
[ "$(lipo -archs "$built/Contents/MacOS/george")" = "x86_64 arm64" ] || { echo "The app isn't for both kinds of Mac."; exit 1 }
work=$(mktemp -d)
ditto "$built" "$work/George.app"
# Copies made on the way aren't George to the Mac: only the one in Applications is.
unlist() { for copy in "$built" "$work/George.app"; do /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u "$copy" 2>/dev/null || true; done }
sign=(codesign --force --deep -i app.george.desktop --entitlements src-tauri/entitlements.plist)
if [ -f "$keys/george.keychain-db" ]; then
  keychain="$keys/george.keychain-db"
  security unlock-keychain -p "$(cat "$keys/password")" "$keychain"
  who=$(security find-identity -p codesigning "$keychain" | grep -oE '[0-9A-F]{40}' | head -1)
  # codesign finds a certificate only in the keychains being searched: this one is, for now.
  searched=(${(f)"$(security list-keychains -d user | sed -E 's/^ *"(.*)"$/\1/')"})
  trap 'security list-keychains -d user -s $searched' EXIT
  security list-keychains -d user -s $searched "$keychain"
  $sign -s "$who" "$work/George.app"
else
  $sign -s - "$work/George.app"
  echo "No certificate in $keys: permissions won't outlast an update of this one."
fi
codesign --verify --deep --strict "$work/George.app"
mkdir -p installers
codesign -d -r- "$work/George.app" 2>/dev/null | sed -n 's/^designated => //p' > installers/signer.txt
tar -czf "installers/George-$version-Mac.tar.gz" -C "$work" George.app
ln -s /Applications "$work/Applications"
hdiutil create -quiet -ov -volname "George $version" -srcfolder "$work" -format UDZO "$image"
echo "Ready: $image"
unlist
