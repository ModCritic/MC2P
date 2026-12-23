"""Creative flight (Motor.flyTick, since 2026-12-07): take-off, [up] and [down] by blocks, the walk keys
across at flying speed, sprinting, a parallel chain, landing without fall damage, a drop, flight ending out of
creative, a ceiling. Flight needs the local player in creative, so the dev player is switched there and back.
Run from the repo: python3 -I dev/tests/test_flight.py [case ...]. Dev client in mc2p-test, any Claude session idle.
"""
import math, os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, check, home, it
from t import *


def mpos():
    s = b('/status')['mannequin']
    return s['x'], s['y'], s['z'], s['health']


def where():
    return b('/dev/where', {})


def creative(on):
    d('gamemode %s @s' % ('creative' if on else 'spectator'), 0.4)


def no_gravity():
    r = b('/dev/command', {'command': 'data get entity {m} NoGravity', 'reply': 'commands.data.entity.query'}).get('reply', '')
    return r.strip().endswith('1b')


def case_not_creative():
    """Out of creative there's no flight."""
    stage()
    creative(False)
    log = act('[fly]')
    check('spectator: no flight', 'only fly in creative' in log, log)


def case_flight():
    """Take off, hover, up 5, across 10 each way, down 3, land: distances within half a block, no fall damage."""
    stage()
    creative(True)
    try:
        x0, y0, z0, h0 = mpos()
        log = act('[fly]')
        print('    ' + log)
        check('took off about a block', 'flying' in log and no_gravity(), log)
        time.sleep(1.5)
        x1, y1, z1, _ = mpos()
        check('hovers (no drift for 1.5 s)', abs(y1 - mpos()[1]) < 0.05 and y1 > y0 + 0.5, (y0, y1))
        log = act('[up] 5')
        y2 = mpos()[1]
        print('    ' + log)
        check('[up] 5: 5 up', abs(y2 - y1 - 5) < 0.5, (y1, y2, log))
        out = {}
        for step in ('[forward] 10', '[left] 4', '[back] 4', '[right] 4'):
            a = mpos()
            log = act(step)
            c = mpos()
            out[step] = (round(math.hypot(c[0] - a[0], c[2] - a[2]), 2), round(c[1] - a[1], 2), log)
            print('    %s: %s' % (step, out[step]))
        check('[forward] 10 at height', abs(out['[forward] 10'][0] - 10) < 1.0 and abs(out['[forward] 10'][1]) < 0.3, out['[forward] 10'])
        check('[left] [back] [right] 4 each', all(abs(out[k][0] - 4) < 0.6 for k in ('[left] 4', '[back] 4', '[right] 4')), out)
        a = mpos()
        log = act('[down] 3')
        c = mpos()
        print('    ' + log)
        check('[down] 3: 3 down', abs(a[1] - c[1] - 3) < 0.5, (a[1], c[1], log))
        # Back over the platform's middle and land: about 4 blocks of descent at 7.5 blocks/s, no fall damage.
        d('tp {m} -105.5 128 -41.5', 0.6)
        log = act('[land]')
        e = mpos()
        print('    ' + log + ' | health %s' % e[3])
        check('[land]: on the floor, flight over, gravity back', 'landed' in log and abs(e[1] - 121) < 0.1 and not no_gravity(), (e, log))
        check('no fall damage', e[3] >= h0, (h0, e[3]))
    finally:
        creative(False)


def case_speed():
    """Flying speeds: 2 s across at the walk keys, then sprinting, against vanilla's numbers (accel 0.05 or 0.1, x0.91 a
    tick from a stand: 16.4 and 32.8 blocks in 40 ticks), and 1 s of [up] (0.15 a tick, x0.6: 6.9 blocks in 20 ticks)."""
    stage()
    creative(True)
    try:
        act('[fly]')
        act('[up] 3')
        d('tp {m} -105.5 125 -1.5 180 0', 0.8)  # the platform's south edge, facing north across it
        a = mpos()
        act('[forward] 2s')
        time.sleep(1.0)
        c = mpos()
        walk = math.hypot(c[0] - a[0], c[2] - a[2])
        d('tp {m} -105.5 125 -1.5 180 0', 0.8)
        a = mpos()
        act('[forwardRun] 2s')
        time.sleep(1.5)
        c = mpos()
        run = math.hypot(c[0] - a[0], c[2] - a[2])
        a = mpos()
        act('[up] 1s')
        time.sleep(0.6)
        c = mpos()
        rise = c[1] - a[1]
        print('    2 s flying %.2f, sprinting %.2f; 1 s up %.2f' % (walk, run, rise))
        # Each includes the glide after letting go (to a stop: v / 0.09 across, 1.5 v up).
        check('flying: about 16.4 + glide (20-23)', 19 < walk < 24, walk)
        check('sprint-flying about twice that', 1.8 < run / walk < 2.2, run / walk)
        check('1 s up: about 6.9 + glide (7-8.2)', 6.8 < rise < 8.5, rise)
    finally:
        d('tp {m} -105.5 125 -41.5', 0.5)
        act('[land]')
        creative(False)


def case_chain():
    """A parallel chain: forward and up at once."""
    stage()
    creative(True)
    try:
        act('[fly]')
        a = mpos()
        log = act('[forward] 6 + [up] 3')
        c = mpos()
        print('    ' + log.replace('\n', ' | '))
        check('forward 6 and up 3 together', abs(math.hypot(c[0] - a[0], c[2] - a[2]) - 6) < 0.8 and abs(c[1] - a[1] - 3) < 0.6, (a, c))
    finally:
        d('tp {m} -105.5 125 -41.5', 0.5)
        act('[land]')
        creative(False)


def case_lag():
    """[up] and [down] go the whole way with the server's answers 3 and 6 ticks late, and a ceiling still stops them."""
    stage()
    creative(True)
    try:
        d('fill -109 121 -45 -101 140 -38 air', 0.3)
        for ticks in (3, 6):
            b('/dev/lag', {'ticks': ticks, 'jitter': 1})
            act('[fly]')
            for word, n, sign in (('up', 5, 1), ('down', 4, -1)):
                y0 = mpos()[1]
                log = act('[%s] %d' % (word, n))
                time.sleep(0.7)
                went = (mpos()[1] - y0) * sign
                check('lag %d: [%s] %d goes %d' % (ticks, word, n, n), abs(went - n) < 0.6 and 'blocked' not in log, (round(went, 2), log))
            act('[land]')
        d('fill -107 126 -43 -104 126 -40 stone', 0.3)
        act('[fly]')
        log = act('[up] 8')
        time.sleep(0.7)
        y = mpos()[1]
        check('lag 6: a ceiling at 126 still stops [up]', 'blocked above' in log and 123.5 < y < 124.3, (y, log))
        act('[land]')
    finally:
        b('/dev/lag', {})
        d('fill -107 126 -43 -104 126 -40 air', 0.2)
        creative(False)


def case_freeze():
    """The game stands still for half a second in the middle of [up] and [down] (/tick freeze): they still go the whole way."""
    import threading
    stage()
    creative(True)
    try:
        d('fill -109 121 -45 -101 140 -38 air', 0.3)
        act('[fly]')
        for word, n, sign in (('up', 6, 1), ('down', 5, -1)):
            y0 = mpos()[1]

            def freeze():
                time.sleep(0.35)
                d('tick freeze', 0.5)
                d('tick unfreeze', 0)
            t = threading.Thread(target=freeze)
            t.start()
            log = act('[%s] %d' % (word, n))
            t.join()
            time.sleep(0.4)
            went = (mpos()[1] - y0) * sign
            check('freeze: [%s] %d still goes %d' % (word, n, n), abs(went - n) < 0.6 and 'blocked' not in log, (round(went, 2), log))
        act('[land]')
    finally:
        d('tick unfreeze', 0.1)
        creative(False)


def case_drop_and_ceiling():
    """[stopFlying] from 2 up falls to the floor; a ceiling stops [up]; leaving creative mid-air ends flight."""
    stage()
    creative(True)
    try:
        act('[fly]')
        act('[up] 1')
        log = act('[stopFlying], [wait] 1')
        e = mpos()
        check('[stopFlying]: fell to the floor', 'falling' in log and abs(e[1] - 121) < 0.1 and not no_gravity(), (e, log))
        d('fill -107 125 -43 -104 125 -40 stone', 0.3)  # a ceiling 4 up
        act('[fly]')
        log = act('[up] 6')
        e = mpos()
        print('    ' + log)
        check('a ceiling stops [up]', 'blocked above' in log and e[1] < 123.3, (e, log))
        d('fill -107 125 -43 -104 125 -40 air', 0.3)
        act('[up] 2')
        creative(False)
        time.sleep(2.0)
        e = mpos()
        check('out of creative mid-air: falls', abs(e[1] - 121) < 0.1 and not no_gravity(), e)
    finally:
        d('fill -107 125 -43 -104 125 -40 air', 0.2)
        creative(False)
        home()


def fall_flying():
    r = b('/dev/command', {'command': 'data get entity {m} FallFlying', 'reply': 'commands.data.entity.query'}).get('reply', '')
    return r.strip().endswith('1b')


def elytra_damage():
    for x in inv() or []:
        if 'elytra' in x:
            m = __import__('re').search(r'\((\d+)/(\d+) durability', x)
            return int(m.group(2)) - int(m.group(1)) if m else 0
    return None


def glide_distance(secs, rocket=False):
    """From 50 up over the platform, facing north level: [glide], optionally a rocket, horizontal distance in secs.
    From 30 up, a 3 s glide only just clears the 81x81 sky platform's north end (y 120, z -81); it lands there in
    2.75 s if the drop before [glide] takes a little longer (measured 2026-12-08)."""
    d('tp {m} -105.5 170 -20.5 180 0', 0.4)
    act('[face north] + [pitch] 0, [wait] 0.3')
    log = act('[glide]')
    if rocket:
        log += ' | ' + act('[slot] 2, [use]')
    a = mpos()
    time.sleep(secs)
    c = mpos()
    flag = fall_flying()
    return math.hypot(c[0] - a[0], c[2] - a[2]), a[1] - c[1], flag, log


def case_glide():
    """[glide] needs the air and an elytra; a glide covers ground with the flag on and wears the elytra 1 a second;
    a firework rocket speeds it up; landing ends it."""
    stage(','.join([it(38, 'elytra'), it(1, 'firework_rocket', 16, ',components:{"minecraft:fireworks":{flight_duration:1}}')]))
    try:
        log = act('[glide]')
        check('on the ground: no glide', 'from the air' in log, log)
        before = elytra_damage()
        dist, drop, flag, log = glide_distance(3.0)
        after = elytra_damage()
        print('    3 s glide: %.1f across, %.1f down, flag %s, wear %s -> %s | %s' % (dist, drop, flag, before, after, log))
        check('glides: far across, slower down than a fall', dist > 15 and drop < 30 and flag, (dist, drop, flag))
        check('the elytra wears about 1 a second', after is not None and before is not None and 2 <= after - before <= 4, (before, after))
        d('tp {m} -105.5 122 -41.5', 1.0)
        check('landing ends the glide', not fall_flying())
        plain, _, _, _ = glide_distance(1.5)
        d('tp {m} -105.5 122 -41.5', 1.0)
        boosted, _, flag2, log = glide_distance(1.5, rocket=True)
        print('    1.5 s plain %.1f, with a rocket %.1f | %s' % (plain, boosted, log))
        check('a rocket speeds the glide up', boosted > plain * 1.4 and flag2, (plain, boosted))
        d('tp {m} -105.5 122 -41.5', 1.0)
        stage()
        d('tp {m} -105.5 150 -41.5', 0.4)
        act('[wait] 0.3')
        log = act('[glide]')
        check('no elytra: no glide', 'wear an elytra' in log, log)
    finally:
        home()


def case_water_flight():
    """Flying in water moves at the swim's speed across (travelInWater under the flight: about 2 blocks/s), faster
    with Depth Strider III; up and down stay the flight's."""
    import test_enchants as E
    out = {}
    creative(True)
    try:
        for name, kit in (('plain', ''), ('strider', it(36, 'iron_boots', 1, ',components:{"minecraft:enchantments":{"minecraft:depth_strider":3}}'))):
            stage(kit)
            d('fill -108 115 -56 -103 120 -42 stone', 0.2)
            d('fill -107 116 -55 -104 120 -43 water', 0.5)
            d('tp {m} -105.5 117 -44.5 180 0', 1.0)
            act('[face north] + [pitch] 0')
            log = act('[fly]')
            a = mpos()
            act('[forward] 2s')
            time.sleep(0.8)
            c = mpos()
            out[name] = math.hypot(c[0] - a[0], c[2] - a[2])
            rise = act('[up] 1')
            print('    %s: %.2f across in 2 s | %s | %s' % (name, out[name], log, rise))
            d('fill -108 115 -56 -103 119 -42 air', 0.2)
            d('fill -108 120 -56 -103 120 -42 stone', 0.2)
    finally:
        creative(False)
        home()
    check("flying in water: the swim's speed (2.5-4.6 in 2 s)", 2.5 < out['plain'] < 4.6, out)
    check('Depth Strider III: faster (about 1.8x)', out['strider'] / out['plain'] > 1.4, out)


def case_creative_invulnerable():
    """In creative nothing hurts the mannequin (the Invulnerable tag): /damage, lava; out of creative the same hurts."""
    stage()
    out = {}
    try:
        for mode in ('creative', 'spectator'):
            d('gamemode %s @s' % mode, 0.8)
            d('data merge entity {m} {Health:20f}', 0.3)
            d('damage {m} 6 minecraft:generic', 0.6)
            h1 = mpos()[3]
            d('data merge entity {m} {Health:20f}', 0.3)  # lava on top of the 6 killed it on 2026-12-08
            d('setblock -106 121 -42 lava', 1.5)
            d('setblock -106 121 -42 air', 0.3)
            d('data merge entity {m} {Fire:0s}', 0.6)
            out[mode] = (h1, mpos()[3])
            d('data merge entity {m} {Health:20f}', 0.3)
    finally:
        d('setblock -106 121 -42 air', 0.1)
        d('gamemode spectator @s', 0.3)
    print('    health after /damage 6, then after lava: %s' % out)
    check('creative: no damage at all', out['creative'] == (20.0, 20.0), out['creative'])
    check('out of creative: hurt', out['spectator'][0] < 20 and out['spectator'][1] < 20, out['spectator'])


def case_creative_hits():
    """The local player's hits in creative: the swing never reaches the server (checked with the heal-back off, so the guard alone
    is tested); a creative player's hit that does reach it is healed back."""
    stage()
    out = {}
    took = lambda c: [e for e in b('/events', {'since': c, 'wait': 0}).get('events', []) if 'took' in e]
    try:
        creative(True)
        for label, body in (('guarded swing', {'heal': False}), ('raw hit, heal-back', {'raw': True, 'heal': True}),
                            ('raw hit, no heal-back', {'raw': True, 'heal': False})):
            d('data merge entity {m} {Health:20f}', 0.3)
            d('tp {m} -105.5 121 -41.5', 0.2)
            d('tp @s -105.5 121 -43 facing entity {m} eyes', 0.6)
            c = b('/events', {})['cursor']
            b('/dev/attack', body)
            time.sleep(1.2)
            out[label] = (mpos()[3], len(took(c)))
    finally:
        b('/dev/attack', {'heal': True, 'hit': False})
        d('data merge entity {m} {Health:20f}', 0.2)
        creative(False)
        d('tp @s -101.5 123 -29.5', 0.3)
    print('    (health, damage events): %s' % out)
    check('creative swing: no damage, no event', out['guarded swing'] == (20.0, 0), out['guarded swing'])
    check('creative hit that lands: healed, no event', out['raw hit, heal-back'] == (20.0, 0), out['raw hit, heal-back'])
    check('without the heal-back the same hit hurts', out['raw hit, no heal-back'][0] < 20 and out['raw hit, no heal-back'][1] == 1, out['raw hit, no heal-back'])


CASES = [case_not_creative, case_flight, case_speed, case_chain, case_lag, case_freeze, case_drop_and_ceiling, case_glide, case_water_flight, case_creative_invulnerable, case_creative_hits]

if __name__ == '__main__':
    want = sys.argv[1:]
    run = [c for c in CASES if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
