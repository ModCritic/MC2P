"""Kill credit test: an arrow kill counts; a creeper hit by an arrow that then vanishes alive doesn't;
a creeper nobody hit that /kill ends doesn't."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *

def kills(): return b('/dev/kills', {}).get('kills', [])
def mannequin(): return (b('/status') or {}).get('mannequin')

d('kill @e[type=creeper,x=-105,y=121,z=-41,distance=..60]', 0.2)
d('kill @e[type=arrow,x=-105,y=121,z=-41,distance=..60]', 0.2)
d('tp {m} -105.5 121 -41.5', 0.6)
s = mannequin()
dy = ((180 - s['yaw']) + 180) % 360 - 180
act('[turnRight] %.1f + [lookDown] %.1f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.1f + [lookDown] %.1f' % (-dy, -s['pitch']))
d('data modify storage mc2p:inv/{m} items set value [{Slot:2b,id:"minecraft:bow",count:1},{Slot:3b,id:"minecraft:arrow",count:20}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0)
print("status yaw/pitch:", mannequin()['yaw'], mannequin()['pitch'])
print("act slot:", act('[slot] 3'))

def shoot_at(health, tag):
    d('summon creeper -105.5 121 -49.5 {NoAI:1b,Health:%sf,Tags:["%s"]}' % (health, tag), 1.0)
    return act('[use] 1s')

k0 = len(kills())
# 1. arrow kill: a 1-health creeper 8 blocks ahead
print("1 shot:", shoot_at(1, "kt1")); time.sleep(2.0)
k1 = kills()[k0:]
print("1 kills:", k1, "PASS" if any(k.startswith("creeper") and "(arrow)" in k for k in k1) else "FAIL")
# 2. arrow hit that doesn't kill, then the creeper vanishes alive (the client loses it, as with an explosion's discard)
k0 = len(kills())
print("2 shot:", shoot_at(20, "kt2")); time.sleep(1.5)
d('tp @e[tag=kt2] -105.5 400 -2000', 2.5)
d('kill @e[tag=kt2]', 1.5)  # dies far away, out of the client's view: must not count either
k2 = kills()[k0:]
print("2 kills:", k2, "PASS" if not k2 else "FAIL")
# 3. a creeper nobody hit, ended by /kill in view
k0 = len(kills())
d('summon creeper -105.5 121 -49.5 {NoAI:1b,Tags:["kt3"]}', 1.0)
d('kill @e[tag=kt3]', 2.0)
k3 = kills()[k0:]
print("3 kills:", k3, "PASS" if not k3 else "FAIL")
d('kill @e[type=arrow,x=-105,y=121,z=-41,distance=..60]', 0.2)
d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
