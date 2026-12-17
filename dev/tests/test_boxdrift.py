"""Replays a chain that walls the mannequin in with dirt (two blocks a side, turning 90 between sides) with no mobs and
logs the mannequin's position after each step group, to show any drift. Arg "respawn" kills and respawns the mannequin
first, as after a death."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
def st(): return (b('/status') or {}).get('mannequin')
def pos(tag):
    s = st(); print("%-28s x %.2f z %.2f y %.2f yaw %s pitch %s ground %s" % (tag, s['x'], s['z'], s['y'], s['yaw'], s['pitch'], s['onGround']))

for h in ["zombie", "skeleton", "creeper", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
if len(sys.argv) > 1 and sys.argv[1] == "respawn":
    d('kill {m}', 2.5)
if st() is None:
    b('/spawn', {}); time.sleep(1.5)
d('tp {m} -105.5 121 -41.5', 0.6)
s = st()
dy = ((180 - s['yaw']) + 180) % 360 - 180
act('[turnRight] %.1f + [lookDown] %.1f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.1f + [lookDown] %.1f' % (-dy, -s['pitch']))
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:iron_sword",count:1},{Slot:1b,id:"minecraft:dirt",count:16},'
  '{Slot:36b,id:"minecraft:iron_boots",count:1},{Slot:37b,id:"minecraft:iron_leggings",count:1},'
  '{Slot:38b,id:"minecraft:iron_chestplate",count:1},{Slot:39b,id:"minecraft:iron_helmet",count:1}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0)
act('[slot] 1')
time.sleep(1.0)
pos("start")
steps = ["[wait] 1, [slot] 2, [lookUp] 180, [lookDown] 150", "[use]", "[lookUp] 30, [use]",
         "[turnRight] 90, [lookDown] 30, [use]", "[lookUp] 30, [use]",
         "[turnRight] 90, [lookDown] 30, [use]", "[lookUp] 30, [use]",
         "[turnRight] 90, [lookDown] 30, [use]", "[lookUp] 30, [use]"]
for s_ in steps:
    log = act(s_).replace("\n", " | ")
    time.sleep(0.3)
    pos(s_[-30:]); print("    ", log[-120:])
