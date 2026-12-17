"""Arrow feedback test. Reads the mod's event journal (/events with since) after each shot:
1. hit: a NoAI creeper 8 ahead -> "your arrow hit creeper"
2. stuck in view: no target, aim 10 deg down -> "stuck in the stone at f.. r0 u-1" (the platform floor ahead)
3. out of view: shoot, then turn 180 before it lands -> "landed out of view"
"""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *

def mannequin(): return (b('/status') or {}).get('mannequin')

for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('kill @e[type=creeper,x=-105,y=121,z=-41,distance=..60]', 0.2)
d('kill @e[type=arrow,x=-105,y=121,z=-41,distance=..60]', 0.2)
d('tp {m} -105.5 121 -41.5', 0.6)
# The lane north of the spot must be open: blocks other suites leave there catch the arrows, and case 2 can pass with its
# arrow stuck in one at body height instead of the floor (seen 2026-12-14).
d('fill -109 121 -62 -102 126 -42 air', 0.5)
s = mannequin()
dy = ((180 - s['yaw']) + 180) % 360 - 180
act('[turnRight] %.1f + [lookDown] %.1f' % (dy, -s['pitch']) if dy >= 0 else '[turnLeft] %.1f + [lookDown] %.1f' % (-dy, -s['pitch']))
d('data modify storage mc2p:inv/{m} items set value [{Slot:2b,id:"minecraft:bow",count:1},{Slot:3b,id:"minecraft:arrow",count:20}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0)
act('[slot] 3')

def cursor(): return b('/events', {})['cursor']
def after(c, wait=2.5):
    time.sleep(wait)
    return [e for e in b('/events', {'since': c, 'wait': 0}).get('events', []) if 'arrow' in e]

def check(name, evs, want):
    ok = any(want in e for e in evs)
    print(name, evs, "PASS" if ok else "FAIL")

# 1. hit
d('summon creeper -105.5 121 -49.5 {NoAI:1b,Tags:["ka1"]}', 1.0)
c = cursor(); act('[use] 1s'); check("1 hit:", after(c), "your arrow hit creeper")
d('kill @e[tag=ka1]', 0.5)
# 2. stuck in view: 10 deg down, the floor ahead
c = cursor(); act('[lookDown] 10, [use] 1s'); check("2 stuck in view:", after(c), "u-1 (")  # in the floor, not a leftover block
# 3. out of view: level shot, then turn away at once
c = cursor(); act('[lookUp] 10, [use] 1s, [turnRight] 180'); check("3 out of view:", after(c, 4), "landed out of view")
act('[turnLeft] 180')
d('kill @e[type=arrow,x=-105,y=121,z=-41,distance=..60]', 0.2)
