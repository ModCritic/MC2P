"""[attack] log wording: a creeper killed by the sword says "died"; one that blows up while attacked says
"blew up (it didn't die)" and isn't credited in /dev/kills."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
def st(): return (b('/status') or {}).get('mannequin')
for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
if st() is None:
    b('/spawn', {}); time.sleep(2.5)
d('tp {m} -105.5 121 -41.5', 0.6)
s = st(); dy = ((180 - s['yaw']) + 180) % 360 - 180
act('[turnRight] %.1f + [lookDown] %.1f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.1f + [lookDown] %.1f' % (-dy, -s['pitch']))
if st() is None:
    b('/spawn', {}); time.sleep(2.5)
    d('tp {m} -105.5 121 -41.5', 0.6)
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:iron_sword",count:1},{Slot:1b,id:"minecraft:dirt",count:16},'
  '{Slot:36b,id:"minecraft:iron_boots",count:1},{Slot:37b,id:"minecraft:iron_leggings",count:1},'
  '{Slot:38b,id:"minecraft:iron_chestplate",count:1},{Slot:39b,id:"minecraft:iron_helmet",count:1}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0)
b('/inventory', {'action': 'move', 'from': 2, 'to': 20}); time.sleep(0.3)
b('/inventory', {'action': 'move', 'from': 20, 'to': 2}); time.sleep(0.3)
print("inventory:", inv())
act('[slot] 1'); d('data modify entity {m} Health set value 20f', 0.3)
def kills(): return b('/dev/kills', {})['kills']
# B: a real kill
k0 = len(kills())
d('summon creeper -105.5 121 -43.5 {NoAI:1b,Health:1f,Tags:["kb"]}', 1.0)
log = act('[attack] 1'); time.sleep(1.0)
print("B log:", log); kb = kills()[k0:]
print("B kills:", kb, "PASS" if "died" in log and "blew up" not in log and kb and kb[0].startswith("creeper") else "FAIL")
# A: hit, then it blows up during the attack
k0 = len(kills())
d('summon creeper -105.5 121 -43.5 {NoAI:1b,ignited:1b,Tags:["ka"]}', 0.2)
log = act('[attack] 3'); time.sleep(1.5)
print("A log:", log); ka = kills()[k0:]
print("A kills:", ka, "PASS" if "blew up (it didn't die)" in log and " died" not in log.replace("didn't die", "") and not ka else "FAIL")
print("health after:", st()['health'])
d('data modify entity {m} Health set value 20f', 0.3)
d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
