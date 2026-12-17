#!/bin/zsh -l
# Builds George as a disk image to hand out: installers/George-<version>-arm64.dmg.
#
# Signed and checked by Apple, it opens with a double click on any Mac. That takes a
# membership in the Apple Developer Program, and:
#   GEORGE_DEVELOPER_ID   the "Developer ID Application: …" certificate, by name
#   GEORGE_NOTARY         a profile kept by `xcrun notarytool store-credentials`
# Without them it's still a working image, but macOS blocks it until the user allows it in
# System Settings, Privacy & Security.
set -e
cd "$(dirname "$0")/.."
# What's handed out says nothing of where it was built, your user name included.
export RUSTFLAGS="--remap-path-prefix=$HOME=~"
# Other flags, so a folder of its own: the everyday build isn't thrown away.
export CARGO_TARGET_DIR="$PWD/src-tauri/target/handout"
version=$(node -p "require('./src-tauri/tauri.conf.json').version")
built=$CARGO_TARGET_DIR/release/bundle/macos/George.app
image="installers/George-$version-arm64.dmg"
[ "$1" = "--no-build" ] || pnpm tauri build --bundles app
work=$(mktemp -d)
ditto "$built" "$work/George.app"
ln -s /Applications "$work/Applications"
if [ -n "$GEORGE_DEVELOPER_ID" ]; then
  codesign --force --deep --options runtime --timestamp -s "$GEORGE_DEVELOPER_ID" -i app.george.desktop --entitlements src-tauri/entitlements.plist "$work/George.app"
else
  codesign --force --deep -s - -i app.george.desktop --entitlements src-tauri/entitlements.plist "$work/George.app"
fi
codesign --verify --deep --strict "$work/George.app"
mkdir -p installers
hdiutil create -quiet -ov -volname "George $version" -srcfolder "$work" -format UDZO "$image"
if [ -n "$GEORGE_DEVELOPER_ID" ]; then
  codesign --timestamp -s "$GEORGE_DEVELOPER_ID" "$image"
  xcrun notarytool submit "$image" --keychain-profile "${GEORGE_NOTARY:?set it to a notarytool profile}" --wait
  xcrun stapler staple "$image"
  spctl --assess --type open --context context:primary-signature -v "$image"
else
  echo "Not signed by a known developer: macOS will block it until the user allows it."
fi
echo "Ready: $image"
