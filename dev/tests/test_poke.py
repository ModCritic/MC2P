"""Poke hurt sounds: a NoAI zombie behind the mannequin (out of view, in its line of sight) is poked every 5 s by
Mobs. Counts "Zombie hurts" events reaching Claude while the mannequin is idle, then while it places and mines."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
b("/dev/unpause", {})
for h in ["zombie", "skeleton", "creeper", "item", "arrow", "wandering_trader", "trader_llama"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('tp {m} -105.5 121 -41.5', 0.8)
d('data modify storage mc2p:inv/{m} items set value [{Slot:0b,id:"minecraft:dirt",count:64}]', 0.3)
b('/inventory', {'action': 'resync'}); time.sleep(1.0); act('[slot] 1, [face north] + [pitch] 60')
d('summon zombie -105.5 121 -36.5 {NoAI:1b,Tags:["kz"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}', 0.5)
def hurts(c): return sum(e.count("Zombie hurts") for e in b('/events', {'since': c, 'wait': 0}).get('events', []))
c = b('/events', {})['cursor']; time.sleep(11)
print("idle 11 s: Zombie hurts heard", hurts(c))
c = b('/events', {})['cursor']; t0 = time.time()
while time.time() - t0 < 11:
    act('[use], [mine], [use], [mine]')
print("placing and mining 11 s: Zombie hurts heard", hurts(c))
d('kill @e[tag=kz]', 0.3)
for x1, x2 in ((-145, -106), (-105, -65)):
    d('fill %d 121 -81 %d 127 -1 air replace dirt' % (x1, x2), 0.2)
d('kill @e[type=item,x=-105,y=121,z=-41,distance=..60]', 0.2)
