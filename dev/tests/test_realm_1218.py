"""Bugs and features from the Realm test of 2026-12-18.

    python3 -I dev/tests/test_realm_1218.py [case ...]

Dev client running, any Claude session idle, the dev player in spectator. Cases marked "lag" hold the mod's commands
back 3 ticks plus 0-1 at random (/dev/lag), as a server over the internet does.
"""
import threading
import json, os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act, inv  # noqa: E402
from test_adv_phase0 import stage  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

SPOT = (-105.5, 121, -41.5)


def check(name, ok, info=''):  # one line each
    P.check(name, ok, str(info).replace('\n', ' | '))


def me():
    return b('/status').get('mannequin', {})


def count(item):
    return sum(int(m.group(1)) for i in (inv() or []) for m in [re.search(r'(\d+) ' + item + r'\b', str(i))] if m)


def lag(ticks=0, jitter=0):
    b('/dev/lag', {'ticks': ticks, 'jitter': jitter})


def tp(x, y, z, yaw=180):
    d('execute in minecraft:overworld run tp {m} %.3f %.3f %.3f' % (x, y, z), 0.6)
    act('[face] %s, [pitch] 0' % yaw)


def drop(item, dx, dz):
    d('summon item %.2f %.2f %.2f {PickupDelay:0s,Item:{id:"minecraft:%s",count:1}}' % (SPOT[0] + dx, SPOT[1] + 0.2, SPOT[2] + dz, item), 0)


def case_twins():
    """Two of the same item next to each other: both must arrive (one was destroyed)."""
    for ticks in (0, 3):
        stage()
        lag(ticks, 1 if ticks else 0)
        for i in range(4):
            drop('stone_pickaxe', 0.2 * i - 0.3, 0.2)
        time.sleep(4)
        n = count('stone_pickaxe')
        check('twins: 4 pickaxes arrive, lag %d' % ticks, n == 4, inv())
        for i in range(8):
            drop('raw_gold', 0.1 * i - 0.4, -0.3)
        time.sleep(6)
        check('twins: 8 raw gold arrive, lag %d' % ticks, count('raw_gold') == 8, inv())
        b('/inventory', {'action': 'resync'})
        time.sleep(0.8)
        check('twins: the storage agrees, lag %d' % ticks, count('raw_gold') == 8 and count('stone_pickaxe') == 4, inv())
        lag()


def case_stray():
    """An answer about one stored item that nobody waits for, arriving while the whole inventory is being read, isn't taken for
    the inventory (it showed as empty, 2026-12-23), and the other way round a pickup's check isn't answered by it."""
    stage()
    P.give('raw_gold', 5) if hasattr(P, 'give') else drop('raw_gold', 0, 0)
    time.sleep(2)
    b('/inventory', {'action': 'resync'})
    time.sleep(0.8)
    had = inv()
    lag(6)
    for path in ('items[{Slot:0b}]', 'items[{Slot:0b}]', 'xp_level'):
        b('/dev/command', {'command': 'data get storage mc2p:inv/{m} ' + path, 'own': True})
    b('/inventory', {'action': 'resync'})
    seen = []
    for _ in range(30):
        time.sleep(0.05)
        seen.append(inv())
    lag()
    check('stray: the inventory never shows as empty', had and all(s == had for s in seen), '%s | %s' % (had, [s for s in seen if s != had][:1]))


def case_sneakjump():
    """Sneaking and jumping at once climbs a 1-high step, as a player holding Shift and W does."""
    for ticks in (0, 3):
        stage()
        d('fill -107 121 -46 -104 121 -43 stone', 0.3)
        tp(-105.5, 121, -41.65)
        lag(ticks, 1 if ticks else 0)
        log = act('[forwardSneak] 1.2 + [jump]')
        lag()
        time.sleep(0.4)
        check('sneakjump: up a step, lag %d' % ticks, me().get('y', 0) >= 121.9, '%s | y %s' % (log, me().get('y')))


def case_sneakuse():
    """[use] + [sneak] places against a furnace instead of opening it, in either order."""
    kit = '{Slot:0b,id:"minecraft:crafting_table",count:2}'
    for chain in ('[use] + [sneak]', '[sneak] 0.5 + [use]'):
        stage(kit)
        d('setblock -106 121 -44 furnace[facing=south]', 0.3)
        act('[aimAtBlock] -106 121 -44')
        log = act(chain)
        check('sneakuse: %s places' % chain, 'placed crafting_table' in log, log)
        d('setblock -106 121 -44 air', 0.1)


def case_snowstairs():
    """[upStairs] over multi-layer snow: full snow blocks, half layers and stone mixed."""
    stage()
    # each cell north: ground height above y 121 in layers of snow on stone
    for i, (stones, layers) in enumerate([(0, 8), (1, 4), (1, 8), (2, 5), (3, 1), (3, 8), (4, 8)]):
        z = -43 - i
        d('fill -107 121 %d -105 126 %d air' % (z, z), 0)
        if stones:
            d('fill -107 121 %d -105 %d %d stone' % (z, 120 + stones, z), 0)
        d('fill -107 %d %d -105 %d %d snow[layers=%d]' % (121 + stones, z, 121 + stones, z, layers), 0.05)
    time.sleep(0.4)
    log = act('[face north], [upStairs] 7')
    y = me().get('y', 0)
    check('snowstairs: climbs to the top', y >= 125.7, '%s | y %s' % (log, y))


def case_snowpillar():
    """A single snow layer is replaced by the first pillar block, as for a player."""
    stage('{Slot:0b,id:"minecraft:cobblestone",count:8}')
    d('setblock -106 121 -42 snow[layers=1]', 0.4)
    log = act('[pillar] 2')
    check('snowpillar: from a single layer', me().get('y', 0) >= 122.9, '%s | y %s' % (log, me().get('y')))


def case_pillarparts():
    """Pillaring from part of a block: a path and 8 layers of snow leave time to place, half a block doesn't and says so."""
    for name, block, up in (('a dirt path', 'dirt_path', 2), ('8 layers of snow', 'snow[layers=8]', 2), ('4 layers of snow', 'snow[layers=4]', 0), ('a slab', 'stone_slab', 0)):
        stage('{Slot:0b,id:"minecraft:cobblestone",count:16}')
        d('setblock -106 121 -42 ' + block, 0.2)
        d('execute in minecraft:overworld run tp {m} -105.5 122 -41.5', 0.8)
        y0 = me().get('y', 0)
        log = act('[slot] 1, [pillar] 2')
        y = me().get('y', 0)
        ok = y == 124 and 'pillared up 2' in log if up else y == y0 and 'mine it first' in log
        check('pillarparts: from ' + name, ok, '%s | y %s to %s' % (log, y0, y))
    stage()


def case_toolbreak():
    """A tool that breaks stops the chain."""
    stage('{Slot:0b,id:"minecraft:stone_pickaxe",count:1,components:{"minecraft:damage":130}}')
    d('setblock -106 121 -43 stone', 0.3)
    r = b('/act', {'chain': '[aimAtBlock] -106 121 -43, [mine], [face south], [forwardWalk] 3', 'look': False})
    log = (r.get('log') or '') + ' | ' + str(r.get('error') or r.get('stopped') or '')
    check('toolbreak: the chain stops', 'forwardWalk' not in log and 'broke' in log, log)
    check('toolbreak: still in place', abs(me().get('z', 0) + 41.5) < 0.5, me().get('z'))


def bridge():
    """The user's bridge: a 1-wide zig-zag path over a drop, full cobblestone next to 4 snow layers one block lower."""
    d('fill -115 119 -56 -95 126 -30 air', 0.3)
    d('fill -115 105 -56 -95 105 -30 stone', 0.3)
    cells, x, z = [], -106, -40
    for i in range(13):
        cells.append((x, z))
        if i % 3 == 2:
            x -= 1
        else:
            z -= 1
    for i, (x, z) in enumerate(cells):
        if i % 3 == 1:
            d('setblock %d 119 %d cobblestone' % (x, z), 0)
            d('setblock %d 120 %d snow[layers=4]' % (x, z), 0)
        else:
            d('setblock %d 120 %d cobblestone' % (x, z), 0)
    time.sleep(0.4)


def case_bridgesneak():
    """Sneaking never walks off an edge, whatever the direction."""
    stage()
    bridge()
    for ticks in (0, 3):
        fell = []
        for yaw in (180, 150, 135, 120, 165, 90, 45, 0, -90):
            d('execute in minecraft:overworld run tp {m} -105.5 121 -39.5', 0.7)
            act('[face] %d, [pitch] 30' % yaw)
            lag(ticks, 1 if ticks else 0)
            log = act('[forwardSneak] 10')
            lag()
            time.sleep(0.5)
            y = me().get('y', 0)
            if y < 119.3:
                fell.append((yaw, round(y, 1), log))
        check('bridgesneak: no falls, lag %d' % ticks, not fell, fell)
    stage()


def case_shaft():
    """Zombies at the top of a 1x1 shaft, hitting the mannequin under them, can be hit back."""
    stage('{Slot:0b,id:"minecraft:iron_sword",count:1},{Slot:36b,id:"minecraft:iron_boots",count:1}')
    d('fill -108 121 -44 -104 122 -40 stone', 0.2)
    d('fill -106 121 -42 -106 124 -42 air', 0.2)
    d('fill -108 123 -44 -104 126 -40 air', 0.2)
    tp(-105.5, 121, -41.5)
    for i, (x, y, z) in enumerate([(-105.35, 121.0, -41.3), (-105.6, 121.0, -41.7)]):
        d('summon zombie %.2f %.2f %.2f {Tags:["shaft%d"],PersistenceRequired:1b,Silent:1b,Health:20f}' % (x, y, z, i), 0.1)
    time.sleep(0.5)
    for pitch in (0, 60):
        log = act('[pitch] %d, [attack] 2' % pitch)
        print('    pitch %d: %s' % (pitch, log[-220:]))
        check('shaft: a zombie in the same cell can be hit, pitch %d' % pitch, 'hit' in log and 'nothing to hit' not in log, log)
    d('kill @e[type=zombie,distance=..40]', 1.5)
    # Exactly in the mannequin's place, its hitbox around the eyes (it happened by chance on 2026-12-23).
    tp(-105.5, 121, -41.5)
    for pitch in (0, 60, -60):
        d('summon zombie -105.5 121 -41.5 {NoAI:1b,PersistenceRequired:1b,Silent:1b,Health:20f}', 0.6)
        log = act('[pitch] %d, [attack] 1' % pitch)
        check('shaft: a zombie around the eyes can be hit, pitch %d' % pitch, 'hit zombie' in log, log)
        d('kill @e[type=zombie,distance=..40]', 1.5)
    stage()


def case_shaftbaby():
    """One at the feet, out of view: a player feels the hits and looks down. One a block away out of view stays unhelped."""
    stage('{Slot:0b,id:"minecraft:iron_sword",count:1}')
    d('fill -108 121 -44 -104 122 -40 stone', 0.2)
    d('fill -106 121 -42 -106 124 -42 air', 0.2)
    tp(-105.5, 121, -41.5)
    baby = 'summon zombie %.2f 121 %.2f {IsBaby:1b,PersistenceRequired:1b,Silent:1b,NoAI:1b,Health:20f}'
    d(baby % (-105.5, -41.4), 0.5)
    log = act('[pitch] -60, [attack] 2')
    check('shaftbaby: at the feet, looking up', 'hit' in log and 'nothing to hit' not in log, log)
    d('kill @e[type=zombie,distance=..40]', 0.3)
    stage('{Slot:0b,id:"minecraft:iron_sword",count:1}')
    d(baby % (-105.5, -39.7), 0.5)  # behind, 1.8 away, in the open
    log = act('[face north], [attack] 1')
    check('shaftbaby: behind and not touching, not hit', 'nothing to hit' in log, log)
    d('kill @e[type=zombie,distance=..40]', 0.3)
    stage()


def case_sneaktoggle():
    """[sneakOn] stays on through turns, other chains and jumps until [sneakOff]."""
    stage()
    d('fill -115 119 -56 -95 120 -44 air', 0.3)
    act('[sneakOn], [face north]')
    st = me()
    check('sneaktoggle: status says so', 'sneaking' in st, st)
    log = act('[forwardWalk] 6')
    y, z = me().get('y', 0), me().get('z', 0)
    check('sneaktoggle: a later walk stops at the edge', y > 120.9 and z > -43.4, '%s | y %s z %s' % (log, y, z))
    r = act('[sneakOff], [face south], [forwardWalk] 2')
    t = me()
    check('sneaktoggle: off again', 'sneaking' not in t and t.get('z', 0) > z + 1.5, r)
    stage()


def case_user():
    """Status gives the user's coordinates, distance, direction and the yaw to face."""
    stage()
    d('execute in minecraft:overworld run tp @s -105.5 131 -61.5', 0.6)
    u = b('/status').get('yourUser', '')
    check('user: position and bearing', 'at -106 131 -62' in u and '20 blocks north' in u and ('yaw -180' in u or 'yaw 180' in u) and '10 up' in u, u)
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 0.5)


def course(cells):
    """Only these blocks (x, y, z) to stand on, over a deep drop."""
    d('setblock -92 131 -32 stone', 0)  # somewhere to stand meanwhile: rebuilt under it, the mannequin fell to its death
    d('execute in minecraft:overworld run tp {m} -91.5 132 -31.5', 0.4)
    d('fill -120 112 -62 -90 128 -30 air', 0.3)
    for x, y, z in cells:
        d('setblock %d %d %d stone' % (x, y, z), 0)
    time.sleep(0.3)


def uncourse():
    d('setblock -92 131 -32 air', 0)
    d('fill -120 118 -62 -90 118 -30 stone', 0.2)
    stage()


def jump_case(name, start, target, chain, extra=(), yaw=180):
    for ticks in (0, 3):
        course([start, target] + list(extra))
        d('execute in minecraft:overworld run tp {m} %.1f %d %.1f' % (start[0] + 0.5, start[1] + 1, start[2] + 0.5), 0.6)
        act('[face] %d, [pitch] 0' % yaw)
        lag(ticks, 1 if ticks else 0)
        log = act(chain)
        lag()
        time.sleep(0.3)
        p = me()
        ok = abs(p.get('y', 0) - target[1] - 1) < 0.1 and abs(p.get('x', 0) - target[0] - 0.5) < 0.2 and abs(p.get('z', 0) - target[2] - 0.5) < 0.2
        check('%s, lag %d' % (name, ticks), ok, '%s | at %s %s %s' % (log, p.get('x'), p.get('y'), p.get('z')))


def case_jumpto():
    """[jumpTo] lands on the block asked for, over gaps, up, down and diagonally."""
    a = (-106, 120, -42)
    for name, t in [('gap of 1', (-106, 120, -44)), ('gap of 2', (-106, 120, -45)), ('gap of 3', (-106, 120, -46)), ('gap of 4', (-106, 120, -47)), ('up 1 over a gap of 2', (-106, 121, -45)), ('up 1 over a gap of 3', (-106, 121, -46)),
                    ('diagonal', (-108, 120, -44)), ('a knight\'s move', (-107, 120, -45)), ('down 3', (-106, 117, -45)), ('beside, up 1', (-107, 121, -42))]:
        jump_case('jumpto: ' + name, a, t, '[jumpTo] %d %d %d' % t)
    uncourse()


def case_jumpto_no():
    """What can't be done is refused where it stands, with the reason."""
    a = (-106, 120, -42)
    for name, t, chain in [('gap of 5', (-106, 120, -48), '[jumpTo] -106 120 -48'), ('up 2', (-106, 122, -44), '[jumpTo] -106 122 -44'), ('up 1 over a gap of 4', (-106, 121, -47), '[jumpTo] -106 121 -47'), ('air', (-106, 120, -44), '[jumpTo] -106 119 -44'),
                           ('stepping into a drop', (-106, 120, -44), '[stepTo] -106 -43')]:
        course([a, t])
        d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)
        log = act(chain)
        p = me()
        check('jumpto_no: ' + name, p.get('y') == 121 and abs(p.get('z', 0) + 41.5) < 0.8 and 'landed' not in log, log)
    uncourse()


def case_neo():
    """Around a pillar to the block behind it, on the side asked for, and only with an open side."""
    a, t = (-106, 120, -42), (-106, 120, -44)
    pillar = [(-106, y, -43) for y in (120, 121, 122, 123)]
    jump_case('neo', a, t, '[neo]', pillar)
    jump_case('neo left', a, t, '[neo left]', pillar)
    for side in ('left', 'right'):
        course([a, t] + pillar)
        d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)
        act('[face north]')
        log = act('[neo %s]' % side)
        check('neo %s says its side' % side, 'round the %s side' % side in log and me().get('y') == 121, log)
    jump_case('neo right', a, t, '[neo] right', pillar)
    jump_case('double neo, 2 thick', a, (-106, 120, -45), '[neo]', pillar + [(-106, y, -44) for y in (120, 121, 122, 123)])
    jump_case('neo to the west', a, (-108, 120, -42), '[neo]', [(-107, y, -42) for y in (120, 121, 122, 123)], yaw=90)
    course([a, t] + pillar + [(x, y, -43) for x in (-107, -105) for y in (121, 122, 123)])
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)
    act('[face north]')
    log = act('[neo]')
    check('neo: refused with both sides shut', me().get('y') == 121 and 'landed' not in log, log)
    uncourse()


def pool(top, fluid='water', bottom=119):
    """A pool two deep in the floor (water at y 119 and 120, or 119 only), x -108..-105, z -46..-43, its rim at y 121."""
    stage()
    d('fill -109 %d -47 -104 120 -42 stone' % (bottom - 1), 0.1)
    d('fill -108 %d -46 -105 120 -43 air' % bottom, 0.1)
    d('fill -108 %d -46 -105 %d -43 %s' % (bottom, top, fluid), 0.5)


def case_water():
    """Out of a pool: jump held in water rises and hops over a rim level with it, as LivingEntity.jumpOutOfFluid does for a
    player, and a rim a block above the water keeps a player in."""
    for ticks in (0, 3):
        for chain in ('[forwardWalk] 3 + [jump] 3', '[sprintJump] 3', '[forwardWalk] 1, [jump] 2 + [forwardWalk] 3s'):
            pool(120)
            d('execute in minecraft:overworld run tp {m} -106.5 119.2 -43.8', 0.6)
            act('[face north] + [pitch] 0')
            lag(ticks, 1 if ticks else 0)
            log = act(chain)
            lag()
            time.sleep(0.3)
            p = me()
            check('water: climbs out with %s, lag %d' % (chain, ticks), p.get('y', 0) == 121 and p.get('z', 0) < -46, '%s | at %s %s %s' % (log, p.get('x'), p.get('y'), p.get('z')))
    stage()


def case_rim():
    """A rim a block above the water keeps the mannequin in, as it does a player."""
    pool(119)
    d('execute in minecraft:overworld run tp {m} -106.5 119 -44.5', 0.6)
    act('[face north] + [pitch] 0')
    log = act('[forwardWalk] 3 + [jump] 3')
    y = me().get('y', 0)
    check('water: a rim a block above the water keeps it in', y < 120.9, '%s | y %s' % (log, y))
    stage()


def case_float():
    """[jump] alone in deep water rises to the surface and bobs there with its eyes (1.62 up) out of the water, as a
    player's stay: the lowest point over the last 2 s counts, since a bounce off the bottom gets high for a moment too."""
    pool(120, bottom=116)
    d('execute in minecraft:overworld run tp {m} -106.5 116 -44.5', 0.6)
    seen, going = [], [True]

    def watch():
        while going[0]:
            seen.append((time.time(), me().get('y', 0)))
            time.sleep(0.05)
    t = threading.Thread(target=watch)
    t.start()
    log = act('[jump] 5')
    end = time.time()
    going[0] = False
    t.join()
    low = min(y for at, y in seen if end - 2.2 < at < end - 0.1)
    check('float: [jump] in water rises and stays up', 120.89 - 1.62 < low < 121.2 and 'held jump' in log, '%s | lowest %s' % (log, low))
    stage()


def case_lava():
    """Jump held in lava rises and hops out too (jumpInLiquid is the same 0.04 for it), fire resistance on."""
    pool(120, 'lava')
    d('effect give {m} fire_resistance 60 0 true', 0.3)  # after pool: stage clears effects
    d('execute in minecraft:overworld run tp {m} -106.5 119.2 -43.8', 0.6)
    act('[face north] + [pitch] 0')
    log = act('[forwardWalk] 4 + [jump] 6')
    time.sleep(0.3)
    p = me()
    check('lava: climbs out', p.get('y', 0) == 121 and p.get('z', 0) < -46, '%s | at %s %s %s' % (log, p.get('x'), p.get('y'), p.get('z')))
    stage()
    d('effect clear {m} fire_resistance', 0.2)


def case_stairs_end():
    """[upStairs] ends on the last block, wherever in its block the mannequin started, with a drop after it."""
    stage()
    x = -106
    d('setblock %d 121 -43 smooth_stone_slab[type=bottom]' % x, 0)
    d('setblock %d 121 -44 stone' % x, 0)
    d('setblock %d 121 -45 stone' % x, 0)
    d('setblock %d 122 -45 snow[layers=4]' % x, 0)
    d('fill %d 121 -46 %d 122 -46 stone' % (x, x), 0.2)
    for start in (-40.05, -40.3, -40.5, -40.7, -40.95):
        d('execute in minecraft:overworld run tp {m} %.1f 121 %.2f' % (x + 0.5, start), 0.6)
        act('[face north] + [pitch] 0')
        log = act('[upStairs] 8')
        time.sleep(0.4)
        p = me()
        check('stairs: from z %.2f it stays on top' % start, p.get('y') == 123, '%s | at %s %s %s' % (log, p.get('x'), p.get('y'), p.get('z')))
    stage()


def case_stepto():
    """The user's bridge, cell by cell with [stepTo]: level cells, half-block dips and corners."""
    stage()
    bridge()
    cells, x, z = [], -106, -40
    for i in range(13):
        cells.append((x, z))
        x, z = (x - 1, z) if i % 3 == 2 else (x, z - 1)
    for ticks in (0, 3):
        d('execute in minecraft:overworld run tp {m} -105.5 121 -39.5', 0.7)
        lag(ticks, 1 if ticks else 0)
        log = act(', '.join('[stepTo] %d %d' % c for c in cells[1:]))
        lag()
        time.sleep(0.4)
        p = me()
        end = cells[-1]
        check('stepto: across the bridge, lag %d' % ticks, p.get('y', 0) >= 120.3 and abs(p.get('x', 0) - end[0] - 0.5) < 0.1 and abs(p.get('z', 0) - end[1] - 0.5) < 0.1,
              '%s | at %s %s %s' % (log, p.get('x'), p.get('y'), p.get('z')))
    stage()


def case_rebind():
    """A new session gets its body back; a server whose address changed gives the nearest body played before."""
    stage('{Slot:0b,id:"minecraft:bread",count:3}')
    P.kill_strays('overworld')  # a body left by an earlier test counts as one played before
    b('/despawn', {})  # before the switch: a tick after it, the old body is let go of and stays standing here, the nearest one
    time.sleep(0.5)
    b('/dev/world', {'key': 'mp:old.example'})
    b('/spawn', {})
    time.sleep(1.5)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:bread",count:3}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1)
    first = b('/status').get('uuid')
    b('/dev/world', {'key': 'mp:old.example', 'forget': True})
    time.sleep(1.5)
    st = b('/status')
    check('rebind: the same world gives the same body', st.get('uuid') == first, st.get('mannequinBound') or st.get('uuid'))
    # a stranger's agent stands closer, but this PC never played it
    d('execute at @s run summon mannequin ~1 ~ ~ {CustomName:"Claude",description:"(MC)2P",Tags:["other"]}', 0.3)
    b('/dev/world', {'key': 'realm:new', 'forget': True})
    time.sleep(5)
    st = b('/status')
    check('rebind: a new address gives the nearest one of ours', st.get('uuid') == first, st.get('mannequinBound') or st.get('uuid'))
    time.sleep(0.6)
    check('rebind: with its items', count('bread') == 3, inv())
    d('kill @e[tag=other]', 0.2)
    b('/dev/world', {})
    time.sleep(0.5)
    b('/spawn', {})
    time.sleep(1)
    P.kill_strays()


def case_farspawn():
    """Creative with the world spawn far away: beside the user. Survival: at the world spawn, and not called dead."""
    b('/spawn', {})
    time.sleep(1.5)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.3)
    old = b('/dev/where', {})['worldSpawn']  # put back exactly at the end
    d('setworldspawn 4000 90 4000', 0.3)
    try:
        for mode, far in (('creative', False), ('survival', True)):
            d('gamemode %s @s' % mode, 0.6)
            d('effect give @s resistance 20 4 true', 0.1)
            d('kill {m}', 2.5)
            r = b('/spawn', {})
            time.sleep(2)
            st = b('/status')
            m = st.get('mannequin')
            if far:
                note = str(st.get('mannequinNote'))
                check('farspawn: survival spawns at the world spawn', m is None, m)
                check('farspawn: and the new body is not "dead"', 'alive' in note and 'is dead' not in note, note)
            else:
                check('farspawn: creative puts it within 20 blocks', bool(m) and m['distanceToPlayer'] <= 20.5, (r.get('message'), m and m['distanceToPlayer']))
        # a bed out there isn't loaded, so it can't be seen: it must be trusted, not forgotten as "missing"
        path = os.path.expanduser('~/.mc2p/spawn.json')
        key = b('/dev/world', {})['key']
        saved = None  # no file until a bed or an anchor has been used (test_spawn takes it away at its end)
        if os.path.exists(path):
            with open(path) as f:
                saved = f.read()
        beds = json.loads(saved or '{}')
        beds[key] = {'dim': 'minecraft:overworld', 'x': 3000, 'y': 80, 'z': 3000, 'kind': 'bed'}
        with open(path, 'w') as f:
            json.dump(beds, f)
        r = b('/spawn', {})
        with open(path) as f:
            kept = key in json.load(f)
        if saved is None:
            os.remove(path)
        else:
            with open(path, 'w') as f:
                f.write(saved)
        check('farspawn: a bed too far to be loaded is trusted', 'at your bed' in r.get('message', '') and kept, r.get('message'))
    finally:
        d('gamemode spectator @s', 0.2)
        d('setworldspawn ' + old, 0.4)
        b('/spawn', {})
        time.sleep(1)


def forced(dim):
    """The chunks /forceload holds in a dimension, as the server lists them. Two of its own first: the answer to one chunk,
    or to none, is a different message."""
    d('execute in %s run forceload add 160000 160000 160016 160000' % dim, 0.1)
    r = P.reply('execute in %s run forceload query' % dim, 'commands.forceload.list.multiple')
    d('execute in %s run forceload remove 160000 160000 160016 160000' % dim, 0.1)
    got = re.findall(r'\[(-?\d+, -?\d+)\]', r)
    assert '10000, 10000' in got and '10001, 10000' in got, r
    return sorted(c for c in got if not c.startswith('1000'))


HOME = 'execute in minecraft:overworld run tp @s -101.5 123 -29.5'


def fetch(name, go, wait=6):
    """The user goes away until the body unloads, types the command, and it has to come, the same one with its items."""
    uid = b('/status').get('uuid')
    d(go, 0.5)
    until(lambda: b('/status').get('mannequin') is None, 20)
    time.sleep(wait)  # its chunk is let go by the server too
    st = b('/status')
    check('%s: the body is out of reach' % name, st.get('mannequin') is None, st.get('mannequinNote'))
    t0 = time.time()
    b('/dev/type', {'text': '/mc2p tp'})
    until(lambda: b('/status').get('mannequin') is not None, 25)
    took = time.time() - t0
    time.sleep(1.5)
    st = b('/status')
    m, you = st.get('mannequin') or {}, st.get('yourUser')
    check('%s: it comes, unhurt and on the ground' % name, m.get('health') == 20 and m.get('onGround'), '%.1f s, %s, user %s' % (took, m, you))
    check('%s: the same body with its items' % name, st.get('uuid') == uid and count('bread') == 3, (st.get('uuid'), inv()))
    return forced('minecraft:overworld')


def tp_stage():
    stage('{Slot:0b,id:"minecraft:bread",count:3}')
    d('gamemode spectator @s', 0.2)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.8)


def tp_end():
    d(HOME, 3)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 1)
    stage()


def case_tpfar():
    """/mc2p tp teleports a body too far away to load, for a user flying high up, and leaves no chunk loaded."""
    tp_stage()
    try:
        left = fetch('tpfar', 'execute in minecraft:overworld run tp @s 3000 200 3000')
        check('tpfar: no chunk left loaded', left == [], left)
    finally:
        tp_end()


def case_tpend():
    """From another dimension, and refused with only the void below."""
    tp_stage()
    try:
        left = fetch('tpend', 'execute in minecraft:the_end run tp @s 60 90 0')
        check('tpend: no chunk left loaded', left == [], left)
        d('tp @s 400 90 0', 2.5)
        b('/dev/type', {'text': '/mc2p tp'})
        time.sleep(2)
        m = b('/status').get('mannequin') or {}
        check('tpend: over the void it stays where it was', not m or m.get('x', 0) < 200, m)
        d('tp @s 60 90 0', 2)
    finally:
        tp_end()


def case_tpkept():
    """A chunk the user keeps loaded stays loaded, and with it loaded there's one body in the world."""
    tp_stage()
    uid = b('/status').get('uuid')
    d('execute in minecraft:overworld run forceload add -106 -42', 0.3)
    try:
        left = fetch('tpkept', 'execute in minecraft:overworld run tp @s 3000 200 3000', 1)
        check('tpkept: the chunk stays loaded', left == ['-7, -3'], left)
        ours = P.reply('execute if entity @e[type=mannequin,nbt={UUID:%s}]' % ints(uid), 'commands.execute.conditional.pass_count')
        check('tpkept: one body in the world', ours.rstrip().endswith(' 1'), ours)
        d('gamemode creative @s', 0.5)  # the agent's commands are off otherwise
        r = b('/command', {'command': 'mc2p tp'}).get('done', '')
        d('gamemode spectator @s', 0.2)
        check('tpkept: not a command the agent can run', '/mc2p tp -> refused' in r, r)
    finally:
        d('execute in minecraft:overworld run forceload remove -106 -42', 0.2)
        tp_end()


def ints(uid):
    n = int(uid.replace('-', ''), 16)
    parts = [(n >> s) & 0xffffffff for s in (96, 64, 32, 0)]
    return '[I;' + ','.join(str(p - (1 << 32) if p >= 1 << 31 else p) for p in parts) + ']'


def until(test, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if test():
            return True
        time.sleep(0.25)
    return False


CASES = {k[5:]: v for k, v in list(globals().items()) if k.startswith('case_')}

if __name__ == '__main__':
    names = sys.argv[1:] or list(CASES)
    sys.stdout.reconfigure(line_buffering=True)
    for n in names:
        print('--', n)
        try:
            CASES[n]()
        except Exception as e:  # noqa: BLE001
            check(n + ': ran', False, repr(e))
        finally:
            lag()
    bad = [n for n, ok in P.results if not ok]
    print('\n%d/%d passed%s' % (len(P.results) - len(bad), len(P.results), '; failed: ' + ', '.join(bad) if bad else ''))
    sys.exit(1 if bad else 0)
