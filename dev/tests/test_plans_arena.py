"""Plan tools in a built arena (bugs found 2026-12-09): stairs, a hill with glass behind it, a trench, floors over a drop.

    python3 -I dev/tests/test_plans_arena.py

Builds a 25x25 arena centered -3 121 -21 (stone floor 3 thick inside a glass wall, a hill to the north, a trench and
three steps to the south) and plays it as agent "pfix".
- [upStairs] up stairs that end at a drop: it climbs to the top step, then stops at the drop;
- [breakWall] with the wall in reach and glass 1 behind, offsets without letters: it mines with no room to back up;
- [breakFloor] on a floor block with nothing under it: it stops before mining it, so no hole opens into the drop.
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_adv_phase0 import check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402
from t import b, d, act  # noqa: E402

AG = 'pfix'
CX, Y, CZ = -3, 120, -21  # the arena's center; the floor's top is at y 120
LOBBY = (-64, 121, -41)  # where the dev player waits in spectator, within simulation distance of the arena


def item(slot, name, n=1):
    return '{Slot:%db,id:"minecraft:%s",count:%d}' % (slot, name, n)


KIT = [item(0, 'stone_pickaxe'), item(1, 'stone_shovel'), item(2, 'cobblestone', 64), item(3, 'cobblestone', 64),
       item(4, 'dirt', 32)]


def mid(v):
    """The middle of block v: "%d.5" would put a negative coordinate in the block below it (-125.5 is block -126)."""
    return '%.1f' % (v + 0.5)


def build_arena(agent):
    """Builds the arena, starts the agent there with KIT, and leaves MC2P_AGENT set to the agent. World edits go
    through the first agent's bridge."""
    cx, cz, y = CX, CZ, Y
    os.environ['MC2P_AGENT'] = 'claude'
    # Clear the arena's air and anything left in it, then the floor, the wall and the fixtures.
    d('kill @e[type=!player,type=!mannequin,x=%d,y=121,z=%d,dx=24,dy=20,dz=24]' % (cx - 12, cz - 12), 0.2)
    d('fill %d %d %d %d %d %d air' % (cx - 12, y - 4, cz - 12, cx + 12, y + 12, cz + 12), 0.4)
    d('fill %d %d %d %d %d %d stone' % (cx - 12, y - 2, cz - 12, cx + 12, y, cz + 12), 0.3)  # 3 thick: floors get dug
    d('fill %d %d %d %d %d %d glass hollow' % (cx - 12, y + 1, cz - 12, cx + 12, y + 3, cz + 12), 0.3)
    d('fill %d %d %d %d %d %d air' % (cx - 11, y + 1, cz - 11, cx + 11, y + 3, cz + 11), 0.3)  # hollow left a lid
    # North: the stone hill, dirt on top, an oak log at its east end.
    d('fill %d %d %d %d %d %d stone' % (cx - 2, y + 1, cz - 9, cx + 2, y + 2, cz - 7), 0.2)
    d('fill %d %d %d %d %d %d dirt' % (cx - 2, y + 3, cz - 9, cx + 2, y + 3, cz - 7), 0.2)
    d('setblock %d %d %d oak_log' % (cx + 3, y + 1, cz - 8), 0.1)
    # East: chest (items), crafting table, furnace.
    d('setblock %d %d %d chest[facing=west]{Items:[%s,%s,%s]}' % (cx + 6, y + 1, cz - 1,
      '{Slot:0b,id:"minecraft:iron_ingot",count:3}', '{Slot:1b,id:"minecraft:stick",count:10}',
      '{Slot:2b,id:"minecraft:coal",count:5}'), 0.2)
    d('setblock %d %d %d crafting_table' % (cx + 6, y + 1, cz), 0.1)
    d('setblock %d %d %d furnace[facing=west]' % (cx + 6, y + 1, cz + 1), 0.1)
    # West: a 3x3 pool 2 deep (its own basin under the 1-thick platform), a lever and a door on the wall.
    d('fill %d %d %d %d %d %d stone' % (cx - 9, y - 2, cz - 2, cx - 5, y - 1, cz + 2), 0.2)
    d('fill %d %d %d %d %d %d water' % (cx - 8, y - 1, cz - 1, cx - 6, y, cz + 1), 0.2)
    d('setblock %d %d %d lever[face=wall,facing=east]' % (cx - 11, y + 2, cz + 6), 0.1)
    d('setblock %d %d %d oak_door[facing=east,half=lower]' % (cx - 12, y + 1, cz + 4), 0.1)
    d('setblock %d %d %d oak_door[facing=east,half=upper]' % (cx - 12, y + 2, cz + 4), 0.1)
    # South: a trench 2 wide and 3 deep across the middle, and a 3-step staircase beside it.
    d('fill %d %d %d %d %d %d stone' % (cx - 5, y - 3, cz + 5, cx + 5, y - 1, cz + 8), 0.2)
    d('fill %d %d %d %d %d %d air' % (cx - 4, y - 2, cz + 6, cx + 4, y, cz + 7), 0.2)
    for i in range(3):
        d('fill %d %d %d %d %d %d stone' % (cx + 7, y + 1, cz + 6 + i, cx + 8, y + 1 + i, cz + 6 + i), 0.1)
    # The cow (north-east) and the zombie (north-west) stand still; the zombie's helmet keeps the sun off it.
    d('summon cow %s %d %s {NoAI:1b,PersistenceRequired:1b,Rotation:[180f,0f]}' % (mid(cx + 9), y + 1, mid(cz - 9)), 0.1)
    d('summon zombie %s %d %s {NoAI:1b,PersistenceRequired:1b,Rotation:[180f,0f],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}'
      % (mid(cx - 9), y + 1, mid(cz - 9)), 0.1)
    # The agent: started through the first agent's bridge, its mannequin spawned at the center facing north.
    r = b('/agents', {'name': agent})
    if 'error' in r:
        raise SystemExit('agent %s: %s' % (agent, r['error']))
    d('gamemode spectator @s', 0.2)
    d('tp @s %s %d %s 180 0' % (mid(cx), y + 1, mid(cz)), 0.8)
    os.environ['MC2P_AGENT'] = agent
    s = b('/status')
    if not (s.get('mannequin') or {}).get('alive', bool(s.get('mannequin'))):
        b('/spawn', {})  # at the world spawn now, like a player: brought over next
        time.sleep(1.5)
    d('tp {m} %s %d %s 180 0' % (mid(cx), y + 1, mid(cz)), 0.5)
    d('data merge entity {m} {Health:20f,Fire:0s,Invulnerable:0b}', 0.1)
    d('effect clear {m}', 0.1)
    d('data modify storage mc2p:inv/{m} items set value [%s]' % ','.join(KIT), 0.3)
    for _ in range(8):
        b('/inventory', {'action': 'resync'})
        time.sleep(0.6)
        if len(b('/inventory').get('items') or []) >= len(KIT):
            break
    b('/dev/food', {'food': 20, 'saturation': 0})
    b('/act', {'chain': '[face north] + [pitch] 0', 'look': False})
    os.environ['MC2P_AGENT'] = 'claude'
    d('tp @s %s %d %s' % (mid(LOBBY[0]), LOBBY[1], mid(LOBBY[2])), 0.3)
    os.environ['MC2P_AGENT'] = agent


build_arena(AG)


def at():
    m = b('/status').get('mannequin') or {}
    return m.get('x'), m.get('y'), m.get('z')


def block(x, y, z):
    return b('/dev/block', {'x': x, 'y': y, 'z': z}).get('state', '')


os.environ['MC2P_AGENT'] = AG
# Stairs: steps at x 4..5, z -15..-13, then the floor 3 below.
d('tp {m} 4.5 121 -15.5', 0.8)  # block z -16, the step at f1
act('[face south]')
log = act('[upStairs]')
p = at()
check('upStairs climbs, then says the drop', 'climbed 3 blocks' in log and 'drops away' in log and abs(p[1] - 124) < 0.1, '%s | at %s' % (log, p))

# The hill's north face (z -30) with the glass wall at z -33: stand at z -30.5 (block -31) facing south, wall at f1.
d('tp {m} -2.5 121 -30.5', 0.8)
act('[face south]')
log = act('[slot] 1, [breakWall] 2x2 1 -1')
cells = [block(x, y, -30) for x in (-3, -2) for y in (121, 122)]
check('breakWall in reach, bare offsets', 'broke 4' in log and all('air' in c for c in cells), '%s | %s' % (log, cells))

# A floor block with nothing under it, 2 blocks ahead of open floor (the floor elsewhere is 3 thick).
d('tp {m} 8.5 121 -26.5', 0.8)
act('[face north]')
d('fill 8 118 -29 8 119 -28 air', 0.3)
log = act('[breakFloor] 1x1 f2 r0')
check('breakFloor stops before a drop', 'a drop under' in log and 'stone' in block(8, 120, -29) and 'lower now' not in log, '%s | %s' % (log, block(8, 120, -29)))

# And on a normal 3-thick floor it digs and steps down.
d('tp {m} 6.5 121 -18.5', 0.8)
act('[face north]')
log = act('[breakFloor] 2x2')
p = at()
check('breakFloor digs and steps down', 'broke 4' in log and 'lower now' in log and abs(p[1] - 120) < 0.1, '%s | at %s' % (log, p))
# The trench (x -7..1, z -15..-14, open down to y 118): stand one block back from its lip (block z -17), facing it.
d('tp {m} -2.5 121 -16.7', 0.8)
act('[face south]')
log = act('[slot] 3, [bridge] 2')
cells = [block(-3, 120, z) for z in (-15, -14)]
check('bridge from a block back from the lip', 'bridged 2' in log and all('cobblestone' in c for c in cells), '%s | %s' % (log, cells))
# Facing solid floor: it refuses at once instead of backing up and waiting.
d('tp {m} -2.5 121 -20.5', 0.8)
act('[face north]')
t0 = time.time()
log = act('[bridge] 2')
check('bridge with no gap ahead refuses', 'no gap within 3 blocks' in log and time.time() - t0 < 6, '%s | %.1f s' % (log, time.time() - t0))
# Facing the hill's 2-high side: [upStairs] says why it took no step.
d('tp {m} -2.5 121 -26.5', 0.8)
act('[face north]')
log = act('[upStairs]')
check('upStairs facing a 2-high block says so', '2 high' in log, log)
# On the trench's rim with the middle of the body over the gap (z -14.8: the hitbox still rests on block -16).
d('tp {m} -5.5 121 -14.8', 0.8)
act('[face south]')
log = act('[slot] 3, [speedBridge] 2')
p = at()
cells = [block(-6, 120, z) for z in (-15, -14)]
check('speedBridge from the rim, body over the gap', 'bridged 2' in log and all('cobblestone' in c for c in cells) and p[1] > 120.5,
      '%s | %s | at %s' % (log, cells, p))
# One flat block before the stairs: it must still end on the top step.
d('tp {m} 5.5 121 -16.5', 0.8)  # block z -17: f1 flat, then the steps at z -15..-13
act('[face south]')
log = act('[upStairs]')
p = at()
check('upStairs with a flat block first ends on top', 'climbed 3 blocks' in log and abs(p[1] - 124) < 0.1, '%s | at %s' % (log, p))
print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
