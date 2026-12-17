// Describes a release in one signed file, update.json, which every George looks at.
// Usage: node scripts/release.mjs <folder with the files> <notes.txt> [address of the files]
// Needs the key in ~/.george-release/update-key.pem.
import { createHash, createPrivateKey, sign } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

const [folder, notes, address] = process.argv.slice(2);
const { version } = JSON.parse(readFileSync(new URL("../src-tauri/tauri.conf.json", import.meta.url), "utf8"));
const from = address ?? `https://github.com/yoni2528/george/releases/download/v${version}`;
const gradle = readFileSync(new URL("../android/app/build.gradle.kts", import.meta.url), "utf8");
const phone = { name: gradle.match(/versionName = "([^"]+)"/)[1], code: Number(gradle.match(/versionCode = (\d+)/)[1]) };

const files = {};
const add = (kind, name, more = {}) => {
  const path = join(folder, name);
  if (!existsSync(path)) return console.log(`without ${name}`);
  files[kind] = { url: `${from}/${name}`, sha256: createHash("sha256").update(readFileSync(path)).digest("hex"), ...more };
};
const signer = existsSync(join(folder, "signer.txt")) ? readFileSync(join(folder, "signer.txt"), "utf8").trim() : "";
// One app for both kinds of Mac.
add("mac-arm64", `George-${version}-Mac.tar.gz`, { signer });
add("mac-x64", `George-${version}-Mac.tar.gz`, { signer });
add("windows-x64", `George-${version}-Windows.exe`);
add("windows-arm64", `George-${version}-Windows-ARM.exe`);
const apk = `George-Android-${phone.name}.apk`;
const android = existsSync(join(folder, apk)) ? { ...phone, url: `${from}/${apk}` } : null;

const release = JSON.stringify({ version, notes: readFileSync(notes, "utf8").trim(), files, android });
const key = createPrivateKey(readFileSync(join(homedir(), ".george-release/update-key.pem")));
writeFileSync(join(folder, "update.json"), JSON.stringify({ release, signature: sign(null, Buffer.from(release), key).toString("base64") }));
console.log(`George ${version}: ${Object.keys(files).join(", ")}${android ? `, Android ${phone.name}` : ""}`);
