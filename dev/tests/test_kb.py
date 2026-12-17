"""Knockback: a zombie that can't walk (movement speed 0, 200 health) starts at z -44.0 and is hit once with
the mannequin standing, once at a sprint, facing north (-z). Prints how far north each hit pushed it,
read from a look's mobs line. Vanilla: the sprint hit adds 0.5 to the base 0.4 (Player.attack)."""
import os, sys, time, re
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
def st(): return (b('/status') or {}).get('mannequin')
H = ('{Tags:["kbz"],PersistenceRequired:1b,equipment:{head:{id:"minecraft:leather_helmet",count:1}},'
     'attributes:[{id:"minecraft:movement_speed",base:0.0},{id:"minecraft:max_health",base:200.0}],Health:200f}')
b("/dev/unpause", {})
for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
if st() is None:
    b('/spawn', {}); time.sleep(2.5)
    d('tp {m} -105.5 121 -41.5', 0.6)  # it spawns at the world spawn, as a player does
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:iron_sword",count:1}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0); act('[slot] 1')
def face_north():
    act('[face north] + [pitch] 0') if 'face' in sys.argv else None
    s = st(); dy = ((180 - s['yaw']) + 180) % 360 - 180
    act('[turnRight] %.2f + [lookDown] %.2f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.2f + [lookDown] %.2f' % (-dy, -s['pitch']))
def zombie_z():
    s = st()
    txt = b('/look', {})
    t = txt.get('text') or txt.get('look') or str(txt)
    m = re.search(r'zombie \d+ f(-?[\d.]+) r(-?[\d.]+)', t)
    return (s['z'] - float(m.group(1))) if m else None, s['z'], (m.group(0) if m else t[:200])
for mode in ("still", "sprint", "still", "sprint"):
    b("/dev/unpause", {}); d("kill @e[tag=kbz]", 0.5)
    d('tp {m} -105.5 121 %.1f' % (-41.5 if mode == "still" else -36.5), 0.8); face_north()
    d('summon zombie -105.5 121 -44.0 ' + H, 1.5)
    log = act('[attack] 1' if mode == "still" else '[forwardRun] 6 + [attack] 1')
    time.sleep(1.5); act('[face north] + [pitch] 0' if 'face' in sys.argv else '[wait] 0.1')
    zz, mz, seen = zombie_z()
    print("%-6s pushed %s blocks | %s | %s" % (mode, "%.2f" % (-44.0 - zz) if zz is not None else "?", seen, log.replace("\n", " | ")[-110:]))
d('kill @e[tag=kbz]', 0.3)
