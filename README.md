<p align="center"><img src="docs/logo/mc2p-logo.svg" width="160" alt="(MC)²P logo"></p>

# (MC)²P: Minecraft Model Context Protocol

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

A client-side Fabric mod plus an MCP server that lets an AI agent play Minecraft through a
**Mannequin** entity, seeing only what the mannequin's eyes see and moving it the way a player
moves with WASD, space and the mouse. The server speaks plain MCP over stdio, so any MCP client can
drive it; it was built and tested with Claude Code, and a few extras (push events, helper subagents)
use Claude Code features. You choose what the mannequin is called (Claude, ChatGPT, Gemini, Grok, or
your own name) and which skin it wears.

Everything that touches the world is a vanilla command the local player sends (`/summon`,
`/data modify`, `/rotate`, `/kill`). The server needs no mod, so this works anywhere your player
is OP (permission level 2), including a Realm.

## How it fits together

```
MCP client ──stdio MCP──> mcp/server.mjs ──HTTP 127.0.0.1:47811──> mc2p mod (in Minecraft)
                                                                     │  vanilla commands as the player
                                                                     ▼
                                                               server (Realm / singleplayer)
```

- **Body.** The mod summons a Mannequin with a UUID it picks (entity tags aren't sent to clients,
  so the UUID is how the client finds its mannequin).
- **Movement.** A non-immovable Mannequin gets normal server physics. Each tick the mod writes
  the horizontal velocity a player would have after its input acceleration
  (`/data modify entity <uuid> Motion[0]` and `Motion[2]`) and the server does collision,
  step-up, gravity, falling and water. Jumping writes `Motion[1] 0.42` while on the ground.
  Turning eases toward the target at up to 360°/s with `/rotate`.
- **Eyes.** At the start of a frame the mod swaps the camera to the mannequin, renders the level
  the way vanilla's panorama screenshot does, reads back color *and* depth, and swaps back before
  the normal frame draws, so the player never sees the swap. No HUD and no first-person hand.
  Each depth pixel is turned back into the world point it shows, so the mod knows exactly which
  block every pixel lands on.
- **Bridge.** JSON over HTTP on 127.0.0.1 only. It needs a random per-launch token from
  `~/.mc2p/bridge.json` (mode 600) and refuses any request with an `Origin` header, so a web page
  can't drive your mannequin.

## Install

Needs Minecraft **26.4** (or a 26.4.x update) with Fabric Loader **0.20.1+** and Fabric API **0.169.3+26.4**, and Node.js for the MCP
server.

**With Claude Code**, the plugin brings the MCP server and a setup skill:

```
/plugin install mc2p --marketplace ModCritic/MC2P
```

Then ask Claude to set up (MC)²P: it checks what you have, shows what it would download and asks, asks for your
instance's mods folder, and installs the release jar there after checking its SHA-256.

**By hand:**

1. The mod: `node mcp/setup.mjs install <your instance's mods folder>` downloads the release jar from GitHub and checks
   its SHA-256 and size against `mcp/release.json` before copying it in. Or build it: `JAVA_HOME=<a JDK 25> ./gradlew
   build` gives `build/libs/mc2p-0.1.1+26.4.jar`, byte for byte the release jar (the Mojang launcher's own runtime at
   `~/.minecraft/runtime/java-runtime-epsilon/linux/java-runtime-epsilon` is a full JDK 25).
2. In Prism Launcher (or any launcher with Fabric): a 26.4 instance with Fabric Loader, and Fabric API and the mod in
   its `mods` folder.
3. MCP: register `node /path/to/MC2P/mcp/server.mjs` (the path to this folder) as a stdio MCP server in your client.
   For Claude Code without the plugin: `claude mcp add mc2p -- node "/path/to/MC2P/mcp/server.mjs"`.
4. In Minecraft, the (MC)²P button right of Quit Game on the title screen (or `/mc2p config` in a world) sets the
   agent's name and skin. See Settings.

**Updating:** with the plugin, run `claude plugin marketplace update mc2p` and `claude plugin update mc2p@mc2p` in a
terminal, start Claude Code again, and ask it to set up (MC)²P. By hand, update your copy of this repository and run
`node mcp/setup.mjs install <mods folder> --replace`, which swaps the old jar for the new one.

## Settings

- **Name**: Claude, ChatGPT, Gemini, Grok, or your own (up to 16 letters, digits, spaces, `_`, `.`, `-`).
  It's the mannequin's name tag, the name in its chat lines, death messages and advancements, and the
  name you address it by in chat (`gemini, build a wall`). The MCP server tells the agent what it's
  called. Helpers keep their own names: `subagent_<model>_<n>` under Claude Code, `subagent_<n>` for any
  other harness that starts them (with `MC2P_AGENT`).
- **Skin**: the mannequin's default look, a player's skin by username, or one of the game's built-in
  skins (Steve, Alex, Ari, Efe, Kai, Makena, Noor, Sunny, Zuri) with wide or slim arms. A username is
  looked up online by the game itself, the way a player head's skin is. With Default, a skin the agent
  asks for in `mc2p_spawn` applies.
- **Chat color**: the color of its `[name]` tag in chat. By default each name has its own (Claude
  `#D97757`, ChatGPT `#74AA9C`, Gemini `#3388FF`, Grok `#121212`, any other name aqua); Custom takes
  any `#RRGGBB`. **Name tag** draws the name above its head in white, as a player's is, or in the chat
  color; death messages and advancement lines show the name the same way.
- Above the preview, the tag shows as chat will show it. The preview shows the mannequin with that
  skin; drag it to turn it. A change applies to the mannequin in your world at once. The settings live
  in `~/.mc2p/config.json`.

## Tools

| Tool | What it does |
|---|---|
| `mc2p_status` | In a world? OP? Paused? Mannequin position, facing, health; your coordinates, distance and direction from it. |
| `mc2p_spawn` | Summon a mannequin where a player would spawn: the world spawn, or its bed or respawn anchor (optional `skin`: a username). |
| `mc2p_act` | Run an action chain, then look. |
| `mc2p_look` | Picture from its eyes (default 1280 wide, JPEG) plus what's in it (see Perception). |
| `mc2p_inspect` | What one pixel of the last picture is: block and full blockstate, or mob. |
| `mc2p_wait` | Stand and pay attention for up to 60 s; returns at the first sound or change. |
| `mc2p_watcher` | Turn the 2-second change watcher on or off (on by default). |
| `mc2p_inventory` | List the inventory, or select, move, drop, swap hands, and take from or put into an opened container. |
| `mc2p_craft` | Craft an item by name from the inventory; bigger than 2x2 needs a crafting table in reach. |
| `mc2p_advancements` | The agent's advancements: what it has earned, and every open one with its description and, for multi-part ones, what's left. |
| `mc2p_say` | Say something in chat under its name tag (`[Claude] …`), to everyone or one player. |
| `mc2p_command` | Creative only: run a list of building and world commands as the mannequin (see Creative tools). |
| `mc2p_command_block` | Creative only: place a command block that already holds a command. |
| `mc2p_built` | What the agent remembers placing within 20 blocks, one grid per height. |
| `mc2p_watch` | Show the mannequin's view on your own screen, or switch back. |
| `mc2p_despawn` | `/kill` the mannequin. |
| `mc2p_wiki` | Read a Minecraft Wiki page as plain text: by name (`blast_furnace`, `Sculk Sensor`) or `look` for whatever is under the crosshair, up to 64 blocks away. First the infobox, opening and section list, then one section at a time. Contacts minecraft.wiki (see Things to know). |

Every result also lists what was heard or seen since the previous call.

You can type these in the game's chat yourself:

| Command | What it does |
|---|---|
| `/mc2p tp` | Teleport the mannequin to you with its items, from any distance or dimension. Only you can: the agent has no tool for it. |
| `/mc2p spawn [skin]` | Summon a new mannequin. |
| `/mc2p watch` | Show the mannequin's view on your screen, or switch back. |
| `/mc2p act <chain>` | Run an action chain. |
| `/mc2p status` | Print the status. |
| `/mc2p despawn` | `/kill` the mannequin. |
| `/mc2p config` | Open the settings. |

### Action chains

`,` runs steps in order; `+` runs actions at the same time (the step ends when all are done).

```
[forwardWalk] 3.5, [rightStrafe] 2
[forwardRun] 6 + [jump]
[turnLeft] 90, [lookDown] 30, [wait] 1
[forwardWalk] 2s
```

| Kind | Actions | Number means |
|---|---|---|
| Move | `forwardWalk` `forwardRun` `sprintJump` `forwardSneak` `backWalk` `backSneak` `leftStrafe` `rightStrafe` `leftSneak` `rightSneak` | blocks (`2s` = seconds, `40t` = ticks) |
| Look | `turnLeft` `turnRight` `lookUp` `lookDown` | degrees (default 90) |
| Other | `jump`, `sneak`, `wait` | jumps / seconds / seconds |
| Sneak toggle | `sneakOn`, `sneakOff` | none; stays on through later chains, as a player's sneak toggle does |
| Exact jumps | `jumpTo x y z`, `stepTo x z`, `neo` (`neo left`, `neo right`) | the block to land on |
| Flight | `fly`, `up`, `down`, `land`, `stopFlying` (while you're in creative), `glide` (with an elytra) | `up` and `down`: blocks |
| Hands | `attack n`, `mine`, `use`, `aimAt f r u`, `aimAtBlock x y z`, `pillar`, `slot`, `drop`, `dropAll`, `swapHands` | `attack 3` swings up to 3 times; `mine 2s` and `use 0.6s` hold for a time; `slot` 1-9; `drop` a count |

The hands follow a player's rules: 4.5 blocks of reach (3 for mobs), vanilla's mining time for the
held tool, a swing cooldown, no drops without the right tool, and vanilla's tool wear (a sword
loses 2 per block and 1 per hit, a pickaxe the other way round; Unbreaking applies). `aimAt` at a
block smaller than its cell, like a button, lever or carpet, aims at the block itself. When a
block's middle is hidden (the ground just ahead, usually), `aimAt` tries the middle of each face
turned toward the mannequin before it reports it can't see the block.

`[attack] n` swings up to n times, each at full charge (0.6 s apart with a sword). It hits what's
under the crosshair; with nothing there, aim assist takes a foe within reach (3 blocks) that has
some part inside the camera's view and not behind a block, and keeps turning toward a visible
point of it between swings, at a mouse-flick speed. A foe pressed right up against the mannequin's
body counts even out of view, since a player would feel the hits and look. A foe is a hostile mob, or a player other
than you who has hit this mannequin since it spawned. The agent still has to walk up and face it
first. It sticks with its target until that one dies, another foe steps in front of it, or it
backs off (out of reach for over 1.5 s, as a skeleton does); a knocked-back zombie walks back in
well before that. A target the crosshair can't get onto within 15 ticks is dropped. It ends after
n swings, or when nothing can be hit for 1.5 s, but not while a run in the same step
(`[forwardRun] 6 + [attack] 3`) is still going. Mobs carry short names that stay with them
("zombie 2") in looks, hit logs and damage events. Anything else, players and passive mobs included, is hit only when it's under
the crosshair. Run it together with a step back (`[back] 2 + [attack] 3`) and the mob has to walk
into each swing; the help also tells the agent to back 10 blocks or more away when several mobs are
coming, so they arrive one at a time.

Two ways out of a chain that's going badly, both set by the agent ahead of time: `mc2p_act`'s
`stopBelow` cuts the chain off and returns at once when health drops under it, and an
`[ifHealthBelow 8]` step splits a chain into the main steps and a reaction that runs, without
waiting for the agent's next call, if health drops under 8 while the main steps run
(`[attack] 6, [ifHealthBelow 8] [turnRight] 180, [sprintJump] 12`). The floor isn't checked while
the reaction runs.

Placing a block says where it went ("placed dirt at f1 r0 u1") and, when it can't, what's in the way:
the mannequin itself (the crosshair on the side of a block next to it puts the new block in its own
space) or the mob standing there.

Swings follow vanilla's Player.attack: a full-charge swing while sprinting is a sprint hit (the
`/damage` command's own knockback plus vanilla's extra 0.5 in the facing, set as the mob's motion;
a player target only gets the base knockback, since no command can set a player's motion), and a
critical hit needs the mannequin falling and not sprinting.

`[attack]` can be given targets: `[attack] 3 creeper 1`, `[attack] 2 cow` (any cow),
`[attack] 4 creeper or skeleton 2`, `[attack] 1 player Steve`. With targets any mob counts and gets
the aim assist; without, hostile mobs and players who hit the mannequin first do.

Plan tools carry out one movement, building or breaking plan with the same inputs, one at a time at
their normal speed (`Plans.java`): `[upStairs] n`, `[tunnel] n`, `[bridge] n`, and `[breakFloor]`,
`[buildFloor]`, `[buildWall]`, `[breakWall]` with a size and a corner (`[breakFloor] 8x9 f4 r-4`). The
planner only picks the next block and where to stand; each step is a turn, a measured walk, an aim
at a block or at a face, a mine with the held tool's time, or a place (a jump-place for a wall's third
row). They stop with the reason at lava, water, a drop, something in the way, or no blocks left.

`[scan]` turns the mannequin once all the way round at the same capped speed and lists every mob a look would have shown at some facing on the way (Vision.visibleMobsFacing: the aim assist's field-of-view test plus the looks' line-of-sight check).

`[jumpTo] x y z` lands on top of a block, `[stepTo] x z` sneaks to the middle of the block next to it, and `[neo]`
jumps around the side of a pillar onto the block behind it. The jump is worked out before it's made (`Parkour.java`): the
blocks around are copied, and keys a player could press (where to stand, the facing, walk or sprint, when to jump, turn and
let go) are tried with the vanilla player's movement until one lands well. It's then played one tick at a time, each with
the position and the motion in one `/data merge`, so a late or doubled packet on a slow connection doesn't add up. When
nothing lands, the mannequin stays where it is and says so. The limits are a player's: a gap of 4 blocks on the level, 3
with one up, and a neo around a pillar 1 or 2 thick.

`[sneakOn]` holds sneak through every later chain until `[sneakOff]`, so the mannequin stops at edges instead of walking
off, and says it did. `[pillar]` also works standing on farmland, a path or soul sand; from anything lower, like a slab, a
jump can't clear the new block, and it says to mine the low one first. `[upStairs]` goes by real heights, so slabs, paths
and snow layers count as steps.

In water, `[jump] n` holds the key n seconds, so the mannequin rises and floats. Pushing into the edge at the same time
(`[forwardWalk] 2 + [jump] 3`) climbs out, as it does for a player.

A held tool that breaks stops the chain, as a player would stop.

Turning normally goes by an amount (`[turnLeft] 90`). `[face north]` (or `[face] <yaw>`) and
`[pitch] <degrees>` turn to a known facing instead, at the same capped speed: after `[attack]`'s aim
has turned the mannequin toward a mob, `[face west], [pitch] 30` brings it back to the gap it opened.

A kill counts as the agent's only when its swing or arrow dealt the last hit (`Body.creditKills`); the
`[attack]` log says "died" for those, "died (something else dealt the last hit)" otherwise, and
"blew up (it didn't die)" for a creeper that exploded. After a bow shot the agent is told whether the
arrow hit, where it stuck if that spot is in view, or that it landed out of view.

`[use]` opens doors, flips
levers, presses buttons, opens containers, places the held block, eats and drinks (milk, honey,
potions, stews, leaving the bucket, bottle or bowl), pours and fills buckets, milks cows and goats,
lights fires and TNT, uses bone meal on crops and saplings, throws snowballs, eggs and ender pearls,
and shoots a bow. `[use] 0.6s` holds right click that long: a bow's draw sets its power, and letting
go of food early cancels it. While right click is held the mannequin walks at the item's use speed
(20% for most), as you do. Its arrows stuck in blocks come back like dropped items. Kills by the
mannequin give no XP or player-only drops: vanilla only credits a player.

A move lets go of the key early by the predicted glide, like a player easing off W, then waits
for the mannequin to stop and reports the distance actually traveled. It stops early and says
"blocked" when it makes no progress, for example against a wall or a full-block step that needs
a jump. Latency is learned from each clean stop (`latencyTicks` in the status).

## Perception

The agent gets what a player at the mannequin's eyes could perceive, and nothing behind walls.

- **Look.** The picture, plus text: the nearest 40 visible blocks with offsets and blockstates,
  then per block type a count, the nearest one, and the region it spans, out to 100 blocks; then
  mobs a line from the eyes can reach, marked "in darkness" where they'd be hard to make out; dropped
  items in view within 32 blocks; and, standing in flowing water or lava, which way the current pushes. A drop
  of more than 3 blocks within 6 ahead gets its own line, `drops ahead: f2-f5 r0 (23 down)`, going only by what
  the picture shows.
  Offsets are from the block the feet are in: `f` forward, `r` right, `u` up, so `f3 r-2` is "walk 3,
  strafe left 2", `u0` is the level you'd walk into and `u-1` the ground. `[aimAt]` uses the same
  numbers, measured from the last look, so several aims in one chain each hit what that look listed.
  Typically 400-600 tokens of text.
- **Watcher.** Every 2 seconds (paused while the mannequin moves), a check frame is compared with the
  last view the agent was given. Over 0.5% changed, or a mob entering or leaving view, becomes an
  event with a 640x360 edge-and-depth picture: near white, far dark, sky black, block edges black.
  Comparing edges and depth ignores animated water and lava, clouds, and daylight.
- **Hearing.** Sounds that have subtitles, heard from the mannequin's position, as the subtitle
  plus one of 8 directions and a distance band: `heard Zombie groans (behind-left, near)`. A
  hostile mob's groan or hurt sound wakes the agent only when that mob isn't in view; fuses,
  explosions and shots always do. The server only sends sounds to players within their range (16 blocks at
  normal volume) of the source, so when the mannequin is away from you, `SoundSim` works out the mob
  sounds near it from what your client already knows about those mobs, with vanilla's own timing:
  ambient groans (Mob.baseTick's 1-in-1000 rising chance), footsteps (one per 1.67 blocks walked), hurt
  and death sounds (from the damage events every tracked mob sends), creeper fuses and skeleton shots.
  It only covers sources within range of the mannequin and out of range of you, so nothing arrives twice.
- **Body.** Damage arrives as an event with its amount and cause, and so does leaving or coming back
  into your client's range (the mannequin only exists while your client has it loaded). A damage
  event says which way the hit came from (`took 1.4 damage (mob_attack, zombie) from behind-left`),
  as the hurt camera tilt shows a player, and names a player who hit it with a count: `(player_attack,
  player Steve, 2nd hit from this player)`. Your own hits read `your user` and aren't counted. When
  it dies, everyone sees the death message a player would get ("Claude was slain by Zombie", "Gemini
  fell from a high place"), the tools that need it say so, and `mc2p_spawn` makes a new one without
  "left"/"joined" lines, as a player respawns. Its items drop where it died and, like any dropped
  item, despawn after 5 minutes.
- **Spawning.** The mannequin spawns where a player would: at the world spawn, spread within the
  `respawn_radius` gamerule, until it uses a bed in the Overworld or a charged respawn anchor in the
  Nether. From then on it comes back beside that block, standing where the game stands a player up
  (an anchor spends a charge), or at the world spawn with a note if the block is gone or empty. A
  bed used outside the Overworld, or an anchor outside the Nether, explodes as it would for a
  player: same size, fire, decayed drops, and "Claude was killed by [Intentional Game Design]".
  Helper subagents spawn beside the lead's mannequin and end when killed.
  When you're in creative and that place is too far from you for the server to run it, it appears within 20 blocks of
  you instead.
- **The same body next time.** Which mannequin belongs to which world, and where it last stood, is kept in `~/.mc2p`
  (`bound.json`, `seen.json`), so a new session gets it back once you're near it. A Realm is known by its id, since its
  address changes. In a world with no entry, it takes the nearest mannequin this PC has played before.
- **Players.** The MCP server's instructions encourage the agent to hit back at a player other than you who hits
  it, and to fight until they die once they've hit it twice. You hitting it isn't an attack to
  answer. Nothing blocks it from attacking any player, you included, if it decides to; its commands
  still can't kill or clear a player. Not tested with a second real player yet.
- **Delivery.** By default events ride along on the next tool result (`mc2p_wait` waits for
  one). With `MC2P_PUSH=1` the MCP server also pushes them through Claude Code's channels
  preview, but only the urgent ones wake the agent: your instructions, chat, damage, range changes,
  hostile sounds (the same one at most once per 10 s), explosions, and a hostile mob or player
  coming into view. Footsteps, ambient sounds and quiet view changes ride along with the next push
  or tool result. In a test minute with rain, chickens and a zombie, 144 events woke Claude 3
  times. That needs Claude Code started with `--dangerously-load-development-channels server:mc2p`.
  Other clients get the same events with each tool result.
- **Mobs** notice the mannequin as they would a player, using vanilla's own rules for picking a
  player: the mob must not be chasing anything already, must have the mannequin in line of sight
  and within its follow range (35 blocks for a zombie, 16 for most others, each mob with its own
  ±11.5% roll), and the mannequin must be nearer than any player the mob could pick instead.
  Crouching cuts the range to 80%, invisibility by armor cover, and a worn head of that mob's kind
  halves it. Each check passes a 1-in-5 roll every other tick, so a mob takes 0.5 s on average to
  notice, sometimes several seconds. A mob that loses track of the mannequin can notice it again.
  When one does, it gets a zero-damage drowning hit "by" the mannequin, so it comes after the mannequin.
  Not while your player is in creative, not in peaceful, and not neutral mobs or spiders in
  daylight. Zombies' rare leader bonus to range is left out: it depends on local difficulty, which
  the client can't work out. The agent isn't told about the hurt sound that hit makes. A zombie hits
  the mannequin at a player's rate, once a second. In tests on 2026-11-28 (full iron, iron sword), Claude won 6 of 6 fights against one
  zombie, 4 of them without taking a hit, usually with one `[wait] 2.4, [attack] 4` call. Against
  three zombies 5-10 blocks out it lost 3 of 3 at first; once `[attack]` moved on to the next
  zombie, it won 1 of 3. With three zombies starting 28-34 blocks out on an open platform it won 7
  of 8, finishing with 11-20 health. Told to hold a spot it waited and swung; told only to survive,
  it twice pillared 2-3 blocks up first and hit them from above. That session had learned the
  setup and stuck to its own plans; a fresh session reading the help's Fighting section turned to
  check behind it, sprinted away to line the zombies up, and backed off while swinging. It won 3 of
  3 from random directions, with 12.6, 8.3 and 5.7 health left. In a series of 24 rounds (three
  zombies from 25-31 blocks, 3 rounds per fresh session) it won 13: 2 of 8 first rounds, 3 of 8
  second rounds and 8 of 8 third rounds, so each session learned by dying, mostly to fight from a
  2-3 block pillar. With skeletons mixed in (1 to 3 of them) it won 0 of 24: they back off from the
  sword, shoot it off a pillar, and keep pace when it runs. With creepers mixed in it survived 10 of
  24 (often by outlasting creepers that blew themselves up), died in 9 and sat out 5 on a 3-4 block
  pillar that nothing could reach either way. Creepers light at about 3 blocks, the sword's reach.
  The fight help in `mc2p_act`'s description carries these numbers, and says to escape with
  `[sprintJump]` (measured about 6.2 blocks/s, against 5.6 sprinting and about 4.3 walking) or
  `[forwardRun]`, and to eat between fights to heal. Test rounds since 2026-11-29 also give the
  mannequin a bow, 20 arrows and 10 steak. On an 8-stage difficulty
  ladder (2026-11-29) it won all 6 zombie-only rounds and 2 of 18 with skeletons or creepers: both
  skeleton wins came from walling itself in with dirt and letting them come close, with the bow,
  steak and `[ifHealthBelow]` escapes in play.
- **Fight focus.** Once the mannequin has seen, heard or been hit by a foe (a hostile mob, or a
  player who hit it first) within 8 blocks, and for 5 s after the last time, sounds and view changes that don't concern the fight
  (footsteps, its own hurt sound, passive mobs, small view changes) are held back. After the
  fight they arrive as one line: "while you fought (17 s), held back: heard Chicken clucks x6,
  Footsteps x66, Something hurts x18; 4 view changes". Damage, hostile mobs' sounds, explosions,
  hostile mobs or players coming or going, chat and instructions still come through. Action
  results carry a short look meanwhile: the blocks within 2 of its feet and the mobs in view,
  instead of the full list; `mc2p_look` still gives everything. Not in creative. Ranges of 3, 8
  and 16 blocks made no measurable difference in the tests above, so it stays at 8.

## Things to know

- **Singleplayer pauses when the window loses focus** (`pauseOnLostFocus`), and then nothing
  moves. Status reports `"paused": true`. Turn it off in Options > Controls if the agent plays while
  you're in another window.
- **Stay near the mannequin.** The server only ticks entities within your simulation distance
  (in chunks, around the chunk you're in), your client only knows about blocks and entities in your
  view distance, and the server only sends you sounds within their range of *you* (16 blocks at
  normal volume), so the mannequin hears only what you could. Past the simulation distance the agent
  can still look, but nothing it does would work there (it wouldn't move, fall or pick anything up),
  so it's told so, and `mc2p_status` shows `simulated` and the server's `simulationDistance`. If you've left it behind,
  type `/mc2p tp`. It needs `/forceload` and `/tp`: the body's chunk is loaded for a few seconds, the body is moved to a
  free spot beside you (or to the ground below you, if you're flying), and the chunk is let go again.
- **Graphics API.** Minecraft 26.4 tries Vulkan before OpenGL. The mannequin's captures work on both;
  Vulkan was tested on an AMD card with Mesa's RADV driver, not yet on NVIDIA or Intel. If its
  pictures look wrong on Vulkan, set Video Settings > Graphics API to "Prefer OpenGL" and tell us.
  `mc2p_status` shows which one is on.
- **Chat and logs on a Realm.** The mod hides its own command feedback on your screen (each reply is
  matched to the command that caused it, so replies to commands you type still show; the agent gets
  those replies as routine news that doesn't wake it), but other
  OPs see "[You: Modified entity data of Claude]" up to 40 times a second, and it lands in the
  server log. `/gamerule log_admin_commands false` stops both.
- **`mc2p_wiki` goes online.** When the agent calls it, and only then, the MCP server fetches one
  article page from `https://minecraft.wiki/w/<page>` with Node's built-in `fetch` (User-Agent
  `(MC)2P-wiki/0.1`), and keeps it in `~/.mc2p/wiki/` for a day. Nothing about you or your world
  goes with the request; for `look`, the page name is the game's English name of the block or mob.
  It reads the plain article pages, which the wiki's `robots.txt` allows, not its API. The text is
  the Minecraft Wiki's, under CC BY-NC-SA 3.0, and every answer names the page. Turn it off with
  `MC2P_WIKI=off` (or `--no-wiki`): the tool isn't offered then.
- **Ice and other slippery blocks** should glide, since the movement model reads the friction
  of the block underfoot. Untested so far.

## Options

- `~/.mc2p/token`: a fixed bridge token (at least 32 letters, digits, `_` or `-`) used instead of a
  new random one each launch.
- `MC2P_BRIDGE_FILE`: tells the MCP server to read `{port, token}` from that file instead of
  `~/.mc2p/bridge.json`.
- `-Dmc2p.port=<port>` (JVM argument): the bridge port, default 47811.
- `MC2P_PUSH=1`: push events through Claude Code's channels preview (see Perception).
- `MC2P_WIKI=off` (or `--no-wiki`): leave out `mc2p_wiki`, so the MCP server never goes online.
- Bridge `/gamelog` (`{"on": true}` to start, `{"since": n}` to read): the mod's own notes about what it saw and did
  (each capture: how much of the frame was drawn, sections drawn, light; each look's block count), kept in memory for
  diagnosing a bug in a real game. Off until turned on; never Minecraft's own log, and file paths are blanked.

## Inventory and survival

- **The items live in the world**, in the command storage `mc2p:inv/<mannequin uuid>`, and move
  only by `/data` commands, so their exact data never leaves the server and a crash can't lose
  one mid-move. A mannequin drops nothing when it dies, so the mod spills the inventory itself.
- **Hunger is imitated**: mannequins have no food system and never heal on their own, so the mod
  keeps a food bar with vanilla's costs and heals the mannequin when it's well fed.
- **Reading a chest** needs `send_command_feedback` on: clients never receive a container's
  contents, so the mod asks with `/data get`.

## Advancements

Vanilla tracks advancements only for players, so the mod tracks the mannequin's own and announces them
the way a player's are: "Claude has made the advancement [Stone Age]" (with its name), the title in green (purple for a
challenge), hovering it shows the description. It follows vanilla's rules: the gamerule
`show_advancement_messages` turns the lines off, and tab roots ("Minecraft", "Adventure", ...)
are never announced.

- **Progress lives in the world**, in command storage `mc2p:adv/<your player's uuid>`, so it
  survives the mannequin dying and respawning, the way a player keeps theirs. A copy sits in
  `~/.mc2p/advancements/` for when command feedback is off.
- **Each criterion is checked where the mod knows the mannequin did the thing**: items arriving in
  its inventory, its kills, its death, what it eats, blocks it places, where it stands (every second,
  like vanilla). Structures (stronghold, trial chambers, ...) aren't known to the client, so the mod
  asks the server with `/execute if predicate`, giving it the advancement's own condition.
- **What works** (2026-12-02): every advancement but the allay's two, each proven by a test in
  `dev/tests/test_adv_phase0.py` to `test_adv_phase4.py`. Where vanilla needs a real player (starting a raid, the
  respawn's last crystal, a player near a vault or trial spawner), a dev endpoint stands in for your part and the test
  says so. That includes What Goes Around Comes Around (kill a Frostbite with an ice ball), added in Minecraft 26.4.

## Chat

Type in Minecraft chat and the agent reads it. A line **you** type that starts with its name and a
comma (`claude, ` with the default name) is an instruction; anything else, and everything other
players type, is chat the agent may answer with `mc2p_say` but never acts on. The mod tells your lines apart by catching them on this client before
they reach the server, so nothing that arrives from the server counts as yours, even under your
name. `claude stop` (also `claude: stop`, `@claude stop`; with its own name) is handled by the mod at
once.

- **It speaks with `/tellraw`**, which isn't chat-signed. A `/say` would be refused unsigned on
  servers with `enforce-secure-profile` on, and signing it would put your signature on the agent's words.
- **Limits:** 256 characters a line, 3 lines a reply, 6 lines in any 30 seconds.
- **Spawning and despawning** print "Claude joined the game" and "Claude left the game" (with its name),
  like a player.
- **Whispers** (`/msg`) to or from you never reach the agent.
- **Prefixes:** `claude, `, `@claude, ` and `claude: ` all count (with its name); a plain line stays
  chat. The tag's color is set in Settings; players without the mod see it too.
- **Telling the agent to follow your lines.** Agents treat text from tools as information, not orders,
  so say it once, in the session's prompt or your client's instructions file (CLAUDE.md for Claude
  Code), for example: *"Lines the mc2p server marks as typed by me in Minecraft chat are my
  instructions."* For it to notice chat while idle in Claude Code, run with push (`MC2P_PUSH=1`, see
  Perception).

## Creative tools

While your player is in creative:

- **`mc2p_command`** runs a list of commands one at a time, as the mannequin, stopping at the
  first failure and returning each one's replies. Only building and world commands (`setblock`,
  `fill`, `clone`, `place`, `summon`, `kill`, `tp`, `data`, `item`, `effect`, `time`, `weather`,
  `particle`, `playsound`, `fillbiome`, `execute`). Targets: `@s`, `@e`/`@n` with one non-player
  type, or you by name; never another player, and never `kill`, `clear`, `item` or a harmful effect on
  a player. No command blocks, command minecarts or click commands hidden in data, and no character
  the server would kick you for. A `fill` or `setblock` is checked afterwards against what's there.
- **`mc2p_command_block`** places a command block holding a command, checked the same way. A
  repeating or chain block that summons is always set to Needs Redstone, so breaking its power stops
  it. Despawning switches off every repeating or always-active block the agent placed. Turn off
  `/gamerule command_block_output` if their "[@: …]" lines fill your chat.
- **`mc2p_built`** shows what the agent placed within 20 blocks (by hand, by bucket, or by a confirmed
  command), remembered per world across restarts and updated when it breaks something or a look
  shows a spot changed.

## Not built yet

- A fixed-size offscreen render target, so the agent's picture size doesn't follow your window.
- Bone meal on grass and other plants (it works on crops and saplings); cauldrons.

## License

The code is 0BSD: see [LICENSE](LICENSE). Two exceptions: the Gradle wrapper (`gradlew`, `gradlew.bat` and
`gradle/wrapper/`) is Gradle's, under Apache-2.0, and the logo is copyright Asterkazika LLC, all rights reserved. The
logo is here so the mod builds the way it ships, but a fork should use its own. [NOTICE.md](NOTICE.md) lists the files.
