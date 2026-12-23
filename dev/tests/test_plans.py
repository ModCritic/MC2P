"""Plan tools and [attack] targets, on the sky platform (stone floor at y 120, mannequin feet at y 121).
Each case sets up its own blocks around -105.5 -41.5 facing north (-z), runs one chain, and checks the world."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *

def st(): return (b('/status') or {}).get('mannequin')
def blk(x, y, z): return b('/dev/block', {'x': x, 'y': y, 'z': z}).get('state')
results = []
def check(name, ok, log):
    results.append((name, ok))
    print("%-12s %s | %s" % (name, "PASS" if ok else "FAIL", log.replace("\n", " | ")[-260:]))

def reset(items):
    b("/dev/unpause", {})
    for h in ["zombie", "skeleton", "creeper", "cow", "item", "arrow"]:
        d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
    d('fill -115 121 -56 -95 128 -30 air', 0.4)          # clear the test area above the floor
    d('fill -115 120 -56 -95 120 -30 stone', 0.4)        # and mend the floor
    d('tp {m} -105.5 121 -41.5', 0.8)
    act('[face north] + [pitch] 0')
    d('data modify storage mc2p:inv/{m} items set value [%s]' % items, 0.3)
    b('/inventory', {'action': 'resync'}); time.sleep(1.0); act('[slot] 1')

KIT = '{Slot:0b,id:"minecraft:iron_pickaxe",count:1},{Slot:1b,id:"minecraft:dirt",count:64},{Slot:2b,id:"minecraft:iron_sword",count:1},{Slot:3b,id:"minecraft:iron_shovel",count:1}'

# --- [attack] targets: a cow ahead-left, a zombie ahead-right, both 2 blocks out and in reach
reset(KIT)
Z = '{NoAI:1b,Tags:["kt"],equipment:{head:{id:"minecraft:leather_helmet",count:1}},attributes:[{id:"minecraft:max_health",base:100.0}],Health:100f}'
d('summon cow -106.5 121 -43.5 {NoAI:1b,Tags:["kt"]}', 0.2)
d('summon zombie -104.5 121 -43.5 ' + Z, 1.2)
log = act('[slot] 3, [attack] 1 cow')
check("attack cow", "hit cow" in log, log)
log = act('[attack] 1 zombie')
check("attack zombie", "hit zombie" in log, log)
log = act('[attack] 1 skeleton')
check("attack none", "nothing to hit (no skeleton" in log, log)
d('kill @e[tag=kt]', 0.3)

# --- [upStairs]: steps at f1 (1 high), f2 (2 high), f3 (3 high), then a wall 2 above the top step at f4
reset(KIT)
for f, top in ((1, 121), (2, 122), (3, 123)):
    d('fill -106 121 %d -106 %d %d stone' % (-42 - f, top, -42 - f), 0.15)
d('fill -106 121 -46 -106 125 -46 stone', 0.3)
log = act('[upStairs]')
s = st()
check("upStairs", "climbed 3 blocks" in log and abs(s['y'] - 124) < 0.1 and abs(s['z'] - (-44.5)) < 0.35, log + " | at %.2f %.2f %.2f" % (s['x'], s['y'], s['z']))

# --- [tunnel] 5 into a stone block
reset(KIT)
d('fill -107 121 -48 -105 123 -43 stone', 0.3)
log = act('[tunnel] 5')
s = st()
ok = all(blk(-106, y, z) == 'air' for y in (121, 122) for z in range(-47, -42)) and abs(s['z'] - (-46.5)) < 0.35
check("tunnel", ok and "tunneled 5 of 5" in log, log + " | at %.2f %.2f" % (s['x'], s['z']))

# --- [bridge] 4 across a gap in the floor
reset(KIT)
d('fill -106 120 -46 -106 120 -43 air', 0.3)
log = act('[slot] 2, [bridge] 4')
s = st()
ok = all(blk(-106, 120, z) == 'dirt' for z in range(-46, -42)) and s['y'] > 120.9
check("bridge", ok and "bridged 4 blocks" in log, log + " | at %.2f %.2f %.2f" % (s['x'], s['y'], s['z']))

reset(KIT)
d('fill -106 120 -46 -106 120 -43 air', 0.3)
log = act('[slot] 2, [speedBridge] 4')
s = st()
ok = all(blk(-106, 120, z) == 'dirt' for z in range(-46, -42)) and s['y'] > 120.9
check("speedBridge", ok and "bridged 4 blocks" in log, log + " | at %.2f %.2f %.2f" % (s['x'], s['y'], s['z']))

# --- a dirt layer on the stone floor to dig and rebuild (feet at y 122 on it)
def dirt_floor():
    d('fill -112 121 -52 -99 121 -38 dirt', 0.4)
    d('tp {m} -105.5 122 -41.5', 0.8)
    act('[face north] + [pitch] 0')

reset(KIT); dirt_floor()
log = act('[slot] 4, [breakFloor] 3x2 f2 r0')
s = st()
cells = [(-106 + r, -43 - f) for f in range(0, 3) for r in range(0, 2)]   # f2..f4 -> z -44..-46, r0..r1 -> x -106..-105
dug = all(blk(x, 121, z) == 'air' for x, z in [(-106, -44), (-106, -45), (-106, -46), (-105, -44), (-105, -45), (-105, -46)])
check("breakFloor", dug and "broke 6 blocks" in log and abs(s['y'] - 121) < 0.1, log + " | at %.2f %.2f %.2f" % (s['x'], s['y'], s['z']))

reset(KIT); dirt_floor()
d('fill -106 121 -46 -105 121 -44 air', 0.3)
log = act('[slot] 2, [buildFloor] 3x2 f2 r0')
built = all(blk(x, 121, z) == 'dirt' for x in (-106, -105) for z in (-44, -45, -46))
check("buildFloor", built and "placed 6 floor blocks" in log, log)

# --- a 3x3 dirt wall at f3, columns r-1..r1, rows y 121..123; then break it again
reset(KIT)
log = act('[slot] 2, [buildWall] 3x3 f3 r-1')
wall = [(x, y, -45) for x in (-107, -106, -105) for y in (121, 122, 123)]
built = all(blk(*c) == 'dirt' for c in wall)
check("buildWall", built and "placed 9 blocks" in log, log + " | " + str([blk(*c) for c in wall]))
d('tp {m} -105.5 121 -41.5', 0.8); act('[face north] + [pitch] 0')   # plan offsets are from where it stands
log = act('[slot] 4, [breakWall] 3x3 f3 r-1')
gone = all(blk(*c) == 'air' for c in wall)
check("breakWall", gone and "broke 9 blocks" in log, log)

d('fill -115 121 -56 -95 128 -30 air', 0.4); d('fill -115 120 -56 -95 120 -30 stone', 0.4)
d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
print("PASSED %d of %d" % (sum(1 for _, ok in results if ok), len(results)))
