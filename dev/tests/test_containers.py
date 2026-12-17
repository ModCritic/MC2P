"""Container put and take check the server (a bug found 2026-12-12).

    python3 -I dev/tests/test_containers.py

Without the check a furnace `put` can lose items: the client's copy shows them, the server never has them, and they're
already gone from the inventory. Here: a normal put and take, a put into a slot the server says is taken, and a put
the server refuses (the furnace swapped for stone after it was opened), which must leave the item in the inventory.
Dev client running, any Claude session idle, the dev player in spectator.
"""
import os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

FURNACE = (-106, 121, -44)  # f2 r0 u0 from the arena spot, facing north


def furnace_items():
    r = b('/dev/command', {'command': 'data get block %d %d %d Items' % FURNACE, 'reply': 'commands.data.block.query'})
    return r.get('reply') or r.get('error') or ''


def inv_count(item):
    items = b('/inventory', {'action': 'list'}).get('items', [])
    # lines read like "hotbar 1: 4 coal": the count is the number right before the item's name
    return sum(int(m.group(1)) for i in items for m in [re.search(r'(\d+) ' + item + r'\b', str(i))] if m)


def open_furnace():
    d('setblock %d %d %d air' % FURNACE, 0.2)
    d('setblock %d %d %d furnace[facing=south]' % FURNACE, 0.4)
    act('[aimAtBlock] %d %d %d, [use], [wait] 1' % FURNACE)


def give(slot, item, count):
    d('data modify storage mc2p:inv/{m} items append value {Slot:%db,id:"minecraft:%s",count:%d}' % (slot, item, count), 0.3)
    b('/inventory', {'action': 'resync'})
    time.sleep(1.0)


def case_put_take():
    """A put lands on the server and leaves the inventory; a take brings it back."""
    stage()
    give(8, 'coal', 4)
    open_furnace()
    r = b('/inventory', {'action': 'put', 'slot': 9, 'to': 2}).get('done', '')
    server = furnace_items()
    print('    put: %s | server: %s' % (r, server[-90:]))
    check('put: the server has the coal in the fuel slot', 'put 4 coal' in r and 'coal' in server and 'Slot: 1b' in server, (r, server))
    check('put: the coal left the inventory', inv_count('coal') == 0, inv_count('coal'))
    r = b('/inventory', {'action': 'container'}).get('done', '')
    check('container reads the server', 'read from the server' in r and 'coal' in r, r)
    r = b('/inventory', {'action': 'take', 'slot': 2}).get('done', '')
    time.sleep(1.0)
    print('    take: %s | server: %s' % (r, furnace_items()[-60:]))
    check('take: back in the inventory, gone from the furnace', 'took 4 coal' in r and inv_count('coal') == 4 and 'coal' not in furnace_items(), r)


def case_taken_slot():
    """A slot the client thinks is free but the server has filled: nothing moves."""
    stage()
    give(8, 'coal', 4)
    open_furnace()
    d('data modify block %d %d %d Items append value {Slot:1b,id:"minecraft:charcoal",count:2}' % FURNACE, 0.4)
    r = b('/inventory', {'action': 'put', 'slot': 9, 'to': 2}).get('done', '')
    print('    %s' % r)
    check('taken on the server: refused, coal kept, charcoal untouched', 'already holds' in r and inv_count('coal') == 4
          and 'charcoal' in furnace_items(), (r, furnace_items()[-80:]))


def case_refused():
    """The server refuses the put (no container there any more): the item stays in the inventory and the answer says so."""
    stage()
    give(8, 'raw_iron', 5)
    open_furnace()
    d('setblock %d %d %d stone' % FURNACE, 0.4)
    r = b('/inventory', {'action': 'put', 'slot': 9, 'to': 1}).get('done', '')
    print('    %s' % r)
    check('refused: says so', "didn't take" in r or 'nothing moved' in r, r)
    check('refused: all 5 raw iron still in the inventory', inv_count('raw_iron') == 5, inv_count('raw_iron'))
    d('setblock %d %d %d air' % FURNACE, 0.2)


CASES = [case_put_take, case_taken_slot, case_refused]

if __name__ == '__main__':
    want = sys.argv[1:]
    for c in [c for c in CASES if not want or c.__name__[5:] in want]:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
