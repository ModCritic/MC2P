import json, subprocess, sys, time, math
S = sys.argv[1]
def call(p, b='{}'):
    return json.loads(subprocess.run(['python3', '-I', f'{S}/b.py', p, b], capture_output=True, text=True).stdout)
for chain in sys.argv[2:]:
    a = call('/status')['mannequin']
    r = call('/act', json.dumps({'chain': chain, 'look': False}))
    time.sleep(1.0)
    b = call('/status')['mannequin']
    d = math.hypot(b['x'] - a['x'], b['z'] - a['z'])
    print(f"{chain:28s} actual {d:5.2f}  dy {b['y']-a['y']:+.1f}  log: {r['log'].strip()}")
