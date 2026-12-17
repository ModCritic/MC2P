"""Simulated mob sounds. The local player goes 40 blocks straight up (past the 16-block sound range, still tracking
every mob), so anything Claude hears comes from SoundSim. Then it comes back within range: each sound once."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *

def cursor(): return b('/events', {})['cursor']
def heard(c, word):
    return [e for e in b('/events', {'since': c, 'wait': 0}).get('events', []) if word in e]
results = []
def check(name, ok, info):
    results.append(ok)
    print("%-22s %s | %s" % (name, "PASS" if ok else "FAIL", info))

b("/dev/unpause", {})
for h in ["zombie", "skeleton", "creeper", "cow", "item", "arrow"]:
    d('kill @e[type=%s,x=-105,y=121,z=-41,distance=..60]' % h, 0.1)
d('tp {m} -105.5 121 -41.5', 0.8); act('[face north] + [pitch] 0')
Z = '{NoAI:1b,Tags:["ks"],equipment:{head:{id:"minecraft:leather_helmet",count:1}}}'
# A wall between them: a mob in sight gets Mobs' 0-damage poke every 5 s, and a /damage inside the half-second
# cooldown that starts sends no damage event and, as in vanilla, no hurt sound (LivingEntity.hurtServer; a /kill
# bypasses the cooldown since 26.4). Sounds still carry past walls.
d('fill -108 121 -39 -103 123 -39 dirt', 0.3)

# far: the local player 40 blocks up
d('tp @s -105.5 161 -41.5', 1.5)
c = cursor()
d('summon zombie -105.5 121 -36.5 ' + Z, 0.5)      # 5 behind the mannequin, out of view
for _ in range(30):                                  # groans come every few seconds on average
    time.sleep(1)
    if heard(c, "Zombie groans"):
        break
g = heard(c, "Zombie groans")
check("far: groans", bool(g), g[:2])
c = cursor(); d('damage @e[tag=ks,limit=1] 2 minecraft:generic', 1.5)
h = heard(c, "Zombie is hurt")
check("far: hurts once", len(h) == 1, h)
c = cursor(); d('kill @e[tag=ks]', 1.5)
k = heard(c, "Zombie dies"); hk = heard(c, "Zombie is hurt")
check("far: dies, no hurt sound", len(k) == 1 and not hk, k + hk)
c = cursor(); d('summon creeper -105.5 121 -36.5 {NoAI:1b,Tags:["ks"],ignited:1b,Fuse:200s}', 2.5)
f = heard(c, "Creeper hisses")
check("far: fuse hiss", bool(f), f)
d('kill @e[tag=ks]', 0.5)

# near: back to 4 blocks above the mannequin; real sounds arrive and the simulation must stay out of it
d('tp @s -105.5 125 -41.5', 1.5)
d('summon zombie -105.5 121 -36.5 ' + Z, 3.5)
c = cursor(); d('damage @e[tag=ks,limit=1] 2 minecraft:generic', 1.5)
h = heard(c, "Zombie is hurt")
check("near: hurts exactly once", len(h) == 1, h)
d('kill @e[tag=ks]', 0.5)
d('fill -108 121 -39 -103 123 -39 air', 0.3)
print("PASSED %d of %d" % (sum(results), len(results)))
