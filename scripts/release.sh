#!/bin/zsh -l
# Releases George: builds for the Mac and Windows, signs, describes it in update.json, and
# puts it all on GitHub. Everyone who has George gets "Restart to update" within hours.
#
# First raise the version in src-tauri/tauri.conf.json, src-tauri/Cargo.toml and
# package.json (and versionCode and versionName in android/app/build.gradle.kts, with a new
# android/dist/george.apk), write what's new in a file, and commit and push. Then:
#   scripts/release.sh <notes.md> [--no-build]
set -e
cd "$(dirname "$0")/.."
notes=${1:?a file with what is new}
version=$(node -p "require('./src-tauri/tauri.conf.json').version")
phone=$(sed -nE 's/.*versionName = "([^"]+)".*/\1/p' android/app/build.gradle.kts)
[ -f "$HOME/.george-release/update-key.pem" ] || { echo "The release keys aren't in ~/.george-release."; exit 1 }
[ -z "$(git status --porcelain)" ] || { echo "There are changes that aren't committed."; exit 1 }
if [ "$2" != "--no-build" ]; then
  scripts/dmg.sh
  scripts/windows-build.sh
fi
out=$(mktemp -d)
cp installers/George-$version-Mac.dmg installers/George-$version-Mac.tar.gz installers/signer.txt $out/
cp installers/George_${version}_x64-setup.exe $out/George-$version-Windows.exe
cp installers/George_${version}_arm64-setup.exe $out/George-$version-Windows-ARM.exe
# The same again under names that never change, so the website's links
# (releases/latest/download/George-Mac.dmg) always fetch the newest.
cp $out/George-$version-Mac.dmg $out/George-Mac.dmg
cp $out/George-$version-Windows.exe $out/George-Windows.exe
cp $out/George-$version-Windows-ARM.exe $out/George-Windows-ARM.exe
cp android/dist/george.apk $out/George-Android-$phone.apk
# Nobody's home folder in what's handed out.
for file in src-tauri/target/handout/universal-apple-darwin/release/george src-tauri/target/*-pc-windows-msvc/release/george.exe; do
  ! strings "$file" | grep -q "$HOME" || { echo "$file names your home folder."; exit 1 }
done
node scripts/release.mjs $out "$notes"
rm $out/signer.txt
gh release create "v$version" $out/* --title "George $version" --notes-file <(cat "$notes"; echo; cat scripts/release-notes.md | sed "s/VERSION/$version/g; s/PHONE/$phone/g"; echo; echo '<details><summary>SHA-256</summary>'; echo; echo '```'; (cd $out && shasum -a 256 *); echo '```'; echo '</details>') --latest --target main
