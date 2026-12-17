"""[face] and [pitch]: absolute looks from odd starting angles end where asked; bad input errors."""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *
def st(): return (b('/status') or {}).get('mannequin')
ok = True
def check(chain, yaw, pitch):
    global ok
    log = act(chain); s = st()
    dy = abs(((s['yaw'] - yaw) + 180) % 360 - 180)
    good = dy < 0.1 and abs(s['pitch'] - pitch) < 0.1
    ok &= good
    print("%-46s -> yaw %7.2f pitch %6.2f %s | %s" % (chain, s['yaw'], s['pitch'], "PASS" if good else "FAIL", log.replace("\n", " | ")[-90:]))
act('[pitch] 0')  # [lookDown] is relative: start level, whatever the last test left
check('[turnRight] 37, [lookDown] 23, [face west]', 90, 23)
check('[turnLeft] 211, [face north], [pitch] 30', 180, 30)
check('[face] -90, [pitch] -45', -90, -45)
check('[turnRight] 68, [face south], [pitch] 0', 0, 0)
check('[face east] + [pitch] 60', -90, 60)
r = b('/act', {'chain': '[face]', 'look': False}); print("no yaw:", (r.get('error') or r.get('log') or '')[:120])
r = b('/act', {'chain': '[pitch]', 'look': False}); print("no pitch:", (r.get('error') or r.get('log') or '')[:120])
check('[pitch] 0, [face south]', 0, 0)
print("ALL PASS" if ok else "SOME FAIL")
