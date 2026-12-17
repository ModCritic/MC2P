import os, sys, time, threading
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
def st(): return (b('/status') or {}).get('mannequin')
H = '{NoAI:1b,Tags:["kt"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}'
for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('tp {m} -105.5 121 -41.5', 0.6)
s = st(); dy = ((180 - s['yaw']) + 180) % 360 - 180
act('[turnRight] %.1f + [lookDown] %.1f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.1f + [lookDown] %.1f' % (-dy, -s['pitch']))
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:iron_sword",count:1}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0); act('[slot] 1')
def kills(): return b('/dev/kills', {})['kills']
# 1: Claude's kill
k0 = len(kills())
d('summon zombie -105.5 121 -43.5 ' + H + ',Health:1f}', 1.5)
log = act('[attack] 1'); time.sleep(1.0); k = kills()[k0:]
print("1:", log); print("1 kills:", k, "PASS" if log.endswith("zombie 1 died") or "zombie 1 died\n" in log or ("died" in log and "something else" not in log) and k else "FAIL")
# 2: another zombie lands the last hit during the attack
k0 = len(kills())
d('summon zombie -105.5 121 -43.5 ' + H + ',Health:20f}', 0.3)
d('summon zombie -107.5 121 -45.5 ' + H + ',Tags:["kt","other"]}', 1.5)
def other():
    time.sleep(0.9)  # after the first swing (charge wait ~0.6 s)
    d('execute as @e[tag=other,limit=1] run damage @e[type=zombie,tag=kt,tag=!other,limit=1,sort=nearest] 40 minecraft:mob_attack by @s', 0)
th = threading.Thread(target=other); th.start()
log = act('[attack] 3'); th.join(); time.sleep(1.0); k = kills()[k0:]
print("2:", log); print("2 kills:", k, "PASS" if "died (something else dealt the last hit)" in log and not k else "FAIL")
d('kill @e[tag=kt]', 0.3); d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
