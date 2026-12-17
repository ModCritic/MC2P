"""Advancement tests for smithing and the decorated pot, the wither, beacons, trading, riding, potion effects and the
effects vanilla gives only players, and quiet sneaking. Same rules as test_adv_phase0.py: the stage by command, the
qualifying action only through the tools Claude uses, the award with its chat line, and a near miss that must not award.
Run from the repo: python3 -I dev/tests/test_adv_phase3.py [case ...]
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, it, look, home, expect, no, quiet, check, awarded, adv, blk, reply, step_up
from test_adv_phase1 import summon, clear_mobs
from t import *


def smith(slot, template=None, addition=None):
    body = {'action': 'smith', 'slot': slot}
    if template:
        body['template'] = template
    if addition:
        body['addition'] = addition
    return b('/inventory', body).get('result', '') or str(b('/inventory', {}))


def slot_of(name):
    for x in inv() or []:
        where, rest = x.split(': ', 1)
        if rest.split(' ')[1] == name:
            n = int(where.split(' ')[1])
            return n
    return None


EXCLUSIVE = ['rib', 'silence', 'snout', 'spire', 'tide', 'vex', 'ward', 'wayfinder']


def case_smithing():
    """Serious Dedication, Cover Me in Debris, Crafting a New Look, Smithing with Style: the smith action at a smithing
    table upgrades diamond gear to netherite and trims armor. Away from the table nothing happens."""
    kit = [it(0, 'diamond_hoe'), it(1, 'netherite_upgrade_smithing_template', 5), it(2, 'netherite_ingot', 5)]
    kit += [it(3 + i, 'diamond_' + p) for i, p in enumerate(['helmet', 'chestplate', 'leggings', 'boots'])]
    stage(','.join(kit))
    r = b('/inventory', {'action': 'smith', 'slot': 1})
    check('no smithing table: refused', 'smithing table' in str(r), r)
    no('Serious Dedication', 'husbandry/obtain_netherite_hoe', 0.3)
    d('setblock -106 121 -43 smithing_table', 0.4)
    r = b('/inventory', {'action': 'smith', 'slot': 1})
    print('   ', r)
    expect('Serious Dedication', 'husbandry/obtain_netherite_hoe', 'Serious Dedication', 'Use a Netherite Ingot to upgrade a Hoe, and then reevaluate your life choices', 3)
    for p in ['helmet', 'chestplate', 'leggings']:
        b('/inventory', {'action': 'smith', 'slot': slot_of('diamond_' + p)})
    no('Cover Me in Debris (three of four)', 'nether/netherite_armor', 0.5)
    b('/inventory', {'action': 'smith', 'slot': slot_of('diamond_boots')})
    expect('Cover Me in Debris', 'nether/netherite_armor', 'Cover Me in Debris', 'Get a full suit of Netherite armor', 3)
    # Trims: eight pieces of armor, each with one of the exclusive templates and an iron ingot.
    kit = [it(i, 'iron_chestplate') for i in range(8)] + [it(8 + i, t + '_armor_trim_smithing_template') for i, t in enumerate(EXCLUSIVE)]
    kit += [it(16, 'iron_ingot', 16)]
    stage(','.join(kit))
    d('setblock -106 121 -43 smithing_table', 0.4)
    no('Crafting a New Look', 'adventure/trim_with_any_armor_pattern', 0.3)
    for i, t in enumerate(EXCLUSIVE):
        r = b('/inventory', {'action': 'smith', 'slot': i + 1, 'template': t + '_armor_trim_smithing_template'})
        print('   ', r.get('result', r))
        if i == 0:
            expect('Crafting a New Look', 'adventure/trim_with_any_armor_pattern', 'Crafting a New Look', 'Craft trimmed armor at a Smithing Table', 3)
        if i == len(EXCLUSIVE) - 2:
            no('Smithing with Style (seven of eight)', 'adventure/trim_with_all_exclusive_armor_patterns', 0.5)
    expect('Smithing with Style', 'adventure/trim_with_all_exclusive_armor_patterns', 'Smithing with Style',
           'Apply these smithing templates at least once: Spire, Snout, Rib, Ward, Silence, Vex, Tide, Wayfinder', 3)
    d('setblock -106 121 -43 air', 0.2)


def case_pot():
    """Careful Restoration: four sherds at a crafting table make a decorated pot. Three sherds and a brick first don't."""
    stage(','.join([it(0, 'angler_pottery_sherd'), it(1, 'archer_pottery_sherd'), it(2, 'arms_up_pottery_sherd'), it(3, 'brick'),
                    it(4, 'blade_pottery_sherd')]))
    d('setblock -106 121 -43 crafting_table', 0.4)
    d('data modify storage mc2p:inv/{m} items[{Slot:4b}].count set value 0', 0.1)  # hold the fourth sherd back
    d('data remove storage mc2p:inv/{m} items[{Slot:4b}]', 0.2)
    b('/inventory', {'action': 'resync'})
    time.sleep(1)
    r = b('/craft', {'item': 'decorated_pot'})
    print('   ', r)
    no('Careful Restoration (a brick in it)', 'adventure/craft_decorated_pot_using_only_sherds', 0.5)
    d('data modify storage mc2p:inv/{m} items append value {Slot:5b,id:"minecraft:blade_pottery_sherd",count:1}', 0.1)
    d('data modify storage mc2p:inv/{m} items append value {Slot:6b,id:"minecraft:brewer_pottery_sherd",count:1}', 0.1)
    d('data modify storage mc2p:inv/{m} items append value {Slot:7b,id:"minecraft:burn_pottery_sherd",count:1}', 0.1)
    d('data modify storage mc2p:inv/{m} items append value {Slot:8b,id:"minecraft:danger_pottery_sherd",count:1}', 0.2)
    b('/inventory', {'action': 'resync'})
    time.sleep(1)
    r = b('/craft', {'item': 'decorated_pot'})
    print('   ', r)
    expect('Careful Restoration', 'adventure/craft_decorated_pot_using_only_sherds', 'Careful Restoration', 'Make a Decorated Pot out of 4 Pottery Sherds', 3)
    d('setblock -106 121 -43 air', 0.2)


def t_shape(missing_arm=False):
    """A soul sand T 3 ahead (base u0, arms u1 along r -1..1) with skulls on the left and middle arms."""
    pts = []
    x, y, z = cell(3, 0, 0)
    d('setblock %d %d %d soul_sand' % (x, y, z), 0.05)
    for r in (-1, 0, 1):
        ax, ay, az = cell(3, r, 1)
        if not (missing_arm and r == 1):
            d('setblock %d %d %d soul_sand' % (ax, ay, az), 0.05)
        if r != 1:
            sx, sy, sz = cell(3, r, 2)
            d('setblock %d %d %d wither_skeleton_skull' % (sx, sy, sz), 0.05)
        pts.append((ax, ay, az))
    return pts


def case_wither():
    """Withering Heights: the mannequin sets the last wither skeleton skull on a soul sand T and the wither forms. On a
    T missing an arm, nothing forms."""
    stage(it(0, 'wither_skeleton_skull', 2))
    d('difficulty normal', 0.1)
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    for missing, last in ((True, False), (False, True)):
        d('fill -108 121 -46 -103 124 -44 air', 0.2)
        home()
        t_shape(missing)
        # Beside the right arm, on a block level with it, so the eyes look down onto its top face (aimed at from the
        # front, the ray meets the arm's south face first and the skull goes on its side, seen 2026-12-02).
        sx, sy, sz = cell(3, 2, 1)
        d('setblock %d %d %d stone' % (sx, sy, sz), 0.1)
        d('tp {m} %.1f %d %.1f' % (sx + 0.5, sy + 1, sz + 0.5), 0.5)
        act('[face north] + [pitch] 0')
        look()
        log = act('[slot] 1, [aimAt] 0 -1 -1, [use], [wait] 1.5')
        print('   ' + log[-140:])
        if not last:
            no('Withering Heights (an arm missing)', 'nether/summon_wither', 0.5)
    expect('Withering Heights', 'nether/summon_wither', 'Withering Heights', 'Summon the Wither', 3)
    n = b('/dev/mobs', {'x': -106, 'y': 123, 'z': -44, 'r': 6}).get('mobs', [])
    check('a wither formed', any(x.startswith('wither') and not x.startswith('wither_') for x in n), n)
    d('kill @e[type=wither]', 0.3)
    d('kill @e[type=wither_skull]', 0.1)
    d('fill -108 121 -46 -103 124 -44 air', 0.2)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    home()


def pyramid(cx, cz, top_y, layers):
    for i in range(layers):
        r = i + 1
        d('fill %d %d %d %d %d %d iron_block' % (cx - r, top_y - i, cz - r, cx + r, top_y - i, cz + r), 0.1)


def case_beacon():
    """Bring Home the Beacon and Beaconator: a beacon set on a full four-layer iron pyramid turns on at level 4. One on a
    pyramid missing a corner of its first layer stays off."""
    stage(it(0, 'beacon', 2))
    cx, cz = -106, -49
    d('fill %d 121 %d %d 125 %d air' % (cx - 5, cz - 5, cx + 5, cz + 5), 0.2)
    pyramid(cx, cz, 124, 4)
    d('setblock %d 124 %d air' % (cx - 1, cz - 1), 0.1)  # the top layer missing a corner: no level at all
    # On the top layer, one block south of its middle (z + 2.5 is past the layer's edge: it drops a level and aims
    # into the pyramid, seen 2026-12-02).
    d('tp {m} %.1f 125 %.1f' % (cx + 0.5, cz + 1.5), 0.5)
    act('[face north] + [pitch] 0')
    look()
    log = act('[slot] 1, [aimAt] 1 0 -1, [use], [wait] 5')
    print('   ' + log[-120:])
    no('Bring Home the Beacon (incomplete)', 'nether/create_beacon', 0.5)
    d('setblock %d 125 %d air' % (cx, cz), 0.1)
    d('setblock %d 124 %d iron_block' % (cx - 1, cz - 1), 0.3)
    look()
    log = act('[aimAt] 1 0 -1, [use], [wait] 5')
    print('   ' + log[-120:])
    expect('Bring Home the Beacon', 'nether/create_beacon', 'Bring Home the Beacon', 'Construct and place a Beacon', 4)
    expect('Beaconator', 'nether/create_full_beacon', 'Beaconator', 'Bring a Beacon to full power', 2)
    d('fill %d 121 %d %d 125 %d air' % (cx - 5, cz - 5, cx + 5, cz + 5), 0.2)
    d('fill %d 120 %d %d 120 %d stone' % (cx - 5, cz - 5, cx + 5, cz + 5), 0.2)


# ---------------------------------------------------------------- trading


def villager_offers(tag='p1'):
    r = reply('data get entity @e[type=villager,tag=%s,limit=1] Offers' % tag, 'commands.data.entity.query')
    return r


def trade_kit():
    return ','.join([it(0, 'paper', 64), it(1, 'emerald', 64), it(2, 'book', 16), it(3, 'paper', 64)])


def case_trade():
    """What a Deal! and Star Trader: [use] on a librarian with no offers rolls them as vanilla would (2 of its level 1
    trades) and lists them; the trade action pays and receives; enough trades level it up with new offers. Just looking
    at the trades doesn't count; neither does trading below y 319."""
    stage(trade_kit())
    summon('villager', 2, 0, 'VillagerData:{profession:"minecraft:librarian",level:1,type:"minecraft:plains"}')
    look()
    check('it starts with no offers', 'Recipes' not in villager_offers(), villager_offers()[-120:])
    log = act('[aimAt] 2 0 1, [use], [wait] 3')
    print('   ' + log[-120:])
    offers = villager_offers()
    print('   offers: ' + offers[-300:])
    check('two level 1 trades were rolled', offers.count('buy:') == 2, offers[-200:])
    no('What a Deal!', 'adventure/trade', 0.5)
    results = []
    for slot in (1, 2, 1, 2, 1, 2, 1, 2):
        r = b('/inventory', {'action': 'trade', 'slot': slot})
        results.append(str(r.get('result', r))[:90])
        time.sleep(0.6)
    print('   ' + ' | '.join(results))
    expect('What a Deal!', 'adventure/trade', 'What a Deal!', 'Successfully trade with a Villager', 3)
    no('Star Trader (at y 121)', 'adventure/trade_at_world_height', 0.3)
    lvl = reply('data get entity @e[type=villager,tag=p1,limit=1] VillagerData.level', 'commands.data.entity.query')
    check('it reached level 2 with new trades (%s)' % lvl[-6:], lvl.strip().endswith('2'), villager_offers()[-200:])
    # Star Trader: the same at the top of the world.
    d('fill -110 318 -46 -100 318 -36 stone', 0.3)
    d('tp @e[type=villager,tag=p1] -105.5 319 -43.5', 0.3)
    d('tp {m} -105.5 319 -41.5', 0.3)
    d('tp @s -101.5 321 -38.5', 2)
    act('[face north] + [pitch] 0')
    look()
    act('[aimAt] 2 0 1, [use], [wait] 2')
    r = b('/inventory', {'action': 'trade', 'slot': 1})
    print('   ' + str(r)[:160])
    expect('Star Trader', 'adventure/trade_at_world_height', 'Star Trader', 'Trade with a Villager at the build height limit', 3)
    clear_mobs()
    d('fill -110 318 -46 -100 318 -36 air', 0.2)
    home()


def vehicle():
    return b('/dev/where', {}).get('vehicle')


def case_riding():
    """Whatever Floats Your Goat!, This Boat Has Legs, Feels Like Home: [use] on a boat gets in, and with a goat aboard
    it counts (alone it doesn't); [sneak] gets out. A saddle goes on a strider; the warped fungus on a stick does nothing
    off it, and while riding [use] boosts and wears the stick. Holding it, the strider walks where the mannequin looks:
    50 blocks across a lava channel in the Overworld."""
    stage(','.join([it(0, 'saddle'), it(1, 'warped_fungus_on_a_stick'), it(2, 'stick')]))
    d('effect give {m} fire_resistance 300 0 true', 0.1)
    x, y, z = P.cell(2, 0, 0)
    d('summon oak_boat %.1f %d %.1f {Tags:["p1"],Rotation:[180f,0f]}' % (x + 0.5, y, z + 0.5), 0.5)
    look()
    print('   ' + act('[slot] 3, [aimAt] 2 0 0, [use], [wait] 1'))
    check('in the boat', vehicle() == 'oak_boat', vehicle())
    no('Whatever Floats Your Goat! (alone)', 'husbandry/ride_a_boat_with_a_goat', 0.5)
    print('   ' + act('[forward] 1, [wait] 0.5'))
    print('   ' + act('[sneak] 0.5, [wait] 0.5'))
    check('out of the boat', vehicle() is None, vehicle())
    clear_mobs()
    d('kill @e[type=oak_boat]', 0.2)
    home()
    d('summon oak_boat %.1f %d %.1f {Tags:["p1"],Rotation:[180f,0f],Passengers:[{id:"minecraft:goat",Tags:["p1"]}]}' % (x + 0.5, y, z + 0.5), 0.5)
    look()
    # The goat sits in the middle of the boat: aim at the boat's near edge, as a player would.
    print('   ' + act('[aimAt] 1 0 0, [use], [wait] 1'))
    expect('Whatever Floats Your Goat!', 'husbandry/ride_a_boat_with_a_goat', 'Whatever Floats Your Goat!', 'Get in a Boat and float with a Goat', 2)
    act('[sneak] 0.5, [wait] 0.5')
    d('kill @e[type=oak_boat]', 0.2)
    clear_mobs()

    # A lava channel 4 wide and 73 long in the arena's west half, on a stone bed so it can't run out under the platform.
    d('fill -131 119 -79 -126 119 -5 stone', 0.3)
    d('fill -130 120 -78 -127 120 -6 lava', 0.5)
    # And nothing above it: a glass wall other tests left across the channel at z -33 stopped the strider there, 15 blocks
    # short of the advancement (2026-12-16).
    d('fill -131 121 -79 -126 126 -5 air', 0.5)
    d('tp {m} -125.5 121 -9.5', 0.4)
    d('tp @s -121.5 126 -30.5 facing -128.5 121 -9.5', 0.5)
    # Held still (NoAI) while it gets its saddle and its rider: a strider wanders, and the aim is at a cell.
    d('summon strider -128.5 121 -9.5 {Tags:["p1"],Rotation:[180f,0f],NoAI:1b}', 0.8)
    act('[face west] + [pitch] 0')
    look()
    print('   ' + act('[slot] 1, [aimAt] 3 0 0, [use], [wait] 0.5'))
    print('   ' + act('[slot] 2, [pitch] 60, [use], [wait] 0.5'))
    no('This Boat Has Legs (not riding)', 'nether/ride_strider', 0.3)
    act('[pitch] 0')
    look()
    # On with the plain stick: with the fungus stick in hand it would walk off west at once, as it does for a player.
    print('   ' + act('[slot] 3, [aimAt] 3 0 0, [use], [wait] 1'))
    check('on the strider', vehicle() == 'strider', vehicle())
    d('data merge entity @e[type=strider,limit=1] {NoAI:0b}', 0.2)
    print('   ' + act('[face north] + [pitch] 0, [slot] 2, [wait] 2'))
    p0 = b('/dev/where', {})
    no('Feels Like Home (a few blocks)', 'nether/ride_strider_in_overworld_lava', 0)
    print('   ' + act('[use]'))
    expect('This Boat Has Legs', 'nether/ride_strider', 'This Boat Has Legs', 'Ride a Strider with a Warped Fungus on a Stick', 2)
    check('the stick took wear', any('warped_fungus_on_a_stick (99/100' in x for x in (inv() or [])), inv())
    expect('Feels Like Home', 'nether/ride_strider_in_overworld_lava', 'Feels Like Home', "Take a Strider for a loooong ride on a lava lake in the Overworld", 25)
    p1 = b('/dev/where', {})
    print('   rode from z %.1f to z %.1f' % (p0.get('z', 0), p1.get('z', 0)))
    act('[sneak] 0.5, [wait] 0.5')
    d('tp {m} -105.5 121 -41.5', 0.4)
    clear_mobs()
    d('kill @e[type=strider]', 0.2)
    d('fill -130 120 -78 -127 120 -6 stone', 0.5)
    d('fill -131 119 -79 -126 119 -5 air', 0.3)
    d('effect clear {m}', 0.1)
    home()


def potion(slot, name):
    return it(slot, 'potion', 1, ',components:{"minecraft:potion_contents":{potion:"minecraft:%s"}}' % name)


# The 18 effects of A Furious Cocktail, longest-lasting first: all must be on at once, and turtle master's resistance
# lasts 40 s (long), poison and regeneration 90 s.
COCKTAIL = ['long_fire_resistance', 'infested', 'long_invisibility', 'long_leaping', 'long_night_vision', 'oozing',
            'long_swiftness', 'long_strength', 'long_water_breathing', 'weaving', 'wind_charged', 'long_slow_falling',
            'long_slowness', 'long_weakness', 'long_poison', 'long_regeneration', 'long_freezing', 'long_turtle_master']
# 26.4 added Freezing (Potions.FREEZING; nether/all_potions lists it), so 18 potions; Turtle Master (the resistance) stays last.


def case_cocktail():
    """A Furious Cocktail: drinking all 18 potions one after another, so every effect is on at the same time. Seventeen of
    them first (no resistance yet) doesn't count."""
    stage(','.join(potion(i, n) for i, n in enumerate(COCKTAIL)))
    for i in range(len(COCKTAIL)):
        if i == len(COCKTAIL) - 1:
            no('A Furious Cocktail (all but the last)', 'nether/all_potions', 2)
        if i >= 9:  # the main inventory's next potion into the hotbar slot just emptied (a glass bottle swaps out)
            b('/inventory', {'action': 'move', 'from': i + 1, 'to': (i - 9) % 9 + 1})
        log = act('[slot] %d, [use]' % ((i if i < 9 else (i - 9) % 9) + 1))
        print('   %s: %s' % (COCKTAIL[i], log.split('\n')[-1][:80]))
    expect('A Furious Cocktail', 'nether/all_potions', 'A Furious Cocktail', 'Have every potion effect applied at the same time', 6)
    d('effect clear {m}', 0.1)


def pool():
    """A water strip 1 deep just north of the mannequin (f1 to f5, r-2 to r1), on a stone bed."""
    d('fill -108 119 -47 -104 119 -42 stone', 0.2)
    d('fill -107 120 -47 -104 120 -43 water', 0.4)


def unpool():
    """The strip back to floor. Only its own blocks: the home spot's floor (z -42) is outside the water, and clearing
    it drops the mannequin through the arena (seen 2026-12-02)."""
    d('fill -107 120 -47 -104 120 -43 stone', 0.2)
    d('fill -108 119 -47 -104 119 -42 air', 0.2)


def case_axolotl():
    """The Healing Power of Friendship!: finishing off a cod that an axolotl beside it hunts gives the mannequin
    regeneration from the axolotl (Axolotl.onStopAttacking). A cod killed with no axolotl near doesn't count."""
    stage(it(0, 'iron_sword'))
    pool()
    d('summon cod -105.5 120.2 -43.5 {NoAI:1b,Tags:["p1"]}', 0.4)
    act('[pitch] 45')  # the cod swims 2 blocks ahead and 2.4 below the eyes, out of a level view
    look()
    print('   ' + act('[attack] 2 cod'))
    no('The Healing Power of Friendship! (no axolotl)', 'husbandry/kill_axolotl_target', 1)
    d('summon cod -105.5 120.2 -43.5 {NoAI:1b,Tags:["p1"]}', 0.2)
    d('summon axolotl -104.5 120.2 -45.5 {NoAI:1b,Tags:["p1"]}', 0.4)
    act('[pitch] 45')
    look()
    print('   ' + act('[attack] 2 cod'))
    expect('The Healing Power of Friendship!', 'husbandry/kill_axolotl_target', 'The Healing Power of Friendship!', 'Team up with an Axolotl and win a fight', 3)
    check('regeneration from the axolotl', 'regeneration' in str(b('/dev/effects', {})), b('/dev/effects', {}))
    clear_mobs()
    unpool()


def has_effect(name, secs, every=0.5):
    for _ in range(int(secs / every) + 1):
        if any(x.startswith(name + ' ') for x in b('/dev/effects', {}).get('effects', [])):
            return True
        time.sleep(every)
    return False


def conduit_frame(cx, cy, cz):
    """ConduitBlockEntity.updateShape's frame: the three 5x5 rings around the conduit, 42 blocks (range 96)."""
    for ox in range(-2, 3):
        for oy in range(-2, 3):
            for oz in range(-2, 3):
                ax, ay, az = abs(ox), abs(oy), abs(oz)
                if (ax > 1 or ay > 1 or az > 1) and (ox == 0 and (ay == 2 or az == 2) or oy == 0 and (ax == 2 or az == 2) or oz == 0 and (ax == 2 or ay == 2)):
                    d('setblock %d %d %d prismarine' % (cx + ox, cy + oy, cz + oz), 0.02)


def case_effect_sources():
    """Effects vanilla only gives players, copied for the mannequin: a beacon's power (haste), a conduit's (in water), a
    warden's darkness, a dolphin's grace while swimming, an elder guardian's mining fatigue (within its 60 s clock)."""
    stage()
    pool()
    d('tp {m} -105.5 120 -43.5', 0.5)  # standing in the water strip
    check('no haste before the beacon', not has_effect('haste', 0))
    pyramid(-90, -41, 120, 1)
    d('setblock -90 121 -41 beacon', 0.3)
    d('data merge block -90 121 -41 {primary_effect:"minecraft:haste"}', 0.2)
    check('a beacon 15 blocks away gives haste', has_effect('haste', 8))
    d('fill -125 121 -45 -119 127 -39 glass', 0.3)
    d('fill -124 122 -44 -120 126 -40 water', 0.3)
    conduit_frame(-122, 124, -42)
    d('setblock -122 124 -42 conduit', 0.3)
    check('a conduit 17 blocks away gives conduit power in water', has_effect('conduit_power', 8))
    d('summon warden -105.5 121 -31.5 {NoAI:1b,Tags:["p1"]}', 0.3)
    check('a warden 12 blocks away brings darkness', has_effect('darkness', 8))
    d('kill @e[type=warden]', 0.2)
    # A swim needs water over the head (Player.updateSwimming), and the dolphin only joins a swimming player: the strip
    # two deep for this part, the mannequin on its floor.
    d('fill -108 118 -48 -103 119 -42 stone', 0.2)
    d('fill -107 119 -47 -104 119 -43 water', 0.4)
    d('tp {m} -105.5 119 -43.5', 0.6)
    d('summon dolphin -105.5 119.2 -46.5 {NoAI:1b,Tags:["p1"]}', 0.3)
    check('no grace before swimming', not has_effect('dolphins_grace', 1))
    act('[face north] + [pitch] 0, [forwardRun] 2')
    check('swimming beside a dolphin gives dolphin\'s grace', has_effect('dolphins_grace', 3))
    d('fill -108 118 -48 -103 118 -42 air', 0.2)
    d('fill -108 119 -48 -103 119 -42 stone', 0.2)  # back to the one-deep strip pool() made
    # A nautilus tamed by the mannequin (Owner): riding it, it breathes (AbstractNautilus.applyEffects).
    import uuid
    u = uuid.UUID(b('/status', {})['uuid']).int
    ints = [((u >> s) & 0xffffffff) for s in (96, 64, 32, 0)]
    ints = [i - (1 << 32) if i >= 1 << 31 else i for i in ints]
    d('kill @e[type=dolphin]', 0.2)
    d('tp {m} -105.5 120 -43.5', 0.4)  # back where it stood before the swim
    act('[face north]')
    d('summon nautilus -105.5 120.2 -45.5 {NoAI:1b,Tags:["p1"],Owner:[I;%d,%d,%d,%d]}' % tuple(ints), 0.4)
    act('[pitch] 30')
    look()
    print('   ' + act('[slot] 9, [aimAt] 2 0 0, [use], [wait] 1'))
    check('riding the nautilus', vehicle() == 'nautilus', vehicle())
    check('riding a nautilus gives its breath', has_effect('breath_of_the_nautilus', 4))
    act('[sneak] 0.5')
    d('summon elder_guardian -105.5 121 -75.5 {NoAI:1b,Tags:["p1"]}', 0.3)
    check('an elder guardian 32 blocks away brings mining fatigue within 61 s', has_effect('mining_fatigue', 62, 1))
    clear_mobs()
    d('fill -125 121 -45 -119 127 -39 air', 0.3)
    d('fill -91 120 -42 -89 120 -40 stone', 0.1)
    d('setblock -90 121 -41 air', 0.1)
    d('tp {m} -105.5 121 -41.5', 0.3)
    unpool()
    d('effect clear {m}', 0.1)


def case_sneak():
    """Sneak 100: sneaking past a sculk sensor doesn't set it off, and that's the advancement. Walking past first does
    set it off (its phase goes active) and doesn't count."""
    stage()
    d('setblock -102 121 -44 sculk_sensor', 0.5)  # 3.5 blocks east of the path north
    # Watched during the walk and just after: its active and cooldown phases (30 + 10 ticks) start mid-walk and are
    # over by the time a check after the walk looks (seen 2026-12-02).
    import threading
    walked = threading.Thread(target=lambda: act('[forward] 5'))
    walked.start()
    phases = []
    while walked.is_alive() or len(phases) < 12:
        phases.append(blk(-102, 121, -44) or '')
        time.sleep(0.15)
    walked.join()
    check('walking past sets the sensor off', any('phase=active' in p or 'phase=cooldown' in p for p in phases),
          [p.split('phase=')[1].split(',')[0] for p in phases if 'phase=' in p])
    no('Sneak 100 (walking)', 'adventure/avoid_vibration', 0.5)
    time.sleep(3)  # its active and cooldown phases (30 + 10 ticks)
    home()
    time.sleep(1.5)
    import threading
    done = []
    walker = threading.Thread(target=lambda: done.append(act('[forwardSneak] 5')))
    walker.start()
    phases = []
    while walker.is_alive():  # watched all the way past, not just after
        phases.append(blk(-102, 121, -44) or '')
        time.sleep(0.15)
    walker.join()
    print('   ' + (done[0] if done else ''))
    check('sneaking past leaves it quiet', len(phases) > 5 and all('phase=inactive' in p for p in phases), [p.split('phase=')[1].split(',')[0] for p in phases])
    expect('Sneak 100', 'adventure/avoid_vibration', 'Sneak 100', "Sneak near a Sculk Sensor or Warden to prevent it from detecting you", 2)
    d('setblock -102 121 -44 air', 0.2)
    home()


CASES = [case_smithing, case_pot, case_wither, case_beacon, case_trade, case_riding, case_cocktail, case_axolotl, case_effect_sources, case_sneak]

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
