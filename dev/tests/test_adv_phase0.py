"""Advancement tests: the 31 advancements the mannequin reaches with its basic actions (crafting, mining, placing,
smelting, buckets, eating, melee and the bow).

Each case sets the stage with commands (blocks, mobs, the kit), forgets progress (/dev/adv reset), then has the
mannequin do the qualifying thing only through action chains, crafting and the inventory, the tools Claude uses.
It checks the award, the chat line coming back ("Claude has made the advancement [..]" with the description in the
hover), and a near miss that must not award. Run from the repo: python3 -I dev/tests/test_adv_phase0.py [case ...]
(no names: every case except the slow ones; "slow" adds bullseye, sniper, biomes, trials and the world-height fall).
Needs the dev client in mc2p-test with a mannequin, and no Claude session acting on the bridge.
"""
import json, math, os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
from t import *

ADV = {}
results = []


def game_jar():
    """The Minecraft jar Fabric Loom merged for this build, for vanilla's own data files (read in place, so Mojang's
    data stays out of the repo). Loom keeps it in Gradle's user home under caches/fabric-loom/<minecraft_version>,
    the version named in gradle.properties."""
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    with open(os.path.join(root, 'gradle.properties'), encoding='utf-8') as f:
        version = next(line.split('=', 1)[1].strip() for line in f if line.strip().startswith('minecraft_version='))
    gradle_home = os.environ.get('GRADLE_USER_HOME') or os.path.expanduser('~/.gradle')
    path = os.path.join(gradle_home, 'caches', 'fabric-loom', version, 'minecraft-merged.jar')
    if not os.path.isfile(path):
        raise FileNotFoundError('%s is missing; build the mod once so Loom sets up Minecraft %s' % (path, version))
    return path


def adv():
    return b('/dev/adv', {})


def reset():
    b('/dev/adv', {'reset': True})
    time.sleep(0.3)


def awarded(aid):
    return aid in adv().get('awarded', [])


def claude_line(title):
    return [h for h in adv().get('heard', []) if h.split(' | ')[1].startswith('Claude ') and '[%s]' % title in h]


def check(name, ok, info=''):
    results.append((name, bool(ok)))
    print('%-34s %s %s' % (name, 'PASS' if ok else 'FAIL', str(info)[-900:]))


def wait_award(aid, secs=4.0):
    end = time.time() + secs
    b('/dev/unpause', {})  # a stray Game Menu freezes singleplayer while commands still run
    while time.time() < end:
        if awarded(aid):
            return True
        time.sleep(0.25)
    return False


def expect(name, aid, title, desc, secs=4.0):
    """The award, then its chat line with the hover text."""
    got = wait_award(aid, secs)
    time.sleep(0.6)
    line = claude_line(title)
    check(name, got and line and desc in line[0], line[:1] or adv().get('awarded'))


def quiet(name, aid, title, secs=4.0):
    """A tab root: awarded, and like vanilla never announced."""
    got = wait_award(aid, secs)
    time.sleep(1.0)
    check(name, got and not claude_line(title), claude_line(title) or adv().get('awarded'))


def no(name, aid, secs=2.0):
    time.sleep(secs)
    check(name + ' (near miss)', not awarded(aid))


def stage(items='', food=None):
    """The sky arena around -105.5 121 -41.5, the mannequin facing north, a kit, progress forgotten."""
    b('/dev/unpause', {})
    w = b('/dev/where', {})
    if 'error' in w and 'integrated' not in w.get('error', ''):
        pass  # a build without /dev/where
    elif 'x' in w and (not w.get('dim', '').endswith('overworld') or abs(w['x'] + 105) > 64 or abs(w['z'] + 41) > 64):
        # Left in another dimension: the mannequin home while it's still loaded near the player, then the player.
        d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
        d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 2)
    elif 'x' not in w or not w.get('alive', True):
        d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 2)  # the follower first: /spawn puts it at the player
        b('/spawn', {})  # an earlier case left it dead or lost: the rest still run
        time.sleep(2)
    # Everything but players and the mannequin: a mob left angry by an earlier case (a piglin) kills it otherwise.
    # Cube mobs first shrunk to the smallest size: a bigger one splits when its death animation ends, a second after the
    # kill. Without this, Uh Oh's leftover cubes pushed the mannequin around during Bullseye (2026-12-02).
    for cube in ('sulfur_cube', 'slime', 'magma_cube'):
        d('execute as @e[type=%s,x=-105,y=121,z=-41,distance=..70] run data merge entity @s {Size:0}' % cube, 0.05)
    d('kill @e[x=-105,y=121,z=-41,distance=..70,type=!player,type=!mannequin]', 0.2)
    d('fill -115 121 -56 -95 128 -30 air', 0.3)
    d('fill -115 119 -56 -95 119 -30 air', 0.2)
    d('fill -115 120 -56 -95 120 -30 stone', 0.3)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.6)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    d('effect clear {m}', 0.1)
    # Full health and no fire: damage from an earlier case carries over, and a bee stung a hurt mannequin to death at
    # the start of the honey case without this (2026-12-02). Hunger heals from whatever the health is, so this sticks.
    d('data merge entity {m} {Health:20f,Fire:0s}', 0.1)
    act('[face north] + [pitch] 0')
    d('data modify storage mc2p:inv/{m} items set value [%s]' % items, 0.3)
    import re
    want = sorted(re.findall(r'id:"minecraft:([a-z0-9_]+)"', items))
    for _ in range(12):  # until the mirror has the whole kit: under load the resync reply can take over a second
        b('/inventory', {'action': 'resync'})
        time.sleep(0.6)
        have = sorted(re.sub(r'^[^:]+: \d+ ', '', x).split(' ')[0] for x in (inv() or []))
        if have == want:  # the same items, not just as many: a one-item kit after a one-item kit matched at once
            break
    act('[slot] 1')
    if food is not None:
        b('/dev/food', {'food': food, 'saturation': 0})
    look()
    reset()


def kill_strays(dim='the_nether'):
    """Mannequins other than the bound one in a dimension (as far as it's loaded). stage() spawns a new mannequin when
    the old one was lost, unloaded in the Nether, and the old ones stay by the portal, several after a few runs (found 2026-12-02).
    distance=0.. keeps the selector to that dimension."""
    d('tag {m} add mc2p_me', 0.1)
    d('execute in minecraft:%s run kill @e[type=mannequin,tag=!mc2p_me,distance=0..]' % dim, 0.2)
    d('tag {m} remove mc2p_me', 0.1)


def look():
    """[aimAt] f r u reads offsets in the last look's frame, as Claude does; take one after moving."""
    b('/look', {})
    time.sleep(0.3)


def home():
    d('tp {m} -105.5 121 -41.5', 0.5)
    act('[face north] + [pitch] 0')
    look()


def it(slot, item, n=1, extra=''):
    return '{Slot:%db,id:"minecraft:%s",count:%d%s}' % (slot, item, n, extra)


def blk(x, y, z):
    return b('/dev/block', {'x': x, 'y': y, 'z': z}).get('state')


def craft(item, n=1):
    return b('/craft', {'item': item, 'count': n}).get('done')


# ---------------------------------------------------------------- story


def case_crafting():
    """Minecraft, Getting an Upgrade, Isn't It Iron Pick?, Suit Up, Cover Me with Diamonds: crafting."""
    stage(','.join([it(0, 'oak_planks', 6), it(1, 'cobblestone', 3), it(2, 'stick', 6), it(3, 'iron_ingot', 9), it(4, 'diamond', 4)]))
    put(2, 0, 0, 'crafting_table')
    act('[aimAt] 2 0 0')
    craft('stick')
    no('Minecraft', 'story/root')
    craft('crafting_table')
    quiet('Minecraft (crafting table, silent)', 'story/root', 'Minecraft')
    no('Getting an Upgrade', 'story/upgrade_tools', 0.5)
    craft('stone_pickaxe')
    expect('Getting an Upgrade', 'story/upgrade_tools', 'Getting an Upgrade', 'Construct a better Pickaxe')
    craft('iron_shovel')
    no("Isn't It Iron Pick?", 'story/iron_tools')
    no('Suit Up', 'story/obtain_armor', 0)
    craft('iron_pickaxe')
    expect("Isn't It Iron Pick?", 'story/iron_tools', "Isn't It Iron Pick?", 'Upgrade your Pickaxe')
    craft('iron_helmet')
    expect('Suit Up', 'story/obtain_armor', 'Suit Up', 'Protect yourself with a piece of iron armor')
    no('Cover Me with Diamonds', 'story/shiny_gear', 0.5)
    craft('diamond_boots')
    expect('Cover Me with Diamonds', 'story/shiny_gear', 'Cover Me with Diamonds', 'Diamond armor saves lives')


def mine_at(f, block, tool_slot, secs=12):
    put(f, 0, 0, block)
    act('[slot] %d, [aimAt] %d 0 0, [mine], [wait] 1' % (tool_slot, f))
    # Onto the mined spot: a drop can slide a block past it, and from half a block short a crying obsidian lay 0.05 out of
    # the pickup reach (the body plus 1 block, as a player's) in a full run (2026-12-17).
    act('[forward] 1, [wait] 1.5')


def case_mining():
    """Stone Age, Diamonds!, Ice Bucket Challenge, Who is Cutting Onions?: mining with the right tool."""
    stage(','.join([it(0, 'wooden_pickaxe'), it(1, 'iron_pickaxe'), it(2, 'diamond_pickaxe')]))
    mine_at(1, 'dirt', 1)
    no('Stone Age', 'story/mine_stone', 0.5)
    home()
    mine_at(1, 'stone', 1)
    expect('Stone Age', 'story/mine_stone', 'Stone Age', 'Mine Stone with your new Pickaxe')
    home()
    mine_at(1, 'coal_ore', 2)
    no('Diamonds!', 'story/mine_diamond', 0.5)
    home()
    mine_at(1, 'diamond_ore', 2)
    expect('Diamonds!', 'story/mine_diamond', 'Diamonds!', 'Acquire diamonds')
    home()
    mine_at(1, 'crying_obsidian', 3)
    expect('Who is Cutting Onions?', 'nether/obtain_crying_obsidian', 'Who is Cutting Onions?', 'Obtain Crying Obsidian')
    check('Ice Bucket Challenge (near miss)', not awarded('story/form_obsidian'))
    home()
    mine_at(1, 'obsidian', 3)
    expect('Ice Bucket Challenge', 'story/form_obsidian', 'Ice Bucket Challenge', 'Obtain a block of Obsidian')


def case_smelting():
    """Acquire Hardware: raw iron and coal into a furnace, wait, take the ingot."""
    stage(','.join([it(0, 'raw_iron'), it(1, 'coal')]))
    put(2, 0, 0, 'furnace[facing=south]')
    act('[aimAt] 2 0 0, [use]')
    time.sleep(1)
    b('/inventory', {'action': 'put', 'slot': 1})
    b('/inventory', {'action': 'put', 'slot': 2})
    time.sleep(11)
    no('Acquire Hardware', 'story/smelt_iron', 0)
    act('[use]')
    time.sleep(1)
    r = b('/inventory', {'action': 'take', 'slot': 3})
    expect('Acquire Hardware', 'story/smelt_iron', 'Acquire Hardware', 'Smelt an Iron Ingot')


def case_lava():
    """Hot Stuff: a bucket of lava; water first as the near miss."""
    stage(','.join([it(0, 'bucket'), it(1, 'bucket')]))
    x, y, z = cell(2, 0, -1)
    d('setblock %d %d %d water' % (x, y, z), 0.3)
    act('[aimAt] 2 0 -1, [use]')
    no('Hot Stuff', 'story/lava_bucket')
    d('setblock %d %d %d lava' % (x, y, z), 0.3)
    act('[slot] 2, [aimAt] 2 0 -1, [use]')
    expect('Hot Stuff', 'story/lava_bucket', 'Hot Stuff', 'Fill a Bucket with lava')
    d('setblock %d %d %d stone' % (x, y, z), 0.2)


# ---------------------------------------------------------------- adventure: fights


def case_kills():
    """Adventure (root) and Monster Hunter: a cow first (root only), then a zombie."""
    stage(it(0, 'iron_sword'))
    d('summon cow -105.5 121 -43.5 {NoAI:1b,Health:1f}', 1.0)
    act('[attack] 1 cow')
    quiet('Adventure (kill anything, silent)', 'adventure/root', 'Adventure')
    check('Monster Hunter (near miss)', not awarded('adventure/kill_a_mob'))
    d('summon zombie -105.5 121 -43.5 {NoAI:1b,Health:1f,equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 1.0)
    act('[attack] 1 zombie')
    expect('Monster Hunter', 'adventure/kill_a_mob', 'Monster Hunter', 'Kill any hostile monster')


def case_take_aim():
    """Take Aim: an arrow hitting a mob; a sword hit first as the near miss."""
    stage(','.join([it(0, 'iron_sword'), it(1, 'bow'), it(2, 'arrow', 16)]))
    Z = '{NoAI:1b,Health:100f,attributes:[{id:"minecraft:max_health",base:100.0}],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}'
    d('summon zombie -105.5 121 -43.5 ' + Z, 1.0)
    act('[attack] 1 zombie')
    no('Take Aim', 'adventure/shoot_arrow')
    d('tp @e[type=zombie,x=-105,y=121,z=-41,distance=..10] -105.5 121 -49.5', 0.8)
    act('[slot] 2, [aimAt] 8 0 0, [use] 1s')
    expect('Take Aim', 'adventure/shoot_arrow', 'Take Aim', 'Shoot something with an Arrow')


def case_take_aim_cooldown():
    """Take Aim when the arrow lands inside the zombie's damage cooldown (as after the mod's 0-damage poke): the hit
    deals damage but sends no damage event, so the mod has to see the arrow go into the zombie."""
    import threading
    stage(','.join([it(0, 'bow'), it(1, 'arrow', 16)]))
    d('summon zombie -105.5 121 -49.5 {NoAI:1b,Tags:["tc"],Health:100f,attributes:[{id:"minecraft:max_health",base:100.0}],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 1.0)
    look()
    t = threading.Timer(0.95, lambda: d('damage @e[tag=tc,limit=1] 0 minecraft:generic', 0))
    t.start()
    act('[aimAt] 8 0 0, [use] 1s')
    t.join()
    expect('Take Aim (hit inside the cooldown)', 'adventure/shoot_arrow', 'Take Aim', 'Shoot something with an Arrow')
    h = reply('data get entity @e[tag=tc,limit=1] Health', 'commands.data.entity.query')
    check('the arrow did hurt it (so vanilla would count it)', h and float(h.split(': ')[-1].rstrip('f')) < 100, h)
    d('kill @e[tag=tc]', 0.2)


def case_catalyst():
    """It Spreads: a kill near a sculk catalyst; the near miss has the catalyst 12 blocks away."""
    stage(it(0, 'iron_sword'))
    Z = 'zombie -105.5 121 -43.5 {NoAI:1b,Health:1f,equipment:{head:{id:"minecraft:leather_helmet",count:1}}}'
    far = put(12, 0, 0, 'sculk_catalyst')
    d('summon ' + Z, 1.0)
    act('[attack] 1 zombie')
    no('It Spreads', 'adventure/kill_mob_near_sculk_catalyst', 2.5)
    d('setblock %d %d %d air' % far, 0.2)
    put(4, 0, 0, 'sculk_catalyst')
    d('summon ' + Z, 1.0)
    act('[attack] 1 zombie')
    expect('It Spreads', 'adventure/kill_mob_near_sculk_catalyst', 'It Spreads', 'Kill a mob near a Sculk Catalyst')


def case_exile():
    """Voluntary Exile: a pillager wearing the ominous banner; a plain pillager first."""
    stage(it(0, 'iron_sword'))
    import zipfile  # vanilla's own banner components, read from the game jar (Mojang data stays out of the repo)
    with zipfile.ZipFile(game_jar()) as jar:
        crit = json.loads(jar.read('data/minecraft/advancement/adventure/voluntary_exile.json'))['criteria']['voluntary_exile']
    head = crit['conditions']['entity']['predicate']['minecraft:equipment']['head']['components']
    banner = '{id:"minecraft:white_banner",count:1,components:%s}' % json.dumps(head)
    d('summon pillager -105.5 121 -43.5 {NoAI:1b,Health:1f}', 1.0)
    act('[attack] 1 pillager')
    no('Voluntary Exile', 'adventure/voluntary_exile')
    d('summon pillager -105.5 121 -43.5 {NoAI:1b,Health:1f,equipment:{head:%s}}' % banner, 1.0)
    act('[attack] 1 pillager')
    expect('Voluntary Exile', 'adventure/voluntary_exile', 'Voluntary Exile', 'Kill a raid captain')


# ---------------------------------------------------------------- adventure: building and places


def step_up():
    """Stands the mannequin on a block: the top of a block 2 up is above eye height from the floor, as for a player."""
    d('setblock -106 121 -42 stone', 0.2)
    d('tp {m} -105.5 122 -41.5', 0.6)
    act('[face north] + [pitch] 0')
    look()


def case_golem():
    """Hired Help: the last carved pumpkin on an iron T; the near miss is missing an arm."""
    stage(it(0, 'carved_pumpkin', 2))
    step_up()
    put(2, 0, -1, 'iron_block'); put(2, 0, 0, 'iron_block'); put(2, -1, 0, 'iron_block')
    act('[aimAt] 2 0 0.4, [use]')
    no('Hired Help', 'adventure/summon_iron_golem', 2.5)
    for f, r, u in ((2, 0, -1), (2, 0, 0), (2, -1, 0), (2, 0, 1)):
        x, y, z = cell(f, r, u); d('setblock %d %d %d air' % (x, y, z), 0.05)
    put(2, 0, -1, 'iron_block'); put(2, 0, 0, 'iron_block'); put(2, -1, 0, 'iron_block'); put(2, 1, 0, 'iron_block')
    act('[aimAt] 2 0 0.4, [use]')
    expect('Hired Help', 'adventure/summon_iron_golem', 'Hired Help', 'Summon an Iron Golem')


def case_bookshelf():
    """The Power of Books: a comparator reading a chiseled bookshelf; a lone bookshelf first."""
    stage(','.join([it(0, 'comparator'), it(1, 'chiseled_bookshelf', 2)]))
    act('[slot] 2, [aimAt] 3 2 -0.6, [use]')
    no('The Power of Books', 'adventure/read_power_of_chiseled_bookshelf')
    act('[slot] 1, [aimAt] 2 0 -0.6, [use], [slot] 2, [aimAt] 1 0 -0.6, [use]')
    expect('The Power of Books', 'adventure/read_power_of_chiseled_bookshelf', 'The Power of Books', 'Read the power signal of a Chiseled Bookshelf using a Comparator')


def case_heart():
    """Heart Transplanter: pale oak log, creaking heart, pale oak log stacked; the heart on one log is the near miss."""
    stage(','.join([it(0, 'pale_oak_log', 2), it(1, 'creaking_heart')]))
    step_up()
    act('[aimAt] 2 0 -1.6, [use], [slot] 2, [aimAt] 2 0 -0.6, [use]')
    no('Heart Transplanter', 'adventure/heart_transplanter')
    act('[slot] 1, [aimAt] 2 0 0.4, [use]')
    expect('Heart Transplanter', 'adventure/heart_transplanter', 'Heart Transplanter', 'Place a Creaking Heart')


def case_rod():
    """Surge Protector: lightning on the rod the mannequin placed, a villager 6 blocks off, no fire. First no villager."""
    stage(it(0, 'lightning_rod', 2))
    put(3, 0, 0, 'stone')
    act('[aimAt] 3 0 0.4, [use]')
    rx, ry, rz = cell(3, 0, 1)
    time.sleep(0.5)
    d('summon lightning_bolt %.1f %d %.1f' % (rx + 0.5, ry + 1, rz + 0.5), 3.0)
    no('Surge Protector', 'adventure/lightning_rod_with_villager_no_fire', 0.5)
    vx, vy, vz = cell(3, 6, 0)
    d('summon villager %.1f %d %.1f {NoAI:1b}' % (vx + 0.5, vy, vz + 0.5), 1.0)
    d('summon lightning_bolt %.1f %d %.1f' % (rx + 0.5, ry + 1, rz + 0.5), 0.5)
    expect('Surge Protector', 'adventure/lightning_rod_with_villager_no_fire', 'Surge Protector', 'Protect a Villager from an undesired shock', 5)


def case_crafter():
    """Crafters Crafting Crafters: the mannequin presses the button on a crafter set up with a crafter's recipe."""
    stage()
    sticks = '[{Slot:0b,id:"minecraft:oak_planks",count:1},{Slot:3b,id:"minecraft:oak_planks",count:1}]'
    crafter = '[{Slot:0b,id:"minecraft:iron_ingot",count:1},{Slot:1b,id:"minecraft:iron_ingot",count:1},{Slot:2b,id:"minecraft:iron_ingot",count:1},' \
              '{Slot:3b,id:"minecraft:iron_ingot",count:1},{Slot:4b,id:"minecraft:crafting_table",count:1},{Slot:5b,id:"minecraft:iron_ingot",count:1},' \
              '{Slot:6b,id:"minecraft:redstone",count:1},{Slot:7b,id:"minecraft:dropper",count:1},{Slot:8b,id:"minecraft:redstone",count:1}]'
    x, y, z = cell(2, 0, 0)
    d('setblock %d %d %d crafter[orientation=south_up]{Items:%s}' % (x, y, z, sticks), 0.3)
    d('setblock %d %d %d stone_button[face=floor]' % (x, y + 1, z), 0.3)
    act('[aimAt] 2 0 1, [use], [wait] 2')
    no('Crafters Crafting Crafters', 'adventure/crafters_crafting_crafters', 1)
    d('setblock %d %d %d air' % (x, y + 1, z), 0.1)
    d('setblock %d %d %d air' % (x, y, z), 0.1)  # setblock refuses a block identical to the one there
    d('setblock %d %d %d crafter[orientation=south_up]{Items:%s}' % (x, y, z, crafter), 0.3)
    d('setblock %d %d %d stone_button[face=floor]' % (x, y + 1, z), 0.3)
    act('[aimAt] 2 0 1, [use], [wait] 2')
    expect('Crafters Crafting Crafters', 'adventure/crafters_crafting_crafters', 'Crafters Crafting Crafters', 'Be near a Crafter when it crafts a Crafter')


def case_honey():
    """Sticky Situation: falling against a honey wall. Standing on a honey block first."""
    stage()
    put(1, 0, -1, 'honey_block')
    act('[forward] 1, [wait] 2')
    no('Sticky Situation', 'adventure/honey_block_slide', 0.5)
    home()
    # a 1x1 shaft at f1 down to y 111, honey on its far side, walls elsewhere
    x, y, z = cell(1, 0, -1)
    d('fill %d 110 %d %d 119 %d stone' % (x - 1, z - 1, x + 1, z + 1), 0.3)
    d('fill %d 111 %d %d 120 %d air' % (x, z, x, z), 0.2)
    d('fill %d 111 %d %d 120 %d honey_block' % (x, z - 1, x, z - 1), 0.3)
    act('[forward] 3s')
    expect('Sticky Situation', 'adventure/honey_block_slide', 'Sticky Situation', 'Jump into a Honey Block to break your fall', 4)
    d('tp {m} -105.5 121 -41.5', 0.5)
    d('fill %d 110 %d %d 119 %d air' % (x - 1, z - 1, x + 1, z + 1), 0.3)


def case_powder_snow():
    """Light as a Rabbit: walking on powder snow in leather boots; without boots it sinks (the near miss)."""
    stage()
    for f in (1, 2, 3):
        x, y, z = cell(f, 0, -1)
        d('setblock %d %d %d stone' % (x, y - 1, z), 0.05)
        d('setblock %d %d %d powder_snow' % (x, y, z), 0.05)
    act('[forward] 2, [wait] 2')
    no('Light as a Rabbit', 'adventure/walk_on_powder_snow_with_leather_boots', 0.5)
    stage('{Slot:36b,id:"minecraft:leather_boots",count:1}')
    for f in (1, 2, 3):
        x, y, z = cell(f, 0, -1)
        d('setblock %d %d %d stone' % (x, y - 1, z), 0.05)
        d('setblock %d %d %d powder_snow' % (x, y, z), 0.05)
    act('[forward] 2, [wait] 2')
    expect('Light as a Rabbit', 'adventure/walk_on_powder_snow_with_leather_boots', 'Light as a Rabbit', 'Walk on Powder Snow')


# ---------------------------------------------------------------- husbandry


def case_eat():
    """Husbandry (root): eat bread; stopping halfway first."""
    stage(it(0, 'bread', 2), food=10)
    act('[use] 0.5s')
    no('Husbandry', 'husbandry/root')
    act('[use] 2s')
    quiet('Husbandry (eat, silent)', 'husbandry/root', 'Husbandry')


def case_nest():
    """Total Beelocation: a bee nest with 3 bees, broken with a Silk Touch axe; a plain axe first."""
    axe = it(0, 'iron_axe')
    silk = it(1, 'iron_axe', 1, ',components:{"minecraft:enchantments":{"minecraft:silk_touch":1}}')
    stage(axe + ',' + silk)
    bee = '{entity_data:{id:"minecraft:bee"},min_ticks_in_hive:2400,ticks_in_hive:0}'
    nest = 'bee_nest[facing=south]{bees:[%s,%s,%s]}' % (bee, bee, bee)
    put(2, 0, 0, nest)
    act('[aimAt] 2 0 0, [mine], [wait] 1')
    no('Total Beelocation', 'husbandry/silk_touch_nest')
    d('kill @e[type=bee,x=-105,y=121,z=-41,distance=..20]', 0.2)
    put(2, 0, 0, nest)
    act('[slot] 2, [aimAt] 2 0 0, [mine], [wait] 1')
    expect('Total Beelocation', 'husbandry/silk_touch_nest', 'Total Beelocation', 'Move a Bee Nest')


def case_uh_oh():
    """Uh Oh: a sulfur cube swallows TNT the mannequin threw; dirt to another cube first."""
    stage(','.join([it(0, 'dirt'), it(1, 'tnt')]))
    d('gamerule mob_griefing true', 0.2)  # off in the test world; a cube can't swallow anything without it
    d('summon sulfur_cube -105.5 121 -45.5 {Size:1}', 1.0)
    act('[pitch] 10, [drop] 1, [wait] 4')
    no('Uh Oh', 'husbandry/uh_oh', 0.5)
    d('execute as @e[type=sulfur_cube,x=-105,y=121,z=-41,distance=..20] run data merge entity @s {Size:0}', 0.1)  # no split
    d('kill @e[type=sulfur_cube,x=-105,y=121,z=-41,distance=..20]', 0.2)
    d('kill @e[type=item,x=-105,y=121,z=-41,distance=..20]', 0.2)  # the dirt it dropped, which the next cube would swallow first
    d('summon sulfur_cube -105.5 121 -45.5 {Size:1}', 1.0)
    act('[slot] 2, [pitch] 10, [drop] 1, [wait] 4')
    expect('Uh Oh', 'husbandry/uh_oh', 'Uh-Oh', 'Have a Sulfur Cube absorb a TNT block')
    d('execute as @e[type=sulfur_cube,x=-105,y=121,z=-41,distance=..20] run data merge entity @s {Size:0}', 0.1)  # no split
    d('kill @e[type=sulfur_cube,x=-105,y=121,z=-41,distance=..20]', 0.2)
    d('gamerule mob_griefing false', 0.2)



# ---------------------------------------------------------------- slow ones (python3 -I ... slow)


def reply(cmd, key):
    """Runs a command through /dev/command and returns the text of its reply with that translation key."""
    return b('/dev/command', {'command': cmd, 'reply': key}).get('reply', '')


def nums(text):
    import re
    inside = text[text.index('[') + 1:text.index(']')]
    return [None if v.strip() == '~' else float(v) for v in inside.split(',')]


def spectate(x, y, z):
    d('gamemode spectator @s', 0.1)
    d('tp @s %.1f %.1f %.1f' % (x, y, z), 0.3)


def come_back():
    """The mannequin home first (it's loaded only near the player), then the player."""
    d('tp {m} -105.5 121 -41.5', 0.3)
    player_home()
    time.sleep(2)
    home()


def player_home():
    # Spectator, as the sound tests expect: test_sounds lifts the player 40 blocks, which kills a survival one.
    d('gamemode spectator @s', 0.3)
    d('tp @s -101.5 123 -29.5', 0.5)


def arrow_flight(pitch_deg, dist, dy):
    """Height of a full-power arrow (3 a tick, move, x0.99, -0.05) when it has gone dist forward, relative to the start."""
    p = math.radians(pitch_deg)
    vx, vy = 3.0 * math.cos(p), -3.0 * math.sin(p)
    x = y = 0.0
    for _ in range(400):
        if x + vx >= dist:
            return y + vy * (dist - x) / vx
        x += vx; y += vy
        vx *= 0.99; vy = vy * 0.99 - 0.05
    return -1e9


def pitch_for(dist, dy):
    lo, hi = -30.0, 30.0
    for _ in range(60):  # arrow_flight falls as pitch goes down (positive pitch = looking down)
        mid = (lo + hi) / 2
        if arrow_flight(mid, dist, dy) > dy:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


def arrow_pos():
    r = reply('data get entity @n[type=arrow,x=-105,y=121,z=-60,distance=..40] Pos', 'commands.data.entity.query')
    try:
        return [float(v.strip().rstrip('d')) for v in r[r.index('[') + 1:r.index(']')].split(',')]
    except ValueError:
        return None


def case_bullseye():
    """Bullseye: a target block's exact center (signal 15) from over 30 blocks; every weaker hit must not count."""
    stage(','.join([it(0, 'bow'), it(1, 'arrow', 64), it(2, 'arrow', 64), it(3, 'arrow', 64), it(4, 'arrow', 64)]))
    d('fill -110 121 -75 -100 126 -42 air', 0.2)
    d('setblock -106 121 -73 stone', 0.1)
    d('setblock -106 122 -73 target', 0.3)
    eye = 121 + 1.62 - 0.1
    dist = 72.0 - 41.5  # mannequin z -41.5, the target's near face at z -72.0
    pitch0 = pitch_for(dist, 122.5 - eye)
    # Aim at a point (ax, ay) on the target's face, east and up from its middle. Each hit, minus where that shot was
    # aimed, estimates where a dead-center aim lands; aim the opposite way of the average. The spread itself (about
    # 0.19 blocks each way at 30 blocks, vanilla's 0.0172 triangle) makes a 15 come up on roughly 1 shot in 60.
    ax = ay = 0.0
    bias = []
    weak_awarded = False
    for shot in range(1, 451):
        b('/dev/unpause', {})  # a stray Game Menu freezes the world; one stopped a run after about 70 shots
        yaw = 180.0 + math.degrees(math.atan2(ax, dist))   # facing north, a bigger yaw points east
        pitch = pitch0 - math.degrees(math.atan2(ay, dist))
        if shot % 10 == 1:  # back on its spot if anything has pushed it: the aim is worked out from there
            w = b('/dev/where', {})
            if 'x' in w and (abs(w['x'] + 105.5) > 0.2 or abs(w['z'] + 41.5) > 0.2):
                d('tp {m} -105.5 121 -41.5', 0.5)
        act('[face] %.4f + [pitch] %.4f, [use] 1s' % (yaw, pitch))
        time.sleep(0.75)
        st = blk(-106, 122, -73)
        sig = int(st.split('power=')[1].split(']')[0].split(',')[0]) if 'power=' in st else 0
        pos = arrow_pos()
        d('kill @e[type=arrow,x=-105,y=121,z=-60,distance=..40]', 0.1)
        got = awarded('adventure/bullseye')
        if got and sig != 15:
            weak_awarded = True
        if sig == 15 and not got:
            got = wait_award('adventure/bullseye', 2)
            if not got:
                check('Bullseye (a 15 must award)', False, 'shot %d hit signal 15 and nothing was awarded' % shot)
                return
        if got:
            print('   shot %d: signal %s' % (shot, sig))
            break
        if pos and abs(pos[2] + 72.0) < 0.6:
            # Measured 2026-12-01 over 44 hits: the signal fits a hit 0.05 west and 0.05 below where the arrow comes to rest.
            hx, hy = pos[0] + 105.5 - 0.05, pos[1] - 122.5 - 0.05
            bias.append((hx - ax, hy - ay))
            ax = -sum(b[0] for b in bias) / len(bias)
            ay = -sum(b[1] for b in bias) / len(bias)
        if shot % 25 == 0:
            print('   %d shots, last signal %s, aiming %.3f %.3f off the middle' % (shot, sig, ax, ay))
    check('Bullseye (weaker hits never count)', not weak_awarded)
    expect('Bullseye', 'adventure/bullseye', 'Bullseye', 'Hit the bullseye of a Target block from at least 30 meters away', 2)


def snipe(z_skel, z_me, tries):
    d('tp {m} -105.5 121 %.1f' % z_me, 0.6)
    act('[face north] + [pitch] 0')
    d('summon skeleton -105.5 121 %.1f {NoAI:1b,Health:1f,Tags:["sn"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}' % z_skel, 1.5)
    dist = abs(z_me - z_skel)
    yaw, pitch = 180.0, pitch_for(dist, 122.0 - (121 + 1.62 - 0.1))
    for _ in range(tries):
        act('[face] %.3f + [pitch] %.3f, [use] 1s' % (yaw, pitch))
        time.sleep(2.0)
        if 'skeleton' not in b('/dev/entities', {'x': -105, 'y': 121, 'z': int(z_skel), 'r': 3}).get('entities', []):
            return True
        pos = arrow_pos()
        if pos:
            yaw -= math.degrees(math.atan2(pos[0] + 105.5, dist)) * 0.7
            # landed short (on the floor in front) or long: steer by where it came down
            pitch += -0.25 if abs(pos[2]) < abs(z_skel) - 0.5 else 0.25
        d('kill @e[type=arrow,x=-105,y=121,z=-50,distance=..60]', 0.1)
    return False


def case_sniper():
    """Sniper Duel: an arrow kill on a skeleton over 50 blocks away; one at 20 first must not count."""
    stage(','.join([it(0, 'bow'), it(1, 'arrow', 64)]))
    d('fill -110 121 -79 -100 126 -20 air', 0.3)
    killed = snipe(-48.5, -28.5, 10)
    check('20-block skeleton killed', killed)
    no('Sniper Duel', 'adventure/sniper_duel', 1)
    killed = snipe(-78.5, -27.5, 30)
    check('51-block skeleton killed', killed)
    expect('Sniper Duel', 'adventure/sniper_duel', 'Sniper Duel', 'Kill a Skeleton from at least 50 meters away', 3)
    d('kill @e[tag=sn]', 0.1)


def stand_on(x, z, words, ytop, ybottom, dim='overworld', radius=40):
    """Stands the mannequin on a floor of the given blocks near x z (a structure's own floor), the follower beside it.
    The area must be loaded first (the follower nearby). The client searches its loaded blocks (/dev/findfloor) in one
    call; asking block by block over the bridge took minutes. Returns the spot or None."""
    f = b('/dev/findfloor', {'x': int(x), 'z': int(z), 'r': radius, 'ytop': ytop, 'ybottom': ybottom, 'words': list(words)})
    if 'x' not in f:
        return None
    sx, sy, sz = f['x'], f['y'], f['z']
    d('execute in minecraft:%s run tp {m} %.1f %d %.1f' % (dim, sx + 0.5, sy, sz + 0.5), 0.3)
    d('execute in minecraft:%s run tp @s %.1f %d %.1f facing entity {m}' % (dim, sx + 3.5, sy + 2, sz + 3.5), 0.5)
    return (sx, sy, sz)


def case_trials():
    """Minecraft: Trial(s) Edition: inside trial chambers found with /locate; standing above them first."""
    stage()
    r = reply('locate structure minecraft:trial_chambers', 'commands.locate.structure.success')
    print('   ' + r)
    x, _, z = nums(r)
    d('data merge entity {m} {Invulnerable:1b,NoGravity:1b}', 0.1)
    d('tp {m} %.1f 90 %.1f' % (x + 0.5, z + 0.5), 0.3)  # the mannequin first, while it's loaded beside the player
    spectate(x + 0.5, 60, z + 0.5)
    time.sleep(4)
    no('Minecraft: Trial(s) Edition', 'adventure/minecraft_trials_edition', 2)
    spot = stand_on(x, z, ('tuff', 'copper'), 0, -55)
    print('   standing on a chamber floor at %s' % (spot,))
    expect('Minecraft: Trial(s) Edition', 'adventure/minecraft_trials_edition', 'Minecraft: Trial(s) Edition', 'Step foot in a Trial Chamber', 6)
    d('data merge entity {m} {Invulnerable:0b,NoGravity:0b}', 0.1)
    come_back()


def case_biomes():
    """Adventuring Time: each biome it lists (57 in 26.4), found with /locate biome; the challenge only once the
    last is in."""
    stage()
    import zipfile
    with zipfile.ZipFile(game_jar()) as jar:
        biomes = list(json.loads(jar.read('data/minecraft/advancement/adventure/adventuring_time.json'))['criteria'])
    d('data merge entity {m} {Invulnerable:1b,NoGravity:1b}', 0.1)
    missing = []
    for i, bio in enumerate(biomes):
        key = 'adventure/adventuring_time ' + bio
        if key in adv().get('criteria', []):
            continue
        if i == len(biomes) - 1:
            check('Adventuring Time waits for the last biome (near miss)', not awarded('adventure/adventuring_time'))
        r = reply('locate biome ' + bio, 'commands.locate.biome.success')
        if '[' not in r:
            missing.append(bio)
            continue
        x, y, z = nums(r)
        d('tp {m} %.1f %.1f %.1f' % (x + 0.5, y, z + 0.5), 0.1)  # the mannequin first, while it's still loaded
        spectate(x + 0.5, y + 3, z + 0.5)
        # /locate names a 4-block biome cell, and the biome a body stands in is blurred at the edges (BiomeManager's
        # seeded zoom), so on a narrow river the spot itself can read as the land beside it, for a player too. Like a
        # player looking for it, the mannequin tries the spot, then a few blocks around it.
        steps = [(0, 0), (2, 0), (-2, 0), (0, 2), (0, -2), (3, 3), (-3, -3), (3, -3), (-3, 3), (5, 0), (-5, 0), (0, 5), (0, -5)]
        for n, (ox, oz) in enumerate(steps):
            if n:
                d('tp {m} %.1f %.1f %.1f' % (x + 0.5 + ox, y, z + 0.5 + oz), 0.1)
            end = time.time() + (6 if n == 0 else 1.6)
            while time.time() < end and key not in adv().get('criteria', []):
                b('/dev/unpause', {})
                time.sleep(0.4)
            if key in adv().get('criteria', []):
                break
        if key not in adv().get('criteria', []):
            missing.append(bio)
        else:
            print('   %2d/%d %s' % (i + 1, len(biomes), bio))
    check('all 56 biomes counted', not missing, missing)
    expect('Adventuring Time', 'adventure/adventuring_time', 'Adventuring Time', 'Discover every biome', 3)
    d('data merge entity {m} {Invulnerable:0b,NoGravity:0b}', 0.1)
    come_back()


def case_fall():
    """Caves & Cliffs: from the build limit (y 320) into water at the bottom of the world; from y 200 first."""
    stage()
    X, Z = -170, -41
    d('fill %d -63 %d %d 318 %d stone' % (X - 2, Z - 2, X + 2, Z + 2), 1.5)  # a casing first: caves and lava lakes cross the shaft
    d('fill %d -63 %d %d 318 %d air' % (X - 1, Z - 1, X + 1, Z + 1), 1.0)
    d('fill %d -63 %d %d -61 %d water' % (X - 1, Z - 1, X + 1, Z + 1), 0.5)
    d('fill %d 319 %d %d 319 %d stone' % (X + 2, Z - 1, X + 4, Z + 1), 0.2)
    d('fill %d 199 %d %d 199 %d stone' % (X + 2, Z - 1, X + 4, Z + 1), 0.2)
    spectate(X + 10, 100, Z + 0.5)
    for top, should in ((200, False), (320, True)):
        d('tp {m} %.1f %d %.1f' % (X + 3.5, top, Z + 0.5), 1.0)
        act('[face west] + [pitch] 0')
        act('[forward] 3')
        end = time.time() + 20
        while time.time() < end:
            b('/dev/unpause', {})
            st = b('/status').get('mannequin') or {}
            if st.get('y', 999) < -58:
                break
            time.sleep(0.3)
        time.sleep(1.5)
        if should:
            expect('Caves & Cliffs', 'adventure/fall_from_world_height', 'Caves & Cliffs', 'Free fall from the top of the world', 2)
        else:
            no('Caves & Cliffs', 'adventure/fall_from_world_height', 0.5)
    come_back()
    d('fill %d 319 %d %d 319 %d air' % (X + 2, Z - 1, X + 4, Z + 1), 0.1)
    d('fill %d 199 %d %d 199 %d air' % (X + 2, Z - 1, X + 4, Z + 1), 0.1)


SLOW = [case_bullseye, case_sniper, case_trials, case_fall, case_biomes]

CASES = [case_crafting, case_mining, case_smelting, case_lava, case_kills, case_take_aim, case_take_aim_cooldown, case_catalyst, case_exile,
         case_golem, case_bookshelf, case_heart, case_rod, case_crafter, case_honey, case_powder_snow, case_eat, case_nest, case_uh_oh]

if __name__ == '__main__':
    want = sys.argv[1:]
    every = CASES + (SLOW if 'slow' in want else [])
    run = [c for c in CASES + SLOW if c.__name__[5:] in want] if want and want != ['slow'] else every
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    print('PASSED %d of %d' % (sum(1 for _, ok in results if ok), len(results)))
