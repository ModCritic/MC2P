"""A look from inside a sealed tunnel the player has never seen into (2026-12-16).

Three tunnels 1 wide, 2 high and 13 long are carved in a stone shell at y 20, about 180 blocks east of the player's
spectator spot over the sky arena, each with iron, gold and coal ore in its walls. The mannequin is put in each one
facing down it, and its first look must list the three ores at their offsets and no more blocks than a sealed tunnel
shows. Before the fix, captures culled with the player's section graph: the look listed caves seen through stone (212 to
2443 blocks) and never the tunnel's ores."""
import os, re, sys, time
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from t import *

Y = 20
X = 75
SITES = (-65, -41, -17)
ORES = (('iron_ore', 3, 1, 0), ('gold_ore', 6, -1, 1), ('coal_ore', 9, 0, -1))

b('/dev/unpause', {})
d('gamemode spectator @s', 0.2)
d('tp @s -101.5 123 -29.5 -90 30', 0.5)
passed = 0
for z in SITES:
    d('fill %d %d %d %d %d %d stone' % (X - 2, Y - 2, z - 2, X + 14, Y + 3, z + 2), 0.3)
    d('fill %d %d %d %d %d %d air' % (X, Y, z, X + 12, Y + 1, z), 0.3)
    d('setblock %d %d %d iron_ore' % (X + 3, Y, z + 1), 0.1)
    d('setblock %d %d %d gold_ore' % (X + 6, Y + 1, z - 1), 0.1)
    d('setblock %d %d %d coal_ore' % (X + 9, Y - 1, z), 0.1)
    time.sleep(1.0)
    d('tp {m} %.1f %d %.1f' % (X + 0.5, Y, z + 0.5), 0.3)
    act('[face east] + [pitch] 0')
    time.sleep(0.3)
    r = b('/look', {})
    v = r.get('vision') or ''
    m = re.search(r'(\d+) distinct blocks visible', v)
    n = int(m.group(1)) if m else 0
    missing = [o for o, f, r, u in ORES
               if not re.search(r'f%d r%d u%d %s|%s \d+, nearest f%d r%d u%d' % (f, r, u, o, o, f, r, u), v)]
    ok = 20 <= n <= 120 and not missing
    passed += ok
    print('%-4s tunnel at %d %d %d: %d blocks listed%s' % ('ok' if ok else 'FAIL', X, Y, z, n,
          ', missing ' + ' '.join(missing) if missing else ''))
    if not ok:
        print('     ' + ((v.split('\n') + [''])[1][:100] if v else str(r.get('error') or r)[:160]))
    # Out before the tunnel is filled in: a mannequin left inside suffocated on a second run.
    d('tp {m} -105.5 121 -41.5', 0.5)
    d('fill %d %d %d %d %d %d stone' % (X, Y, z, X + 12, Y + 1, z), 0.2)

print('PASSED %d of %d' % (passed, len(SITES)))
