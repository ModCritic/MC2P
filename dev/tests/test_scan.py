"""[scan]: zombies ahead (f10), right (r12), left (r-8), behind (f-15) and one behind a dirt wall (hidden).
The scan should list the four in the open with those offsets, not the walled one, and end facing north.
A plain look from the same spot (the control) shows only the one ahead."""
import os, sys, time, re
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
b("/dev/unpause", {})
for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('tp {m} -105.5 121 -41.5', 0.8); act('[face north] + [pitch] 0')
Z = '{NoAI:1b,Tags:["ks"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}'
for x, z in ((-105.5, -51.5), (-93.5, -41.5), (-113.5, -41.5), (-105.5, -26.5), (-99.5, -47.5)):
    d('summon zombie %.1f 121 %.1f %s' % (x, z, Z), 0.2)
d("fill -104 121 -46 -97 124 -46 dirt", 0.3)   # a wide wall hides the one at -99.5 -47.5
time.sleep(1.0)
look = b('/look', {})
t = look.get('text') or str(look)
m = re.search(r'mobs in view: ([^\n]*)', t)
print("control look:", m.group(1)[:200] if m else t[:200])
print("before scan:", b("/status")["mannequin"]["pitch"]); log = act("[scan]")
print("scan:", log)
s = b('/status')['mannequin']
print("facing after:", s['yaw'], s['pitch'])
want = ["f10 r0", "r12", "r-8", "f-15"]
ok = all(w in log for w in want) and log.count("zombie") == 4 and abs(((s['yaw'] - 180) + 180) % 360 - 180) < 0.5
print("PASS" if ok else "FAIL")
d("kill @e[tag=ks]", 0.3); d("fill -104 121 -46 -97 124 -46 air", 0.3)
