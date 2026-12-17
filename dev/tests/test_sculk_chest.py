"""Sculk sensors hearing Claude's switches, and a trapped chest Claude opens: the mod's simulations (2026-12-10) against
the same thing done for real by the dev player (a real player's press and open, through /dev/use).

    python3 -I dev/tests/test_sculk_chest.py [sculk|chest]

Dev client running, any Claude session idle. The dev player becomes creative to press and open, then goes back to spectator.
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

S = (-106, 121, -49)    # sculk sensor, 6 blocks from the button
C = (-102, 121, -49)    # calibrated sensor facing west, tuned to 9 by a dust line into its back (east)
BUTTON = (-106, 121, -43)
PLAYER = '-103.5 121 -40.5'  # the dev player's spot: the button in reach, out of the sensor's 8 blocks


def blk(p):
    return b('/dev/block', {'x': p[0], 'y': p[1], 'z': p[2]}).get('state', '')


def freq(p):
    r = b('/dev/command', {'command': 'data get block %d %d %d last_vibration_frequency' % p, 'reply': 'commands.data.block.query'})
    return r.get('reply', '').rsplit(' ', 1)[-1]


def watch(seconds):
    """The two sensors' phase and power, sampled every 0.1 s: [(t, S state, C state)] where they're active."""
    seen = {'S': [], 'C': []}
    t0 = time.time()
    while time.time() - t0 < seconds:
        for name, p in (('S', S), ('C', C)):
            st = blk(p)
            if 'phase=active' in st:
                seen[name].append((round(time.time() - t0, 1), st.split('power=')[1].split(',')[0].rstrip(']')))
        time.sleep(0.1)
    return seen


def lamps():
    """(lamp beside S, lamp under the block below S)."""
    return 'lit=true' in blk((-107, 121, -49)), 'lit=true' in blk((-106, 119, -49))


def sculk_rig():
    stage()
    d('fill -110 119 -52 -94 119 -46 stone', 0.2)
    d('setblock -106 121 -44 stone', 0.1)
    d('setblock -106 121 -43 stone_button[face=wall,facing=south]', 0.1)
    d('setblock -106 121 -49 sculk_sensor', 0.1)
    d('setblock -107 121 -49 redstone_lamp', 0.1)
    d('setblock -106 119 -49 redstone_lamp', 0.1)
    d('setblock -102 121 -49 calibrated_sculk_sensor[facing=west]', 0.1)
    d('setblock -94 121 -49 redstone_block', 0.1)
    d('fill -101 121 -49 -95 121 -49 redstone_wire[east=side,west=side]', 3.0)  # 15 at -95 down to 9 at -101; let it settle


def press(real):
    if real:
        d('gamemode creative @s', 0.3)
        d('tp @s %s 0 0' % PLAYER, 2.5)  # the teleport's own vibration settles first
        b('/dev/use', {'x': BUTTON[0], 'y': BUTTON[1], 'z': BUTTON[2], 'face': 'south'})
    else:
        act('[aimAtBlock] -106 121 -43, [use]')


def case_sculk():
    """A button 6 blocks from a sculk sensor: power, frequency, both lamps, and the calibrated sensor (tuned 9) firing on
    the release and not the press, the same for Claude's press as for a real player's."""
    out = {}
    for who in ('player', 'claude'):
        sculk_rig()
        press(who == 'player')
        t_lamps = None
        seen = {'S': [], 'C': []}
        t0 = time.time()
        while time.time() - t0 < 3.0:
            for name, p in (('S', S), ('C', C)):
                st = blk(p)
                if 'phase=active' in st:
                    seen[name].append((round(time.time() - t0, 1), st.split('power=')[1].split(',')[0].rstrip(']')))
            if seen['S'] and t_lamps is None:
                t_lamps = lamps()
            time.sleep(0.08)
        out[who] = {'S power': sorted({pw for _, pw in seen['S']}), 'S first': seen['S'][0][0] if seen['S'] else None,
                    'C power': sorted({pw for _, pw in seen['C']}), 'C first': seen['C'][0][0] if seen['C'] else None,
                    'lamps': t_lamps, 'S freq': freq(S), 'C freq': freq(C)}
        d('gamemode spectator @s', 0.3)
        print('    %s: %s' % (who, out[who]))
    pl, cl = out['player'], out['claude']
    check("sculk: same power as a player's press", pl['S power'] and cl['S power'] == pl['S power'], (pl['S power'], cl['S power']))
    check('sculk: the lamps beside it and below its block light', cl['lamps'] == (True, True) and pl['lamps'] == cl['lamps'],
          (pl['lamps'], cl['lamps']))
    check('sculk: same frequency read (10)', cl['S freq'] == pl['S freq'] == '10', (pl['S freq'], cl['S freq']))
    check("calibrated (tuned 9): fires on the release, like a player's", cl['C power'] == pl['C power'] and pl['C power']
          and cl['C first'] is not None and cl['C first'] > 0.8 and cl['C freq'] == '9', (pl, cl))
    timing = abs((cl['S first'] or 99) - (pl['S first'] or 0))
    check('sculk: about the same time after the press (within 0.4 s)', timing < 0.4, (pl['S first'], cl['S first']))


def chest_rig():
    stage()
    d('setblock -106 121 -44 trapped_chest[facing=south]', 0.1)
    d('setblock -105 121 -44 iron_door[facing=south,half=lower]', 0.1)
    d('setblock -105 122 -44 iron_door[facing=south,half=upper]', 0.1)
    d('setblock -107 121 -44 note_block', 0.1)
    d('setblock -106 119 -44 redstone_lamp', 0.8)  # under the block below the chest, which the chest strongly powers


def chest_out():
    return ('open=true' in blk((-105, 121, -44)), 'lit=true' in blk((-106, 119, -44)), 'powered=true' in blk((-107, 121, -44)))


def case_chest():
    """A trapped chest opened: the door beside it, a note block beside it and a lamp under its block switch on, and off
    when it closes, the same for Claude's open as for a real player's."""
    out = {}
    for who in ('player', 'claude'):
        chest_rig()
        if who == 'player':
            d('gamemode creative @s', 0.3)
            d('tp @s %s 0 0' % PLAYER, 1.0)
            b('/dev/use', {'x': -106, 'y': 121, 'z': -44, 'face': 'south'})
        else:
            act('[aimAtBlock] -106 121 -44, [use]')
        time.sleep(0.6)
        on = chest_out()
        if who == 'player':
            b('/dev/close', {})
        else:
            act('[wait] 0.1')
        time.sleep(0.8)
        off = chest_out()
        d('gamemode spectator @s', 0.3)
        out[who] = (on, off)
        print('    %s: open %s, closed %s' % (who, on, off))
    check("trapped chest open: door, lamp and note block like a player's", out['claude'][0] == out['player'][0] == (True, True, True),
          out)
    check("trapped chest closed: all off like a player's", out['claude'][1] == out['player'][1] == (False, False, False), out)


CASES = [case_sculk, case_chest]

if __name__ == '__main__':
    want = sys.argv[1:]
    run = [c for c in CASES if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    d('tp @s -101.5 123 -29.5', 0.2)
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
