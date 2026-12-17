#!/usr/bin/env node
// Installs the (MC)²P mod jar into a Minecraft mods folder: the release named in release.json, checked against its
// SHA-256 and size before it goes anywhere. Zero dependencies, like server.mjs. Nothing runs on its own: the plugin's
// setup skill (or you) calls it.
//
//   node mcp/setup.mjs info                                   what it would download, and from where
//   node mcp/setup.mjs install <mods folder> [--jar <file>] [--replace]
//
// install downloads the jar from release.json's url (or takes --jar, a copy you downloaded yourself, for example with
// `gh release download` while the repository is private), checks it, and copies it into the mods folder as
// mc2p-<version>.jar. If an older mc2p jar is already there it stops and lists it, unless --replace says to remove it.
// Exit codes: 0 done, 1 bad use or a failed check, 2 download failed, 3 an older mc2p jar is in the way.
import { createHash } from "node:crypto";
import { existsSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const REL = JSON.parse(readFileSync(join(HERE, "release.json"), "utf8"));

function fail(code, msg) {
  console.error(msg);
  process.exit(code);
}

function sha256(buf) {
  return createHash("sha256").update(buf).digest("hex");
}

// The bytes are the release's only if both the size and the SHA-256 match what release.json pins.
function check(buf, from) {
  if (buf.length !== REL.size) {
    fail(1, `${from} is ${buf.length} bytes, but the release jar is ${REL.size}: not installing it`);
  }
  const got = sha256(buf);
  if (got !== REL.sha256) {
    fail(1, `${from} has SHA-256 ${got}, but the release jar's is ${REL.sha256}: not installing it`);
  }
}

async function download() {
  const url = new URL(REL.url);
  if (url.protocol !== "https:" || url.hostname !== "github.com") {
    fail(1, `release.json's url must be an https://github.com/ address, not ${REL.url}`);
  }
  let res;
  try {
    res = await fetch(url, { redirect: "follow", headers: { "User-Agent": "(MC)2P-setup/" + REL.version } });
  } catch (e) {
    fail(2, `couldn't reach ${REL.url}: ${e.message}`);
  }
  if (!res.ok) {
    fail(2, `${REL.url} answered ${res.status}. While the repository is private, download the jar with\n` +
      `  gh release download ${REL.tag} -R ${REL.repo} -p ${REL.jar}\nand run install again with --jar <that file>.`);
  }
  return Buffer.from(await res.arrayBuffer());
}

const [cmd, ...rest] = process.argv.slice(2);
if (cmd === "info") {
  console.log(JSON.stringify({ ...REL, installsAs: `mc2p-${REL.version}.jar` }, null, 2));
  process.exit(0);
}
if (cmd !== "install" || !rest.length || rest[0].startsWith("--")) {
  fail(1, "usage: node mcp/setup.mjs info | install <mods folder> [--jar <file>] [--replace]");
}
const mods = resolve(rest[0]);
const jarAt = rest.indexOf("--jar");
const local = jarAt >= 0 ? rest[jarAt + 1] : null;
const replace = rest.includes("--replace");
if (!existsSync(mods) || !statSync(mods).isDirectory()) {
  fail(1, `${mods} isn't a folder. Point it at your instance's mods folder (create it if the instance has none yet).`);
}
const older = readdirSync(mods).filter((f) => /^mc2p-.*\.jar$/i.test(f) && f !== `mc2p-${REL.version}.jar`);
if (older.length && !replace) {
  fail(3, `already in ${mods}: ${older.join(", ")}. Run again with --replace to remove ${older.length > 1 ? "them" : "it"}.`);
}
const buf = local ? readFileSync(local) : await download();
check(buf, local ?? REL.url);
// Written beside the target under a name the game won't load (not .jar), then renamed, so a half-written jar never
// sits in the mods folder.
const part = join(mods, `.mc2p-${REL.version}.jar.part`);
writeFileSync(part, buf);
renameSync(part, join(mods, `mc2p-${REL.version}.jar`));
for (const f of replace ? older : []) {
  rmSync(join(mods, f));
}
console.log(`installed mc2p-${REL.version}.jar in ${mods} (SHA-256 ${REL.sha256})` +
  (replace && older.length ? `; removed ${older.join(", ")}` : ""));
