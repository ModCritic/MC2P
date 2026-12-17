"""Advancement tests for items used on blocks and mobs, breeding and taming, XP and enchanting, player-only kill loot,
and the Nether and the End. Same rules as test_adv_phase0.py: the stage by command, the qualifying action only
through the tools Claude uses, the award with its chat line, and a near miss that must not award.
Run from the repo: python3 -I dev/tests/test_adv_phase1.py [case ...]
"""
import os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, it, look, home, expect, no, quiet, check, awarded, adv, blk, reply, step_up, nums, spectate
import math
from t import *


def results():
    return P.results


# ---------------------------------------------------------------- part 1: items used on blocks


def case_wax():
    """Wax On and Wax Off: honeycomb on copper, then an axe on the waxed copper. Honeycomb on stone first."""
    stage(','.join([it(0, 'honeycomb', 4), it(1, 'iron_axe')]))
    put(2, 0, 0, 'stone')
    act('[aimAt] 2 0 0, [use]')
    no('Wax On', 'husbandry/wax_on')
    put(2, 0, 0, 'copper_block')
    act('[aimAt] 2 0 0, [use]')
    expect('Wax On', 'husbandry/wax_on', 'Wax On', 'Apply Honeycomb to a Copper block!')
    check('the copper is waxed', blk(*cell(2, 0, 0)) == 'waxed_copper_block', blk(*cell(2, 0, 0)))
    act('[slot] 2, [aimAt] 2 0 0, [use]')
    expect('Wax Off', 'husbandry/wax_off', 'Wax Off', 'Scrape Wax off of a Copper block!')
    check('the wax is off', blk(*cell(2, 0, 0)) == 'copper_block', blk(*cell(2, 0, 0)))


def case_bulb():
    """Lighten Up: scraping a lit oxidized copper bulb with an axe; an unlit one first."""
    stage(it(0, 'iron_axe'))
    put(2, 0, 0, 'oxidized_copper_bulb[lit=false]')
    act('[aimAt] 2 0 0, [use]')
    no('Lighten Up', 'adventure/lighten_up')
    check('an unlit bulb still scrapes', blk(*cell(2, 0, 0)).startswith('weathered_copper_bulb'), blk(*cell(2, 0, 0)))
    put(2, 0, 0, 'oxidized_copper_bulb[lit=true]')
    act('[aimAt] 2 0 0, [use]')
    expect('Lighten Up', 'adventure/lighten_up', 'Lighten Up', 'Scrape a Copper Bulb with an Axe')


def case_sign():
    """Glow and Behold!: glow ink on a sign facing the mannequin; an ink sac first does nothing."""
    stage(','.join([it(0, 'ink_sac'), it(1, 'glow_ink_sac')]))
    put(2, 0, 0, 'oak_sign[rotation=0]')  # rotation 0 faces south, toward the mannequin
    act('[aimAt] 2 0 0, [use]')
    no('Glow and Behold!', 'husbandry/make_a_sign_glow')
    act('[slot] 2, [aimAt] 2 0 0, [use]')
    expect('Glow and Behold!', 'husbandry/make_a_sign_glow', 'Glow and Behold!', 'Make the text of any kind of sign glow')
    r = reply('data get block %d %d %d front_text.has_glowing_text' % cell(2, 0, 0), 'commands.data.block.query')
    check('the front text glows', r.endswith('1b'), r)


def case_lodestone():
    """Country Lode, Take Me Home: a compass on a lodestone; on stone first."""
    stage(it(0, 'compass'))
    put(2, 0, 0, 'stone')
    act('[aimAt] 2 0 0, [use]')
    no('Country Lode, Take Me Home', 'adventure/use_lodestone')
    put(2, 0, 0, 'lodestone')
    act('[aimAt] 2 0 0, [use]')
    expect('Country Lode, Take Me Home', 'adventure/use_lodestone', 'Country Lode, Take Me Home', 'Use a Compass on a Lodestone')
    check('the compass tracks it', any('lodestone' in x or 'compass' in x for x in (inv() or [])), inv())


def case_jukebox():
    """Sound of Music: a disc into a jukebox in a meadow; the same jukebox outside the meadow first."""
    stage(','.join([it(0, 'music_disc_cat'), it(1, 'music_disc_13')]))
    put(2, 0, 0, 'jukebox')
    act('[aimAt] 2 0 0, [use]')
    no('Sound of Music', 'adventure/play_jukebox_in_meadows')
    check('it plays', 'has_record=true' in blk(*cell(2, 0, 0)), blk(*cell(2, 0, 0)))
    x, y, z = cell(3, 2, 0)
    d('fillbiome %d %d %d %d %d %d minecraft:meadow' % (x - 2, y - 2, z - 2, x + 2, y + 3, z + 2), 1.0)
    put(3, 2, 0, 'jukebox')
    act('[slot] 2, [aimAt] 3 2 0, [use]')
    expect('Sound of Music', 'adventure/play_jukebox_in_meadows', 'Sound of Music', 'Make the Meadows come alive')
    d('fillbiome %d %d %d %d %d %d minecraft:eroded_badlands' % (x - 2, y - 2, z - 2, x + 2, y + 3, z + 2), 0.3)


def case_honey():
    """Bee Our Guest: a bottle on a full hive with a campfire under it; without the campfire first (bees come out angry)."""
    stage(it(0, 'glass_bottle', 2))
    bee = '{entity_data:{id:"minecraft:bee"},min_ticks_in_hive:2400,ticks_in_hive:0}'
    put(3, 0, 1, 'beehive[facing=south,honey_level=5]{bees:[%s]}' % bee)
    put(3, 0, 0, 'stone')
    look()
    act('[aimAt] 3 0 1, [use]')
    no('Bee Our Guest', 'husbandry/safely_harvest_honey')
    check('honey bottle in hand', any('honey_bottle' in x for x in (inv() or [])), inv())
    d('kill @e[type=bee,x=-105,y=121,z=-41,distance=..20]', 0.3)
    put(3, 0, 0, 'campfire[lit=true]')
    put(3, 0, 1, 'beehive[facing=south,honey_level=5]{bees:[%s]}' % bee)
    act('[aimAt] 3 0 1, [use]')
    expect('Bee Our Guest', 'husbandry/safely_harvest_honey', 'Bee Our Guest', 'Use a Campfire to collect Honey from a Beehive')


def case_seeds():
    """A Seedy Place and Planting the Past: till dirt with a hoe, plant wheat seeds, then torchflower seeds."""
    stage(','.join([it(0, 'iron_hoe'), it(1, 'wheat_seeds', 4), it(2, 'torchflower_seeds', 2)]))
    for r in (0, 1):
        x, y, z = cell(2, r, -1)
        d('setblock %d %d %d dirt' % (x, y, z), 0.1)
    act('[aimAt] 2 0 -0.6, [use]')
    no('A Seedy Place', 'husbandry/plant_seed')
    check('tilled to farmland', blk(*cell(2, 0, -1)).startswith('farmland'), blk(*cell(2, 0, -1)))
    act('[slot] 2, [aimAt] 2 0 -0.6, [use]')
    expect('A Seedy Place', 'husbandry/plant_seed', 'A Seedy Place', 'Plant a seed and watch it grow')
    check('Planting the Past (near miss)', not awarded('husbandry/plant_any_sniffer_seed'))
    # Tilled just before planting: dry farmland with nothing on it turns back to dirt on its next random tick
    # (FarmlandBlock.randomTick), and tilled at the start, this one had in a full run (2026-12-17).
    act('[slot] 1, [aimAt] 2 1 -0.6, [use], [slot] 3, [use]')
    expect('Planting the Past', 'husbandry/plant_any_sniffer_seed', 'Planting the Past', 'Plant any Sniffer seed')


def case_brush():
    """Respecting the Remnants and Smells Interesting: brushing suspicious sand. A sherd from desert pyramid loot (rolled
    until one comes out), and a sniffer egg left in the sand. Brushing plain sand first does nothing."""
    stage(it(0, 'brush'))
    put(2, 0, -2, 'stone')  # sand falls, and the arena is one layer with air under it
    put(2, 0, -1, 'sand')
    act('[aimAt] 2 0 -0.6, [use] 5.5s')
    no('Respecting the Remnants', 'adventure/salvage_sherd', 0.5)
    for i in range(10):
        put(2, 0, -1, 'suspicious_sand{LootTable:"minecraft:archaeology/desert_pyramid"}')
        look()
        act('[aimAt] 2 0 -0.6, [use] 5.5s, [forward] 1, [wait] 1.5')
        home()
        if awarded('adventure/salvage_sherd'):
            print('   a sherd on try %d' % (i + 1))
            break
    expect('Respecting the Remnants', 'adventure/salvage_sherd', 'Respecting the Remnants', 'Brush a Suspicious block to obtain a Pottery Sherd')
    check('Smells Interesting (near miss)', not awarded('husbandry/obtain_sniffer_egg'))
    put(2, 0, -1, 'suspicious_sand{item:{id:"minecraft:sniffer_egg",count:1}}')
    look()
    act('[aimAt] 2 0 -0.6, [use] 5.5s, [forward] 1, [wait] 1.5')
    expect('Smells Interesting', 'husbandry/obtain_sniffer_egg', 'Smells Interesting', 'Obtain a Sniffer Egg')


def case_anchor():
    """Not Quite "Nine" Lives: a respawn anchor to its 4th charge; three charges first."""
    stage(it(0, 'glowstone', 4))
    put(2, 0, 0, 'respawn_anchor')
    act('[aimAt] 2 0 0, [use], [wait] 0.3, [use], [wait] 0.3, [use], [wait] 0.3')  # a click every 0.3 s, as a player would
    no('Not Quite "Nine" Lives', 'nether/charge_respawn_anchor')
    act('[use]')
    expect('Not Quite "Nine" Lives', 'nether/charge_respawn_anchor', 'Not Quite "Nine" Lives', 'Charge a Respawn Anchor to the maximum')


def case_totem():
    """Postmortal: a totem of undying in the offhand saves the mannequin from a deadly hit, and is used up."""
    stage(it(0, 'iron_sword') + ',{Slot:40b,id:"minecraft:totem_of_undying",count:1}')
    d('damage {m} 40 minecraft:generic', 2.5)
    expect('Postmortal', 'adventure/totem_of_undying', 'Postmortal', 'Use a Totem of Undying to cheat death')
    st = b('/status').get('mannequin') or {}
    check('alive after it', st.get('health', 0) > 0, st.get('health'))
    check('the totem is gone from storage', not any('totem' in x for x in (inv() or [])), inv())


def case_loot_chest():
    """War Pigs: opening a chest that still holds bastion loot rolls it; a chest without a loot table first."""
    stage()
    put(2, 0, 0, 'chest[facing=south]')
    act('[aimAt] 2 0 0, [use], [wait] 1')
    no('War Pigs', 'nether/loot_bastion')
    chest = put(2, 1, 0, 'chest[facing=south]{LootTable:"minecraft:chests/bastion_treasure"}')  # cell() reads the current facing: before aiming
    act('[aimAt] 2 1 0, [use], [wait] 1.5')
    expect('War Pigs', 'nether/loot_bastion', 'War Pigs', 'Loot a Chest in a Bastion Remnant')
    r = reply('data get block %d %d %d Items' % chest, 'commands.data.block.query')
    check('the chest holds its loot now', 'id:' in r or '"id"' in r or 'minecraft:' in r, r[:120])



# ---------------------------------------------------------------- part 2: items used on mobs


def summon(kind, f, r, extra='', u=0):
    x, y, z = cell(f, r, u)
    d('summon %s %.1f %d %.1f {NoAI:1b,PersistenceRequired:1b,Tags:["p1"]%s}' % (kind, x + 0.5, y, z + 0.5, (',' + extra) if extra else ''), 0.4)
    return (x, y, z)


def clear_mobs():
    d('kill @e[tag=p1]', 0.2)
    d('kill @e[type=item,x=-105,y=121,z=-41,distance=..20]', 0.2)


def wake():
    d('execute as @e[tag=p1] run data merge entity @s {NoAI:0b}', 0.2)


def pen():
    """A 5x5 glass pen at f1..f5, r-2..r2 for mobs that need their AI, open toward the mannequin."""
    x0, y, z0 = cell(1, -2, 0)
    x1, _, z1 = cell(5, 2, 0)
    d('fill %d %d %d %d %d %d glass hollow' % (min(x0, x1) - 1, y - 1, min(z0, z1) - 1, max(x0, x1) + 1, y + 2, max(z0, z1) + 1), 0.2)
    d('fill %d %d %d %d %d %d air' % (min(x0, x1), y, min(z0, z1), max(x0, x1), y + 2, max(z0, z1)), 0.2)
    d('fill %d %d %d %d %d %d stone' % (min(x0, x1), y - 1, min(z0, z1), max(x0, x1), y - 1, max(z0, z1)), 0.2)
    xf, _, zf = cell(0, 0, 0)
    d('fill %d %d %d %d %d %d air' % (min(x0, x1) - 1, y, max(z0, z1) + 1, max(x0, x1) + 1, y + 1, max(z0, z1) + 1), 0.2)  # the near wall open


def wait_for(aid, secs):
    end = time.time() + secs
    while time.time() < end:
        b('/dev/unpause', {})
        if awarded(aid):
            return True
        time.sleep(0.5)
    return False


def breed(kind, food, extra='', secs=20):
    """Two adults side by side at f2 r-1 and f2 r1, fed by the mannequin, then left to their own AI."""
    clear_mobs()
    summon(kind, 2, -1, extra)
    summon(kind, 2, 1, extra)
    look()
    return act('[slot] %d, [aimAt] 2 -1 0, [use], [wait] 0.5, [aimAt] 2 1 0, [use], [wait] 0.5' % food)


def case_breed():
    """The Parrots and the Bats: two cows fed wheat have a calf; one fed cow first has none."""
    stage(it(0, 'wheat', 8))
    pen()
    clear_mobs()
    summon('cow', 2, -1)
    summon('cow', 2, 1)
    look()
    act('[aimAt] 2 -1 0, [use], [wait] 0.5')
    wake()
    no('The Parrots and the Bats', 'husbandry/breed_an_animal', 8)
    clear_mobs()
    print('   ' + breed('cow', 1))
    wake()
    check('a calf within 20 s', wait_for('husbandry/breed_an_animal', 20))
    expect('The Parrots and the Bats', 'husbandry/breed_an_animal', 'The Parrots and the Bats', 'Breed two animals together', 1)
    clear_mobs()


def tame_until(kind, food_slot, extra, f=2, r=0, tries=30):
    summon(kind, f, r, extra)
    look()
    for i in range(tries):
        log = act('[slot] %d, [aimAt] %d %d 0, [use], [wait] 0.3' % (food_slot, f, r))
        if 'tamed' in log:
            return i + 1
    return 0


def case_tame():
    """Best Friends Forever: a wolf takes a bone (1 in 3 a try); a bone to a skeleton first does nothing."""
    stage(','.join([it(0, 'bone', 64), it(1, 'cod', 64)]))
    summon('skeleton', 2, 0, 'equipment:{head:{id:"minecraft:leather_helmet",count:1}}')
    look()
    act('[aimAt] 2 0 0, [use]')
    no('Best Friends Forever', 'husbandry/tame_an_animal')
    clear_mobs()
    n = tame_until('wolf', 1, '')
    check('wolf tamed in %d tries' % n, n > 0)
    expect('Best Friends Forever', 'husbandry/tame_an_animal', 'Best Friends Forever', 'Tame an animal')
    r = reply('execute as @e[type=wolf,tag=p1,limit=1] on owner run data get entity @s UUID', 'commands.data.entity.query')
    check('the wolf is owned by the mannequin', r.startswith('Claude'), r)
    clear_mobs()


def case_catalogue():
    """A Complete Catalogue and The Whole Pack: every cat and wolf variant tamed; neither awards before the last."""
    stage(','.join([it(0, 'bone', 64), it(1, 'cod', 64), it(2, 'bone', 64), it(3, 'cod', 64)]))
    cats = ['all_black', 'black', 'british_shorthair', 'calico', 'jellie', 'persian', 'ragdoll', 'red', 'siamese', 'tabby', 'white']
    wolves = ['ashen', 'black', 'chestnut', 'pale', 'rusty', 'snowy', 'spotted', 'striped', 'woods']
    for kind, slot, names, aid in (('cat', 2, cats, 'husbandry/complete_catalogue'), ('wolf', 1, wolves, 'husbandry/whole_pack')):  # slot 1 bones, 2 cod
        for i, v in enumerate(names):
            if i == len(names) - 1:
                check('%s waits for the last variant (near miss)' % aid, not awarded(aid))
            clear_mobs()
            if tame_until(kind, slot, 'variant:"minecraft:%s"' % v) == 0:
                check('%s %s tamed' % (kind, v), False)
        title = 'A Complete Catalogue' if kind == 'cat' else 'The Whole Pack'
        desc = 'Tame all Cat variants!' if kind == 'cat' else 'Tame one of each Wolf variant'
        expect(title, aid, title, desc, 3)
    clear_mobs()


def case_frogs():
    """When the Squad Hops into Town: a lead on a frog of each kind; two kinds first."""
    stage(it(0, 'lead', 8))
    for i, v in enumerate(['temperate', 'warm', 'cold']):
        if i == 2:
            no('When the Squad Hops into Town', 'husbandry/leash_all_frog_variants', 1)
        summon('frog', 2, -1 + i, 'variant:"minecraft:%s"' % v)  # within the 3-block reach for using things on mobs
        look()
        act('[aimAt] 2 %d -0.3, [use], [wait] 0.3' % (-1 + i))  # small mobs: aim low on them
        clear_mobs()  # a leashed frog is pulled toward the mannequin, into the next aim
    print('   ' + str([c for c in adv().get('criteria', []) if 'frog' in c]))
    expect('When the Squad Hops into Town', 'husbandry/leash_all_frog_variants', 'When the Squad Hops into Town', 'Get each Frog variant on a Lead')
    clear_mobs()


def case_buckets():
    """Tactical Fishing, The Cutest Predator, Bukkit Bukkit: a water bucket on a fish, an axolotl, a tadpole in water.
    An empty bucket on the fish first does nothing."""
    stage(','.join([it(0, 'bucket'), it(1, 'water_bucket'), it(2, 'water_bucket'), it(3, 'water_bucket')]))
    for r in (-1, 0, 1):  # a pool sunk into the floor (water at floor height spreads and pushes the mannequin off its aim)
        x, y, z = cell(1, r, -1)  # right in front: from 2 away the floor hides a pool's bottom, for a player too
        d('setblock %d %d %d glass' % (x, y - 1, z), 0.05)
        d('setblock %d %d %d water' % (x, y, z), 0.05)
    summon('cod', 1, -1, '', -1)
    summon('axolotl', 1, 0, '', -1)
    summon('tadpole', 1, 1, '', -1)
    look()
    act('[aimAt] 1 -1 -1.35, [use]')
    no('Tactical Fishing', 'husbandry/tactical_fishing', 1)
    for slot, r, aid, title, desc in ((2, -1, 'husbandry/tactical_fishing', 'Tactical Fishing', 'Catch a Fish... without a Fishing Rod!'),
                                      (3, 0, 'husbandry/axolotl_in_a_bucket', 'The Cutest Predator', 'Catch an Axolotl in a Bucket'),
                                      (4, 1, 'husbandry/tadpole_in_a_bucket', 'Bukkit Bukkit', 'Catch a Tadpole in a Bucket')):
        act('[slot] %d, [aimAt] 1 %d -1.35, [use]' % (slot, r))
        expect(title, aid, title, desc)
    clear_mobs()


def case_wolf_armor():
    """Shear Brilliance and Good as New: wolf armor on a tame wolf, sheared off, then a scute mending worn armor."""
    stage(','.join([it(0, 'wolf_armor'), it(1, 'shears'), it(2, 'armadillo_scute', 4)]))
    m = b('/status')['mannequin']
    summon('wolf', 2, 0)
    d('execute as @e[tag=p1,type=wolf] run data modify entity @s Owner set from entity {m} UUID', 0.3)
    look()
    act('[aimAt] 2 0 0, [use], [wait] 0.5')
    no('Shear Brilliance', 'husbandry/remove_wolf_armor', 0.5)
    act('[slot] 2, [aimAt] 2 0 0, [use], [wait] 0.5')
    expect('Shear Brilliance', 'husbandry/remove_wolf_armor', 'Shear Brilliance', 'Remove Wolf Armor from a Wolf using Shears')
    d('item replace entity @e[tag=p1,type=wolf,limit=1] armor.body with wolf_armor[damage=3]', 0.5)
    act('[slot] 3, [aimAt] 2 0 0, [use], [wait] 0.5')
    expect('Good as New', 'husbandry/repair_wolf_armor', 'Good as New', 'Fully repair damaged Wolf Armor using Armadillo Scutes')
    clear_mobs()


def case_armadillo():
    """Isn't It Scute?: brushing an armadillo; brushing a cow first does nothing."""
    stage(it(0, 'brush'))
    summon('cow', 2, 0)
    look()
    act('[aimAt] 2 0 0, [use]')
    no("Isn't It Scute?", 'adventure/brush_armadillo', 1)
    clear_mobs()
    summon('armadillo', 2, 0)
    act('[aimAt] 2 0 0, [use]')
    expect("Isn't It Scute?", 'adventure/brush_armadillo', "Isn't It Scute?", 'Get Armadillo Scutes from an Armadillo using a Brush')
    clear_mobs()


def case_snifflet():
    """Little Sniffs: torchflower seeds to a baby sniffer; an adult first doesn't count."""
    stage(it(0, 'torchflower_seeds', 8))
    summon('sniffer', 2, 0, 'Age:0')
    look()
    act('[aimAt] 2 0 0, [use]')
    no('Little Sniffs', 'husbandry/feed_snifflet', 1)
    clear_mobs()
    summon('sniffer', 2, 0, 'Age:-24000')
    act('[aimAt] 2 0 0, [use]')
    expect('Little Sniffs', 'husbandry/feed_snifflet', 'Little Sniffs', 'Feed a Snifflet')
    clear_mobs()


def case_cure():
    """Zombie Doctor: a thrown splash potion of weakness, then a golden apple; the apple alone first does nothing.
    The cure's 3-5 minutes are cut to 2 s once it has started (time passing is the test's to set)."""
    stage(','.join([it(0, 'golden_apple', 2), it(1, 'splash_potion', 1, ',components:{"minecraft:potion_contents":{potion:"minecraft:weakness"}}')]))
    d('time set day', 0.1)
    summon('zombie_villager', 3, 0, 'equipment:{head:{id:"minecraft:leather_helmet",count:1}}')
    look()
    act('[aimAt] 3 0 0, [use], [wait] 1')
    no('Zombie Doctor', 'story/cure_zombie_villager', 1)
    act('[slot] 2, [aimAt] 3 0 -1, [use], [wait] 1.5')
    for _ in range(8):  # the bottle's flight and the reply can each take a moment: ask again for up to 4 s
        r = reply('data get entity @e[tag=p1,type=zombie_villager,limit=1] active_effects', 'commands.data.entity.query') or ''
        if 'weakness' in r:
            break
        time.sleep(0.5)
    check('the potion weakened it', 'weakness' in r, r[:120])
    act('[slot] 1, [aimAt] 3 0 0, [use], [wait] 1')
    d('execute as @e[tag=p1,type=zombie_villager] run data merge entity @s {ConversionTime:40}', 0.3)
    check('cured within 10 s', wait_for('story/cure_zombie_villager', 10))
    expect('Zombie Doctor', 'story/cure_zombie_villager', 'Zombie Doctor', 'Weaken and then cure a Zombie Villager', 1)
    d('kill @e[type=villager,x=-105,y=121,z=-41,distance=..20]', 0.2)
    clear_mobs()


def case_froglights():
    """With Our Powers Combined!: frogs of all three kinds eat small magma cubes; the mannequin picks up the froglights."""
    stage()
    d('gamerule mob_griefing true', 0.1)
    pen()
    for i, v in enumerate(['temperate', 'warm', 'cold']):
        summon('frog', 3, -2 + 2 * i, 'variant:"minecraft:%s"' % v)
        summon('magma_cube', 4, -2 + 2 * i, 'Size:0')
    wake()
    # The loot table's froglight goes by the eating frog's variant: warm pearlescent, cold verdant, temperate ochre.
    # A frog may eat a neighbor's cube (a run on 2026-12-02 ended with two of one kind), so wait for all three kinds and
    # give a frog another cube while its kind is missing.
    light = {'temperate': 'ochre_froglight', 'warm': 'pearlescent_froglight', 'cold': 'verdant_froglight'}
    end = time.time() + 90
    next_feed = time.time() + 20
    while time.time() < end:
        b('/dev/unpause', {})
        have = ' '.join(b('/dev/items', {'x': -105, 'y': 121, 'z': -44, 'r': 6}).get('items', []))
        missing = [i for i, v in enumerate(['temperate', 'warm', 'cold']) if light[v] not in have]
        if not missing:
            break
        if time.time() > next_feed:
            for i in missing:
                summon('magma_cube', 4, -2 + 2 * i, 'Size:0')
            wake()
            next_feed = time.time() + 20
        time.sleep(1)
    print('   ' + str(b('/dev/items', {'x': -105, 'y': 121, 'z': -44, 'r': 6})))
    for f, r in ((2, -2), (3, -2), (4, -2), (4, 0), (3, 0), (2, 0), (2, 2), (3, 2), (4, 2)):
        home()
        x, y, z = cell(f, r, 0)
        d('tp {m} %.1f %d %.1f' % (x + 0.5, y, z + 0.5), 0.8)
        if awarded('husbandry/froglights'):
            break
    expect('With Our Powers Combined!', 'husbandry/froglights', 'With Our Powers Combined!', 'Have all Froglights in your inventory', 2)
    d('gamerule mob_griefing false', 0.1)
    home()
    clear_mobs()


BREEDS = [('cow', 'wheat', ''), ('mooshroom', 'wheat', ''), ('sheep', 'wheat', ''), ('goat', 'wheat', ''), ('pig', 'carrot', ''),
          ('chicken', 'wheat_seeds', ''), ('rabbit', 'carrot', ''), ('fox', 'sweet_berries', ''), ('ocelot', 'cod', 'Trusting:1b'),
          ('bee', 'dandelion', ''), ('axolotl', 'tropical_fish_bucket', ''), ('frog', 'slime_ball', ''), ('turtle', 'seagrass', ''),
          ('armadillo', 'spider_eye', ''), ('sniffer', 'torchflower_seeds', ''), ('strider', 'warped_fungus', ''),
          ('hoglin', 'crimson_fungus', 'IsImmuneToZombification:1b'), ('panda', 'bamboo', ''), ('cat', 'cod', 'OWNER'), ('wolf', 'beef', 'OWNER'),
          ('horse', 'golden_carrot', 'Tame:1b'), ('donkey', 'golden_carrot', 'Tame:1b'), ('llama', 'hay_block', 'Tame:1b'),
          ('camel', 'cactus', 'Tame:1b'), ('nautilus', 'pufferfish_bucket', 'OWNER'), ('mule', 'golden_carrot', 'Tame:1b')]


def case_two_by_two():
    """Two by Two: every breedable kind (the mule from a horse and a donkey); not awarded before the last."""
    foods = sorted(set(f for _, f, _ in BREEDS))
    stage(','.join(it(i, f, 64 if f not in ('tropical_fish_bucket', 'pufferfish_bucket') else 1) for i, f in enumerate(foods)))
    pen()
    # Hoglins and the like attack it (the mod's poke makes hostiles notice it); a dead mannequin fails every kind after.
    d('data merge entity {m} {Invulnerable:1b}', 0.2)
    b('/dev/food', {'food': 20, 'saturation': 20})
    missing = []
    for n, (kind, food, extra) in enumerate(BREEDS):
        key = 'husbandry/bred_all_animals minecraft:' + kind
        if n == len(BREEDS) - 1:
            check('Two by Two waits for the last kind (near miss)', not awarded('husbandry/bred_all_animals'))
        d('data modify storage mc2p:inv/{m} items set value [%s]' % it(0, food, 64 if 'bucket' not in food else 2), 0.3)
        for _ in range(10):  # until the mirror has the new food: feeding the last kind's food fails quietly
            b('/inventory', {'action': 'resync'}); time.sleep(0.6)
            if any(food in x for x in (inv() or [])):
                break
        clear_mobs()
        d('kill @e[x=-105,y=121,z=-44,distance=..9,type=!mannequin,type=!player]', 0.3)  # earlier kinds' babies get in the way of the aim
        home()  # square to north: cell() rounds offsets to whole blocks, [aimAt] uses the exact angle, so an angled facing misses
        water = kind in ('axolotl', 'nautilus')
        x0, y0, z0 = cell(1, -2, -1); x1, _, z1 = cell(5, 2, -1)
        d('fill %d %d %d %d %d %d %s' % (min(x0, x1), y0 - 1, min(z0, z1), max(x0, x1), y0 - 1, max(z0, z1), 'glass' if water else 'air'), 0.1)
        d('fill %d %d %d %d %d %d %s' % (min(x0, x1), y0, min(z0, z1), max(x0, x1), y0, max(z0, z1), 'water' if water else 'stone'), 0.2)
        owner = extra == 'OWNER'
        ex = '' if owner else extra
        u = -1 if water else 0
        if kind == 'mule':
            summon('horse', 2, -1, 'Tame:1b'); summon('donkey', 2, 1, 'Tame:1b')
        else:
            summon(kind, 2, -1, ex, u); summon(kind, 2, 1, ex, u)
        if owner:
            d('execute as @e[tag=p1] run data modify entity @s Owner set from entity {m} UUID', 0.3)
        if kind == 'panda':
            x, y, z = cell(4, 2, 0); d('setblock %d %d %d dirt' % (x, y - 1, z), 0.1); d('setblock %d %d %d bamboo' % (x, y, z), 0.1)  # bamboo can't stand on stone
        look()
        a = -1.3 if water else -0.3  # low on the body: turtles and frogs are short
        got = False
        for attempt in range(3):  # finding each other is vanilla's pathing; a player feeds them again if nothing comes of it
            if b('/dev/unpause', {}).get('wasPaused'):
                print('   (the game was paused before feeding the %s)' % kind)
            fed = act('[slot] 1, [aimAt] 2 -1 %s, [use], [wait] 0.5, [aimAt] 2 1 %s, [use], [wait] 0.5' % (a, a))
            wake()
            if kind in ('turtle',):
                d('execute as @e[tag=p1,type=turtle] run data merge entity @s {home_pos:[I;%d,%d,%d]}' % cell(3, 0, 0), 0.1)
            end = time.time() + 40
            while time.time() < end and not got:
                b('/dev/unpause', {})
                got = key in adv().get('criteria', [])
                time.sleep(0.5)
            if got:
                break
            loves = [reply('data get entity @e[tag=p1,limit=1,sort=%s] InLove' % o, 'commands.data.entity.query').split(': ')[-1] for o in ('nearest', 'furthest')]
            kids = reply('execute if entity @e[tag=!p1,type=%s,x=-105,y=121,z=-44,distance=..9]' % (kind if kind != 'mule' else 'mule'), 'commands.execute.conditional.pass_count').split(': ')[-1]
            st = b('/status').get('mannequin') or {}
            print('   %s attempt %d: love now %s, others of its kind nearby %s; at %.1f %.1f %.1f yaw %s; fed: %s' % (kind, attempt + 1, loves, kids or 0,
                  st.get('x', 0), st.get('y', 0), st.get('z', 0), st.get('yaw'), ' | '.join(l for l in fed.split('\n') if 'use' in l)))
            d('execute as @e[tag=p1] run data merge entity @s {NoAI:1b}', 0.2)
            d('tp @e[tag=p1,limit=1] %.1f %d %.1f' % ((cell(2, -1, u)[0] + 0.5), cell(2, -1, u)[1], cell(2, -1, u)[2] + 0.5), 0.2)
            d('tp @e[tag=p1,limit=1,sort=furthest] %.1f %d %.1f' % ((cell(2, 1, u)[0] + 0.5), cell(2, 1, u)[1], cell(2, 1, u)[2] + 0.5), 0.2)
            look()
        print('   %2d/%d %-10s %s' % (n + 1, len(BREEDS), kind, 'bred' if got else 'NOT BRED'))
        if not got:
            missing.append(kind)
    check('every kind bred', not missing, missing)
    expect('Two by Two', 'husbandry/bred_all_animals', 'Two by Two', 'Breed all the animals!', 2)
    d('data merge entity {m} {Invulnerable:0b}', 0.2)
    clear_mobs()


CASES2 = [case_breed, case_tame, case_frogs, case_buckets, case_wolf_armor, case_armadillo, case_snifflet, case_cure]
SLOW2 = [case_catalogue, case_froglights, case_two_by_two]


# ---------------------------------------------------------------- part 3: XP and enchanting


def xp():
    return (b('/status').get('mannequin') or {}).get('experience', '')


def case_xp():
    """XP: an orb the mannequin walks into fills its bar (7 points: level 1), and its kill drops a zombie's 5."""
    stage(it(0, 'iron_sword'))
    # From level 0: a mannequin that already earned XP elsewhere (trading, seen 2026-12-02) makes "level 1" the wrong check.
    d('data modify storage mc2p:inv/{m} xp_level set value 0', 0.1)
    d('data modify storage mc2p:inv/{m} xp_points set value 0', 0.2)
    b('/inventory', {'action': 'resync'})
    time.sleep(1)
    before = xp()
    d('execute at {m} run summon experience_orb ~ ~0.5 ~-1.5 {Value:7}', 2.5)
    after = xp()
    check('an orb collected: %s -> %s' % (before, after), after.startswith('level 1'), after)
    d('summon zombie -105.5 121 -43.5 {NoAI:1b,Health:1f,equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 1.0)
    act('[attack] 1 zombie, [wait] 3')
    check('the kill dropped XP that came to it', xp() != after, xp())


def case_enchant():
    """Enchanter: an iron pickaxe at a table ringed by 15 bookshelves, at level 30. Picking an offer with no lapis
    first is refused."""
    stage(it(0, 'iron_pickaxe'))
    d('data modify storage mc2p:inv/{m} xp_level set value 30', 0.2)
    b('/inventory', {'action': 'resync'}); time.sleep(1)
    tx, ty, tz = cell(3, 0, 0)
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if max(abs(dx), abs(dz)) == 2 and not (dz == 2 and dx == 0):
                d('setblock %d %d %d bookshelf' % (tx + dx, ty, tz + dz), 0.02)
    d('setblock %d %d %d enchanting_table' % (tx, ty, tz), 0.3)
    look()
    log = act('[aimAt] 3 0 0, [use]')
    print('   ' + log.replace('\n', ' ')[-400:])
    check('three offers shown', '1)' in log and '3)' in log, log[-200:])
    r = b('/inventory', {'action': 'enchant', 'slot': 3})
    check('refused without lapis', 'lapis' in str(r.get('done', r)), r.get('done'))
    no('Enchanter', 'story/enchant_item', 0.5)
    d('data modify storage mc2p:inv/{m} items append value {Slot:5b,id:"minecraft:lapis_lazuli",count:3}', 0.2)
    b('/inventory', {'action': 'resync'}); time.sleep(1)
    act('[aimAt] 3 0 0, [use]')
    r = b('/inventory', {'action': 'enchant', 'slot': 3})
    print('   ' + str(r.get('done')))
    expect('Enchanter', 'story/enchant_item', 'Enchanter', 'Enchant an item at an Enchanting Table')
    check('level went down by 3', xp().startswith('level 27'), xp())


CASES3 = [case_xp, case_enchant]


# ---------------------------------------------------------------- part 4: the Nether and End, the overworld half


def kill_until(kind, extra, aid, tries, slot=1):
    for i in range(tries):
        d('summon %s -105.5 121 -43.5 {NoAI:1b,Health:1f,Tags:["p1"]%s}' % (kind, (',' + extra) if extra else ''), 0.8)
        act('[slot] %d, [attack] 1 %s, [forward] 1.5, [wait] 1' % (slot, kind))
        home()
        if awarded(aid):
            return i + 1
    return 0


def case_blaze_rod():
    """Into Fire: blazes the mannequin kills drop rods (player-only loot, rolled by the mod); a kill by command first drops none."""
    stage(it(0, 'iron_sword'))
    d('summon blaze -105.5 121 -43.5 {NoAI:1b,Tags:["p1"]}', 0.8)
    d('kill @e[tag=p1]', 1.5)
    check('a blaze killed by command drops no rod', not any('blaze_rod' in x for x in b('/dev/items', {'x': -105, 'y': 121, 'z': -43, 'r': 4}).get('items', [])))
    n = kill_until('blaze', '', 'nether/obtain_blaze_rod', 12)
    check('a rod within 12 blazes (%d)' % n, n > 0)
    expect('Into Fire', 'nether/obtain_blaze_rod', 'Into Fire', 'Relieve a Blaze of its rod', 1)


def case_wither_skull():
    """Spooky Scary Skeleton: a wither skeleton skull (5.5% a kill with Looting III), from the mannequin's kills."""
    stage(it(0, 'iron_sword', 1, ',components:{"minecraft:enchantments":{"minecraft:looting":3}}'))
    n = kill_until('wither_skeleton', 'equipment:{head:{id:"minecraft:leather_helmet",count:1}}', 'nether/get_wither_skull', 150)
    check('a skull within 150 kills (%d)' % n, n > 0)
    expect('Spooky Scary Skeleton', 'nether/get_wither_skull', 'Spooky Scary Skeleton', 'Obtain a Wither Skeleton', 1)


def case_overworld_nether_things():
    """Hidden in the Depths, Oh Shiny, Stay Hydrated!, Uneasy Alliance: ancient debris mined, gold dropped to a piglin,
    a dried ghast placed in water, a ghast killed in the Overworld. Each needs only its item, mob or block."""
    stage(','.join([it(0, 'diamond_pickaxe'), it(1, 'gold_ingot', 4), it(2, 'dried_ghast'), it(3, 'bow'), it(4, 'arrow', 32)]))
    put(1, 0, 0, 'ancient_debris')
    print('   ' + act('[aimAt] 1 0 0, [mine], [forward] 0.5, [wait] 1.5').replace('\n', ' | ')[:300])
    expect('Hidden in the Depths', 'nether/obtain_ancient_debris', 'Hidden in the Depths', 'Obtain Ancient Debris')
    home()
    # Oh Shiny counts only without gold armor on (its player condition): the piglin would attack, so keep the mannequin alive.
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    d('gamerule mob_griefing true', 0.1)
    d('summon piglin -105.5 121 -45.5 {IsImmuneToZombification:1b,Tags:["p1"]}', 1.0)
    act('[slot] 2, [pitch] 10, [drop] 1, [wait] 8')
    expect('Oh Shiny', 'nether/distract_piglin', 'Oooh, Shiny!', 'Distract Piglins with gold')
    d('gamerule mob_griefing false', 0.1)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    clear_mobs()
    home()
    x, y, z = cell(2, 0, -1)
    d('setblock %d %d %d glass' % (x, y - 1, z), 0.05); d('setblock %d %d %d water' % (x, y, z), 0.2)
    look()  # [aimAt] measures in the last look's frame, and home() teleported (failed once in a full run, 2026-12-17)
    print('   ' + act('[slot] 3, [aimAt] 2 0 -1, [use]').replace('\n', ' | ')[:200])
    expect('Stay Hydrated!', 'husbandry/place_dried_ghast_in_water', 'Stay Hydrated!', 'Place a Dried Ghast block into water')
    home()
    d('summon ghast -105.5 124 -50.5 {NoAI:1b,Health:1f,Tags:["p1"]}', 1.0)
    look()
    act('[slot] 4, [aimAt] 9 0 3, [use] 1s, [wait] 2')
    expect('Uneasy Alliance', 'nether/uneasy_alliance', 'Uneasy Alliance', 'Rescue a Ghast from the Nether', 3)
    clear_mobs()


def case_brew():
    """Local Brewery: water bottles, nether wart and blaze powder into a brewing stand; take out the awkward potion."""
    water = ',components:{"minecraft:potion_contents":{potion:"minecraft:water"}}'
    stage(','.join([it(0, 'potion', 1, water), it(1, 'nether_wart'), it(2, 'blaze_powder')]))
    put(2, 0, 0, 'brewing_stand')
    act('[aimAt] 2 0 0, [use], [wait] 1')
    for slot, to in ((1, 1), (2, 4), (3, 5)):  # bottle, ingredient, fuel: BrewingStandBlockEntity slots 0, 3, 4
        print('   put: ' + str(b('/inventory', {'action': 'put', 'slot': slot, 'to': to}).get('done')))
    no('Local Brewery', 'nether/brew_potion', 0.5)
    time.sleep(21)  # 400 ticks to brew
    act('[use], [wait] 1')
    print('   take: ' + str(b('/inventory', {'action': 'take', 'slot': 1}).get('done')))
    expect('Local Brewery', 'nether/brew_potion', 'Local Brewery', 'Brew a Potion')


def case_eye_spy():
    """Eye Spy: a thrown eye of ender flies toward the nearest stronghold; inside one, the advancement."""
    stage(it(0, 'ender_eye', 4))
    r = reply('locate structure #minecraft:eye_of_ender_located', 'commands.locate.structure.success')
    sx, _, sz = nums(r)
    act('[pitch] -30, [use], [wait] 0.8')  # an eye lives 80 ticks: watch it fly in that time

    def eye_pos():
        r = reply('data get entity @e[type=eye_of_ender,limit=1] Pos', 'commands.data.entity.query')
        return [float(v.strip().rstrip('d')) for v in r[r.index('[') + 1:r.index(']')].split(',')] if '[' in r else None
    a = eye_pos(); time.sleep(1.5); z2 = eye_pos()
    if a and z2:
        want = math.atan2(sz - a[2], sx - a[0]); got = math.atan2(z2[2] - a[2], z2[0] - a[0])
        check('the eye flies toward the stronghold', abs((want - got + math.pi) % (2 * math.pi) - math.pi) < 0.35, (round(want, 2), round(got, 2)))
    else:
        check('the eye flies toward the stronghold', False, (a, z2))
    time.sleep(4)
    no('Eye Spy', 'story/follow_ender_eye', 0)
    d('data merge entity {m} {Invulnerable:1b,NoGravity:1b}', 0.1)
    d('tp {m} %.1f 30 %.1f' % (sx + 0.5, sz + 0.5), 0.3)
    spectate(sx + 0.5, 30, sz + 0.5)
    time.sleep(4)
    found = False
    spot = P.stand_on(sx, sz, ('stone_brick',), 40, -55)
    print('   standing on a stronghold floor at %s' % (spot,))
    expect('Eye Spy', 'story/follow_ender_eye', 'Eye Spy', 'Follow an Eye of Ender', 6)
    d('data merge entity {m} {Invulnerable:0b,NoGravity:0b}', 0.1)
    P.come_back()


def case_rare_drops():
    """Player-only kill loot (PlayerLoot): a zombie's rare drop is one of iron ingot, carrot or potato. With Looting III
    it comes 5.5% of kills; 80 zombies, one swing each. The game must keep running through the rare pool (its
    modifier is a single object where other pools have a list, which crashed it on 2026-12-02), and each rare kill drops one of the three, never all."""
    looting = ',components:{"minecraft:enchantments":{"minecraft:looting":3}}'
    stage(it(0, 'netherite_sword', 1, looting))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    look()
    rare = several = 0
    for i in range(80):
        d('kill @e[type=item,x=-105,y=121,z=-43,distance=..6]', 0.1)
        summon('zombie', 2, 0, 'Health:1f,equipment:{head:{id:"minecraft:leather_helmet",count:1}},active_effects:[{id:"minecraft:fire_resistance",duration:600}]')
        act('[attack] 1 zombie')
        time.sleep(0.4)
        got = [x for x in b('/dev/items', {'x': -105.5, 'y': 121, 'z': -43.5, 'r': 3}).get('items', [])
               if any(k in x for k in ('iron_ingot', 'carrot', 'potato'))]
        if got:
            rare += 1
            several += len(got) > 1
            print('   kill %d: %s' % (i + 1, got))
    check('the game kept running through 80 kills', 'mannequin' in b('/status', {}), b('/status', {}).get('mannequinNote'))
    check('rare drops came (%d)' % rare, rare > 0)
    check('one rare item per rare kill', several == 0, several)
    d('kill @e[type=item,x=-105,y=121,z=-43,distance=..6]', 0.1)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


CASES4 = [case_blaze_rod, case_overworld_nether_things, case_brew, case_eye_spy]
SLOW4 = [case_wither_skull, case_rare_drops]


def mannequin_pos():
    """From the integrated server (/dev/where): works in any dimension, with no command reply to wait for."""
    r = b('/dev/where', {})
    return [r['x'], r['y'], r['z']] if 'x' in r else None


def guard():
    """Invulnerable and fire-proof: on the far side of a portal it waits for the follower, and a Nether portal can
    open into fire (without this it burned to death 14 s after arriving, 2026-12-01)."""
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    d('effect give {m} fire_resistance 300 0 true', 0.1)


def arrived(test, secs=15):
    """Polls the mannequin's position until test(pos) says it's on the other side of a portal."""
    end = time.time() + secs
    while time.time() < end:
        p = mannequin_pos()
        if p and test(p):
            return p
        time.sleep(0.3)
    return None


def follow(dim):
    """The dev follower: the dev player (spectator) goes where the mannequin went, so the client has that dimension."""
    p = mannequin_pos()
    d('gamemode spectator @s', 0.1)
    d('execute in minecraft:%s run tp @s %.1f %.1f %.1f' % (dim, p[0] + 2, p[1] + 2, p[2] + 2), 4)


def case_nether():
    """We Need to Go Deeper, Nether, A Terrible Fortress, Those Were the Days, Hot Tourist Destinations: the mannequin
    lights an obsidian frame with flint and steel and walks through; the dev player follows; fortress, bastion and the
    five Nether biomes found with /locate. Standing beside the portal first changes nothing."""
    stage(it(0, 'flint_and_steel'))
    d('fill -108 120 -46 -103 125 -46 obsidian', 0.2)
    d('fill -106 121 -46 -105 124 -46 air', 0.3)  # a 2x4 opening, its bottom row the floor's obsidian
    look()
    act('[aimAt] 4 0 -1, [use], [wait] 1')
    check('the portal opened', blk(-106, 121, -46).startswith('nether_portal'), blk(-106, 121, -46))
    no('We Need to Go Deeper', 'story/enter_the_nether', 1)
    guard()
    act('[forward] 3s')
    # Follow at once: the portal keeps the chunk it lands in loaded for 15 s, then the mannequin freezes unloaded.
    p = arrived(lambda p: abs(p[0] + 105.5) > 40)  # an eighth of the way to x 0: the Nether
    check('it went through (%s)' % p, p is not None)
    follow('the_nether')
    P.kill_strays('the_nether')  # earlier runs' lost mannequins wait by this portal
    expect('We Need to Go Deeper', 'story/enter_the_nether', 'We Need to Go Deeper', 'Build, light, and enter a Nether Portal', 1)
    quiet('Nether (root, silent)', 'nether/root', 'Nether')
    print('   in the Nether at %s' % mannequin_pos())
    d('data merge entity {m} {Invulnerable:1b,NoGravity:1b}', 0.1)
    for struct, aid, title, desc, floor in (('fortress', 'nether/find_fortress', 'A Terrible Fortress', 'Break your way into a Nether Fortress', ('nether_brick',)),
                                            ('bastion_remnant', 'nether/find_bastion', 'Those Were the Days', 'Enter a Bastion Remnant', ('blackstone', 'brick'))):
        r = reply('locate structure minecraft:%s' % struct, 'commands.locate.structure.success')
        x, _, z = nums(r)
        # The mannequin first, while it's still loaded near the follower, then the follower: the other way round it is
        # unloaded by the time its tp runs ("No entity was found", seen 2026-12-02) and never moves.
        d('execute in minecraft:the_nether run tp {m} %.1f 120 %.1f' % (x + 0.5, z + 0.5), 0.3)
        d('execute in minecraft:the_nether run tp @s %.1f 124 %.1f' % (x + 0.5, z + 0.5), 4)
        spot = None
        for dx in range(-12, 13, 3):
            for dz in range(-12, 13, 3):
                for y in range(110, 30, -1):
                    st = blk(int(x) + dx, y, int(z) + dz) or ''
                    if any(f in st for f in floor) and (blk(int(x) + dx, y + 1, int(z) + dz) or '').startswith('air') \
                            and (blk(int(x) + dx, y + 2, int(z) + dz) or '').startswith('air'):
                        spot = (int(x) + dx, y + 1, int(z) + dz)
                        break
                if spot:
                    break
            if spot:
                break
        check('a %s floor near the located %s (%s)' % (floor[0], struct, spot), spot is not None)
        no(title + ' (elsewhere in the Nether)', aid, 1.5)
        if spot:
            d('execute in minecraft:the_nether run tp {m} %.1f %d %.1f' % (spot[0] + 0.5, spot[1], spot[2] + 0.5), 0.3)
            d('execute in minecraft:the_nether run tp @s %.1f %d %.1f' % (spot[0] + 0.5, spot[1] + 4, spot[2] + 0.5), 0.3)
        expect(title, aid, title, desc, 8)
    for bio in ('nether_wastes', 'crimson_forest', 'warped_forest', 'soul_sand_valley', 'basalt_deltas'):
        r = reply('locate biome minecraft:' + bio, 'commands.locate.biome.success')
        x, y, z = nums(r)
        d('execute in minecraft:the_nether run tp {m} %.1f %.1f %.1f' % (x + 0.5, y, z + 0.5), 0.1)
        d('execute in minecraft:the_nether run tp @s %.1f %.1f %.1f' % (x + 0.5, y + 3, z + 0.5), 0.1)
        P.wait_award('nether/explore_nether', 6)
    expect('Hot Tourist Destinations', 'nether/explore_nether', 'Hot Tourist Destinations', 'Explore all Nether biomes', 1)
    d('data merge entity {m} {Invulnerable:0b,NoGravity:0b}', 0.1)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 3)
    d('fill -108 120 -46 -103 125 -46 air', 0.2); d('fill -108 120 -46 -103 120 -46 stone', 0.2)
    home()


def dragon(path):
    """The test dragon's health as this client sees it (/dev/mobs): a Health reply doesn't reach the dev reply path."""
    for e in b('/dev/mobs', {'x': 100, 'y': 50, 'z': -4, 'r': 20}).get('mobs', []):
        if e.startswith('ender_dragon'):
            return e
    return ''


def health(text):
    import re
    m = re.search(r' ([0-9.]+)/', text)
    return float(m.group(1)) if m else None


def case_end():
    """The End?, End, Free the End, Remote Getaway, The City at the End of the Game: the mannequin puts the last eye in
    a ring of frames, walks into the portal it opens, and the dev player follows. On the spawn platform it hits a
    hovering dragon (only a player's hit counts there, so the mod copies it) and kills it with an arrow, walks into an
    end gateway, and finds an end city (by /locate, like the fortress)."""
    stage(','.join([it(0, 'ender_eye', 2), it(1, 'iron_sword'), it(2, 'bow'), it(3, 'arrow', 16)]))
    # A ring of 12 frames facing in, flush with the floor, around a 3x3 hole 4-6 blocks north. The near middle one empty.
    d('fill -108 119 -48 -104 120 -44 air', 0.2)
    for x in (-107, -106, -105):
        d('setblock %d 120 -48 end_portal_frame[facing=south,eye=true]' % x, 0.05)
        if x != -106:
            d('setblock %d 120 -44 end_portal_frame[facing=north,eye=true]' % x, 0.05)
    for z in (-47, -46, -45):
        d('setblock -108 120 %d end_portal_frame[facing=east,eye=true]' % z, 0.05)
        d('setblock -104 120 %d end_portal_frame[facing=west,eye=true]' % z, 0.05)
    d('setblock -106 120 -44 end_portal_frame[facing=north,eye=false]', 0.3)
    look()
    act('[aimAt] 2 0 -1, [use], [wait] 1')
    check('the eye went in', blk(-106, 120, -44) == 'end_portal_frame[eye=true,facing=north]', blk(-106, 120, -44))
    time.sleep(0.5)
    check('the portal opened', all(blk(x, 120, z) == 'end_portal' for x in (-107, -106, -105) for z in (-47, -46, -45)), blk(-106, 120, -46))
    no('The End?', 'story/enter_the_end', 1)
    guard()
    act('[forward] 2s')
    p = arrived(lambda p: abs(p[0] - 100.5) < 3 and abs(p[2] - 0.5) < 3)  # the End's spawn platform
    follow('the_end')
    expect('The End?', 'story/enter_the_end', 'The End?', 'Enter the End Portal', 1)
    quiet('End (root, silent)', 'end/root', 'The End')
    p = mannequin_pos()
    print('   in the End at %s' % p)
    check('on the spawn platform', p is not None and abs(p[0] - 100.5) < 1.5 and abs(p[2] - 0.5) < 1.5, p)

    # The dragon. Its crystals go first (by command; they'd heal it), then a dragon summoned to hover beside the platform
    # is frozen with NoAI once its hitbox parts have taken their places (parts only move in its AI tick).
    d('execute in minecraft:the_end run kill @e[type=end_crystal]', 0.3)
    d('tp {m} 100.5 50 0.5', 0.3)
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    d('execute in minecraft:the_end run tp @s 104.5 53 6.5', 0.5)
    d('execute in minecraft:the_end run summon ender_dragon 100.5 51 -8.5 {DragonPhase:10,Rotation:[180f,0f],Tags:["p1"]}', 2)
    d('execute in minecraft:the_end run data merge entity @e[type=ender_dragon,tag=p1,limit=1] {NoAI:1b}', 0.5)
    parts = b('/dev/parts', {}).get('parts', [])
    print('   parts: %s' % parts)
    head = next((p.split()[1:] for p in parts if p.startswith('head ')), None)
    if head:
        hx, hy, hz = (float(v) for v in head)
        # Stand 2 blocks south of the head, eyes about level with it.
        d('execute in minecraft:the_end run fill %d %d %d %d %d %d obsidian' % (int(hx) - 1, int(hy) - 3, int(hz) + 1, int(hx) + 1, int(hy) - 3, int(hz) + 3), 0.2)
        d('execute in minecraft:the_end run tp {m} %.1f %d %.1f' % (hx, int(hy) - 2, hz + 2.2), 0.5)
    act('[face north] + [pitch] 0')
    look()
    before = health(dragon('Health'))
    log = act('[slot] 2, [attack] 1 ender_dragon, [wait] 1')
    print('   ' + log[-200:])
    time.sleep(0.5)
    after = health(dragon('Health'))
    check("the hit hurt it like a player's (%s -> %s)" % (before, after), before is not None and after is not None and before - after > 2.0, log[-120:])
    d('execute in minecraft:the_end run data merge entity @e[type=ender_dragon,tag=p1,limit=1] {Health:2f}', 0.3)
    no('Free the End', 'end/kill_dragon', 0.5)
    log = act('[attack] 1 ender_dragon, [wait] 1')
    print('   ' + log[-200:])
    expect('Free the End', 'end/kill_dragon', 'Free the End', 'Good luck', 4)
    d('execute in minecraft:the_end run kill @e[type=ender_dragon,tag=p1]', 0.3)
    d('tp {m} 100.5 50 0.5', 0.5)

    # An end gateway on the platform's east edge, exact exit 200 blocks east on a pad.
    d('execute in minecraft:the_end run forceload add 288 -8 320 8', 0.5)
    d('execute in minecraft:the_end run fill 290 59 -6 318 59 6 end_stone', 0.3)  # wide: the walk carries on past the exit
    d('execute in minecraft:the_end run setblock 103 50 0 end_gateway{exit_portal:[I;300,60,0],ExactTeleport:1b}', 0.3)
    d('tp {m} 100.5 50 0.5', 0.3)
    act('[face east] + [pitch] 0')
    no('Remote Getaway', 'end/enter_end_gateway', 0.5)
    act('[forward] 2s')
    p = arrived(lambda p: p[0] > 250)
    check('it came out at the exit', p is not None and 295 < p[0] < 320 and p[1] > 55, p)
    expect('Remote Getaway', 'end/enter_end_gateway', 'Remote Getaway', 'Escape the island', 8)
    follow('the_end')
    d('execute in minecraft:the_end run forceload remove 288 -8 320 8', 0.2)
    d('execute in minecraft:the_end run setblock 103 50 0 air', 0.2)

    # An end city: stood on its purpur floor near /locate's answer (the mannequin moved first, then the follower).
    r = reply('locate structure minecraft:end_city', 'commands.locate.structure.success')
    x, _, z = nums(r)
    d('data merge entity {m} {NoGravity:1b}', 0.1)
    d('execute in minecraft:the_end run tp {m} %.1f 120 %.1f' % (x + 0.5, z + 0.5), 0.3)
    d('execute in minecraft:the_end run tp @s %.1f 124 %.1f' % (x + 0.5, z + 0.5), 5)
    spot = None
    for rr in range(0, 41, 4):
        for dx in range(-rr, rr + 1, 4):
            for dz in ((-rr, rr) if abs(dx) != rr else range(-rr, rr + 1, 4)):
                for y in range(110, 40, -1):
                    st = blk(int(x) + dx, y, int(z) + dz) or ''
                    if 'purpur' in st and (blk(int(x) + dx, y + 1, int(z) + dz) or '').startswith('air') \
                            and (blk(int(x) + dx, y + 2, int(z) + dz) or '').startswith('air'):
                        spot = (int(x) + dx, y + 1, int(z) + dz)
                        break
                if spot:
                    break
            if spot:
                break
        if spot:
            break
    check('a purpur floor near the located end city (%s)' % (spot,), spot is not None)
    no('The City at the End of the Game (above it, not on it)', 'end/find_end_city', 1)
    if spot:
        d('execute in minecraft:the_end run tp {m} %.1f %d %.1f' % (spot[0] + 0.5, spot[1], spot[2] + 0.5), 0.3)
        d('execute in minecraft:the_end run tp @s %.1f %d %.1f facing entity {m}' % (spot[0] + 3.5, spot[1] + 3, spot[2] + 3.5), 0.5)
    expect('The City at the End of the Game', 'end/find_end_city', 'The City at the End of the Game', 'Go on in, what could happen?', 6)
    d('data merge entity {m} {Invulnerable:0b,NoGravity:0b}', 0.1)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 3)
    home()


def case_end_things():
    """The Next Generation, You Need a Mint, Sky's the Limit, Great View From Up Here, on the sky arena: the dragon egg
    teleports when hit and drops when it falls onto a torch; a bottle fills only at the dragon's breath; an item
    frame's elytra comes off with a hit; a shulker's bullet lifts the mannequin."""
    stage(','.join([it(0, 'iron_pickaxe'), it(1, 'glass_bottle', 2), it(2, 'iron_sword')]))
    # The egg teleports instead of breaking.
    d('setblock -106 121 -44 dragon_egg', 0.3)
    look()
    log = act('[slot] 1, [aimAt] 2 0 0, [mine] 1')
    print('   ' + log[-160:])
    import re
    m = re.search(r'teleported away \((-?\d+) (-?\d+) (-?\d+)\)', log)
    check('the egg teleported, not broken', m is not None and blk(-106, 121, -44) == 'air'
          and blk(int(m.group(1)), int(m.group(2)), int(m.group(3))) == 'dragon_egg', log[-120:])
    if m:
        d('setblock %s %s %s air' % m.groups(), 0.2)
    no('The Next Generation', 'end/dragon_egg', 0.5)
    # The torch trick: stone holding the egg up, a torch under the stone; mine the stone and the egg drops on the torch.
    d('setblock -106 121 -44 torch', 0.1)
    d('setblock -106 122 -44 stone', 0.1)
    d('setblock -106 123 -44 dragon_egg', 0.3)
    look()
    log = act('[aimAt] 2 0 1, [mine] 1, [wait] 1.5')
    print('   ' + log[-160:])
    act('[forward] 1s, [wait] 1')
    expect('The Next Generation', 'end/dragon_egg', 'The Next Generation', 'Hold the Dragon Egg', 4)
    home()

    # A bottle near a plain cloud does nothing; near the dragon's breath it fills.
    d('kill @e[type=item,x=-105,y=121,z=-41,distance=..20]', 0.2)
    d('fill -107 121 -45 -105 122 -43 air', 0.2)
    act('[slot] 2')
    d('execute at {m} run summon area_effect_cloud ~ ~ ~ {Radius:3f,Duration:600,Tags:["p1"]}', 0.5)
    act('[pitch] 0, [use]')
    no('You Need a Mint', 'end/dragon_breath', 1)
    d('kill @e[type=area_effect_cloud]', 0.2)
    d('execute at {m} run summon area_effect_cloud ~ ~ ~ {Radius:3f,Duration:600,Tags:["p1"],custom_particle:{type:"minecraft:dragon_breath",power:1.0f}}', 0.5)
    log = act('[use]')
    print('   ' + log[-120:])
    expect('You Need a Mint', 'end/dragon_breath', 'You Need a Mint', "Collect Dragon's Breath in a Glass Bottle", 3)
    r = reply('data get entity @e[type=area_effect_cloud,limit=1] Radius', 'commands.data.entity.query')
    check('the cloud shrank by half a block', '2.5' in r, r)
    d('kill @e[type=area_effect_cloud]', 0.2)

    # An item frame on a wall 2 north, holding an elytra: a hit knocks it out.
    d('setblock -106 121 -45 stone', 0.1)
    d('setblock -106 122 -45 stone', 0.2)
    d('summon item_frame -105.5 122.5 -43.97 {Facing:3b,Item:{id:"minecraft:elytra",count:1},Tags:["p1"]}', 0.5)
    act('[slot] 3')
    look()
    no("Sky's the Limit", 'end/elytra', 0.5)
    log = act('[aimAt] 2 0 1, [attack] 1, [wait] 1')
    print('   ' + log[-160:])
    act('[forward] 1s, [wait] 1')
    expect("Sky's the Limit", 'end/elytra', "Sky's the Limit", 'Find Elytra', 4)
    home()
    d('kill @e[type=item_frame]', 0.2)
    d('fill -107 121 -45 -105 122 -43 air', 0.2)

    # A shulker 4 ahead; the Mobs poke turns it on the mannequin, and its bullet brings levitation. Not invulnerable: no
    # mob targets an invulnerable entity (LivingEntity.canBeSeenAsEnemy), which would keep the shulker quiet (fixed 2026-12-02).
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    d('summon shulker -105.5 121 -45.5 {Tags:["p1"]}', 0.5)
    lev = False
    for _ in range(40):
        b('/dev/unpause', {})
        e = b('/dev/effects', {})
        if 'levitation' in str(e):
            lev = True
            break
        time.sleep(0.5)
    check('a shulker bullet brought levitation', lev)
    d('kill @e[type=shulker]', 0.1)
    d('kill @e[type=shulker_bullet]', 0.1)
    no('Great View From Up Here', 'end/levitate', 0.5)
    # One bullet lifts about 10 blocks; vanilla players stack several. A stronger effect stands in for the rest.
    d('effect give {m} levitation 8 9', 0.1)
    expect('Great View From Up Here', 'end/levitate', 'Great View From Up Here', 'Levitate up 50 blocks from the attacks of a Shulker', 12)
    d('effect clear {m}', 0.1)
    d('tp {m} -105.5 121 -41.5', 0.5)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    home()


FOODS = ['apple', 'baked_potato', 'beef', 'beetroot', 'beetroot_soup', 'bread', 'carrot', 'chicken', 'chorus_fruit', 'cod',
         'cooked_beef', 'cooked_chicken', 'cooked_cod', 'cooked_mutton', 'cooked_porkchop', 'cooked_rabbit', 'cooked_salmon',
         'cookie', 'dried_kelp', 'enchanted_golden_apple', 'glow_berries', 'golden_apple', 'golden_carrot', 'honey_bottle',
         'melon_slice', 'mushroom_stew', 'mutton', 'poisonous_potato', 'porkchop', 'potato', 'pufferfish', 'pumpkin_pie',
         'rabbit', 'rabbit_stew', 'rotten_flesh', 'salmon', 'spider_eye', 'suspicious_stew', 'sweet_berries', 'tropical_fish']


def case_balanced_diet():
    """A Balanced Diet: all 40 foods eaten one at a time from the hotbar, hungry each time, looking at the sky so the
    berries get eaten instead of planted. Chorus fruit teleports the mannequin (copied from vanilla)."""
    stage(food=0)
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    eaten = []
    for batch in (FOODS[:9], FOODS[9:18], FOODS[18:27], FOODS[27:36], FOODS[36:]):
        d('data modify storage mc2p:inv/{m} items set value [%s]' % ','.join(it(i, f) for i, f in enumerate(batch)), 0.3)
        for _ in range(12):
            b('/inventory', {'action': 'resync'})
            time.sleep(0.6)
            if len(inv() or []) == len(batch):
                break
        for i, f in enumerate(batch):
            if f == FOODS[-1]:
                no('A Balanced Diet', 'husbandry/balanced_diet', 0.3)
            b('/dev/food', {'food': 0, 'saturation': 0})
            log = act('[slot] %d, [pitch] -90, [use] 3s' % (i + 1))
            ok = ('ate ' in log or 'drank ' in log)
            if ok:
                eaten.append(f)
            else:
                print('   %s: %s' % (f, log[-160:]))
            if f == 'chorus_fruit':
                print('   chorus: ' + log[-120:])
                check('chorus fruit teleported it', 'teleported you' in log, log[-120:])
                home()
    check('ate all 40 (%d)' % len(eaten), len(eaten) == 40, sorted(set(FOODS) - set(eaten)))
    expect('A Balanced Diet', 'husbandry/balanced_diet', 'A Balanced Diet', 'Eat everything that is edible, even if it\'s not good for you', 3)
    d('effect clear {m}', 0.1)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)


def nether_portal_here():
    """case_nether's frame 4 north of the arena spot, lit with flint and steel through [aimAt] and [use]."""
    d('fill -108 120 -46 -103 125 -46 obsidian', 0.2)
    d('fill -106 121 -46 -105 124 -46 air', 0.3)
    look()
    act('[aimAt] 4 0 -1, [use], [wait] 1')
    return blk(-106, 121, -46).startswith('nether_portal')


def case_fast_travel():
    """Subspace Bubble: in through the arena's portal, 950 blocks along in the Nether (by command: the walk isn't the
    point), a frame built there and lit by the mannequin, and out about 7,200 blocks from where it went in."""
    stage(it(0, 'flint_and_steel'))
    check('the first portal opened', nether_portal_here())
    guard()
    act('[forward] 3s')
    p = arrived(lambda p: abs(p[0] + 105.5) > 40)
    check('in the Nether (%s)' % p, p is not None)
    follow('the_nether')
    X, Z = int(p[0]) + 950, int(p[2])
    d('execute in minecraft:the_nether run tp {m} %.1f 104 %.1f' % (X + 0.5, Z + 0.5), 0.3)  # the mannequin first (see case_nether)
    d('data merge entity {m} {NoGravity:1b}', 0.1)
    d('execute in minecraft:the_nether run tp @s %d 100 %d' % (X + 2, Z + 2), 3)
    d('execute in minecraft:the_nether run fill %d 97 %d %d 105 %d obsidian hollow' % (X - 5, Z - 7, X + 5, Z + 3), 0.3)
    d('execute in minecraft:the_nether run fill %d 97 %d %d 102 %d obsidian' % (X - 2, Z - 4, X + 3, Z - 4), 0.2)
    d('execute in minecraft:the_nether run fill %d 98 %d %d 101 %d air' % (X, Z - 4, X + 1, Z - 4), 0.2)
    d('execute in minecraft:the_nether run tp {m} %.1f 98 %.1f' % (X + 0.5, Z + 0.5), 0.5)
    d('data merge entity {m} {NoGravity:0b}', 1)
    act('[face north] + [pitch] 0')
    look()
    act('[aimAt] 4 0 -1, [use], [wait] 1')
    check('the far portal opened', blk(X, 98, Z - 4).startswith('nether_portal'), blk(X, 98, Z - 4))
    no('Subspace Bubble', 'nether/fast_travel', 0.5)
    act('[forward] 3s')
    # The follower goes where the portal comes out (8 times the Nether coordinates) at once, so that side is loaded.
    d('execute in minecraft:overworld run tp @s %d 140 %d' % (X * 8, (Z - 4) * 8), 2)
    q = arrived(lambda q: q[0] > 5000, 60)  # the Overworld side gets generated first: a long wait
    check('out in the Overworld far away (%s)' % q, q is not None)
    follow('overworld')
    expect('Subspace Bubble', 'nether/fast_travel', 'Subspace Bubble', 'Use the Nether to travel 7 km in the Overworld', 10)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 3)
    d('fill -108 120 -46 -103 125 -46 air', 0.2); d('fill -108 120 -46 -103 120 -46 stone', 0.2)
    home()


CASES5 = [case_nether, case_fast_travel, case_end, case_end_things, case_balanced_diet]

CASES = [case_wax, case_bulb, case_sign, case_lodestone, case_jukebox, case_honey, case_seeds, case_brush, case_anchor,
         case_totem, case_loot_chest]

if __name__ == '__main__':
    want = sys.argv[1:]
    every = CASES + CASES2 + SLOW2 + CASES3 + CASES4 + SLOW4 + CASES5
    run = [c for c in every if c.__name__[5:] in want] if want else CASES + CASES2 + CASES3 + CASES4
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
