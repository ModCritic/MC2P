# test helpers: d(cmd) runs a dev command as the player; act(chain) runs a chain; inv() lists the inventory
import json, subprocess, sys, time
import os
S = os.path.dirname(os.path.abspath(__file__))
def b(path, body=None):
    return json.loads(subprocess.run(['python3', '-I', f'{S}/b.py', path, json.dumps(body or {})], capture_output=True, text=True).stdout)
def d(c, wait=0.25): b('/dev/command', {'command': c}); time.sleep(wait)
def act(chain): r = b('/act', {'chain': chain, 'look': False}); return (r.get('log') or r.get('error') or '').strip()
def inv(): return b('/inventory').get('items')
def give(item, n=1, extra=''):  # drops an item on the mannequin so it picks it up
    d('execute at {m} run summon item ~ ~0.5 ~ {Item:{id:"minecraft:%s",count:%d%s}}' % (item, n, extra), 1.2)

import math
def square_up():
    """Turns the mannequin to the nearest cardinal direction so f/r offsets are whole blocks."""
    yaw = b('/status')['mannequin']['yaw']
    off = yaw - 90 * round(yaw / 90)
    if abs(off) > 0.01:
        act(f"[turnLeft] {off}" if off > 0 else f"[turnRight] {-off}")
def cell(f, r, u):
    """Absolute block for offsets f r u, using the mod's own formula (Hands.aimAt / Vision.offsets)."""
    s = b('/status')['mannequin']; yaw = math.radians(s['yaw'])
    dx = -f * math.sin(yaw) - r * math.cos(yaw); dz = f * math.cos(yaw) - r * math.sin(yaw)
    return (math.floor(s['x']) + round(dx), math.floor(s['y']) + u, math.floor(s['z']) + round(dz))
def put(f, r, u, block, wait=0.4):
    x, y, z = cell(f, r, u); d(f"setblock {x} {y} {z} {block}", wait); return (x, y, z)
