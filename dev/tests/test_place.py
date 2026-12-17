"""Placement messages: where a placed block went; own space; a mob in the way."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
b("/dev/unpause", {})
for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('tp {m} -105.5 121 -41.5', 0.8)
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:dirt",count:16}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0); act('[slot] 1')
ok = True
def check(name, log, want):
    global ok
    good = want in log
    ok &= good
    print("%-12s %s | %s" % (name, "PASS" if good else "FAIL", log.replace("\n", " | ")[-150:]))
# 1. a plain place on the floor ahead
check("placed at", act('[face north] + [pitch] 60, [use]'), "placed dirt at f1 r0 u0")
# 2. head-high block ahead, crosshair on its near side: the new block would go into the mannequin's own cell
d('setblock -106 122 -43 dirt', 0.5)
check("own space", act('[pitch] 0, [use]'), "into your own space")
# 3. a zombie standing where the block would go (west floor, nothing there yet)
d('summon zombie -106.5 121 -41.5 {NoAI:1b,Tags:["kp"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 1.5)
check("mob in way", act('[face west] + [pitch] 60, [use]'), "is standing in the way")
d('kill @e[tag=kp]', 0.3)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
print("ALL PASS" if ok else "SOME FAIL")
