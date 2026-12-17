"""Fixes for bugs found 2026-12-12: spawn and craft results, [mine] and [use] after a failed aim, placing on a far floor block, folded sound lines,
dropped items and water currents in the look, the status's simulation fields, wall fill confirmation, [buildWall] in a
small room, and the look's depth check. Containers are in test_containers.py, pickups in test_pickups.py, the wiki in
test_wiki.py.

    python3 -I dev/tests/test_fixes_1214.py [case ...]

Dev client running, any Claude session idle, the dev player in spectator.
"""
import json, os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check, look  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

SPOT = (-105.5, 121, -41.5)


def cursor():
    return b('/events', {}).get('cursor', 0)


def events_since(cur):
    return b('/events', {'since': cur, 'wait': 0}).get('events', [])


def look_text():
    r = b('/look', {})
    time.sleep(0.2)
    return r.get('vision', '') or ''


def case_spawn_result():
    """The spawn result shows where the mannequin landed (the world spawn), not the local player's spot."""
    b('/despawn', {})
    time.sleep(0.5)
    r = b('/spawn', {})
    m = r.get('mannequin') or {}
    time.sleep(2.0)
    w = b('/dev/where', {})
    gap = ((m.get('x', 0) - w.get('x', 0)) ** 2 + (m.get('z', 0) - w.get('z', 0)) ** 2) ** 0.5
    print('    result %.1f %.1f | server %.1f %.1f | %s' % (m.get('x', 0), m.get('z', 0), w.get('x', 0), w.get('z', 0), r.get('message', '')[:70]))
    check('spawn: the result is where it landed (within 1.5)', gap < 1.5 and 'world spawn' in r.get('message', ''), gap)
    d('execute in minecraft:overworld run tp {m} %.1f %d %.1f' % SPOT, 0.8)


def case_craft_result():
    """The craft result lists the inventory after the craft."""
    stage()
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:oak_log",count:2}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    r = b('/craft', {'item': 'oak_planks', 'count': 8})
    items = ' '.join(str(i) for i in r.get('items', []))
    print('    %s | items: %s' % (r.get('done', ''), items))
    check('craft: planks listed, logs gone', 'oak_planks' in items and 'oak_log' not in items, items)


def case_failed_aim():
    """After an aim that fails, [mine] breaks nothing and [use] places nothing."""
    stage()
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:oak_planks",count:16}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    act('[slot] 1, [face north], [pitch] 40')
    d('fill -107 121 -46 -104 123 -44 stone', 0.3)  # a wall: the block behind it can't be seen
    log = act('[aimAtBlock] -106 122 -47, [mine]')
    print('    ' + log.replace('\n', ' | ')[-140:])
    check('[mine] after a failed aim: nothing broken', "can't see" in log and 'aim failed' in log and '-> broke' not in log, log[-200:])
    log = act('[aimAtBlock] -106 122 -47, [use]')
    check('[use] after a failed aim: nothing placed', 'aim failed' in log and '-> placed' not in log, log[-200:])
    log = act('[aimAtBlock] -106 122 -44, [mine] 0.2')
    check('a good aim clears it', 'aim failed' not in log, log[-160:])
    d('fill -107 121 -46 -104 123 -44 air', 0.3)


def case_far_floor():
    """[aimAtBlock] on a floor block 2-3 blocks out, then [use], places on that block's top, not one cell short."""
    stage()
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:oak_planks",count:16}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    act('[slot] 1, [face north], [pitch] 0')
    ok = 0
    for z in (-44, -45):
        d('fill -107 121 -47 -104 122 -42 air', 0.3)
        log = act('[aimAtBlock] -106 120 %d, [use]' % z)
        time.sleep(0.5)
        above = b('/dev/block', {'x': -106, 'y': 121, 'z': z}).get('state', '')
        nearer = b('/dev/block', {'x': -106, 'y': 121, 'z': z + 1}).get('state', '')
        print('    floor z %d: on it %s, one nearer %s | %s' % (z, above, nearer, log.replace('\n', ' | ')[-80:]))
        ok += 'oak_planks' in above and 'oak_planks' not in nearer
    check('far floor: the plank lands on the aimed block (both distances)', ok == 2, ok)
    d('fill -107 121 -47 -104 122 -42 air', 0.3)


def case_sounds_fold():
    """The same groan from the same spot 5 times in a few seconds is one line; rain from all sides is one line."""
    stage()
    cur = cursor()
    for _ in range(5):
        d('playsound minecraft:entity.zombie.ambient hostile @a -105.5 121 -36.5 1 1', 0.8)
    time.sleep(1.0)
    groans = [e for e in events_since(cur) if 'groans' in e]
    print('    groans: %s' % groans)
    check('a repeated groan is one line', len(groans) == 1, groans)
    cur = cursor()
    for x, z in ((-100, -41), (-111, -41), (-105, -35), (-105, -47), (-100, -36)):
        d('playsound minecraft:weather.rain weather @a %d 122 %d 1 1' % (x, z), 0.5)
    time.sleep(1.0)
    rain = [e for e in events_since(cur) if 'Rain' in e or 'rain' in e]
    print('    rain: %s' % rain)
    check('rain from five sides is one line, with no direction', len(rain) == 1 and 'around you' in rain[0], rain)


def case_look_items():
    """A dropped item in view is listed with its offset; one behind a wall isn't."""
    stage()
    act('[face north], [pitch] 10')
    d('summon item -105.5 121 -45.5 {Item:{id:"minecraft:oak_log",count:2},PickupDelay:32767s,Tags:["look_t"]}', 0.3)
    d('fill -107 121 -50 -104 123 -50 stone', 0.2)
    d('summon item -105.5 121 -51.5 {Item:{id:"minecraft:stick",count:4},PickupDelay:32767s,Tags:["look_t"]}', 1.0)
    text = look_text()
    line = next((l for l in text.split('\n') if l.startswith('items on the ground')), '')
    print('    ' + line)
    check('look: the log in view is listed with an offset', re.search(r'2 oak_log f\d', line) is not None, line)
    check('look: the stick behind the wall is not', 'stick' not in line, line)
    d('kill @e[tag=look_t]', 0.2)
    d('fill -107 121 -50 -104 123 -50 air', 0.2)


def case_current():
    """Standing in flowing water, the look says which way the current pushes."""
    stage()
    d('fill -108 120 -45 -103 120 -38 stone', 0.2)
    d('fill -107 121 -44 -104 121 -39 stone replace air', 0.2)
    d('fill -106 121 -44 -105 121 -39 air', 0.2)  # a channel two wide running north-south
    d('setblock -106 121 -44 water', 0.1)
    d('setblock -105 121 -44 water', 1.5)  # sources at the north end: the water flows south past the spot
    act('[face north], [pitch] 0')
    text = look_text()
    line = next((l for l in text.split('\n') if 'current' in l), '')
    print('    ' + line)
    check('current: pushes south (behind, facing north)', 'pushes you south' in line and 'behind' in line, line)
    d('fill -108 121 -45 -103 121 -38 air', 0.2)


def case_simulation():
    """Status says whether the server simulates the mannequin's chunk, and the server's simulation distance."""
    st = b('/status', {}).get('mannequin') or {}
    print('    simulated %s, simulationDistance %s, %s blocks from the player' % (st.get('simulated'), st.get('simulationDistance'), st.get('distanceToPlayer')))
    check('status: simulated near the player, with the distance', st.get('simulated') is True and (st.get('simulationDistance') or 0) > 0, st)


def case_wall_fill():
    """Wall fills confirm: walls change their connection states once they have neighbors."""
    d('gamemode creative @s', 0.5)
    try:
        r = b('/command', {'command': 'fill -110 121 -48 -101 121 -48 red_sandstone_wall'})
        text = json.dumps(r)
        print('    ' + text[-200:])
        check('wall fill: all confirmed, none "hold something else"', 'confirmed 10 of 10' in text and 'something else' not in text, text[-200:])
    finally:
        d('fill -110 121 -48 -101 121 -48 air', 0.3)
        d('gamemode spectator @s', 0.5)


def case_command_window():
    """/command reads only its own command's replies: another command failing in the same window (the mod's creative
    re-assert of Invulnerable answers "Nothing changed" when the tag is already set) no longer makes it read as failed."""
    import threading
    d('gamemode creative @s', 0.5)
    stop = []

    def noise():
        while not stop:
            d('data merge entity {m} {Invulnerable:1b}', 0.03)
    th = threading.Thread(target=noise)
    try:
        th.start()
        texts = []
        for _ in range(4):
            texts.append(json.dumps(b('/command', {'command': 'fill -110 121 -48 -101 121 -48 stone'}).get('done')))
            b('/command', {'command': 'fill -110 121 -48 -101 121 -48 air'})
        bad = [t for t in texts if 'failed' in t or 'Nothing changed' in t]
        print('    ' + ' || '.join(t[:90] for t in texts))
        check('fills read as done with another command failing around them', not bad, bad[:1])
    finally:
        stop.append(1)
        th.join()
        d('fill -110 121 -48 -101 121 -48 air', 0.3)
        d('gamemode spectator @s', 0.5)


def case_wall_in_room():
    """[buildWall] from the middle of a 3x3 room (its fourth wall, two ahead), with a table in a back corner: it builds
    all 9 without walking off."""
    stage()
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:oak_planks",count:32}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    d('fill -109 121 -45 -103 124 -39 air', 0.2)
    d('fill -108 121 -44 -108 123 -40 stone', 0.1)  # west wall (r-2)
    d('fill -104 121 -44 -104 123 -40 stone', 0.1)  # east wall (r+2)
    d('fill -108 121 -40 -104 123 -40 stone', 0.1)  # back wall (f-2)
    d('setblock -107 121 -41 crafting_table', 0.3)  # back-left corner
    d('execute in minecraft:overworld run tp {m} %.1f %d %.1f' % SPOT, 0.8)
    log = act('[slot] 1, [face north], [pitch] 0, [buildWall] 3x3 f2 r-1')
    placed = sum('oak_planks' in b('/dev/block', {'x': x, 'y': y, 'z': -44}).get('state', '') for x in (-107, -106, -105) for y in (121, 122, 123))
    print('    placed %d of 9 | %s' % (placed, log.replace('\n', ' | ')[-140:]))
    check('wall in a small room: all 9 placed', placed == 9, (placed, log[-200:]))
    d('fill -109 121 -45 -103 124 -39 air', 0.3)


def case_depth_check():
    """The look's depth check agrees with raycasts off center too, and catches a picture read upside down
    (/dev/flip reads the rows the wrong way round; a flip leaves the center pixel where it was)."""
    stage()
    act('[face north], [pitch] 20')
    d('fill -108 121 -50 -103 125 -50 stone', 0.5)  # a wall ahead, floor below: up and down differ
    ok = b('/look', {'debug': True}).get('centerCheck', '')
    b('/dev/flip', {'on': True})
    try:
        flipped = b('/look', {'debug': True}).get('centerCheck', '')
    finally:
        b('/dev/flip', {'on': False})
    print('    normal: %s\n    flipped: %s' % (ok, flipped[:160]))
    check('depth check: all 4 off-center points agree', 'off-center 4 of 4 agree' in ok, ok)
    check('depth check: an upside-down read is caught', 'off-center 4 of 4' not in flipped and 'off-center' in flipped, flipped)
    d('fill -108 121 -50 -103 125 -50 air', 0.3)


def case_floor_covered():
    """10: [breakFloor] breaks the floor cells with nothing on top and names the one with a block on it (the user's rule,
    2026-12-15)."""
    stage()
    d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:iron_pickaxe",count:1}]', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    d('fill -107 121 -46 -104 123 -42 air', 0.2)
    d('fill -107 119 -46 -104 119 -42 stone', 0.2)  # something to stand on after stepping down
    d('setblock -105 121 -44 cobblestone', 0.5)  # on the floor cell at f2 r1
    act('[slot] 1, [face north], [pitch] 30')
    log = act('[breakFloor] 2x2 f1 r0')
    covered = b('/dev/block', {'x': -105, 'y': 120, 'z': -44}).get('state', '')
    print('    %s | covered cell: %s' % (log.split('\n')[-1][:200], covered))
    check('breakFloor: 3 broken, the covered cell left and named', 'broke 3' in log and 'in the way' in log and 'cobblestone on it' in log
          and 'stone' in covered, log[-220:])
    d('fill -107 120 -46 -104 120 -42 stone', 0.2)
    d('fill -107 121 -46 -104 123 -42 air', 0.2)
    d('execute in minecraft:overworld run tp {m} %.1f %d %.1f' % SPOT, 0.6)


def case_gamelog():
    """19: /gamelog is off until turned on, then logs each capture and look; no paths in it."""
    b('/gamelog', {'on': False})
    cur = b('/gamelog', {}).get('cursor', 0)
    b('/look', {})
    off = b('/gamelog', {'since': cur}).get('lines', [])
    b('/gamelog', {'on': True})
    b('/look', {})
    time.sleep(0.5)
    on = [l['text'] for l in b('/gamelog', {'since': cur}).get('lines', [])]
    b('/gamelog', {'on': False})
    print('    off: %d lines | on: %s' % (len(off), on[:2]))
    check('gamelog: nothing while off', not off, off)
    check('gamelog: a capture line and a look line while on', any(t.startswith('capture ') for t in on) and any(t.startswith('look: ') for t in on), on)


CASES = [case_gamelog, case_floor_covered, case_depth_check, case_wall_in_room, case_spawn_result, case_craft_result, case_failed_aim, case_far_floor, case_sounds_fold, case_look_items, case_current,
         case_simulation, case_wall_fill, case_command_window]

if __name__ == '__main__':
    want = sys.argv[1:]
    for c in [c for c in CASES if not want or c.__name__[5:] in want]:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
