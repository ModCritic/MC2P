---
name: setup
description: Install or update the (MC)²P Fabric mod for Minecraft 26.4 in the player's mods folder, so the mc2p tools have a game to talk to. Use when the user asks to set up, install or update (MC)²P or the Minecraft mod, or when mc2p_status can't reach the game because the mod isn't installed.
---

# Set up (MC)²P

The plugin already brings the MCP server (the mc2p tools). This sets up the other half: the mod, a jar that goes in the
mods folder of a Minecraft 26.4 instance with Fabric. Do the steps in order and stop at any "ask".

The installer is `mcp/setup.mjs` in this plugin: two folders up from this skill's base directory, then `mcp/`. Run it
with `node`. It installs only the release jar named in `mcp/release.json`, after checking its SHA-256 and size.

1. **What's needed.** Tell the user: Minecraft 26.4 with Fabric Loader 0.20.1 or newer and Fabric API 0.169.3+26.4 in
   the same mods folder (Prism Launcher, MultiMC and the Fabric installer for the official launcher all set up Fabric),
   and Node.js, which the MCP server already uses. Ask whether Fabric is set up; if not, point them to
   https://fabricmc.net/use/ and Fabric API's page, and wait.
2. **What gets downloaded.** Run `node <installer> info` and show the user the jar's name, size, SHA-256 and URL (a
   GitHub Release of ModCritic/MC2P). Ask before downloading anything.
3. **Where it goes.** Ask for the instance's mods folder. Don't guess; common places:
   - Official launcher: `~/.minecraft/mods` (Linux), `%APPDATA%\.minecraft\mods` (Windows),
     `~/Library/Application Support/minecraft/mods` (macOS).
   - Prism Launcher: `<Prism data folder>/instances/<instance>/minecraft/mods`; Flatpak Prism keeps its data in
     `~/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher`.
   - MultiMC: `<MultiMC folder>/instances/<instance>/.minecraft/mods`.
4. **Install.** `node <installer> install "<mods folder>"`. If it says an older `mc2p-*.jar` is in the way, show the user
   and ask before running it again with `--replace`. If the download answers 404 (the repository is private), the user
   downloads the jar with `gh release download` as the installer says, and you run install with `--jar <that file>`.
5. **First run.** The user starts the instance. In the title screen, the (MC)²P button right of Quit Game sets the
   mannequin's name, skin and chat color (`/mc2p config` in a world). Then `mc2p_status` should find the game, and
   `mc2p_spawn` brings the mannequin in. If the world is singleplayer, Options > Controls > "Pause on lost focus" off
   keeps it running while the game window is in the background.
