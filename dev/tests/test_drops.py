"""The look's "drops ahead" line: python3 -I dev/tests/test_drops.py [case ...]. A platform's edge 2 blocks ahead, over floors at
several depths; the line has to name what the picture shows, and stay quiet about steps, slopes and walls."""
import os, re, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

BOX = '-112 %d -56 -99 %d -36'


def look_drops():
    text = b('/look', {}).get('vision', '')
    m = re.search(r'^drops ahead: (.*)$', text, re.M)
    if not text:
        return 'NO LOOK'
    return m.group(1) if m else None


def drops(pitch, yaw=180):
    """The answer once three looks in a row agree: on a busy machine the game redraws changed blocks late, and a look goes by the
    picture (a new pit had no floor in it yet, 2026-12-23)."""
    act('[face] %d, [pitch] %d' % (yaw, pitch))
    said = [look_drops()]
    while len(said) < 12 and not (len(said) >= 3 and said[-1] == said[-2] == said[-3]):
        time.sleep(0.3)
        said.append(look_drops())
    return said[-1]


def edge(depth, floor='stone'):
    """The floor ends after f1; beyond it a floor this many blocks down."""
    d('fill ' + BOX % (104, 126) + ' air', 0.1)
    d('fill -112 120 -43 -99 120 -36 stone', 0)
    if depth:
        d('fill -112 %d -56 -99 %d -44 %s' % (120 - depth, 120 - depth, floor), 0)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    # Until the client has the floor: on a busy machine half a second wasn't enough, and a look saw a pit with none.
    for _ in range(60):
        if not depth or 'air' not in str(b('/dev/block', {'x': -106, 'y': 120 - depth, 'z': -50}).get('state')):
            break
        time.sleep(0.1)
    time.sleep(0.2)


def check(name, got, want):
    P.check(name, (got is None) if want is None else bool(got and re.fullmatch(want, got)), got)


def case_depths():
    """Over 3 blocks is named with its depth, 3 and less isn't. From 1.5 back the edge hides the near part of the floor below."""
    for depth, want in ((1, None), (2, None), (3, None), (4, r'f2-f4 r-1 to r1 \(bottom not in view\), f5-f6 r-1 to r1 \(4 down\)'),
                        (9, r'f2-f6 r-1 to r1 \(bottom not in view\)')):
        edge(depth)
        check('depths: %d down, looking down' % depth, drops(50), want)
    for depth, want in ((3, None), (4, r'f1-f\d r-1 to r1 \(4 down\)'), (9, r'(f1(-f2)? r-1 to r1 \(bottom not in view\), )?f[123]-f\d r-1 to r1 \(9 down\)')):
        edge(depth)
        close()
        check('depths: %d down, at the edge' % depth, drops(60), want)


def close():
    """To 0.3 from the edge, where the way down is in view."""
    d('execute in minecraft:overworld run tp {m} -105.5 121 -42.7', 0.5)


def case_level():
    """Looking level, the bottom of a cliff isn't in view, and the line says that."""
    edge(12)
    check('level: a cliff', drops(0), r'f2-f6 r-1 to r1 \(bottom not in view\)')
    edge(2)
    check('level: 2 down is quiet', drops(0), None)
    edge(0)
    check('level: over a very deep drop', drops(0), r'f2-f6 r-1 to r1 \(bottom not in view\)')


def case_quiet():
    """Flat ground, a slope down, steps up, a wall, grass and snow on the floor: nothing to say."""
    stage()
    check('quiet: flat, level', drops(0), None)
    check('quiet: flat, down', drops(45), None)
    edge(0)
    for i in range(12):
        d('fill -112 %d %d -99 %d %d stone' % (119 - i, -44 - i, 119 - i, -44 - i), 0)
    time.sleep(0.3)
    check('quiet: stairs down, looking down them', drops(50), None)
    edge(1)
    d('fill -112 120 -46 -99 123 -46 stone', 0.3)
    check('quiet: a wall', drops(20), None)
    stage()
    d('fill -108 121 -49 -103 121 -43 short_grass', 0)
    d('fill -108 121 -46 -103 121 -46 snow[layers=2]', 0.3)
    check('quiet: grass and snow', drops(35), None)
    d('fill -108 121 -49 -103 121 -43 air', 0.2)


def case_shapes():
    """A hole 1 wide, one to the side only, and the far side of a gap."""
    edge(0)
    d('fill -112 120 -56 -99 120 -36 stone', 0)
    d('fill -112 112 -56 -99 112 -36 stone', 0)
    d('setblock -106 120 -45 air', 0.4)
    check('shapes: a 1x1 hole 3 ahead shows 0.6 of its side: quiet', drops(45), None)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -43.7', 0.5)
    check('shapes: a 1x1 hole at its edge', drops(75), r'f1 r0 \((8 down|bottom not in view)\)')
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.3)
    d('setblock -106 120 -45 stone', 0)
    d('fill -105 120 -46 -105 120 -44 air', 0.4)
    check('shapes: a slot to the right', drops(50), r'f2(-f[34])? r1 \(8 down\)(, f\d(-f\d)? r1 \(bottom not in view\))?|f2-f4 r1 \(bottom not in view\)')
    d('fill -105 120 -46 -105 120 -44 stone', 0)
    d('fill -107 120 -45 -105 120 -44 air', 0.4)
    check('shapes: a gap of 2, floor after it', drops(45), r'(?!.*f[456]).*f2.*r-1 to r1.*')


def case_fluids():
    """Lava and water at the bottom are named when they can be seen."""
    for fluid in ('lava', 'water'):
        edge(0)
        d('fill -113 113 -57 -98 113 -43 stone', 0)
        d('fill -113 114 -57 -98 115 -43 stone', 0)
        d('fill -112 114 -56 -99 114 -44 ' + fluid, 0)
        d('fill -112 115 -56 -99 115 -44 air', 0.8)
        close()
        check('fluids: ' + fluid, drops(60), r'.*\(6(\.\d)?(-6\.\d)? down to %s\).*' % fluid)
    d('fill -113 112 -57 -98 116 -36 air', 0.2)


def case_facing():
    """The other cardinal directions and a diagonal; on the edge of the last block too."""
    for yaw, side, x, z in ((0, 'south', -105.5, -40.3), (90, 'west', -106.7, -41.5), (-90, 'east', -104.3, -41.5), (135, 'diagonal', -106.6, -42.6)):
        d('fill ' + BOX % (104, 126) + ' air', 0.1)
        d('fill -107 120 -43 -105 120 -41 stone', 0)
        d('fill -112 114 -56 -99 114 -36 stone', 0)
        d('execute in minecraft:overworld run tp {m} %.2f 121 %.2f' % (x, z), 0.5)
        check('facing: ' + side, drops(60, yaw), r'f1 r-1 to r1 \(bottom not in view\), f2-f\d r-1 to r1 \(6 down\)' if yaw != 135 else r'f1.*f\d-f6 r0 \(6 down\).*')
    d('execute in minecraft:overworld run tp {m} -105.5 121 -43.2', 0.5)
    check('facing: feet past the edge', drops(60), r'f1.*6 down.*')


def case_changed():
    """A look 0 to 0.2 s after blocks changed shows them as they are now: the block at the picture's center by its depth is the
    one a raycast finds. When the player's frame had queued the redraw, a look took the old picture (2026-12-24)."""
    d('fill ' + BOX % (104, 126) + ' air', 0.1)
    d('fill -112 120 -56 -99 120 -36 stone', 0)
    d('fill -112 121 -52 -99 126 -52 stone', 0)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    act('[face] 180, [pitch] 0')
    b('/look', {})
    wrong = []
    rounds = 24
    for i in range(rounds):
        wall = 'gold_block' if i % 2 == 0 else 'air'
        d('fill -112 121 -46 -99 126 -46 ' + wall, 0)
        for _ in range(100):  # until the client has it
            if wall in str(b('/dev/block', {'x': -106, 'y': 122, 'z': -46}).get('state')):
                break
            time.sleep(0.01)
        time.sleep(i // 2 * 0.02)
        said = b('/look', {'debug': True}).get('centerCheck', '')
        m = re.match(r'center by depth (.*), by raycast (.*?);', said)
        if not m or m.group(1) != m.group(2):
            wrong.append((i // 2 * 20, wall, said[:90]))
        time.sleep(0.3)
    P.check('changed: %d looks right after a change show it' % rounds, not wrong, '%d wrong (delay ms, wall, check) %s' % (len(wrong), wrong[:3]))


def case_order(seconds=45):
    """Sections filled and emptied within a frame or two are drawn as they are in the end. The first change's mesh could come in
    after the second's and stay: 3 of 8 late ones did without RenderSectionMixin's guard, 0 of 9 with it (2026-12-24, 2.5 minutes
    each at 10 frames a second; a short run may see none come in late). Looks run all the while. A section still marked for a
    redraw is fine: nobody can see it. One that says it's waiting for its mesh isn't: with an old mesh in, it says so for good."""
    import threading
    box = 'fill -128 128 -64 -81 143 -33 '
    d(box + 'air', 0.2)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    act('[face] 180, [pitch] -50')

    def state():  # the six sections above the eyes and to their north, and the count of old meshes that came in late
        r = b('/dev/sections', {})
        return r['lateMeshes'], {x['d']: x['mesh'] if x.get('dirty') == 'false' else 'to be redrawn'
                                 for x in r['sections'] if re.fullmatch(r'-?[01] 1 (-1|0)', x['d'])}
    going = [True]

    def look():
        while going[0]:
            b('/look', {})
    t = threading.Thread(target=look)
    t.start()
    first, wrong, n, t0 = state()[0], [], 0, time.time()
    try:
        while time.time() - t0 < seconds:
            full = n % 4 == 3
            d(box + ('air' if full else 'stone'), 0.02 * (n % 8))
            d(box + ('stone' if full else 'air'), 0.35)
            want = 'compiled' if full else 'empty'
            if any(v not in (want, 'to be redrawn') for v in state()[1].values()):
                time.sleep(1.5)  # a redraw still on its way is fine, one that never comes isn't
                now = state()[1]
                wrong += [(n, k, v) for k, v in now.items() if v not in (want, 'to be redrawn')]
            n += 1
    finally:
        going[0] = False
        t.join()
        d(box + 'air', 0.3)
    P.check('order: sections end up drawn as they are', len(state()[1]) == 6 and not wrong,
            '%d changes, %d old meshes came in late, wrong: %s' % (n, state()[0] - first, wrong[:4]))


CASES = {k[5:]: v for k, v in list(globals().items()) if k.startswith('case_')}
if __name__ == '__main__':
    sys.stdout.reconfigure(line_buffering=True)
    stage()
    for n in sys.argv[1:] or CASES:
        print('--', n)
        try:
            CASES[n]()
        except Exception as e:
            P.check(n + ' crashed', False, repr(e))
    d('fill ' + BOX % (104, 126) + ' air', 0.1)
    d('fill -120 118 -62 -90 118 -30 stone', 0.2)
    stage()
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
    sys.exit(0 if all(ok for _, ok in P.results) else 1)
