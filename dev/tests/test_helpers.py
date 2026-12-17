"""Subagent helpers (since 2026-12-09): extra mannequins the lead starts with Claude Code's Agent tool.

    python3 -I dev/tests/test_helpers.py

Dev client running, any Claude session idle. Checks the mod's rules: creative only, only after the local player's
"claude, ..." line mentions subagents, numbered names, spawning beside Claude, ended by "no more subagents" or leaving creative, no respawn.
"""
import json, os, subprocess, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

S = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')


def ab(agent, path, body=None):
    env = dict(os.environ, MC2P_AGENT=agent)
    out = subprocess.run(['python3', '-I', f'{S}/b.py', path, json.dumps(body or {})], capture_output=True, text=True, env=env).stdout
    return json.loads(out) if out.strip() else {}


def say(text):
    ab('claude', '/dev/type', {'text': text})
    time.sleep(0.8)


def mode(m):
    ab('claude', '/dev/command', {'command': 'gamemode %s @s' % m})
    time.sleep(0.8)


def claim(model='opus'):
    return ab('claude', '/agents', {'claim': 'subagent_' + model})


def pos(agent):
    m = ab(agent, '/status').get('mannequin') or {}
    return m.get('x'), m.get('y'), m.get('z')


stage()
ab('claude', '/dev/command', {'command': 'tp @s -101.5 123 -29.5'})
say('claude, no more subagents')  # whatever an earlier run left
mode('spectator')
r = claim()
check('not in creative: refused', 'creative' in r.get('error', ''), r)
mode('creative')
r = claim()
check('creative, not asked: refused', 'asks for them' in r.get('error', ''), r)

cur = ab('claude', '/events', {}).get('cursor', 0)
say('claude, use two opus subagents to help with the wall')
ins = ab('claude', '/events', {'since': cur, 'wait': 0}).get('instructions', [])
check('the instruction says subagents are unlocked', any('subagents unlocked' in str(i) for i in ins), ins)
a, b2 = claim().get('claimed'), claim().get('claimed')
check('two claims, two names', a and b2 and a != b2 and a.startswith('subagent_opus_'), (a, b2))

r = ab(a, '/spawn', {})
time.sleep(1.5)
lp, hp = pos('claude'), pos(a)
dist = ((lp[0] - hp[0]) ** 2 + (lp[2] - hp[2]) ** 2) ** 0.5 if lp[0] is not None and hp[0] is not None else 99
check('the helper spawns beside Claude', dist < 3.6, (r.get('message'), lp, hp))
uuid = ab(a, '/status').get('uuid', '')
tag = ab('claude', '/dev/command', {'command': 'data get entity %s CustomName' % uuid, 'reply': 'commands.data.entity.query'}).get('reply', '')
want = 'subagent_Opus_' + a.rsplit('_', 1)[1]
check('its name tag', want in tag, tag)

cur = ab('claude', '/events', {}).get('cursor', 0)
say('claude, no more subagents')
time.sleep(1.0)
gone = not (ab(a, '/status').get('mannequin'))
act = ab(a, '/act', {'chain': '[forward] 1', 'look': False})
heard = ab('claude', '/events', {'since': cur, 'wait': 0}).get('events', [])
check('"no more subagents" despawns it', gone, ab(a, '/status'))
check('then its tools refuse', 'asks for them' in act.get('error', ''), act)
check('and Claude hears it', any('subagents' in str(e) and 'gone' in str(e) for e in heard), heard)

say('claude, ok, subagents again')
c = claim().get('claimed')
ab(c, '/spawn', {})
time.sleep(1.5)
cur = ab('claude', '/events', {}).get('cursor', 0)
mode('spectator')
time.sleep(1.0)
heard = ab('claude', '/events', {'since': cur, 'wait': 0}).get('events', [])
check('leaving creative despawns helpers', not ab(c, '/status').get('mannequin'), ab(c, '/status'))
check('and Claude hears why', any('left creative' in str(e) for e in heard), heard)

mode('creative')
say('claude, subagents are fine again')
d = claim().get('claimed')
ab(d, '/spawn', {})
time.sleep(1.5)
du = ab(d, '/status').get('uuid', '')
ab('claude', '/dev/command', {'command': 'kill %s' % du})
time.sleep(2.0)
r = ab(d, '/spawn', {})
check('a dead helper does not respawn', "don't respawn" in (r.get('message', '') + r.get('error', '')), r)

say('claude, no more subagents')
mode('spectator')
print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
