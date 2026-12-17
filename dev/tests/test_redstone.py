"""Redstone Claude switches works like a player's: a button also powers the block it's on, so an iron door next to that
block opens (fixed 2026-12-09).

    python3 -I dev/tests/test_redstone.py [case ...]

Dev client running, any Claude session idle. The rig: block A in front of the mannequin with a button or lever on its near face;
around A, an iron door (east), a sticky piston (west), and dust leading to a lamp (north). None touches the switch, so
they only get power through A, the way a player's switch powers the block it's on (ButtonBlock/LeverBlock
.updateNeighbours updates the neighbors of both).
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check, it  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

A = (-106, 121, -44)


def blk(x, y, z):
    return b('/dev/block', {'x': x, 'y': y, 'z': z}).get('state', '')


def outputs():
    """(door open, piston extended, lamp lit) around A."""
    door = 'open=true' in blk(-105, 121, -44)
    piston = 'extended=true' in blk(-107, 121, -44)
    lamp = 'lit=true' in blk(-106, 121, -46)
    return door, piston, lamp


def rig(switch):
    """A with `switch` on its south face (toward the mannequin), and the three outputs around it."""
    d('setblock -106 121 -44 stone', 0.1)
    d('setblock -105 121 -44 iron_door[facing=south,half=lower]', 0.1)
    d('setblock -105 122 -44 iron_door[facing=south,half=upper]', 0.1)
    d('setblock -107 121 -44 sticky_piston[facing=west]', 0.1)
    d('setblock -106 121 -45 redstone_wire[north=side,south=side]', 0.1)
    d('setblock -106 121 -46 redstone_lamp', 0.1)
    d('setblock -106 121 -43 %s[face=wall,facing=south]' % switch, 0.6)


def case_button():
    """A stone button: all three outputs on while pressed (20 ticks), off after."""
    stage(it(0, 'stone_sword'))
    rig('stone_button')
    before = outputs()
    log = act('[aimAtBlock] -106 121 -43, [use]')
    time.sleep(0.4)
    on = outputs()
    time.sleep(1.8)
    off = outputs()
    print('    before %s, pressed %s, after %s | %s' % (before, on, off, log.replace('\n', ' | ')[-120:]))
    check('button: door, piston and lamp on', on == (True, True, True), on)
    check('button: all off once it pops out', off == (False, False, False), off)


def case_lever():
    """A lever: all on after the first [use], all off after the second, and off when the lever is mined while on."""
    stage(it(0, 'stone_pickaxe'))
    rig('lever')
    act('[aimAtBlock] -106 121 -43, [use]')
    time.sleep(0.5)
    on = outputs()
    act('[use]')
    time.sleep(0.5)
    off = outputs()
    check('lever on: door, piston and lamp on', on == (True, True, True), on)
    check('lever off: all off', off == (False, False, False), off)
    act('[use]')
    time.sleep(0.5)
    act('[aimAtBlock] -106 121 -43, [mine]')
    time.sleep(0.6)
    mined = outputs()
    check('mining a lever that is on: all off', mined == (False, False, False), (mined, blk(-106, 121, -43)))


def case_plate():
    """A stone pressure plate the mannequin walks onto powers the door beside it, and lets go after it steps off."""
    stage()
    d('setblock -105 121 -42 stone_pressure_plate', 0.1)
    d('setblock -104 121 -42 iron_door[facing=west,half=lower]', 0.1)
    d('setblock -104 122 -42 iron_door[facing=west,half=upper]', 0.5)
    act('[right] 1')
    time.sleep(0.6)
    on = 'open=true' in blk(-104, 121, -42)
    act('[left] 1')
    time.sleep(1.6)
    off = 'open=true' in blk(-104, 121, -42)
    check('pressure plate: door opens under the mannequin', on, blk(-104, 121, -42))
    check('pressure plate: door closes after it steps off', not off, blk(-104, 121, -42))


def case_arrow_button():
    """An arrow from Claude's bow presses a wooden button (ButtonBlock.entityInside), which opens a door through its block."""
    stage(it(0, 'bow') + ',' + it(1, 'arrow', 16))
    d('setblock -108 121 -47 stone', 0.1)
    d('setblock -108 121 -46 oak_button[face=wall,facing=south]', 0.1)
    d('setblock -107 121 -47 iron_door[facing=south,half=lower]', 0.1)
    d('setblock -107 122 -47 iron_door[facing=south,half=upper]', 0.5)
    log = act('[aimAtBlock] -108 121 -46, [use] 1s')
    opened = False
    for _ in range(10):
        time.sleep(0.2)
        opened = opened or 'open=true' in blk(-107, 121, -47)
    check('arrow on a wooden button: the door opens', opened, (log.replace('\n', ' | ')[-160:], blk(-108, 121, -46)))


def case_torch():
    """A redstone torch Claude places under a block powers that block, and the door beside the block opens."""
    stage(it(0, 'redstone_torch', 4))
    d('setblock -103 122 -45 stone', 0.1)
    d('setblock -102 121 -45 iron_door[facing=south,half=lower]', 0.1)
    d('setblock -102 122 -45 iron_door[facing=south,half=upper]', 0.5)
    log = act('[aimAtBlock] -103 120 -45, [use]')
    time.sleep(0.6)
    check('placed torch: the door beside the block above opens', 'open=true' in blk(-102, 121, -45),
          (log.replace('\n', ' | ')[-120:], blk(-103, 121, -45)))


def case_floor_button():
    """A button on top of A (face=floor) powers A, so the door, piston and lamp around A switch on."""
    stage(it(0, 'stone_sword'))
    rig('stone_button')
    d('setblock -106 121 -43 air', 0.1)
    d('setblock -106 122 -44 oak_button[face=floor,facing=north]', 0.6)
    act('[aimAtBlock] -106 122 -44, [use]')
    time.sleep(0.4)
    on = outputs()
    check('floor button: door, piston and lamp on', on == (True, True, True), on)


def case_repeater():
    """[use] on a repeater sets the next delay instead of placing the held block."""
    stage(it(0, 'cobblestone', 8))
    d('setblock -106 121 -44 repeater[delay=1,facing=north]', 0.5)
    log = act('[aimAtBlock] -106 121 -44, [use]')
    time.sleep(0.5)
    st = blk(-106, 121, -44)
    check('repeater: delay 1 -> 2', 'delay=2' in st, (st, log.replace('\n', ' | ')[-100:]))


def case_comparator():
    """[use] on a comparator switches compare/subtract, and its output follows at once. Rear 15 (east), side 15 (north),
    lamp in front (west): compare lights it, subtract turns it off. The control: a bare /setblock from subtract to compare
    leaves the lamp dark (the comparator doesn't recheck its inputs), which is why [use] nudges it."""
    stage()
    spots = ['-106 121 -43', '-107 121 -43', '-105 121 -43', '-106 121 -44']

    def build(mode):
        for p in spots:
            d('setblock %s air' % p, 0.05)
        d('setblock -106 121 -43 comparator[facing=east,mode=%s]' % mode, 0.1)
        d('setblock -107 121 -43 redstone_lamp', 0.1)
        d('setblock -105 121 -43 redstone_block', 0.1)
        d('setblock -106 121 -44 redstone_block', 1.0)  # placed after the comparator, so it reads them

    lamp = lambda: 'lit=true' in blk(-107, 121, -43)
    build('subtract')
    control_before = lamp()
    d('setblock -106 121 -43 comparator[facing=east,mode=compare]', 1.0)
    control_after = lamp()
    build('compare')
    before = lamp()
    log = act('[aimAtBlock] -106 121 -43, [use]')
    time.sleep(0.5)
    sub = lamp()
    act('[use]')
    time.sleep(0.5)
    back = lamp()
    print('    control: subtract %s, bare setblock to compare %s | claude: compare %s, subtract %s, compare %s' % (
        control_before, control_after, before, sub, back))
    check('control: a bare /setblock to compare leaves the lamp dark', not control_before and not control_after,
          (control_before, control_after))
    check('comparator: compare mode lights the lamp', before and back, (before, back))
    check('comparator: subtract turns it off at once', not sub, (sub, log.replace('\n', ' | ')[-100:]))


def case_daylight():
    """[use] on a daylight detector inverts it, and its power is the server's own at once: the same the detector's block
    entity settles on a second later (DaylightDetectorBlockEntity recomputes every 20 ticks), and not the day value."""
    stage()
    d('time set noon', 0.1)
    d('setblock -106 121 -44 daylight_detector', 2.5)
    day = blk(-106, 121, -44)
    log = act('[aimAtBlock] -106 121 -44, [use]')
    time.sleep(0.25)
    now = blk(-106, 121, -44)
    time.sleep(2.2)
    settled = blk(-106, 121, -44)
    pw = lambda st: st.split('power=')[1].split(']')[0].split(',')[0] if 'power=' in st else '?'
    print('    day %s, right after %s, settled %s' % (pw(day), pw(now), pw(settled)))
    check('daylight detector inverted: the server\'s power at once', 'inverted=true' in now and pw(now) == pw(settled)
          and pw(now) != pw(day), (day, now, settled, log.replace('\n', ' | ')[-100:]))


def case_note():
    """[use] on a note block tunes it up one note (and plays it)."""
    stage(it(0, 'cobblestone', 8))
    d('setblock -106 121 -44 note_block[note=0]', 0.5)
    log = act('[aimAtBlock] -106 121 -44, [use]')
    time.sleep(0.5)
    st = blk(-106, 121, -44)
    check('note block: note 0 -> 1', 'note=1' in st, (st, log.replace('\n', ' | ')[-100:]))


CASES = [case_button, case_lever, case_plate, case_arrow_button, case_torch, case_floor_button, case_repeater, case_comparator,
         case_daylight, case_note]

if __name__ == '__main__':
    want = sys.argv[1:]
    run = [c for c in CASES if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    # Leave the arena empty: doors, lamps and wire left here get in later suites' way (test_arrows' lane, seen 2026-12-14).
    d('fill -112 121 -54 -98 125 -38 air', 0.5)
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
