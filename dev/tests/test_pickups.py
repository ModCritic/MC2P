"""Pickups count only what reaches the storage, and items the local player hands over wake Claude (bugs found 2026-12-12).

    python3 -I dev/tests/test_pickups.py

Dev client running, any Claude session idle, the dev player in spectator.
"""
import os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d  # noqa: E402
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

SPOT = (-105.5, 121, -41.5)


def events_since(cur):
    return b('/events', {'since': cur, 'wait': 0}).get('events', [])


def cursor():
    return b('/events', {}).get('cursor', 0)


def inv_count(item):
    items = b('/inventory', {'action': 'list'}).get('items', [])
    # lines read like "hotbar 1: 4 coal": the count is the number right before the item's name
    return sum(int(m.group(1)) for i in items for m in [re.search(r'(\d+) ' + item + r'\b', str(i))] if m)


def urgent_since(cur):
    """The events after cur that are marked urgent (the bridge's `urgent` list runs beside `events`)."""
    r = b('/events', {'since': cur, 'wait': 0})
    return [e for e, u in zip(r.get('events', []), r.get('urgent', [])) if u]


def case_plain():
    """An item dropped next to Claude, away from the local player: picked up, a routine line."""
    stage()
    cur = cursor()
    d('summon item %.1f %.1f %.1f {Item:{id:"minecraft:oak_log",count:3}}' % (SPOT[0] + 0.6, SPOT[1] + 0.3, SPOT[2]), 2.5)
    ev = [e for e in events_since(cur) if 'picked up' in str(e)]
    print('    %s | oak_log in inventory: %d' % (ev, inv_count('oak_log')))
    check('plain: picked up, in the inventory', any('3 oak_log' in str(e) for e in ev) and inv_count('oak_log') == 3, ev)
    check('plain: not marked as from the user', not any('your user gave you' in str(e) for e in ev), ev)


def case_from_user():
    """An item that first appears beside the local player (thrown by them) and lands at Claude: picked up and urgent."""
    stage()
    d('execute in minecraft:overworld run tp @s %.1f %.1f %.1f' % (SPOT[0] + 2.0, SPOT[1] + 1, SPOT[2]), 1.0)
    cur = cursor()
    d('summon item %.1f %.1f %.1f {Item:{id:"minecraft:cooked_porkchop",count:3}}' % (SPOT[0] + 0.6, SPOT[1] + 0.3, SPOT[2]), 2.5)
    urgent = [e for e in urgent_since(cur) if 'picked up' in str(e)]
    print('    urgent: %s' % urgent)
    check('from the user: urgent, and says so', any('your user gave you' in str(e) and 'porkchop' in str(e) for e in urgent), urgent)
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 0.5)


def case_stale():
    """The client thinks a slot holds coal, the server's storage doesn't: no false "picked up", the coal stays on the
    ground, and the inventory is corrected from the storage."""
    stage()
    d('data modify storage mc2p:inv/{m} items append value {Slot:5b,id:"minecraft:coal",count:1}', 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)
    d('data remove storage mc2p:inv/{m} items[{Slot:5b}]', 0.3)  # no resync: the client's copy is now stale
    cur = cursor()
    d('summon item %.1f %.1f %.1f {Item:{id:"minecraft:coal",count:1},Tags:["stale_t"]}' % (SPOT[0] + 0.6, SPOT[1] + 0.3, SPOT[2]), 4.5)
    ev = [e for e in events_since(cur) if 'picked up' in str(e)]
    ground = b('/dev/items', {'x': SPOT[0], 'y': SPOT[1], 'z': SPOT[2], 'r': 3}).get('items', [])
    print('    events: %s | on the ground: %s | coal in inventory: %d' % (ev, ground, inv_count('coal')))
    check('stale: no "picked up" for the coal the storage never got', not any('coal' in str(e) for e in ev) or inv_count('coal') >= 1, ev)
    check('stale: the coal is not destroyed (on the ground or in the inventory)', any('coal' in g for g in ground) or inv_count('coal') >= 1,
          (ground, inv_count('coal')))
    d('kill @e[type=item,tag=stale_t]', 0.2)


CASES = [case_plain, case_from_user, case_stale]

if __name__ == '__main__':
    want = sys.argv[1:]
    for c in [c for c in CASES if not want or c.__name__[5:] in want]:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
