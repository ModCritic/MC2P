"""Where the lead mannequin (re)spawns, like a player (since 2026-12-10).

    python3 -I dev/tests/test_spawn.py [case ...]

Dev client running, any Claude session idle, the dev player in spectator.
"""
import json, os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

SPAWN_FILE = os.path.expanduser('~/.mc2p/spawn.json')


def where():
    w = b('/dev/where', {})
    return w.get('x'), w.get('y'), w.get('z'), w.get('worldSpawn', '')


def respawn():
    """Despawn and spawn again, then where the server has the new mannequin, and the spawn message."""
    b('/despawn', {})
    time.sleep(0.5)
    r = b('/spawn', {})
    time.sleep(2.0)
    return where(), r.get('message', '') + r.get('error', '')


def home():
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)


def case_world_spawn():
    """With no spawn point set, a new mannequin lands within respawn_radius of the world spawn, not at the local player."""
    if os.path.exists(SPAWN_FILE):
        os.remove(SPAWN_FILE)
    stage()
    (x, y, z, ws), msg = respawn()
    sx, sy, sz = (int(v) for v in ws.split())
    # PlayerSpawnFinder (:44, :74-77) picks from a square of side 2r+1 around the spawn, as spreadplayers does: r per axis.
    dist = max(abs(x - sx - 0.5), abs(z - sz - 0.5))
    print('    world spawn %s, landed %.1f %.1f %.1f (%.1f away on the farther axis) | %s' % (ws, x, y, z, dist, msg))
    check('spawn: at the world spawn, within the radius', dist <= 10.5 and 'world spawn' in msg, (dist, msg))
    home()


def case_bed():
    """After using a bed, a new mannequin stands up beside it; after the bed is broken, back to world spawn with a note."""
    stage()
    d('setblock -106 121 -44 red_bed[facing=north,part=foot]', 0.1)
    d('setblock -106 121 -45 red_bed[facing=north,part=head]', 0.6)
    log = act('[aimAtBlock] -106 121 -44, [use]')
    time.sleep(0.5)
    act('[wait] 0.2')  # gets up, if it lay down
    (x, y, z, _), msg = respawn()
    dist = ((x + 105.5) ** 2 + (z + 44.5) ** 2) ** 0.5
    print('    bed set: %s | landed %.1f %.1f %.1f (%.1f from the bed) | %s' % (log.replace('\n', ' | ')[-80:], x, y, z, dist, msg))
    check('bed: respawns beside the bed', dist < 2.5 and 'at your bed' in msg, (dist, msg))
    home()
    d('setblock -106 121 -45 air', 0.1)
    d('setblock -106 121 -44 air', 0.5)
    (x, y, z, ws), msg = respawn()
    check('bed gone: back at the world spawn, with vanilla\'s note', 'world spawn' in msg and 'missing' in msg, msg)
    home()


def explosion_rig(slabs=False):
    """slabs: a floor of top stone slabs around the anchor, where the blast's fire can't go (not a full block), so the
    drops it leaves aren't burned up; vanilla's fire burned anywhere from 0 to 11 of them on a stone floor."""
    stage()
    d('fill -110 118 -50 -100 119 -40 stone', 0.3)
    if slabs:
        d('fill -114 118 -54 -97 120 -37 stone_slab[type=top]', 0.3)
    d('setblock -106 121 -46 respawn_anchor[charges=2]', 0.6)


def real_use():
    """The dev player uses the rig's anchor for real. Switching to spectator in the same moment can cancel the click (1 in 4
    on 2026-12-22, none with 0.05 s between), so it waits."""
    b('/dev/use', {'x': -106, 'y': 121, 'z': -46, 'face': 'south'})
    time.sleep(0.2)


def crater():
    """Stone blocks gone from the rig's floor (y 118-120) around the anchor."""
    gone = 0
    for x in range(-110, -101):
        for zz in range(-50, -41):
            for y in (118, 119, 120):
                if 'stone' not in b('/dev/block', {'x': x, 'y': y, 'z': zz}).get('state', 'stone'):
                    gone += 1
    return gone


def claude_uses_anchor(glass=False, prep=None):
    """Claude uses the rig's anchor from 4 blocks off (home); returns its log, health after, and the last death line.
    glass: Claude stands on glass, where the blast's fire can't go (ServerExplosion.createFire needs a solid block below)."""
    explosion_rig()
    if glass:
        d('setblock -106 120 -42 glass', 0.2)
    drops()
    home()
    d('data merge entity {m} {Health:20f}', 0.2)
    if prep:
        prep()  # after the rig: stage() resets the mannequin
    before = b('/dev/kills', {}).get('lastDeathMs', 0)
    log = act('[aimAtBlock] -106 121 -46, [use]')
    time.sleep(2.0)
    st = b('/status').get('mannequin') or {}
    k = b('/dev/kills', {})
    return log, st.get('health'), k.get('lastDeath', '') if k.get('lastDeathMs', 0) != before else ''


def drops(clear=True):
    """Items lying around the rig (stack counts summed), then cleared."""
    items = b('/dev/items', {'x': -105.5, 'y': 121.5, 'z': -45.5, 'r': 12}).get('items', [])
    if clear:
        d('kill @e[type=item,x=-105.5,y=121,z=-45.5,distance=..14]', 0.3)
    return sum(int(i.split()[0]) for i in items)


def fires():
    """Fire blocks around the rig, counted (and put out) by fill's reply ("Successfully filled N block(s)")."""
    import re
    r = b('/dev/command', {'command': 'fill -114 117 -54 -98 126 -38 air replace fire', 'reply': 'commands.fill.success'})
    m = re.search(r'filled (\d+)', r.get('reply') or '')
    return int(m.group(1)) if m else 0


def case_anchor_overworld():
    """A charged anchor used in the overworld explodes like a player's: the anchor goes, a crater about as big as
    vanilla's (the dev player's own use, for comparison), and at 4 blocks it kills Claude as it would an unarmored player
    on Normal (34 damage), with vanilla's [Intentional Game Design] message."""
    explosion_rig()
    drops()
    d('gamemode creative @s', 0.3)
    d('tp @s -103.5 121 -42.5 0 0', 1.0)
    real_use()
    d('gamemode spectator @s', 0.1)  # a creative player picks up drops too
    time.sleep(1.0)
    real_fire = fires()
    real_drops = drops()
    real = crater()
    d('tp @s -101.5 123 -29.5', 0.5)
    log, health, death = claude_uses_anchor()
    our_fire = fires()
    our_drops = drops()
    ours = crater()
    anchor = b('/dev/block', {'x': -106, 'y': 121, 'z': -46}).get('state', '')
    print('    crater: vanilla %d blocks, Claude\'s %d | health %s | death: %s | %s' % (real, ours, health, death,
          log.replace('\n', ' | ')[-90:]))
    check('anchor in the overworld: it explodes and is gone', 'respawn_anchor' not in anchor and 'exploded' in log, (anchor, log))
    check('crater about as big as vanilla\'s (within 40%)', real > 0 and abs(ours - real) <= 0.4 * real, (real, ours))
    print('    fire blocks: vanilla %d, Claude\'s %d | items dropped: vanilla %d, Claude\'s %d' % (real_fire, our_fire, real_drops, our_drops))
    check('fire about as much as vanilla\'s', real_fire > 0 and 0.4 * real_fire <= our_fire <= 2.5 * real_fire, (real_fire, our_fire))
    check('Claude killed by [Intentional Game Design]', death == 'Claude was killed by [Intentional Game Design]', (health, death))
    b('/spawn', {})
    time.sleep(1.5)
    home()


def blast_zombie():
    """A tagged zombie 4 blocks north of the anchor, with 200 health and fire resistance (so neither sunlight nor the
    blast's fire is its last hit)."""
    d('kill @e[tag=blast_t]', 0.2)
    d('summon zombie -105.5 121 -49.5 {NoAI:1b,PersistenceRequired:1b,Tags:["blast_t"],CustomName:"Testy",'
      'attributes:[{id:"minecraft:max_health",base:200.0}],Health:200f}', 0.3)
    d('effect give @e[tag=blast_t] fire_resistance 60 0 true', 0.3)


def case_anchor_others():
    """Others hurt by the blast: the dev player's real one leaves a mob "killed by [Intentional Game Design]"; Claude's,
    through a TNT owned by a stand-in of that name, "blown up by [Intentional Game Design]", with the same damage. The
    stand-in is gone afterward."""
    out = []
    for who in ('vanilla', 'claude'):
        if who == 'vanilla':
            explosion_rig()
            blast_zombie()
            d('gamemode creative @s', 0.3)
            d('tp @s -103.5 121 -42.5 0 0', 1.0)
            real_use()
            d('gamemode spectator @s', 0.1)
            time.sleep(1.0)
            d('tp @s -101.5 123 -29.5', 0.3)
        else:
            # The zombie after the rig: stage() clears mobs.
            claude_uses_anchor(prep=lambda: (blast_zombie(), d('effect give {m} resistance 10 4 true', 0.2)))
        c = b('/dev/combat', {'tag': 'blast_t'})
        z = (c.get('entities') or [{}])[0]
        out.append((round(200 - z.get('health', 200), 1), z.get('deathMessage', '')))
        if who == 'claude':
            time.sleep(1.0)
            owners = b('/dev/combat', {'tag': 'blast_t'}).get('blastOwners')
        d('kill @e[tag=blast_t]', 0.2)
    (rd, rm), (cd, cm) = out
    print('    vanilla: %s damage, "%s" | Claude\'s: %s damage, "%s" | stand-ins left: %s' % (rd, rm, cd, cm, owners))
    check('vanilla (reference): killed by [Intentional Game Design]', rm == 'Testy was killed by [Intentional Game Design]', rm)
    check('others: blown up by [Intentional Game Design]', cm == 'Testy was blown up by [Intentional Game Design]', cm)
    check('others: the same damage as vanilla\'s (within 10%)', rd > 0 and abs(cd - rd) <= 0.1 * rd, (rd, cd))
    check('the stand-in owner is gone', owners == 0, owners)
    d('effect clear {m}', 0.2)
    home()


def case_anchor_drops():
    """On a slab floor (no fire), the drops of the dev player's real blast and Claude's: block_explosion_drop_decay is on,
    so each block's drop survives 1 in 5 (ExplosionCondition :30, radius 5). The TNT stand-in follows tnt_explosion_drop_decay instead (off by default), so
    without the mod's thinning it drops every block."""
    out = []
    for who in ('vanilla', 'claude'):
        if who == 'vanilla':
            explosion_rig(slabs=True)
            drops()
            d('gamemode creative @s', 0.3)
            d('tp @s -103.5 121 -42.5 0 0', 1.0)
            real_use()
            d('gamemode spectator @s', 0.1)
            time.sleep(1.5)
            d('tp @s -101.5 123 -29.5', 0.5)
        else:
            claude_uses_anchor(prep=lambda: (d('fill -114 118 -54 -97 120 -37 stone_slab[type=top]', 0.3), drops(),
                                             d('effect give {m} resistance 10 4 true', 0.2)))
        n = drops()
        out.append((crater(), n))
    (rb, ri), (cb, ci) = out
    print('    vanilla: %d of %d blocks dropped | Claude\'s: %d of %d' % (ri, rb, ci, cb))
    check('drops decay like vanilla\'s (about 1 in 5 of the blocks, both)', rb > 20 and cb > 20 and 0.05 * rb <= ri <= 0.4 * rb
          and 0.05 * cb <= ci <= 0.4 * cb, out)
    d('effect clear {m}', 0.2)
    d('fill -114 118 -54 -97 120 -37 stone', 0.3)
    home()


def case_anchor_wet():
    """An anchor with water beside it (RespawnAnchorBlock.explode :155-163): the blast breaks nothing and lights nothing,
    the dev player's real one and Claude's alike."""
    out = []
    for who in ('vanilla', 'claude'):
        explosion_rig()
        drops()
        if who == 'vanilla':
            d('setblock -107 121 -46 water', 0.5)
            d('gamemode creative @s', 0.3)
            d('tp @s -103.5 121 -42.5 0 0', 1.0)
            real_use()
            d('gamemode spectator @s', 0.1)
            time.sleep(1.0)
            d('tp @s -101.5 123 -29.5', 0.5)
        else:
            home()
            d('effect give {m} resistance 5 4 true', 0.2)  # survive it: this case is about the blocks
            # The water last: its current reaches Claude in about a second and carried it out of reach (2026-12-24).
            d('setblock -107 121 -46 water', 0.1)
            print('    ' + act('[aimAtBlock] -106 121 -46, [use]').replace('\n', ' | ')[:200])
            time.sleep(2.0)
        out.append((crater(), fires(), b('/dev/block', {'x': -106, 'y': 121, 'z': -46}).get('state', '')))
    print('    (crater, fire, the anchor\'s cell after): vanilla %s, Claude\'s %s' % (out[0], out[1]))
    check('wet anchor: both went off', not any('anchor' in o[2] for o in out), [o[2] for o in out])
    check('wet anchor: nothing broken or lit, as vanilla', out[0][:2] == (0, 0) and out[1][:2] == (0, 0), out)
    d('effect clear {m}', 0.2)
    d('fill -110 121 -50 -100 122 -40 air', 0.3)
    home()


def case_anchor_easy():
    """On Easy the same blast does min(34.4 / 2 + 1, 34.4) = 18.2 (Player.hurtServer:692): Claude lives on 1.8, which also
    shows the TNT itself didn't hurt it a second time. A full food bar would heal it meanwhile (to about 3.8 before the read)."""
    def prep():
        b('/dev/food', {'food': 17, 'saturation': 0})  # no natural regen below 18 (FoodData.tick)
        # The blast pushes Claude (ServerExplosion.hurtEntities pushes whatever it reaches, hurt or not), sometimes into
        # a cell its fire lit, as it would a player: fire resistance keeps that out of the number read here.
        d('effect give {m} fire_resistance 30 0 true', 0.3)

    d('difficulty easy', 0.3)
    try:
        log, health, death = claude_uses_anchor(glass=True, prep=prep)
    finally:
        d('difficulty normal', 0.3)
        b('/dev/food', {'food': 20, 'saturation': 5})
    print('    health %s | death: %s | %s' % (health, death or '-', log.replace('\n', ' | ')[-60:]))
    check('Easy: Claude lives with vanilla\'s damage (health 1.8 +- 0.6)', health is not None and abs(health - 1.8) <= 0.6 and not death,
          (health, death))
    d('effect clear {m}', 0.2)
    d('data merge entity {m} {Health:20f}', 0.2)
    home()


def case_anchor_nether():
    """In the Nether a charged anchor sets the spawn point; the next spawn stands Claude up beside it and spends a charge
    (2 to 1), as ServerPlayer's respawn does."""
    stage()
    N = 'execute in minecraft:the_nether run '
    d(N + 'forceload add 0 0', 0.5)
    try:
        d(N + 'fill 1 98 1 15 107 15 glass hollow', 0.3)  # a sealed room: no lava gets in
        d(N + 'fill 2 99 2 14 99 14 stone', 0.3)
        d(N + 'setblock 8 100 10 respawn_anchor[charges=2]', 0.3)
        # Claude first, while it's still loaded near the dev player, then the dev player (test_adv_phase1 case_nether).
        d(N + 'tp {m} 8.5 100 6.5 0 0', 0.3)
        d(N + 'tp @s 12.5 103 4.5', 4)
        P.kill_strays('the_nether')
        b('/look', {})
        time.sleep(0.3)
        log = act('[aimAtBlock] 8 100 10, [use]')
        (x, y, z, _), msg = respawn()
        st = b('/status').get('mannequin') or {}
        anchor = b('/dev/block', {'x': 8, 'y': 100, 'z': 10}).get('state', '')
        dist = ((x - 8.5) ** 2 + (z - 10.5) ** 2) ** 0.5 if x is not None else 99
        print('    %s | landed %s %s %s (%.1f from the anchor) | %s | anchor now %s' % (log.replace('\n', ' | ')[-70:], x, y, z, dist,
              msg, anchor))
        check('Nether: using a charged anchor sets the spawn point', 'respawn point set' in log, log)
        check('Nether: the new mannequin stands up beside the anchor', dist < 2.5 and 'respawn anchor' in msg, (dist, msg))
        check('Nether: the respawn spent a charge (2 to 1)', 'charges=1' in anchor, anchor)
    finally:
        d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.3)
        d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 3)
        d(N + 'fill 1 98 1 15 107 15 air', 0.3)
        d(N + 'forceload remove 0 0', 0.3)
        if os.path.exists(SPAWN_FILE):
            os.remove(SPAWN_FILE)  # back to world spawn for later tests


CASES = [case_world_spawn, case_bed, case_anchor_overworld, case_anchor_others, case_anchor_drops, case_anchor_wet, case_anchor_easy, case_anchor_nether]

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
