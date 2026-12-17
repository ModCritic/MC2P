"""Advancement tests for Monsters Hunted, vaults, the dragon's respawn, raids and the omens. Same rules as
test_adv_phase0.py: the stage by command, the qualifying action only through the tools Claude uses, the award with its
chat line, and a near miss that must not award. Where vanilla needs a real player (in play, the local player does that
part; decided 2026-11-30), a dev endpoint or the dev player stands in for it, and the test says so.
Run from the repo: python3 -I dev/tests/test_adv_phase4.py [case ...]
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, it, look, home, expect, no, quiet, check, awarded, adv, blk, reply
from test_adv_phase1 import clear_mobs
from t import *

HELMET = 'equipment:{head:{id:"minecraft:leather_helmet",count:1}}'

# Monsters Hunted's 42, with where each stands so one swing reaches it: (f, u) from the mannequin's feet.
# 26.4 added the Frostbite (adventure/kill_all_mobs lists it): 42 kinds.
HUNTED = ['blaze', 'bogged', 'breeze', 'camel_husk', 'cave_spider', 'creaking', 'creeper', 'drowned', 'elder_guardian',
          'enderman', 'endermite', 'evoker', 'frostbite', 'ghast', 'guardian', 'hoglin', 'husk', 'magma_cube', 'parched', 'phantom',
          'piglin', 'piglin_brute', 'pillager', 'ravager', 'shulker', 'silverfish', 'skeleton', 'slime', 'spider',
          'stray', 'vex', 'vindicator', 'witch', 'wither', 'wither_skeleton', 'zoglin', 'zombie', 'zombie_horse',
          'zombie_nautilus', 'zombie_villager', 'zombified_piglin', 'ender_dragon']
AT = {'ghast': (3.5, 0), 'ravager': (2.5, 0), 'wither': (2.5, 0), 'ender_dragon': (4, 0), 'elder_guardian': (2.5, 0),
      'phantom': (2, 1), 'vex': (2, 1)}


def case_hunted_two():
    """Monsters Hunted for the zombie nautilus and the ender dragon alone (debugging)."""
    stage(it(0, 'netherite_sword'))
    global HUNTED
    keep = HUNTED
    HUNTED = ['zombie_nautilus', 'ender_dragon']
    try:
        hunt()
    finally:
        HUNTED = keep


def case_hunted():
    """Monsters Hunted: one swing each at all 42 kinds (1 health, held still); the award only after the last. The ender
    dragon goes last: its head has to be under the crosshair (Dragon.partOnCrosshair)."""
    stage(it(0, 'netherite_sword'))
    hunt()


def hunt():
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    for i, kind in enumerate(HUNTED):
        if kind == 'ender_dragon':
            no('Monsters Hunted (all but the dragon)', 'adventure/kill_all_mobs', 1)
        f, u = AT.get(kind, (2, 0))
        d('tp {m} -105.5 121 -41.5', 0.3)  # back on its spot: a hit or a death can push it
        x, y, z = -106, 121, -42
        extra = ',Invul:0' if kind == 'wither' else ''
        if kind == 'ender_dragon':
            # Hovering (phase 10), facing away; its parts only take their places in an AI tick, then it's held still.
            d('summon ender_dragon %.2f %d %.2f {DragonPhase:10,Health:1f,Tags:["p1"],Rotation:[180f,0f]}' % (x + 0.5, y + 1, z + 0.5 - f), 1.5)
            d('data merge entity @e[type=ender_dragon,tag=p1,limit=1] {NoAI:1b}', 0.5)
            # It drifts while hovering: stand 2.5 blocks south of its body, facing it.
            body = next((pt for pt in b('/dev/parts', {}).get('parts', []) if pt.startswith('body ')), None)
            if body:
                bx, by, bz = map(float, body.split()[1:])
                d('tp {m} %.2f 121 %.2f facing %.2f %.2f %.2f' % (bx, bz + 2.5 + 1.5, bx, by + 1, bz), 0.5)
                act('[pitch] 10')
        else:
            d('summon %s %.2f %d %.2f {NoAI:1b,PersistenceRequired:1b,Health:1f,Tags:["p1"],%s%s,Rotation:[0f,0f],active_effects:[{id:"minecraft:fire_resistance",duration:2000}]}'
              % (kind, x + 0.5, y + u, z + 0.5 - f, HELMET, extra), 0.4)
        look()
        log = act('[attack] 1 %s' % kind)
        print('   %-16s %s' % (kind, log.split('\n')[-1][:110]))
        d('kill @e[tag=p1]', 0.2)
        d('kill @e[type=item,x=-105,y=121,z=-41,distance=..20]', 0.1)
        d('kill @e[type=experience_orb,x=-105,y=121,z=-41,distance=..20]', 0.1)
    expect('Monsters Hunted', 'adventure/kill_all_mobs', 'Monsters Hunted', 'Kill one of every hostile monster', 4)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


def case_vault():
    """Under Lock and Key, Revaulting: a trial key in a vault gives its reward once; an ominous trial key in an ominous
    vault. A plain key in the ominous vault is refused and counts for neither, and the same vault twice gives nothing
    more. Vaults wake only for a player standing near (in play, the local player): the dev player stands there in
    survival (in creative the mod would treat the mannequin as creative too, and keep the key)."""
    stage(','.join([it(0, 'trial_key', 3), it(1, 'ominous_trial_key')]))
    d('setblock -106 121 -44 vault[facing=south]', 0.2)
    d('setblock -105 121 -44 vault[facing=south,ominous=true]{config:{key_item:{id:"minecraft:ominous_trial_key",count:1},'
      'loot_table:"minecraft:chests/trial_chambers/reward_ominous"}}', 0.2)
    d('gamemode survival @s', 0.2)
    d('tp @s -104.5 121 -40.2 facing -105.5 121.5 -44', 2.5)  # within the vaults' 4-block activation range
    print('   ' + str((blk(-106, 121, -44), blk(-105, 121, -44))))
    look()
    log = act('[slot] 1, [aimAt] 2 1 0, [use], [wait] 1')  # the plain key at the ominous vault (f2 r1 is x -105)
    print('   ' + log.split('\n')[-2][:120])
    no('Revaulting (plain key)', 'adventure/revaulting', 0.5)
    no('Under Lock and Key (ominous vault)', 'adventure/under_lock_and_key', 0)
    log = act('[aimAt] 2 0 0, [use], [wait] 1.5')  # the plain key at the plain vault (x -106)
    print('   ' + log.split('\n')[-2][:120])
    expect('Under Lock and Key', 'adventure/under_lock_and_key', 'Under Lock and Key', 'Unlock a Vault with a Trial Key', 2)
    check('the key went into the vault', any(x.endswith(': 2 trial_key') for x in inv() or []), inv())
    states = []
    for _ in range(24):  # its own unlocking and ejecting: one item every 20 ticks
        states.append((blk(-106, 121, -44) or '').split('vault_state=')[-1].rstrip(']'))
        if states[-1] in ('active', 'inactive') and 'ejecting' in states:
            break
        time.sleep(0.5)
    check('the vault went through unlocking and ejecting', 'ejecting' in states, sorted(set(states)))
    loot = b('/dev/items', {'x': -105.5, 'y': 122, 'z': -43.5, 'r': 5}).get('items', [])
    check('the vault threw out its reward', len(loot) > 0, loot)
    check('no minecart left behind', not any('minecart' in x for x in b('/dev/entities', {'x': -106, 'y': 121, 'z': -44, 'r': 4}).get('entities', [])),
          b('/dev/entities', {'x': -106, 'y': 121, 'z': -44, 'r': 4}))
    d('kill @e[type=item,x=-105,y=121,z=-43,distance=..6]', 0.3)
    keys = [x for x in inv() or [] if 'trial_key' in x]
    log = act('[aimAt] 2 0 0, [use], [wait] 1.5')
    again = b('/dev/items', {'x': -105.5, 'y': 122, 'z': -43.5, 'r': 4}).get('items', [])
    check('the same vault gives nothing twice', not again and keys == [x for x in inv() or [] if 'trial_key' in x], (again, keys))
    log = act('[slot] 2, [aimAt] 2 1 0, [use], [wait] 1.5')
    print('   ' + log.split('\n')[-2][:120])
    time.sleep(6)
    expect('Revaulting', 'adventure/revaulting', 'Revaulting', 'Unlock an Ominous Vault with an Ominous Trial Key', 2)
    d('kill @e[type=item,x=-105,y=121,z=-43,distance=..6]', 0.3)
    d('fill -106 121 -44 -105 121 -44 air', 0.2)
    d('gamemode spectator @s', 0.2)
    d('tp @s -101.5 123 -29.5', 0.3)


def case_respawn():
    """The End... Again...: with the dragon dead, crystals on the exit portal's four sides. Three are set by command,
    the mannequin places the fourth with [use]; the respawn starts when a player places a crystal (in play, the local
    player; /dev/dragonfight respawn stands in). The award comes when the new dragon appears, not before."""
    from test_adv_phase1 import guard
    stage(it(0, 'end_crystal', 2))
    fight = b('/dev/dragonfight', {}).get('fight', {})
    check('the dragon is dead and the exit portal is there', fight.get('dragon_killed') and fight.get('exit_portal_location'), fight)
    px, py, pz = fight.get('exit_portal_location', [0, 61, 0])
    guard()
    d('execute in minecraft:the_end run fill %d %d %d %d %d %d end_stone' % (px - 1, py, pz + 4, px + 1, py, pz + 6), 0.3)
    d('execute in minecraft:the_end run tp {m} %.1f %d %.1f' % (px + 0.5, py + 1, pz + 5.5), 0.5)  # the mannequin first
    d('execute in minecraft:the_end run tp @s %.1f %d %.1f facing %d %d %d' % (px + 7.5, py + 5, pz + 9.5, px, py + 1, pz), 4)
    for dx, dz in ((3, 0), (-3, 0), (0, -3)):
        d('execute in minecraft:the_end run summon end_crystal %.1f %d %.1f {ShowBottom:0b}' % (px + dx + 0.5, py + 1, pz + dz + 0.5), 0.2)
    act('[face north] + [pitch] 0')
    look()
    log = act('[slot] 1, [aimAt] 2 0 -1, [use], [wait] 1')  # the bedrock rim 3 south of the middle
    print('   ' + log.split('\n')[-2][:120])
    no('The End... Again... (crystals only)', 'end/respawn_dragon', 1)
    print('   respawning: %s' % b('/dev/dragonfight', {'respawn': True}).get('fight', {}).get('respawn_stage'))
    expect('The End... Again...', 'end/respawn_dragon', 'The End... Again...', 'Respawn the Ender Dragon', 90)
    d('execute in minecraft:the_end run kill @e[type=ender_dragon]', 12)  # dead again for the next run (its death takes 10 s)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)  # the mannequin first, then the player
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 3)
    d('effect clear {m}', 0.1)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


def raiders():
    return [x for x in b('/dev/entities', {'x': -105.5, 'y': 100, 'z': -41.5, 'r': 120}).get('entities', [])
            if x.split(' ')[0] in ('pillager', 'vindicator', 'evoker', 'witch', 'ravager', 'illusioner')]


def case_raid():
    """Hero of the Village: in a raid the local player started (Bad Omen II in a village, the dev player), the mannequin
    kills one raider of the first wave; the rest die by command, which makes no hero. The award and the effect come when
    the raid's bar turns to victory, not before."""
    stage(it(0, 'netherite_sword'))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)  # raiders leave an invulnerable entity alone
    was = reply('difficulty', 'commands.difficulty.query')
    d('difficulty easy', 0.2)  # three waves
    # A village: a raid stops at once where ServerLevel.isVillage is false, which wants village POIs a villager has
    # claimed (PoiManager.isVillageCenter, IS_OCCUPIED). Three beds and a bell, three villagers raiders can't hurt.
    d('setblock -105 121 -36 bell', 0.3)
    for x in (-100, -98, -96):
        d('setblock %d 121 -35 red_bed[facing=north,part=foot]' % x, 0.1)
        d('setblock %d 121 -36 red_bed[facing=north,part=head]' % x, 0.1)
        d('summon villager %d.5 121 -33.5 {Invulnerable:1b,PersistenceRequired:1b,Tags:["vl"]}' % x, 0.1)
    for _ in range(60):
        if b('/dev/raid', {'x': -105, 'y': 121, 'z': -36, 'check': True}).get('village'):
            break
        time.sleep(1)
    check('the beds and bell count as a village', b('/dev/raid', {'x': -105, 'y': 121, 'z': -36, 'check': True}).get('village'))
    # The local player's part through vanilla's own path: the dev player, in survival in the village, with Bad Omen II.
    # Vanilla turns it into Raid Omen II (BadOmenMobEffect) and starts a raid at level 2 when that runs out (30 s),
    # which the mod reads from the local player's own effects for the hero effect's level.
    d('gamemode survival @s', 0.2)
    d('tp @s -101.5 121 -36.5', 0.3)
    d('effect give @s resistance 120 4 true', 0.1)
    d('effect give @s bad_omen 60 1', 1)
    started = False
    for _ in range(45):
        if any('raid' in x.lower() for x in b('/dev/bossbars', {}).get('bars', [])):
            started = True
            break
        time.sleep(1)
    check('the raid started from the Raid Omen', started)
    d('gamemode spectator @s', 0.2)
    d('tp @s -101.5 123 -29.5', 0.3)
    killed_one = False
    start = time.time()
    while time.time() - start < 240:
        b('/dev/unpause', {})
        if awarded('adventure/hero_of_the_village'):
            break
        r = raiders()
        if r and not killed_one:
            time.sleep(1)
            d('tp @e[type=#minecraft:raiders,type=!ravager,type=!witch,limit=1,sort=random] -105.5 121 -43.5 0 0', 0.2)
            d('data merge entity @e[type=#minecraft:raiders,x=-105.5,y=121,z=-43.5,distance=..1,limit=1] {NoAI:1b,Health:1f}', 0.4)
            look()
            log = act('[attack] 1 pillager or vindicator or evoker')
            print('   ' + log.split('\n')[-1][:120])
            killed_one = 'died' in log
            if killed_one:
                no('Hero of the Village (raid still on)', 'adventure/hero_of_the_village', 1)
        elif r:
            d('kill @e[type=#minecraft:raiders]', 0.2)
        time.sleep(2)
    print('   %.0f s' % (time.time() - start))
    expect('Hero of the Village', 'adventure/hero_of_the_village', 'Hero of the Village', 'Successfully defend a village from a raid', 5)
    check('the Hero of the Village effect at the omen\'s level (II)', any(x.startswith('hero_of_the_village 2 ') for x in b('/dev/effects', {}).get('effects', [])),
          b('/dev/effects', {}))
    d('setblock -105 121 -36 air', 0.2)
    d('fill -100 121 -36 -96 121 -35 air', 0.2)
    d('kill @e[tag=vl]', 0.2)
    d('kill @e[type=#minecraft:raiders]', 0.2)
    d('difficulty %s' % (was.split()[-1].lower() if was else 'normal'), 0.2)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    d('effect clear {m}', 0.1)


def effects_now():
    return {x.split(' ')[0] for x in b('/dev/effects', {}).get('effects', [])}


def wait_effect(name, secs):
    for _ in range(int(secs * 2)):
        if name in effects_now():
            return True
        time.sleep(0.5)
    return False


OMEN = ',components:{"minecraft:ominous_bottle_amplifier":0}'
# Each comes from a source with its own passing test (the cocktail, effect_sources, the raid, potions and food).
BY_COMMAND = ['fire_resistance', 'infested', 'invisibility', 'jump_boost', 'night_vision', 'oozing', 'poison', 'regeneration',
              'resistance', 'slow_falling', 'slowness', 'speed', 'strength', 'water_breathing', 'weakness', 'weaving',
              'wind_charged', 'absorption', 'blindness', 'breath_of_the_nautilus', 'conduit_power', 'darkness', 'dolphins_grace',
              'glowing', 'haste', 'hero_of_the_village', 'hunger', 'mining_fatigue', 'nausea', 'wither', 'freezing', 'levitation']
# 26.4 added Freezing (nether/all_effects lists it): 35 effects, 32 of them by command. Levitation stays last.


def case_all_effects():
    """How Did We Get Here?: all 35 effects at once (26.4 added Freezing). The omens go through the mod: an ominous bottle
    gives Bad Omen, a trial spawner that sees it turns it into Trial Omen (and turns ominous), a second bottle, a village
    turns Bad Omen into Raid Omen, and a third bottle outside it. The other 32 by command within Raid Omen's 30 s; one
    short doesn't count."""
    stage(','.join(it(i, 'ominous_bottle', 1, OMEN) for i in range(3)))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    act('[slot] 1, [use]')
    check('the ominous bottle gives Bad Omen', wait_effect('bad_omen', 4), effects_now())
    d('setblock -105 121 -48 trial_spawner', 0.3)
    check('a trial spawner that sees it turns it into Trial Omen', wait_effect('trial_omen', 6) and 'bad_omen' not in effects_now(), effects_now())
    time.sleep(1)
    check('and the spawner turns ominous', 'ominous=true' in (blk(-105, 121, -48) or ''), blk(-105, 121, -48))
    act('[slot] 2, [use]')
    check('Bad Omen again beside Trial Omen', wait_effect('bad_omen', 4), effects_now())
    d('setblock -103 121 -38 bell', 0.1)
    d('setblock -101 121 -37 red_bed[facing=north,part=foot]', 0.1)
    d('setblock -101 121 -38 red_bed[facing=north,part=head]', 0.1)
    d('summon villager -99.5 121 -36.5 {Invulnerable:1b,Tags:["vl"]}', 0.3)
    for _ in range(40):  # a village once the villager has claimed the bed or the bell (occupied POIs)
        if b('/dev/raid', {'x': -105, 'y': 121, 'z': -41, 'check': True}).get('village'):
            break
        time.sleep(1)
    check('in the village Bad Omen turns into Raid Omen', wait_effect('raid_omen', 12) and 'bad_omen' not in effects_now(), effects_now())
    d('kill @e[tag=vl]', 0.1)
    d('fill -103 121 -38 -101 121 -37 air', 0.3)  # the village gone, so the next Bad Omen stays
    act('[slot] 3, [use]')
    check('Bad Omen beside Trial Omen and Raid Omen', wait_effect('bad_omen', 4), effects_now())
    for e in BY_COMMAND[:-1]:
        d('effect give {m} minecraft:%s 120 0 true' % e, 0.05)
    no('How Did We Get Here? (all but one)', 'nether/all_effects', 3)
    d('effect give {m} minecraft:levitation 10 0 true', 0.1)
    expect('How Did We Get Here?', 'nether/all_effects', 'How Did We Get Here?', 'Have every effect applied at the same time', 4)
    print('   %d effects: %s' % (len(effects_now()), sorted(effects_now())))
    d('effect clear {m}', 0.2)
    d('setblock -105 121 -48 air', 0.2)
    d('tp {m} -105.5 121 -41.5', 0.3)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


def case_goes_around():
    """What Goes Around Comes Around (added in 26.4): a Frostbite killed by an ice ball the mannequin threw. Each mob stands
    still 3 blocks north at 1 health, so one ice ball (2 damage at throwing speed, IceBall.getDamage, about 1.9 through a
    zombie's natural armor) is the killing blow.
    Near miss first: a zombie killed the same way."""
    aid = 'adventure/what_goes_around_comes_around'
    stage('{Slot:0b,id:"minecraft:ice_ball",count:16}')

    def mobs():
        r = b('/dev/mobs', {'x': -105.5, 'y': 121, 'z': -44.5, 'r': 2})
        return r['mobs'] if 'mobs' in r else None  # None: the game didn't answer, which must never pass as "gone"

    for kind, near_miss in (('zombie', True), ('frostbite', False)):
        # Nothing left from before that could hit a 1-health mob first: in one full run the frostbite's kill wasn't the
        # mannequin's (2026-12-17; the cause wasn't caught, and the earlier cases here start a raid and a hoglin hunt).
        d('kill @e[type=!player,type=!mannequin,type=!item_frame,type=!glow_item_frame,type=!painting,type=!armor_stand,'
          'type=!marker,type=!block_display,type=!item_display,type=!text_display,type=!interaction,'
          'x=-105.5,y=121,z=-44.5,distance=..32]', 1.2)
        d('summon minecraft:%s -105.5 121 -44.5 {NoAI:1b,Health:1f,PersistenceRequired:1b,Rotation:[180f,0f],'
          'active_effects:[{id:"minecraft:fire_resistance",duration:2000,show_particles:0b}]}' % kind, 1.0)
        # Fire resistance: zombies burn in daylight even with NoAI, and at 1 health the sun killed them before the ice
        # ball could (2026-12-16).
        before = mobs()
        check('a %s stands there at 1 health' % kind, before == ['%s 1.0/%s' % (kind, before[0].split('/')[-1])] if before else False, before)
        act('[use]')
        time.sleep(1.5)
        after = mobs()
        # gone, or at 0 health in its death animation (listed for another second)
        check('the ice ball killed the %s' % kind, after is not None and all(m.split()[-1].startswith('0.0/') for m in after), after)
        if near_miss:
            no('What Goes Around Comes Around, a zombie', aid)
    expect('What Goes Around Comes Around', aid, 'What Goes Around Comes Around', 'Kill a Frostbite using an Ice Ball', 4)


CASES = [case_hunted, case_vault, case_respawn, case_raid, case_all_effects, case_goes_around]
DEBUG = [case_hunted_two]

if __name__ == '__main__':
    want = sys.argv[1:]
    run = [c for c in CASES + DEBUG if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
