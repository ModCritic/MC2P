"""Advancement tests for the crossbow, trident, mace, spear, shield, wind charges, hitting projectiles back, spyglass,
beds and fishing. Same rules as test_adv_phase0.py: the stage by command, the qualifying action only through the
tools Claude uses, the award with its chat line, and a near miss that must not award.
Run from the repo: python3 -I dev/tests/test_adv_phase2.py [case ...]
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, it, look, home, expect, no, quiet, check, awarded, adv, blk, reply, step_up, nums, spectate
from test_adv_phase1 import summon, clear_mobs, wake
from t import *


def ench(name, lvl):
    return ',components:{"minecraft:enchantments":{"minecraft:%s":%d}}' % (name, lvl)


HELMET = 'equipment:{head:{id:"minecraft:leather_helmet",count:1}}'  # the undead burn in daylight without one


def line_of(kinds, start=3, extra='', health='Health:1f'):
    """Mobs in a row straight north of the mannequin, one a block from f=start, frozen, helmeted, on 1 health."""
    for i, k in enumerate(kinds):
        summon(k, start + i, 0, ','.join(x for x in (health, HELMET, extra) if x))


def mobs_near(x, y, z, r):
    return [e for e in b('/dev/mobs', {'x': x, 'y': y, 'z': z, 'r': r}).get('mobs', []) if not e.startswith('mannequin')]


# ---------------------------------------------------------------- crossbow


def case_crossbow():
    """Ol' Betsy and Who's the Pillager Now?: [use] held loads the crossbow, [use] shoots it; a pillager killed by its
    bolt. Loading without shooting, and a pillager killed by a bow, don't count."""
    stage(','.join([it(0, 'crossbow'), it(1, 'bow'), it(2, 'arrow', 16)]))
    log = act('[slot] 1, [use] 0.8s')
    check('let go too soon: not loaded', 'loaded' not in log or "isn't loaded" in log, log[-120:])
    log = act('[use] 1.5s')
    check('loaded after 1.25 s', 'loaded the crossbow' in log, log[-120:])
    check('the arrow left the inventory', any('arrow' in x and '15' in x for x in (inv() or [])), inv())
    no("Ol' Betsy", 'adventure/ol_betsy', 0.5)
    log = act('[use], [wait] 1')
    check('shot', 'shot the crossbow' in log, log[-120:])
    expect("Ol' Betsy", 'adventure/ol_betsy', "Ol' Betsy", 'Shoot a Crossbow', 2)
    # A pillager killed by a bow arrow first.
    clear_mobs()
    summon('pillager', 6, 0, 'Health:1f')
    look()
    act('[slot] 2, [aimAt] 6 0 0, [use] 1s, [wait] 1.5')
    no("Who's the Pillager Now?", 'adventure/whos_the_pillager_now', 0.5)
    clear_mobs()
    summon('pillager', 6, 0, 'Health:1f')
    look()
    log = act('[slot] 1, [use] 1.5s, [aimAt] 6 0 0, [use], [wait] 1.5')
    print('   ' + log[-200:])
    expect("Who's the Pillager Now?", 'adventure/whos_the_pillager_now', "Who's the Pillager Now?",
           'Give a Pillager a taste of their own medicine', 3)
    clear_mobs()


def case_two_birds():
    """Two Birds, One Arrow: Piercing I sends one bolt through two phantoms. A plain crossbow kills only the first."""
    stage(','.join([it(0, 'crossbow'), it(1, 'crossbow', 1, ench('piercing', 1)), it(2, 'arrow', 16)]))
    for slot in (1, 2):
        clear_mobs()
        summon('phantom', 3, 0, 'Health:1f,' + HELMET, 1)
        summon('phantom', 5, 0, 'Health:1f,' + HELMET, 1)
        look()
        log = act('[slot] %d, [use] 1.5s, [aimAt] 4 0 1, [use], [wait] 2' % slot)
        print('   ' + log[-160:])
        left = mobs_near(-105, 122, -45, 6)
        if slot == 1:
            check('a plain bolt kills one phantom', len(left) == 1, left)
            no('Two Birds, One Arrow', 'adventure/two_birds_one_arrow', 0.5)
    expect('Two Birds, One Arrow', 'adventure/two_birds_one_arrow', 'Two Birds, One Arrow',
           'Kill two Phantoms with a piercing Arrow', 3)
    clear_mobs()


def case_arbalistic():
    """Arbalistic: Piercing IV, five kinds of mob in a row, one bolt. Four kinds first (the fifth is a second zombie)
    doesn't count."""
    stage(','.join([it(0, 'crossbow', 1, ench('piercing', 4)), it(1, 'arrow', 16)]))
    for kinds, last in ((['zombie', 'skeleton', 'creeper', 'husk', 'zombie'], False),
                        (['zombie', 'skeleton', 'creeper', 'husk', 'stray'], True)):
        clear_mobs()
        line_of(kinds, 2)
        look()
        log = act('[slot] 1, [use] 1.5s, [pitch] 0, [use], [wait] 2')
        print('   ' + log[-160:])
        left = mobs_near(-105, 121, -45, 8)
        check('the bolt went through all five (%d left)' % len(left), len(left) == 0, left)
        if not last:
            no('Arbalistic', 'adventure/arbalistic', 0.5)
    expect('Arbalistic', 'adventure/arbalistic', 'Arbalistic', 'Kill five unique mobs with one crossbow shot', 3)
    clear_mobs()


# ---------------------------------------------------------------- trident


def has_item(name):
    return any(name in x for x in (inv() or []))


def case_trident():
    """A Throwaway Joke and Very Very Frightening: a thrown trident hits a zombie; in a thunderstorm a Channeling trident
    calls lightning onto a villager. A melee hit with the trident, and Channeling in clear weather, don't count. A Loyalty
    trident comes back to the inventory."""
    stage(','.join([it(0, 'trident'), it(1, 'trident', 1, ench('channeling', 1)), it(2, 'trident', 1, ench('loyalty', 3))]))
    d('weather clear', 0.2)
    summon('zombie', 2, 0, 'Health:40f')
    look()
    act('[slot] 1, [aimAt] 2 0 1, [attack] 1, [wait] 0.5')
    no('A Throwaway Joke', 'adventure/throw_trident', 0.5)
    clear_mobs()
    summon('zombie', 5, 0, 'Health:40f')
    look()
    log = act('[aimAt] 5 0 1, [use] 1s, [wait] 1.5')
    print('   ' + log[-160:])
    check('the trident left the hand', len([x for x in (inv() or []) if ' trident' in x]) == 2, inv())
    expect('A Throwaway Joke', 'adventure/throw_trident', 'A Throwaway Joke',
           'Throw a Trident at something.\nNote: Throwing away your only weapon is not a good idea.', 3)
    clear_mobs()
    # Channeling in clear weather: no bolt.
    summon('villager', 5, 0, 'Health:40f')
    look()
    act('[slot] 2, [aimAt] 5 0 1, [use] 1s, [wait] 2')
    no('Very Very Frightening', 'adventure/very_very_frightening', 0.5)
    d('kill @e[type=trident]', 0.2)
    give('trident', 1, ench('channeling', 1))
    clear_mobs()
    d('weather thunder', 7)  # the thunder level ramps up over 5 s; Channeling needs isThundering (over 0.9)
    summon('villager', 5, 0, 'Health:40f')
    look()
    slot = next((i + 1 for i, x in enumerate(inv() or []) if 'channeling' in x), 2)
    log = act('[slot] %d, [aimAt] 5 0 1, [use] 1s, [wait] 2' % slot)
    print('   ' + log[-160:])
    expect('Very Very Frightening', 'adventure/very_very_frightening', 'Very Very Frightening', 'Strike a Villager with lightning', 4)
    d('weather clear', 0.2)
    clear_mobs()
    d('kill @e[type=witch]', 0.2)
    d('kill @e[type=trident]', 0.2)
    # Loyalty: thrown at a zombie, back in the inventory.
    summon('zombie', 5, 0, 'Health:40f')
    look()
    act('[slot] 3, [aimAt] 5 0 1, [use] 1s, [wait] 4')
    check('the Loyalty trident came back', any('loyalty' in x for x in (inv() or [])), inv())
    clear_mobs()


def case_trident_cooldown():
    """A Throwaway Joke from a trident that lands inside the zombie's hurt cooldown, so no damage event comes (zero-damage
    pokes all through the throw, as Mobs' poke can land just before): the hit is seen from the trident bouncing back
    off the zombie, which by then has happened before the client first sees the trident (2026-12-17)."""
    import threading
    stage(it(0, 'trident'))
    summon('zombie', 5, 0, 'Health:40f')
    look()
    b('/dev/adv', {'reset': True})
    act('[slot] 1, [aimAt] 5 0 1')
    got = []
    throw = threading.Thread(target=lambda: got.append(act('[use] 1s, [wait] 1.5')))
    throw.start()
    while throw.is_alive():
        d('damage @e[tag=p1,type=zombie,limit=1] 0 minecraft:drown by {m}', 0.1)
    print('   ' + (got[0][-120:] if got else '').replace('\n', ' | '))
    expect('A Throwaway Joke (inside a hurt cooldown)', 'adventure/throw_trident', 'A Throwaway Joke',
           'Throw a Trident at something.\nNote: Throwing away your only weapon is not a good idea.', 3)
    clear_mobs()
    d('kill @e[type=trident]', 0.2)


# ---------------------------------------------------------------- spyglass


def case_spyglass():
    """Is It a Bird?, Is It a Balloon?, Is It a Plane?: the crosshair on a parrot, a ghast and a dragon while the
    spyglass is up. Looking at a chicken first, and at the parrot without the spyglass, don't count."""
    stage(it(0, 'spyglass'))
    summon('chicken', 6, 0)
    look()
    act('[slot] 1, [aimAt] 6 0 0, [use] 1s')
    no('Is It a Bird?', 'adventure/spyglass_at_parrot', 0.3)
    clear_mobs()
    summon('parrot', 6, 0)
    look()
    act('[slot] 2, [aimAt] 6 0 0, [wait] 1')
    no('Is It a Bird? (no spyglass)', 'adventure/spyglass_at_parrot', 0.3)
    log = act('[slot] 1, [aimAt] 6 0 0, [use] 1s')
    print('   ' + log[-140:])
    expect('Is It a Bird?', 'adventure/spyglass_at_parrot', 'Is It a Bird?', 'Look at a Parrot through a Spyglass', 2)
    r = b('/act', {'chain': '[aimAt] 6 0 0, [use] 1s', 'look': True})
    check('the look that ends the spyglass chain is zoomed', r.get('vision', '').startswith('Through the spyglass'), r.get('vision', '')[:90])
    r = b('/look', {})
    check('the next look sees normally', not r.get('vision', '').startswith('Through the spyglass'), r.get('vision', '')[:90])
    clear_mobs()
    summon('ghast', 20, 0, '', 2)
    look()
    act('[aimAt] 20 0 4, [use] 1s')
    expect('Is It a Balloon?', 'adventure/spyglass_at_ghast', 'Is It a Balloon?', 'Look at a Ghast through a Spyglass', 2)
    clear_mobs()
    summon('ender_dragon', 30, 0, '', 6)
    look()
    act('[aimAt] 30 0 8, [use] 1s')
    expect('Is It a Plane?', 'adventure/spyglass_at_dragon', 'Is It a Plane?', 'Look at the Ender Dragon through a Spyglass', 2)
    clear_mobs()


# ---------------------------------------------------------------- bed


def put_bed(f=2):
    """A red bed straight ahead, foot at f, head at f+1, head to the north."""
    x, y, z = cell(f, 0, 0)
    d('setblock %d %d %d red_bed[facing=north,part=foot]' % (x, y, z), 0.1)
    d('setblock %d %d %d red_bed[facing=north,part=head]' % (x, y, z - 1), 0.3)
    return x, y, z - 1


def case_bed():
    """Sweet Dreams: [use] on a bed at night lies down. By day it only sets the respawn point; a zombie close by keeps
    it up. Daybreak gets it up, and after a death it comes back by the bed."""
    stage()
    head = put_bed(2)
    d('time set day', 0.3)
    look()
    log = act('[aimAt] 2 0 0, [use]')
    check('by day: no sleep', 'only at night' in log, log[-120:])
    no('Sweet Dreams', 'adventure/sleep_in_bed', 0.3)
    d('time set midnight', 0.5)
    summon('zombie', 4, 3)
    log = act('[aimAt] 2 0 0, [use]')
    check('a zombie close by: no sleep', 'monsters nearby' in log, log[-120:])
    no('Sweet Dreams (monster)', 'adventure/sleep_in_bed', 0.3)
    clear_mobs()
    log = act('[aimAt] 2 0 0, [use]')
    print('   ' + log[-140:])
    expect('Sweet Dreams', 'adventure/sleep_in_bed', 'Sweet Dreams', 'Sleep in a Bed to change your respawn point', 2)
    check('the bed shows occupied', 'occupied=true' in (blk(*head) or ''), blk(*head))
    d('time set day', 2.5)
    check('daybreak got it up', 'occupied=false' in (blk(*head) or ''), blk(*head))
    # Die and come back: beside the bed, not beside the local player.
    d('kill {m}', 2)
    b('/spawn', {})
    time.sleep(2)
    from test_adv_phase1 import mannequin_pos
    p = mannequin_pos()
    check('respawned by the bed (%s)' % p, p is not None and abs(p[0] - head[0] - 0.5) < 3 and abs(p[2] - head[2] - 0.5) < 3, p)
    d('fill -107 121 -45 -105 121 -43 air', 0.2)


# ---------------------------------------------------------------- shield


def arrow_at(f, speed=1.2):
    """An arrow at f blocks along the facing (north, so -z), flying back at the mannequin's chest."""
    x, y, z = cell(f, 0, 0)
    vz = speed if f > 0 else -speed
    d('summon arrow %.1f %.1f %.1f {Motion:[0d,0.02d,%.2fd],pickup:0b}' % (x + 0.5, y + 1.1, z + 0.5, vz), 0.05)


def case_shield():
    """Not Today, Thank You: with the shield up, an arrow from the front is stopped. One from behind gets through, and
    one from the front with the shield down hits."""
    import threading
    stage(it(0, 'shield'))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    look()
    arrow_at(6)
    time.sleep(2)
    no('Not Today, Thank You (no shield)', 'story/deflect_arrow', 0.3)
    th = threading.Thread(target=act, args=('[slot] 1, [use] 4s',))
    th.start()
    time.sleep(1)
    arrow_at(-6)
    time.sleep(1.5)
    no('Not Today, Thank You (from behind)', 'story/deflect_arrow', 0.3)
    arrow_at(6)
    th.join()
    expect('Not Today, Thank You', 'story/deflect_arrow', 'Not Today, Thank You', 'Deflect a projectile with a Shield', 2)
    check('the shield took wear', any('shield' in x and '336/336' not in x for x in (inv() or [])), inv())
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    d('kill @e[type=arrow]', 0.1)


# ---------------------------------------------------------------- wind charge


def health():
    st = b('/status').get('mannequin', {})
    return st.get('health')


def case_wind_charge():
    """Who Needs Rockets?: a wind charge thrown at its feet as it jumps launches the mannequin past 7 blocks, and it
    lands with no fall damage (vanilla spares players that). One thrown far ahead doesn't count."""
    stage(it(0, 'wind_charge', 8))
    look()
    act('[slot] 1, [pitch] -10, [use], [wait] 1.5')
    no('Who Needs Rockets? (thrown away)', 'adventure/who_needs_rockets', 0.3)
    h0 = health()
    log = act('[pitch] 90, [jump] + [use], [wait] 4')
    print('   ' + log[-160:])
    expect('Who Needs Rockets?', 'adventure/who_needs_rockets', 'Who Needs Rockets?', 'Use a Wind Charge to launch yourself upward 8 blocks', 2)
    h1 = health()
    check('no fall damage after the launch (%s -> %s)' % (h0, h1), h0 is not None and h1 is not None and h1 >= h0 - 0.01, (h0, h1))
    home()


# ---------------------------------------------------------------- hitting projectiles back


def incoming(kind, owner_tag, f, u, speed, extra=''):
    """A projectile of the given kind f blocks ahead and u up, flying at the mannequin's head, owned by the mob tagged."""
    x, y, z = cell(f, 0, u)
    d('summon %s %.1f %.1f %.1f {Motion:[0d,0d,%.2fd],Tags:["p1"]%s}' % (kind, x + 0.5, y + 0.2, z + 0.5, speed, extra), 0.05)
    d('execute as @e[tag=p1,type=%s] run data modify entity @s Owner set from entity @e[tag=%s,limit=1] UUID' % (kind, owner_tag), 0.05)


def case_deflect():
    """Return to Sender and Blowback: [attack] as a ghast's fireball or a breeze's wind charge comes in sends it back
    the way the mannequin looks; back at the mob, it kills it. A ghast killed by an arrow first doesn't count."""
    stage(','.join([it(0, 'iron_sword'), it(1, 'bow'), it(2, 'arrow', 8)]))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    summon('ghast', 12, 0, 'Health:1f,Tags:["p1","shooter"]', 2)
    look()
    act('[slot] 2, [aimAt] 12 0 3, [use] 1s, [wait] 1.5')
    no('Return to Sender (arrow)', 'nether/return_to_sender', 0.3)
    clear_mobs()
    summon('ghast', 12, 0, 'Health:1f,Tags:["p1","shooter"]', 2)
    look()
    act('[slot] 1, [aimAt] 12 0 3')
    incoming('fireball', 'shooter', 6, 1, 0.35, ',acceleration_power:0.02d')  # chest height, as a ghast aims
    log = act('[attack] 1 fireball, [wait] 3')
    print('   ' + log[-180:])
    expect('Return to Sender', 'nether/return_to_sender', 'Return to Sender', 'Destroy a Ghast with a fireball', 3)
    clear_mobs()
    summon('breeze', 8, 0, 'Health:1f,Tags:["p1","shooter"]', 0)
    look()
    act('[aimAt] 8 0 1')  # its body, level with the incoming charge: aimed low, the charge sent back hits the floor
    # Slow and steady: at the default 0.1 acceleration a tick it covers the 5 blocks in about 7 ticks and the swing
    # rarely catches it in reach.
    incoming('breeze_wind_charge', 'shooter', 5, 1, 0.3, ',acceleration_power:0.0d')
    log = act('[attack] 1 breeze_wind_charge, [wait] 2')
    print('   ' + log[-180:])
    expect('Blowback', 'adventure/blowback', 'Blowback', 'Kill a Breeze with a deflected Breeze-shot Wind Charge', 3)
    clear_mobs()
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


# ---------------------------------------------------------------- mace


def mob_health(kind='zombie'):
    """The first such mob's health as the client sees it (/dev/mobs). A `data get ... Health` reply doesn't reach the dev
    reply path while Pos replies do (seen 2026-12-01), for reasons not yet known."""
    import re
    for e in b('/dev/mobs', {'x': -105, 'y': 121, 'z': -42, 'r': 12}).get('mobs', []):
        m = re.match(kind + r'\S* ([0-9.]+)/', e)
        if m:
            return float(m.group(1))
    return None


def case_mace():
    """Over-Overkill: falling 40 blocks with a Density V mace, the mannequin smashes a zombie for over 100 and lands
    unhurt. A plain hit on the ground first doesn't count."""
    stage(it(0, 'mace', 1, ench('density', 5)))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    summon('zombie', 1, 0, 'Health:500f,attributes:[{id:"minecraft:max_health",base:500d}]')
    look()
    act('[slot] 1, [aimAt] 1 0 1, [attack] 1 zombie, [wait] 0.5')
    no('Over-Overkill (on the ground)', 'adventure/overoverkill', 0.3)
    h0 = mob_health()
    # [attack] starts early in the fall and waits for the zombie to come into reach, aiming at it on the way down, as an
    # agent would: a fixed [wait] 0.9 left the swing about a tick from the landing, and with the pokes below slowing the
    # bridge it came after it, a plain hit (2026-12-17).
    d('tp {m} -105.5 161 -41.5', 0.3)
    act('[face north] + [pitch] 65')
    log = act('[wait] 0.3, [attack] 1 zombie, [wait] 1')
    print('   ' + log[-200:])
    h1 = mob_health()
    check('the smash took over 100 (%s -> %s)' % (h0, h1), h0 is not None and h1 is not None and h0 - h1 >= 100, log[-120:])
    expect('Over-Overkill', 'adventure/overoverkill', 'Over-Overkill', 'Deal 50 hearts of damage in a single hit using the Mace', 2)
    # Again with 0-damage pokes around the smash, as Mobs' poke lands on a mob that hasn't noticed the mannequin: a hit
    # inside the hurt cooldown sends no damage event, and vanilla still counts it (Body.silentSwing). Without that, about
    # 1 smash in 10 missed the award (before 2026-12-03).
    b('/dev/adv', {'reset': True})
    home()
    time.sleep(2.5)  # past the first smash's impulse window (Uses.startImpulse, 40 ticks), or this fall isn't counted
    d('tp {m} -105.5 161 -41.5', 0.3)
    act('[face north] + [pitch] 65')
    import threading
    got = []
    h0 = mob_health()
    smash = threading.Thread(target=lambda: got.append(act('[wait] 0.3, [attack] 1 zombie, [wait] 1')))
    smash.start()
    time.sleep(0.5)
    while smash.is_alive():
        d('damage @e[tag=p1,type=zombie,limit=1] 0 minecraft:drown by {m}', 0.15)
    h1 = mob_health()
    print('   ' + (got[0][-120:] if got else '') + ' | health %s -> %s' % (h0, h1))
    expect('Over-Overkill (inside a hurt cooldown)', 'adventure/overoverkill', 'Over-Overkill', 'Deal 50 hearts of damage in a single hit using the Mace', 2)
    clear_mobs()
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    home()


# ---------------------------------------------------------------- fishing


def case_fishing():
    """Fishy Business: cast into a pool, [waitBite], reel in during the bite. Reeling in before any bite catches nothing."""
    stage(it(0, 'fishing_rod', 1, ench('lure', 3)))
    x0, y, z0 = cell(2, -3, 0)
    x1, _, z1 = cell(13, 3, 0)  # a cast at -15 pitch lands at f10, past a pool ending at f9 (2026-12-02)
    d('fill %d %d %d %d %d %d stone' % (min(x0, x1), y - 2, min(z0, z1), max(x0, x1), y - 2, max(z0, z1)), 0.2)
    d('fill %d %d %d %d %d %d water' % (min(x0, x1), y - 1, min(z0, z1), max(x0, x1), y - 1, max(z0, z1)), 0.5)
    look()
    log = act('[slot] 1, [pitch] -15, [use], [wait] 1.5, [use]')
    print('   ' + log[-160:])
    check('nothing before a bite', 'nothing on the line' in log, log[-100:])
    def displays():
        return [x for x in b('/dev/entities', {'x': -105.5, 'y': 121, 'z': -46, 'r': 16}).get('entities', []) if x.startswith('block_display')]
    act('[use], [wait] 1.5')
    check('the float (red over white) and the line are out', len(displays()) == 3, displays())
    act('[use], [wait] 0.5')
    check('and gone after reeling in', not displays(), displays())
    no('Fishy Business (no bite)', 'husbandry/fishy_business', 0.3)
    for i in range(5):
        log = act('[use], [waitBite] 40, [use], [wait] 2')
        print('   ' + log[-200:])
        if P.wait_award('husbandry/fishy_business', 2):
            break
    expect('Fishy Business', 'husbandry/fishy_business', 'Fishy Business', 'Catch a fish', 1)
    d('fill %d %d %d %d %d %d stone' % (min(x0, x1), y - 1, min(z0, z1), max(x0, x1), y - 1, max(z0, z1)), 0.2)
    d('fill %d %d %d %d %d %d air' % (min(x0, x1), y - 2, min(z0, z1), max(x0, x1), y - 2, max(z0, z1)), 0.2)
    d('kill @e[type=item,x=-105,y=121,z=-41,distance=..20]', 0.2)



# ---------------------------------------------------------------- spear


def case_spear():
    """Mob Kabob: a sprinting charge with an iron spear held out runs through five zombies in a row. Walking slowly
    through them first is too slow to hurt."""
    stage(it(0, 'iron_spear'))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    # Packed 0.6 apart, so one stab of the charge (2 to 4.8 blocks ahead) reaches four or five of them at once, as a run
    # into a crowd would; in a spaced-out line the first one slows the mannequin below the spear's damage speed.
    for i, k in enumerate(['zombie', 'husk', 'zombie', 'husk', 'zombie']):
        d('summon %s -105.5 121 %.2f {NoAI:1b,PersistenceRequired:1b,Tags:["p1"],Health:100f,attributes:[{id:"minecraft:max_health",base:100d}],%s}'
          % (k, -47.5 - 0.6 * i, HELMET), 0.1)
    look()
    log = act('[slot] 1, [use] 1.5s + [forwardSneak] 1.5')
    no('Mob Kabob (too slow)', 'adventure/spear_many_mobs', 0.3)
    home()
    log = act('[use] 3s + [forwardSprint] 12')
    print('   ' + log[-220:])
    expect('Mob Kabob', 'adventure/spear_many_mobs', 'Mob Kabob', 'Hit five mobs in the same Charge attack using the Spear', 2)
    clear_mobs()
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    home()


CASES = [case_crossbow, case_two_birds, case_arbalistic, case_trident, case_trident_cooldown, case_spyglass, case_bed, case_shield, case_wind_charge, case_deflect, case_mace,
         case_fishing, case_spear]

if __name__ == '__main__':
    want = sys.argv[1:]
    every = CASES
    run = [c for c in every if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
