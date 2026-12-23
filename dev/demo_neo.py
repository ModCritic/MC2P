"""A neo, a jump over a gap of 3 and a jump up, seen from the side, for a review video (python3 -I dev/demo_neo.py while
recording the game window, 'set' first, 'go' 10 s later once chat has faded). The dev player is the camera, in spectator."""
import os, sys, time
_dev = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, _dev); sys.path.insert(0, os.path.join(_dev, 'tests'))
from t import act, d
from test_adv_phase0 import kill_strays, stage
from test_realm_1218 import course, uncourse

A, N, G, U = (-106, 120, -42), (-106, 120, -44), (-106, 120, -48), (-106, 121, -51)
if sys.argv[1:] == ['set']:
    kill_strays('overworld')
    stage()
    course([A, N, G, U] + [(-106, y, -43) for y in (120, 121, 122, 123)])
    d('time set noon', 0.1)
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.3)
    act('[face north], [pitch] 0')
    d('execute in minecraft:overworld run tp @s -99.5 123.6 -46 90 24', 0.5)
elif sys.argv[1:] == ['go']:
    time.sleep(0.5)
    print(act('[neo right], [jumpTo] %d %d %d, [jumpTo] %d %d %d' % (G + U)))
else:
    uncourse()
    d('execute in minecraft:overworld run tp @s -101.5 123 -29.5', 0.3)
