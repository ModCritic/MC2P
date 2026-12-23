"""Enchantments and effects the mannequin copies from a player (2026-12-02).

Attributes worked out by Stats: Speed, Slowness, Swift Sneak, Jump Boost, Depth Strider (and the plain water speed),
Soul Speed, Haste, Mining Fatigue, Efficiency, Aqua Affinity, Strength. The melee enchantments: Sweeping Edge,
Knockback, Fire Aspect, Bane of Arthropods, Impaling, Wind Burst, Lunge. Riptide, the two curses, Silk Touch's lost
experience, the mannequin's own effects in its captures (Sight), and the enderman stare (Mobs).
Every case measures a control that must come out different, so a missing effect fails it.
Run from the repo: python3 -I dev/tests/test_enchants.py [case ...]. Dev client in mc2p-test, no Claude session acting.
"""
import base64, io, math, os, re, sys, threading, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import test_adv_phase0 as P
from test_adv_phase0 import stage, it, look, home, check, reply
from test_adv_phase1 import summon, clear_mobs
from t import *


def nums(text):
    """Every number in a reply ("-105.5d", "155s" and "amplifier: 3b" all count)."""
    return [float(x) for x in re.findall(r'-?\d+(?:\.\d+)?', text or '')]


TOUGH = 'Health:100f,attributes:[{id:"minecraft:max_health",base:100d}]'


def ench(name, lvl):
    return ',components:{"minecraft:enchantments":{"minecraft:%s":%d}}' % (name, lvl)


def mpos():
    s = b('/status')['mannequin']
    return s['x'], s['y'], s['z']


def moved(chain, after=0.6):
    x0, _, z0 = mpos()
    act(chain)
    time.sleep(after)
    x1, _, z1 = mpos()
    return math.hypot(x1 - x0, z1 - z0)


def heights(chain, secs):
    """Runs a chain and polls the mannequin's height meanwhile: every height seen, in order."""
    top = [mpos()[1]]
    done = threading.Event()

    def poll():
        while not done.is_set():
            try:
                top.append(mpos()[1])
            except Exception:
                pass
    th = threading.Thread(target=poll)
    th.start()
    heights.log = act(chain)
    time.sleep(secs)
    done.set()
    th.join()
    return top


def peak_y(chain, secs):
    return max(heights(chain, secs))


def dealt(log):
    m = re.search(r'for ([0-9.]+)', log)
    return float(m.group(1)) if m else None


def mob_hp(kind):
    out = []
    for e in b('/dev/mobs', {'x': -105.5, 'y': 121, 'z': -41.5, 'r': 10}).get('mobs', []):
        m = re.match(kind + r' ([0-9.]+)/', e)
        if m:
            out.append(float(m.group(1)))
    return out


def mob_pos(tag='p1'):
    r = reply('data get entity @e[tag=%s,limit=1] Pos' % tag, 'commands.data.entity.query')
    n = nums(r[r.find('['):])
    return n[-3:] if len(n) >= 3 else None


def mob_data(path, tag='p1', kind=None):
    sel = '@e[tag=%s,limit=1%s]' % (tag, ',type=' + kind if kind else '')
    return reply(('data get entity %s %s' % (sel, path)).strip(), 'commands.data.entity.query')


def mine_secs(f, u=0):
    """Seconds an [aimAt] + [mine] of the block at f 0 u takes, aim not counted."""
    act('[aimAt] %d 0 %d' % (f, u))
    t = time.time()
    log = act('[mine]')
    return time.time() - t, log


def deep_pool():
    """A water pool two deep, x -107..-104, z -55..-43, its floor at y 118: the mannequin's eyes are under water at
    the bottom. North of the home spot, whose floor block stays."""
    d('fill -108 118 -56 -103 120 -42 stone', 0.2)
    d('fill -107 119 -55 -104 120 -43 water', 0.5)


def undeep_pool():
    d('fill -108 118 -56 -103 119 -42 air', 0.2)
    d('fill -108 120 -56 -103 120 -42 stone', 0.3)


def into_pool():
    d('tp {m} -105.5 119 -44.5 180 0', 1.0)
    act('[face north] + [pitch] 0')
    look()  # [aimAt] offsets are read in the last look's frame


# ---------------------------------------------------------------- movement


def case_speed():
    """Speed II walks 40% farther in the same time, Slowness I 15% shorter (MobEffects: +0.2 and -0.15 a level,
    add_multiplied_total)."""
    stage()
    base = moved('[forward] 2s')
    home()
    d('effect give {m} speed 30 1', 0.6)
    fast = moved('[forward] 2s')
    home()
    d('effect clear {m}', 0.2)
    d('effect give {m} slowness 30 0', 0.6)
    slow = moved('[forward] 2s')
    d('effect clear {m}', 0.2)
    print('    plain %.2f, speed II %.2f, slowness I %.2f' % (base, fast, slow))
    check('Speed II: 1.4x the distance', 1.3 < fast / base < 1.5, fast / base)
    check('Slowness I: 0.85x the distance', 0.78 < slow / base < 0.92, slow / base)


def case_swift_sneak():
    """Swift Sneak III leggings: sneaking at 0.3 + 0.45 = 0.75 of a walk, 2.5x a plain sneak."""
    stage()
    plain = moved('[forwardSneak] 2s')
    stage(it(37, 'iron_leggings', 1, ench('swift_sneak', 3)))
    swift = moved('[forwardSneak] 2s')
    print('    plain sneak %.2f, Swift Sneak III %.2f' % (plain, swift))
    check('Swift Sneak III: 2.5x the sneak', 2.1 < swift / plain < 2.9, swift / plain)


def case_jump_boost():
    """Jump Boost II: 0.42 + 0.2 jump power (LivingEntity.getJumpBoostPower), a much higher jump."""
    stage()
    y0 = mpos()[1]
    plain = peak_y('[jump]', 1.0) - y0
    d('effect give {m} jump_boost 30 1', 0.6)
    boosted = peak_y('[jump]', 1.2) - y0
    d('effect clear {m}', 0.2)
    print('    plain jump %.2f, Jump Boost II %.2f' % (plain, boosted))
    check('a plain jump about 1.25 high', 1.0 < plain < 1.45, plain)
    check('Jump Boost II about 2.2 high', 1.8 < boosted < 2.7, boosted)


def case_water():
    """In water the server's 0.8 slowdown stands (a walk along a pool's floor at about 2 blocks a second, half the
    land's), and Depth Strider III on the floor brings it back to a land walk (water_movement_efficiency 1)."""
    stage()
    deep_pool()
    into_pool()
    plain = moved('[forward] 2s')
    stage(it(36, 'iron_boots', 1, ench('depth_strider', 3)))
    deep_pool()
    into_pool()
    strider = moved('[forward] 2s')
    undeep_pool()
    home()
    print('    pool floor plain %.2f, Depth Strider III %.2f' % (plain, strider))
    check('plain: a player\'s water walk, 2 s (about 3.5)', 2.6 < plain < 4.6, plain)
    check('Depth Strider III: about 2x', strider / plain > 1.7, strider / plain)


def case_soul_speed():
    """Soul Speed III boots on soul sand: +0.0615 movement speed and the sand's slowdown gone, about 4x a plain walk
    on soul sand."""
    stage()
    d('fill -106 120 -56 -105 120 -43 soul_sand', 0.3)
    plain = moved('[forward] 1.5s')
    stage(it(36, 'iron_boots', 1, ench('soul_speed', 3)))
    d('fill -106 120 -56 -105 120 -43 soul_sand', 0.3)
    fast = moved('[forward] 1.5s')
    boots = [x for x in (inv() or []) if 'iron_boots' in x]
    d('fill -106 120 -56 -105 120 -43 stone', 0.3)
    home()
    print('    on soul sand plain %.2f, Soul Speed III %.2f; boots now %s' % (plain, fast, boots))
    walk = moved('[forward] 1.5s')
    print('    on stone %.2f' % walk)
    check('soul sand slows a plain walk (to about 0.6)', 0.45 < plain / walk < 0.72, plain / walk)
    check('Soul Speed III: much faster on soul sand', fast / plain > 2.2, fast / plain)


# ---------------------------------------------------------------- mining


def case_mining():
    """Haste II mines 1.4x as fast, Mining Fatigue I at 0.3x, Efficiency V far faster (deepslate, wooden pickaxe:
    45 ticks plain)."""
    stage(','.join([it(0, 'wooden_pickaxe'), it(1, 'wooden_pickaxe', 1, ench('efficiency', 5))]))
    put(1, 0, 0, 'deepslate')
    plain, log = mine_secs(1)
    print('    plain %.2f s  %s' % (plain, log[-60:]))
    put(1, 0, 0, 'deepslate')
    d('effect give {m} haste 30 1', 0.6)
    haste, _ = mine_secs(1)
    d('effect clear {m}', 0.2)
    put(1, 0, 0, 'deepslate')
    d('effect give {m} mining_fatigue 30 0', 0.6)
    tired, _ = mine_secs(1)
    d('effect clear {m}', 0.2)
    put(1, 0, 0, 'deepslate')
    act('[slot] 2')
    eff, _ = mine_secs(1)
    print('    haste II %.2f s, fatigue I %.2f s, Efficiency V %.2f s' % (haste, tired, eff))
    check('Haste II faster (about 0.7x the time)', haste < plain * 0.85, haste / plain)
    check('Mining Fatigue I slower (about 3.3x the time)', tired > plain * 2.5, tired / plain)
    check('Efficiency V much faster', eff < plain * 0.35, eff / plain)


def case_aqua_affinity():
    """Under water mining takes 5x as long (submerged_mining_speed 0.2); an Aqua Affinity helmet makes it 1."""
    stage(it(0, 'iron_pickaxe'))
    deep_pool()
    into_pool()
    put(1, 0, 0, 'deepslate')
    print('    in the pool at %s, block %s' % (mpos(), b('/dev/block', dict(zip('xyz', cell(1, 0, 0)))).get('state')))
    wet, log = mine_secs(1)
    print('    ' + log[-100:])
    stage(','.join([it(0, 'iron_pickaxe'), it(39, 'iron_helmet', 1, ench('aqua_affinity', 1))]))
    deep_pool()
    into_pool()
    put(1, 0, 0, 'deepslate')
    aqua, _ = mine_secs(1)
    undeep_pool()
    home()
    print('    under water plain %.2f s, Aqua Affinity %.2f s' % (wet, aqua))
    check('Aqua Affinity mines under water at land speed', aqua < wet * 0.45, aqua / wet)


# ---------------------------------------------------------------- combat


def hit(kind, chain='[wait] 1, [attack] 1 %s'):
    return act(chain % kind)


def case_strength():
    """Strength I adds 3 to a punch (MobEffects: attack_damage +3 a level)."""
    stage()
    summon('pig', 2, 0, TOUGH)
    look()
    act('[aimAt] 2 0 0')
    plain = dealt(hit('pig'))
    d('effect give {m} strength 30 0', 0.6)
    strong = dealt(hit('pig'))
    d('effect clear {m}', 0.2)
    clear_mobs()
    print('    punch %s, with Strength I %s' % (plain, strong))
    check('Strength I: 1 -> 4', plain == 1.0 and strong == 4.0, (plain, strong))


def sweep_cows(sword):
    stage(it(0, sword[0], 1, sword[1]))
    for r in (-1, 0, 1):
        summon('cow', 2, r, 'Health:20f')
    look()
    act('[aimAt] 2 0 0')
    log = hit('cow')
    time.sleep(0.6)
    hp = sorted(mob_hp('cow'))
    clear_mobs()
    return hp, log


def case_sweep():
    """A full-strength sword hit standing still sweeps the cows on either side: 1 damage each with a plain sword,
    1 + 0.75 x 6 = 5.5 with Sweeping Edge III (iron sword, 6)."""
    hp, log = sweep_cows(('iron_sword', ''))
    print('    plain sword: %s  %s' % (hp, log[-80:]))
    check('plain sword: the hit 6, the sweep 1 each (cows have 10)', hp == [4.0, 9.0, 9.0], hp)
    hp, log = sweep_cows(('iron_sword', ench('sweeping_edge', 3)))
    print('    Sweeping Edge III: %s  %s' % (hp, log[-80:]))
    check('Sweeping Edge III: the sweep 5.5 each', hp == [4.0, 4.5, 4.5], hp)
    hp, log = sweep_cows(('iron_axe', ''))
    check('an axe doesn\'t sweep', hp == [1.0, 10.0, 10.0], hp)


def knock_cow(item):
    stage(it(0, item[0], 1, item[1]))
    summon('cow', 2, 0, 'Health:100f,attributes:[{id:"minecraft:max_health",base:100d},{id:"minecraft:movement_speed",base:0d}]')
    d('data merge entity @e[tag=p1,limit=1] {NoAI:0b}', 0.5)
    look()
    act('[aimAt] 2 0 0')
    p0 = mob_pos()
    hit('cow')
    time.sleep(1.5)
    p1 = mob_pos()
    clear_mobs()
    return math.hypot(p1[0] - p0[0], p1[2] - p0[2]) if p0 and p1 else None


def case_knockback():
    """Knockback II: 2 more on top of a hit's 0.4 (Player.getKnockback, causeExtraKnockback). The cow can't walk."""
    plain = knock_cow(('stick', ''))
    strong = knock_cow(('stick', ench('knockback', 2)))
    print('    plain stick %s blocks, Knockback II %s blocks' % (plain, strong))
    check('Knockback II throws the cow far farther', plain is not None and strong is not None and strong > plain * 2.5 and strong > 3, (plain, strong))


def case_fire_aspect():
    """Fire Aspect II sets the pig on fire for 8 s; a plain sword doesn't."""
    stage(','.join([it(0, 'iron_sword'), it(1, 'iron_sword', 1, ench('fire_aspect', 2))]))
    summon('pig', 2, 0, TOUGH)
    look()
    act('[aimAt] 2 0 0')
    hit('pig')
    plain = nums(mob_data('Fire'))
    act('[slot] 2')
    hit('pig')
    lit = nums(mob_data('Fire'))
    clear_mobs()
    print('    Fire after a plain hit %s, after Fire Aspect II %s' % (plain, lit))
    check('Fire Aspect II: about 160 ticks of fire', lit and 120 < lit[0] <= 160, lit)
    check('a plain sword: none', plain and plain[0] <= 0, plain)


def case_bane():
    """Bane of Arthropods V on a spider: Slowness IV (amplifier 3); a plain sword gives none."""
    stage(','.join([it(0, 'iron_sword'), it(1, 'iron_sword', 1, ench('bane_of_arthropods', 5))]))
    summon('spider', 2, 0, TOUGH)
    look()
    act('[aimAt] 2 0 0')
    hit('spider')
    plain = mob_data('active_effects')
    act('[slot] 2')
    log = hit('spider')
    slowed = mob_data('active_effects')
    clear_mobs()
    print('    %s | effects after plain: %r, after Bane V: %r' % (log[-60:], plain[:80], slowed[:120]))
    check('Bane V: Slowness IV on the spider', 'slowness' in slowed and 'amplifier: 3' in slowed, slowed)
    check('a plain sword: no slowness', 'slowness' not in plain, plain)
    check('Bane V adds 12.5 against a spider', dealt(log) == 18.5, log[-60:])


def case_impaling():
    """Impaling V: 12.5 more against a turtle (#sensitive_to_impaling) with a trident in melee (9 base)."""
    stage(','.join([it(0, 'trident'), it(1, 'trident', 1, ench('impaling', 5))]))
    summon('turtle', 2, 0, TOUGH)
    look()
    act('[aimAt] 2 0 0')
    plain = dealt(hit('turtle'))
    act('[slot] 2')
    imp = dealt(hit('turtle'))
    clear_mobs()
    print('    trident %s, Impaling V %s' % (plain, imp))
    check('Impaling V: 9 -> 21.5', plain == 9.0 and imp == 21.5, (plain, imp))


def smash_peak(mace):
    stage(it(0, 'mace', 1, mace))
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    # One block ahead (straight below, the aim assist finds no crosshair spot on it) and up on a 2-block pillar, so it's
    # in reach for the last 5 blocks of the fall: from the floor it is only the last 3, and the swing sometimes comes
    # on the landing tick, too late for a smash.
    d('fill -106 121 -43 -106 122 -43 stone', 0.2)
    d('summon zombie -105.5 123 -42.5 {NoAI:1b,PersistenceRequired:1b,Tags:["p1"],Health:200f,attributes:[{id:"minecraft:max_health",base:200d}],'
      'equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 0.3)
    d('tp {m} -105.5 130 -41.5 180 45', 0.1)
    ys = heights('[attack] 1 zombie', 2.5)
    print('    ' + ' '.join('%.1f' % y for y in ys[:30]) + ' | ' + heights.log.replace('\n', ' | ')[:120])
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
    clear_mobs()
    d('fill -106 121 -43 -106 122 -43 air', 0.2)
    home()
    # The biggest climb after a low point: none for a fall that only goes down, the bounce for Wind Burst. (A cut-off at
    # 2/3 of the samples catches the landing after the bounce, with polling as fast as it is since 2026-12-03.)
    rise, low = 0.0, ys[0]
    for y in ys:
        low = min(low, y)
        rise = max(rise, y - low)
    return rise


def case_wind_burst():
    """Wind Burst I: a smash throws the smasher 1.2 up (the explosion at its feet), so it rises well above the floor;
    a plain mace's smash leaves it there."""
    plain = smash_peak('')
    burst = smash_peak(ench('wind_burst', 1))
    print('    rise after a plain smash %.2f, after Wind Burst I %.2f' % (plain, burst))
    check('Wind Burst I bounces the mannequin up', burst > 3, burst)
    check('a plain smash doesn\'t', plain < 0.5, plain)


def case_lunge():
    """Lunge III: a jab pushes the mannequin 1.37 forward (0.458 a level) and costs food; a plain spear and a hungry
    one (food 6) don't move."""
    stage(it(0, 'iron_spear'))
    plain = moved('[wait] 1, [attack] 1', 1.0)
    stage(it(0, 'iron_spear', 1, ench('lunge', 3)), food=20)
    lunged = moved('[wait] 1, [attack] 1', 1.0)
    stage(it(0, 'iron_spear', 1, ench('lunge', 3)), food=6)
    hungry = moved('[wait] 1, [attack] 1', 1.0)
    print('    plain %.2f, Lunge III %.2f, Lunge III at food 6 %.2f' % (plain, lunged, hungry))
    check('Lunge III pushes forward', lunged > 2.0, lunged)
    check('a plain spear doesn\'t', plain < 0.3, plain)
    check('food 6: no lunge', hungry < 0.3, hungry)


def case_riptide():
    """Riptide III in water launches the mannequin along its look (strength 3); out of water nothing happens."""
    stage(it(0, 'trident', 1, ench('riptide', 3)))
    dry = act('[use] 1s, [wait] 0.5')
    stayed = [x for x in (inv() or []) if 'trident' in x]
    deep_pool()
    into_pool()
    act('[pitch] -10')
    x0, y0, z0 = mpos()
    log = act('[use] 1s, [wait] 1')
    x1, y1, z1 = mpos()
    undeep_pool()
    home()
    went = math.hypot(x1 - x0, z1 - z0)
    print('    dry: %s | in water: %s, moved %.2f' % (dry[-80:], log[-80:], went))
    check('out of water: nothing, the trident stays', 'nothing happened' in dry and stayed, (dry[-80:], stayed))
    check('in water: launched far', went > 5, went)


# ---------------------------------------------------------------- curses and silk touch


def case_binding():
    """Curse of Binding: the helmet can't come out of the head slot (not in creative); a plain one can."""
    stage(it(39, 'iron_helmet', 1, ench('binding_curse', 1)))
    r = b('/inventory', {'action': 'move', 'from': 40, 'to': 2})
    still = [x for x in (inv() or []) if x.startswith('head')]
    check('a bound helmet stays on', 'Curse of Binding' in str(r) and still, (r, still))
    stage(it(39, 'iron_helmet'))
    r = b('/inventory', {'action': 'move', 'from': 40, 'to': 2})
    off = not [x for x in (inv() or []) if x.startswith('head')]
    check('a plain helmet comes off', off, r)


def case_vanishing():
    """Curse of Vanishing: on death the cursed sword is gone, the stick drops."""
    stage(','.join([it(0, 'iron_sword', 1, ench('vanishing_curse', 1)), it(1, 'stick')]))
    d('kill {m}', 2.0)
    items = b('/dev/items', {'x': -105.5, 'y': 121, 'z': -41.5, 'r': 5}).get('items', [])
    print('    dropped: %s' % items)
    check('the stick dropped, the cursed sword vanished', any('stick' in x for x in items) and not any('sword' in x for x in items), items)
    stage()


def xp_points():
    s = (b('/status').get('mannequin') or {}).get('experience', '')
    n = nums(str(s))
    return n


def case_silk_xp():
    """Diamond ore: an iron pickaxe brings experience, Silk Touch and a wooden pickaxe (no drops) bring none."""
    d('data modify storage mc2p:inv/{m} xp_level set value 0', 0.1)
    out = {}
    for name, tool in (('iron', it(0, 'iron_pickaxe')), ('silk', it(0, 'iron_pickaxe', 1, ench('silk_touch', 1))), ('wood', it(0, 'wooden_pickaxe'))):
        stage(tool)
        d('data modify storage mc2p:inv/{m} xp_level set value 0', 0.1)
        d('data modify storage mc2p:inv/{m} xp_points set value 0', 0.1)
        b('/inventory', {'action': 'resync'})
        time.sleep(0.6)
        before = xp_points()
        put(1, 0, 0, 'diamond_ore')
        act('[aimAt] 1 0 0, [mine], [wait] 2')
        orbs = [e for e in b('/dev/entities', {'x': -105.5, 'y': 121, 'z': -42.5, 'r': 4}).get('entities', []) if 'experience_orb' in e]
        time.sleep(1.5)
        out[name] = (before, xp_points(), len(orbs))
    print('    xp (before, after, orbs seen): %s' % out)
    check('iron pickaxe: experience', out['iron'][1] != out['iron'][0], out['iron'])
    check('Silk Touch: none', out['silk'][1] == out['silk'][0] and out['silk'][2] == 0, out['silk'])
    check('wooden pickaxe: none', out['wood'][1] == out['wood'][0] and out['wood'][2] == 0, out['wood'])


# ---------------------------------------------------------------- vision


SHOTS = os.environ.get('MC2P_SHOTS') or __import__('tempfile').mkdtemp(prefix='mc2p-vision-')


def brightness(name):
    """A /look's picture, saved as SHOTS/<name>.jpg (b.py keeps the image only when given a path), and its mean
    brightness, 0-255."""
    import subprocess
    from PIL import Image, ImageStat
    path = os.path.join(SHOTS, name + '.jpg')
    b_py = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'b.py')
    subprocess.run(['python3', '-I', b_py, '/look', '{}', path], capture_output=True)
    return ImageStat.Stat(Image.open(path).convert('L')).mean[0]


def case_vision():
    """The mannequin's own Blindness and Darkness darken its captures and its Night Vision lights up a night; the
    local player's Night Vision doesn't reach them."""
    stage()
    d('time set noon', 0.5)
    day = brightness('day')
    d('effect give {m} blindness 30 0', 2.5)
    blind = brightness('blind')
    d('effect clear {m}', 0.5)
    d('effect give {m} darkness 30 0', 2.5)
    dark = brightness('darkness')
    d('effect clear {m}', 0.5)
    d('time set midnight', 1.0)
    night = brightness('night')
    d('effect give @s night_vision 60 0 true', 1.0)
    users = brightness('night_users_nv')
    d('effect clear @s night_vision', 0.3)
    d('effect give {m} night_vision 60 0', 1.5)
    nv = brightness('night_own_nv')
    d('effect clear {m}', 0.3)
    d('time set noon', 0.5)
    print('    pictures in %s' % SHOTS)
    print('    mean brightness: day %.1f, blind %.1f, darkness %.1f, night %.1f, night with the user\'s NV %.1f, with its own NV %.1f'
          % (day, blind, dark, night, users, nv))
    check('Blindness darkens its view', blind < day * 0.6, (day, blind))
    check('Darkness darkens its view', dark < day * 0.85, (day, dark))
    check('its own Night Vision lights the night', nv > night * 1.5, (night, nv))
    check('the user\'s Night Vision stays out', abs(users - night) < night * 0.2 + 3, (night, users))


# ---------------------------------------------------------------- endermen


def angry():
    return 'angry_at' in mob_data('', kind='enderman')


def stare_test(head=''):
    stage(head)
    d('time set midnight', 0.5)
    d('summon enderman -105.5 121 -49.5 {PersistenceRequired:1b,Tags:["p1"],Rotation:[0f,0f],'
      'attributes:[{id:"minecraft:movement_speed",base:0d}]}', 0.5)
    # Eyes 2.55 up, 8 blocks north; the mannequin's at 1.62: a hair above level.
    act('[face north] + [pitch] -6.6')
    got = False
    end = time.time() + 6
    while time.time() < end and not got:
        got = angry()
        time.sleep(0.3)
    clear_mobs()
    d('time set noon', 0.3)
    return got


def case_enderman():
    """Staring an enderman in the eyes angers it within a few seconds; with a carved pumpkin on, or looking at its
    feet, it doesn't."""
    pumpkin = stare_test(it(39, 'carved_pumpkin'))
    check('a carved pumpkin: no anger', not pumpkin)
    stage()
    d('time set midnight', 0.5)
    d('summon enderman -105.5 121 -49.5 {PersistenceRequired:1b,Tags:["p1"],attributes:[{id:"minecraft:movement_speed",base:0d}]}', 0.5)
    act('[face north] + [pitch] 30')
    time.sleep(5)
    away = angry()
    clear_mobs()
    check('looking at its feet: no anger', not away)
    stared = stare_test()
    check('a stare in the eyes angers it', stared)


# ---------------------------------------------------------------- swimming, Riptide, Wind Burst, endermen, fog, players (2026-12-02)


def where():
    return b('/dev/where', {})


def swim_pool():
    """Five deep, x -107..-104, z -55..-43, its floor at y 115."""
    d('fill -108 115 -56 -103 120 -42 stone', 0.2)
    d('fill -107 116 -55 -104 120 -43 water', 0.5)


def unswim_pool():
    d('fill -108 115 -56 -103 119 -42 air', 0.2)
    d('fill -108 120 -56 -103 120 -42 stone', 0.3)


def case_swim():
    """Sprinting with the eyes under water swims: the server's pose turns to swimming, looking up rises and looking down
    sinks (Player.travel); let go and it stands again. Under a ceiling a standing pose that doesn't fit turns into a
    crouch (Player.updatePlayerPose)."""
    stage()
    swim_pool()
    d('tp {m} -105.5 116 -44.5 180 0', 1.0)
    act('[face north] + [pitch] -30')
    poses = []
    done = threading.Event()

    def poll():
        while not done.is_set():
            poses.append(where().get('pose'))
    th = threading.Thread(target=poll)
    th.start()
    y0 = mpos()[1]
    act('[forwardRun] 1.5s')
    up = mpos()[1] - y0
    done.set()
    th.join()
    act('[wait] 0.5')
    stood = where().get('pose')
    d('tp {m} -105.5 118.5 -44.5 180 0', 1.0)
    act('[face north] + [pitch] 40')
    y1 = mpos()[1]
    act('[forwardRun] 1s')
    down = y1 - mpos()[1]
    unswim_pool()
    home()
    print('    poses while swimming %s; rose %.2f looking up, sank %.2f looking down, then %s' % (sorted(set(poses)), up, down, stood))
    check('the swim pose while swimming', 'swimming' in poses, sorted(set(poses)))
    check('looking up it rises', up > 0.8, up)
    check('looking down it sinks', down > 0.8, down)
    check('standing again after', stood == 'standing', stood)
    # A top slab right over the head: 1.5 of room, too little to stand.
    x, y, z = cell(0, 0, 1)
    d('setblock %d %d %d oak_slab[type=top]' % (x, y, z), 0.6)
    act('[wait] 0.3')
    low = where().get('pose')
    d('setblock %d %d %d air' % (x, y, z), 0.6)
    act('[wait] 0.3')
    up_again = where().get('pose')
    check('under a 1.5 ceiling it crouches, then stands', low == 'crouching' and up_again == 'standing', (low, up_again))


def case_riptide_look():
    """Riptide's spin shows on this client's copy of the mannequin for the 20 ticks, then stops."""
    stage(it(0, 'trident', 1, ench('riptide', 1)))
    deep_pool()
    into_pool()
    seen = []
    done = threading.Event()

    def poll():
        while not done.is_set():
            seen.append(bool(where().get('clientSpin')))
    th = threading.Thread(target=poll)
    th.start()
    act('[use] 1s, [wait] 1.5')
    done.set()
    th.join()
    after = where().get('clientSpin')
    undeep_pool()
    home()
    check('spinning during the launch, not after', any(seen) and not after, (seen.count(True), len(seen), after))


def door_states():
    return [b('/dev/block', {'x': x, 'y': 121, 'z': z}).get('state') for x, z in ((-104, -42), (-107, -42), (-105, -40), (-106, -40))]


def case_wind_trigger():
    """Wind Burst's blast opens a wooden door, flips a lever and puts out a candle beside the smash; an iron door stays
    shut. A plain mace's smash touches none of them."""
    out = {}
    for name, mace in (('plain', ''), ('burst', ench('wind_burst', 1))):
        stage(it(0, 'mace', 1, mace))
        d('setblock -104 121 -42 oak_door[facing=west,half=lower]', 0.1)
        d('setblock -104 122 -42 oak_door[facing=west,half=upper]', 0.1)
        d('setblock -107 121 -42 iron_door[facing=east,half=lower]', 0.1)
        d('setblock -107 122 -42 iron_door[facing=east,half=upper]', 0.1)
        d('setblock -105 121 -40 candle[lit=true]', 0.1)
        d('setblock -106 121 -40 lever[face=floor]', 0.3)
        d('data merge entity {m} {Invulnerable:1b}', 0.1)
        d('fill -106 121 -43 -106 122 -43 stone', 0.2)
        d('summon zombie -105.5 123 -42.5 {NoAI:1b,PersistenceRequired:1b,Tags:["p1"],Health:200f,attributes:[{id:"minecraft:max_health",base:200d}],'
          'equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 0.3)
        d('tp {m} -105.5 130 -41.5 180 45', 0.1)
        log = act('[attack] 1 zombie, [wait] 2')
        out[name] = door_states()
        print('    %s: %s | %s' % (name, out[name], log[-80:]))
        d('data merge entity {m} {Invulnerable:0b}', 0.1)
        clear_mobs()
        d('fill -108 121 -43 -103 122 -40 air', 0.3)
        home()
    wood, iron, candle, lever = out['burst']
    check('Wind Burst: the wooden door opens', 'open=true' in wood, wood)
    check('Wind Burst: the iron door stays shut', 'open=false' in iron, iron)
    check('Wind Burst: the candle goes out', 'lit=false' in candle, candle)
    check('Wind Burst: the lever flips', 'powered=true' in lever, lever)
    check('a plain smash: nothing changed', 'open=false' in out['plain'][0] and 'lit=true' in out['plain'][2] and 'powered=false' in out['plain'][3], out['plain'])


def frozen():
    """The enderman's movement speed reads 0: the freeze modifier (x0) is on it."""
    r = reply('attribute @e[tag=p1,type=enderman,limit=1] minecraft:movement_speed get', 'commands.attribute.value.get.success')
    n = nums(r)
    return bool(n) and n[-1] == 0.0


def case_enderman_freeze():
    """An enderman angry at the mannequin stands still while it stares at it from within 16, and walks again when it
    looks away (EndermanFreezeWhenLookedAt)."""
    stage()
    d('time set midnight', 0.5)
    # nearly held in place: left to wander, it walked out of the fixed stare before it got angry, which starts over. Not a
    # speed of 0, which is what frozen() reads.
    d('summon enderman -105.5 121 -51.5 {PersistenceRequired:1b,Tags:["p1"],attributes:[{id:"minecraft:movement_speed",base:0.01d}]}', 0.5)
    check('not frozen before the stare', not frozen())
    act('[face north] + [pitch] -5.4')
    got = False
    end = time.time() + 8
    while time.time() < end and not got:
        got = frozen()
        time.sleep(0.3)
    act('[pitch] 50')
    time.sleep(1.5)
    after = frozen()
    clear_mobs()
    d('time set noon', 0.3)
    check('frozen while stared at', got)
    check('free again when it looks away', not after)


def case_water_fog():
    """Under water its view starts murky and clears as a player's does (water vision over 30 s): the fog color
    brightens with it."""
    stage()
    deep_pool()
    into_pool()
    d('fill -107 118 -55 -104 118 -55 sea_lantern', 0.3)
    first = brightness('water_first')
    time.sleep(8)
    later = brightness('water_later')
    undeep_pool()
    home()
    print('    under water at first %.1f, 8 s later %.1f' % (first, later))
    check('the view clears over time', later > first * 1.1 + 2, (first, later))


def player_nbt(path):
    """Numbers in the dev player's data at path; read after the colon, since the name (Player442) has digits too."""
    r = reply('data get entity @s ' + path, 'commands.data.entity.query')
    return nums(r[r.find(':') + 1:])


def case_fire_player():
    """Hits on a player go through an invisible endermite stand-in (Hands.playerHit): Fire Aspect II sets the dev player
    on fire for 8 s and Knockback II throws it far, where a plain sword does neither; no stand-in is left over. The dev
    player is in survival for this, with Resistance V and Fire Resistance so nothing hurts it."""
    stage(','.join([it(0, 'iron_sword'), it(1, 'iron_sword', 1, ench('fire_aspect', 2)), it(2, 'iron_sword', 1, ench('knockback', 2))]))
    d('gamemode survival @s', 0.3)
    d('effect give @s resistance 120 4 true', 0.1)
    d('effect give @s fire_resistance 120 0 true', 0.1)
    out = {}
    try:
        for slot, name in ((1, 'plain'), (2, 'fire'), (3, 'knockback')):
            d('tp @s -105.5 121 -43.5 0 0', 0.5)
            # Until the player is back: in a full run the tp once landed late, the start was read where the last hit had
            # thrown it, and the swing found no one in reach (2026-12-16).
            for _ in range(20):
                p = player_nbt('Pos')
                if len(p) >= 3 and abs(p[0] + 105.5) < 0.3 and abs(p[2] + 43.5) < 0.3:
                    break
                time.sleep(0.25)
            time.sleep(1.0)
            act('[slot] %d, [face north] + [pitch] 10' % slot)
            p0 = player_nbt('Pos')
            log = act('[wait] 1, [attack] 1 player')
            time.sleep(1.0)
            p1 = player_nbt('Pos')
            fire = player_nbt('Fire')
            push = math.hypot(p1[0] - p0[0], p1[2] - p0[2]) if len(p0) >= 3 and len(p1) >= 3 else None
            out[name] = (fire[-1] if fire else None, push)
            print('    %s: Fire %s, pushed %s | %s' % (name, out[name][0], push, log[-90:]))
            d('effect give @s fire_resistance 120 0 true', 0.1)
            time.sleep(0.3)
        left = [e for e in b('/dev/entities', {'x': -105.5, 'y': 121, 'z': -43.5, 'r': 12}).get('entities', []) if 'endermite' in e]
    finally:
        d('effect clear @s', 0.1)
        d('gamemode spectator @s', 0.3)
        d('tp @s -101.5 123 -29.5', 0.5)
    check('Fire Aspect II: the player burns about 8 s', out['fire'][0] is not None and 120 < out['fire'][0] <= 160, out['fire'])
    check('a plain sword: no fire', out['plain'][0] is not None and out['plain'][0] <= 0, out['plain'])
    check('Knockback II throws the player far farther', out['knockback'][1] and out['plain'][1] is not None and out['knockback'][1] > out['plain'][1] * 2 and out['knockback'][1] > 3,
          (out['plain'][1], out['knockback'][1]))
    check('no stand-in left', not left, left)


def arrow_damage(difficulty, z=-46.5):
    """Health the dev player loses to one 0.75 s bow shot (power 0.6875, not a crit: ceil(2.06 x 2) = 5) on a difficulty,
    the player standing at z (the mannequin at -41.5)."""
    d('difficulty %s' % difficulty, 0.3)
    d('effect give @s instant_health 1 4 true', 0.6)
    d('tp @s -105.5 121 %.1f 0 0' % z, 1.5)
    h0 = player_nbt('Health')
    log = act('[face north] + [pitch] -1, [use] 0.75s, [wait] 1')
    h1 = player_nbt('Health')
    return (h0[-1] - h1[-1]) if h0 and h1 else None, log


def case_arrow_player():
    """The mannequin's arrows hurt a player the same on every difficulty, as a player's do (a living non-player
    shooter's would scale: x1.5 on Hard, half + 1 on Easy). The dev player stands 5 blocks off in survival."""
    stage(','.join([it(0, 'bow'), it(1, 'arrow', 64)]))
    d('gamemode survival @s', 0.3)
    # Food under 18 first, or natural regeneration heals a point during a reading (Easy read 4.0 on 2026-12-03).
    d('effect give @s hunger 3 255 true', 3.5)
    out = {}
    control = None
    try:
        for diff in ('normal', 'hard', 'easy'):
            out[diff], log = arrow_damage(diff)
            print('    %s: %s | %s' % (diff, out[diff], log[-70:].replace('\n', ' ')))
        # Point-blank, 2.5 blocks: it lands in about a tick, before this client sees the arrow; ownerFor at the summon.
        out['close'], log = arrow_damage('hard', -44.0)
        print('    hard, point-blank: %s' % out['close'])
        # The same shot summoned straight from a command, owned by the mannequin: the mod never sees it in flight.
        import uuid
        u = uuid.UUID(b('/status', {})['uuid']).int
        ints = [((u >> sh) & 0xffffffff) for sh in (96, 64, 32, 0)]
        ints = [i - (1 << 32) if i >= 1 << 31 else i for i in ints]
        d('difficulty hard', 0.3)
        d('effect give @s instant_health 1 4 true', 0.6)
        d('tp @s -105.5 121 -46.5 0 0', 1.5)
        h0 = player_nbt('Health')
        d('summon arrow -105.5 122.4 -42.6 {Owner:[I;%d,%d,%d,%d],Motion:[0d,0d,-2.0625d],damage:2d}' % tuple(ints), 1.0)
        h1 = player_nbt('Health')
        control = (h0[-1] - h1[-1]) if h0 and h1 else None
        print('    control on hard: %s' % control)
    finally:
        d('difficulty normal', 0.2)
        d('effect give @s instant_health 1 4 true', 0.3)
        d('effect give @s saturation 1 20 true', 0.3)
        d('gamemode spectator @s', 0.3)
        d('tp @s -101.5 123 -29.5', 0.5)
        d('kill @e[type=arrow,x=-105,y=121,z=-44,distance=..10]', 0.2)
    # Arrow damage is ceil(impact speed x 2): at 69% power the speed starts at 2.06 and loses 1% a tick, so it lands 4
    # or 5. Scaled it would be 6-7.5 on Hard and 3-3.5 on Easy.
    ok = lambda v: v is not None and 3.9 <= v <= 5.1
    check('Normal: 4-5', ok(out['normal']), out)
    check('Hard: 4-5, not 6-7.5', ok(out['hard']), out)
    check('Easy: 4-5, not 3-3.5', ok(out['easy']), out)
    check('Hard point-blank: 4-5', ok(out['close']), out)
    check('control: an arrow the mod doesn\'t track is scaled on Hard (6-7.5)', control is not None and 5.9 <= control <= 7.6, control)


def tag_line():
    r = b('/look', {})
    for line in (r.get('vision') or '').splitlines():
        if line.startswith('name tags seen through blocks'):
            return line
    return ''


def case_name_tags():
    """A player behind a wall, standing, shows its name tag to the look with a bearing and a distance band (64 blocks at
    most); crouched, invisible, past 64, in a team whose tags are hidden, or in spectator, it doesn't. In plain view
    it's in the mobs line instead. [scan] reports tags it passed on the way round."""
    stage()
    d('fill -110 121 -46 -101 125 -46 stone', 0.3)  # a wall 4.5 blocks north of the mannequin
    d('gamemode creative @s', 0.3)
    out = {}
    try:
        d('tp @s -105.5 121 -53.5 0 0', 1.5)  # 12 blocks off, behind the wall
        out['standing'] = tag_line()
        b('/dev/sneak', {'on': True})
        time.sleep(0.6)
        out['crouched'] = tag_line()
        b('/dev/sneak', {'on': False})
        time.sleep(0.5)
        d('effect give @s invisibility 30 0 true', 0.6)
        out['invisible'] = tag_line()
        d('effect clear @s invisibility', 0.5)
        d('team add mc2p_hidden', 0.1)
        d('team modify mc2p_hidden nametagVisibility never', 0.1)
        d('team join mc2p_hidden @s', 0.5)
        out['team never'] = tag_line()
        d('team remove mc2p_hidden', 0.4)
        # Past the sky platform's edge (z -81): a block to stand on, or the player falls out of the picture.
        d('setblock -106 120 -91 stone', 0.1)
        d('fill -106 120 -108 -106 120 -104 stone', 0.1)
        d('tp @s -105.5 121 -90.5 0 0', 2.0)  # 49 blocks: still in range
        out['49 blocks'] = tag_line()
        d('tp @s -105.5 121 -107.5 0 0', 2.0)  # 66 from the eyes: past 64
        out['66 blocks'] = tag_line()
        d('tp @s -105.5 121 -106.0 0 0', 2.0)  # 64.5 from the eyes, 64.5 to the feet: just past
        out['64.5 blocks'] = tag_line()
        d('tp @s -105.5 121 -104.5 0 0', 2.0)  # 63 to the feet: just inside
        out['63 blocks'] = tag_line()
        d('setblock -106 120 -91 air', 0.1)
        d('fill -106 120 -108 -106 120 -104 air', 0.1)
        d('tp @s -105.5 121 -53.5 0 0', 1.5)
        act('[face south]')
        scan = act('[scan]')
        act('[face north]')
        d('gamemode spectator @s', 0.5)
        out['spectator'] = tag_line()
        d('gamemode creative @s', 0.3)
        d('fill -110 121 -46 -101 125 -46 air', 0.6)
        r = b('/look', {})
        plain = [l for l in (r.get('vision') or '').splitlines() if l.startswith('mobs in view')]
    finally:
        b('/dev/sneak', {'on': False})
        d('effect clear @s', 0.1)
        d('team remove mc2p_hidden', 0.1)
        d('fill -110 121 -46 -101 125 -46 air', 0.2)
        d('setblock -106 120 -91 air', 0.1)
        d('fill -106 120 -108 -106 120 -104 air', 0.1)
        d('gamemode spectator @s', 0.3)
        d('tp @s -101.5 123 -29.5', 0.5)
    for k, v in out.items():
        print('    %-11s %s' % (k, v[:150]))
    print('    scan: ' + scan[-160:].replace('\n', ' '))
    print('    no wall: ' + (plain[0][:150] if plain else ''))
    check('standing behind a wall: tag, straight ahead, 8-16 blocks', 'your user (straight ahead' in out['standing'] and '8-16 blocks' in out['standing'], out['standing'])
    check('crouched: no tag', out['crouched'] == '', out['crouched'])
    check('invisible: no tag', out['invisible'] == '', out['invisible'])
    check('team with tags hidden: no tag', out['team never'] == '', out['team never'])
    check('49 blocks: tag, 32-64', '32-64 blocks' in out['49 blocks'], out['49 blocks'])
    check('66 blocks: no tag', out['66 blocks'] == '', out['66 blocks'])
    check('64.5 blocks: no tag', out['64.5 blocks'] == '', out['64.5 blocks'])
    check('63 blocks: tag', '32-64 blocks' in out['63 blocks'], out['63 blocks'])
    check('spectator: no tag', out['spectator'] == '', out['spectator'])
    check('[scan] reports the tag', 'name tags seen through blocks: your user' in scan, scan[-200:])
    check('no wall: in the mobs line, not as a tag', plain and 'your user' in plain[0], plain)


CASES = [case_speed, case_swift_sneak, case_jump_boost, case_water, case_soul_speed, case_mining, case_aqua_affinity,
         case_strength, case_sweep, case_knockback, case_fire_aspect, case_bane, case_impaling, case_wind_burst, case_lunge,
         case_riptide, case_binding, case_vanishing, case_silk_xp, case_vision, case_enderman,
         case_swim, case_riptide_look, case_wind_trigger, case_enderman_freeze, case_water_fog, case_fire_player, case_arrow_player, case_name_tags]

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
