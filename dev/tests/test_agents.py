"""Several Claude sessions at once: agents (mc2p.hub), each its own copy of the mod with its own mannequin and bridge.

    python3 -I dev/tests/test_agents.py [case ...]

Dev client running, any Claude session idle. Uses agent "claude" (the first) and "atest" (made here), on the sky arena.
"""
import json, os, subprocess, sys, threading, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_adv_phase0 import stage, check  # noqa: E402

S = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
OTHER = 'atest'


def ab(agent, path, body=None):
    env = dict(os.environ, MC2P_AGENT=agent)
    out = subprocess.run(['python3', '-I', f'{S}/b.py', path, json.dumps(body or {})], capture_output=True, text=True, env=env).stdout
    return json.loads(out) if out.strip() else {}


def ad(agent, cmd, wait=0.25):
    ab(agent, '/dev/command', {'command': cmd})
    time.sleep(wait)


def pos(agent):
    m = ab(agent, '/status').get('mannequin') or {}
    return m.get('x'), m.get('y'), m.get('z')


def two():
    """The first agent at the arena center, the other 4 blocks east of it, both facing north."""
    stage()
    r = ab('claude', '/agents', {'name': OTHER})
    names = [a['name'] for a in r.get('agents', [])]
    st = ab(OTHER, '/status')
    if not st.get('mannequin'):
        ad('claude', 'tp @s -101.5 121 -41.5 180 0', 0.6)
        ab(OTHER, '/spawn', {})
        time.sleep(1.5)
    ad(OTHER, 'tp {m} -101.5 121 -41.5 180 0', 0.5)
    ad('claude', 'tp @s -101.5 123 -29.5', 0.3)
    ad(OTHER, 'data merge entity {m} {Health:20f}', 0.1)
    return names


def case_two_bodies():
    """Two agents, two mannequins, two bridges; each status names its own agent."""
    names = two()
    a, o = ab('claude', '/status'), ab(OTHER, '/status')
    ua, uo = a.get('uuid'), o.get('uuid')
    check('both agents listed', 'claude' in names and OTHER in names, names)
    check('each status names its agent', a.get('agent') == 'claude' and o.get('agent') == OTHER, (a.get('agent'), o.get('agent')))
    check('two different mannequins', ua and uo and ua != uo, (ua, uo))
    # A request carrying the wrong agent's name is refused (a stale bridge.json after a crash).
    info = json.load(open(os.path.expanduser('~/.mc2p/agents/%s/bridge.json' % OTHER)))
    import urllib.request, urllib.error
    req = urllib.request.Request('http://127.0.0.1:%d/status' % info['port'], data=b'{}', method='POST',
                                 headers={'Authorization': 'Bearer ' + info['token'], 'X-Mc2p-Agent': 'claude'})
    try:
        urllib.request.urlopen(req)
        code = 200
    except urllib.error.HTTPError as e:
        code = e.code
    check('a request for another agent is refused (409)', code == 409, code)


def case_together():
    """Both walk and look at the same time; each moves its own mannequin and gets its own picture."""
    two()
    before = {g: pos(g) for g in ('claude', OTHER)}
    res = {}

    def run(agent, chain):
        res[agent] = ab(agent, '/act', {'chain': chain, 'look': True})

    ts = [threading.Thread(target=run, args=('claude', '[forward] 4')), threading.Thread(target=run, args=(OTHER, '[back] 3'))]
    [t.start() for t in ts]
    [t.join() for t in ts]
    after = {g: pos(g) for g in ('claude', OTHER)}
    dz = {g: round(after[g][2] - before[g][2], 2) for g in before}
    print('    moved in z: %s' % dz)
    check('the first went forward (north) about 4', -4.6 < dz['claude'] < -3.4, dz)
    check('the other went back (south) about 3', 2.4 < dz[OTHER] < 3.6, dz)
    imgs = {g: bool(res[g].get('vision')) for g in res}
    check('each got a look', all(imgs.values()), imgs)
    blocks = {g: (res[g].get('vision') or '')[:120] for g in res}
    check('the pictures differ (different eyes)', blocks['claude'] != blocks[OTHER], blocks)


def own(reply, name, health):
    """The reply names this mannequin and its health is the one set (Hunger may have healed it a little since)."""
    import re
    m = re.match(r'(\S+) has the following entity data: ([\d.]+)f', reply.strip())
    return bool(m) and m.group(1) == name and abs(float(m.group(2)) - health) < 1.0


def case_replies():
    """A reply goes to the agent whose command asked: each reads its own mannequin's health at the same time."""
    two()
    ad('claude', 'data merge entity {m} {Health:17f}', 0.1)
    ad(OTHER, 'data merge entity {m} {Health:11f}', 0.4)
    res = {}

    def ask(agent):
        res[agent] = ab(agent, '/dev/command', {'command': 'data get entity {m} Health', 'reply': 'commands.data.entity.query'}).get('reply', '')

    for _ in range(3):
        ts = [threading.Thread(target=ask, args=(g,)) for g in ('claude', OTHER)]
        [t.start() for t in ts]
        [t.join() for t in ts]
        if own(res['claude'], 'Claude', 17) and own(res[OTHER], OTHER, 11):
            break
    print('    replies: %s' % res)
    check('the first got its own health', own(res['claude'], 'Claude', 17), res['claude'])
    check('the other got its own health', own(res[OTHER], OTHER, 11), res[OTHER])
    ad('claude', 'data merge entity {m} {Health:20f}', 0.1)
    ad(OTHER, 'data merge entity {m} {Health:20f}', 0.1)


def case_chat_names():
    """'<name>, ...' typed by the local player reaches only that agent as an instruction."""
    two()
    cur = {g: ab(g, '/events', {}).get('cursor', 0) for g in ('claude', OTHER)}
    ab('claude', '/dev/type', {'text': '%s, wave at the cow' % OTHER})
    time.sleep(0.6)
    ab('claude', '/dev/type', {'text': 'claude, look north'})
    time.sleep(0.8)
    got = {g: ab(g, '/events', {'since': cur[g], 'wait': 0}).get('instructions', []) for g in cur}
    print('    instructions: %s' % got)
    check('the other got its line', any('wave at the cow' in str(x) for x in got[OTHER]), got[OTHER])
    check('the other did not get the first\'s line', not any('look north' in str(x) for x in got[OTHER]), got[OTHER])
    check('the first got its line', any('look north' in str(x) for x in got['claude']), got['claude'])
    check('the first did not get the other\'s line', not any('wave at the cow' in str(x) for x in got['claude']), got['claude'])


CASES = [case_two_bodies, case_together, case_replies, case_chat_names]

if __name__ == '__main__':
    import test_adv_phase0 as P
    want = sys.argv[1:]
    run = [c for c in CASES if c.__name__[5:] in want] if want else CASES
    for c in run:
        print('--', c.__name__[5:], '|', c.__doc__.strip().split('\n')[0])
        try:
            c()
        except Exception as e:
            check(c.__name__ + ' crashed', False, repr(e))
    # The other agent's mannequin goes: left on the arena, it took an XP orb a later test dropped for the first.
    ab(OTHER, '/despawn')
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
