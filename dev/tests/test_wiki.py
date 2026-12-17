"""mc2p_wiki: Minecraft Wiki pages as plain text, from a topic or what's under the crosshair (since 2026-12-11).

    python3 -I dev/tests/test_wiki.py [--no-game]

Fetches a few pages from minecraft.wiki (cached in ~/.mc2p/wiki for a day). The look cases need the dev client running,
any Claude session idle and the dev player in spectator; --no-game skips them.
"""
import json, os, re, subprocess, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b, d, act  # noqa: E402
from test_adv_phase0 import stage, check  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

SERVER = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'mcp', 'server.mjs')


class Mcp:
    """mcp/server.mjs over stdio, as Claude Code drives it."""

    def __init__(self, env=None):
        self.p = subprocess.Popen(['node', SERVER], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                                  env=dict(os.environ, **(env or {})))
        self.n = 0
        self.rpc('initialize', {'protocolVersion': '2025-11-25', 'capabilities': {}, 'clientInfo': {'name': 'test', 'version': '0'}})

    def rpc(self, method, params):
        self.n += 1
        self.p.stdin.write(json.dumps({'jsonrpc': '2.0', 'id': self.n, 'method': method, 'params': params}) + '\n')
        self.p.stdin.flush()
        while True:
            m = json.loads(self.p.stdout.readline())
            if m.get('id') == self.n:
                return m

    def tools(self):
        return [t['name'] for t in self.rpc('tools/list', {})['result']['tools']]

    def wiki(self, **args):
        """(text, isError)"""
        r = self.rpc('tools/call', {'name': 'mc2p_wiki', 'arguments': args})
        if 'error' in r:
            return r['error'].get('message', ''), True
        return '\n'.join(c.get('text', '') for c in r['result']['content']), bool(r['result'].get('isError'))

    def close(self):
        self.p.stdin.close()
        self.p.wait(timeout=5)


def case_offline_parts(m):
    """Listed by default and gone with MC2P_WIKI=off; a page with its infobox, opening, sections and license; one section;
    a missing page; the cache."""
    check('listed by default', 'mc2p_wiki' in m.tools())
    off = Mcp({'MC2P_WIKI': 'off'})
    check('MC2P_WIKI=off: not listed, and refused', 'mc2p_wiki' not in off.tools() and off.wiki(topic='blast_furnace')[1])
    off.close()
    text, err = m.wiki(topic='blast_furnace')
    print('    ' + text.replace('\n', ' | ')[:240])
    check('page: title, infobox, sections, license', not err and 'Minecraft Wiki: Blast Furnace' in text and 'Infobox:' in text
          and 'Sections (' in text and 'Usage' in text and 'CC BY-NC-SA 3.0' in text, text[:300])
    text, err = m.wiki(topic='blast_furnace', section='usage')
    check('a section', not err and '## Usage' in text and 'smelt' in text.lower(), text[:200])
    text, err = m.wiki(topic='zzz_not_a_real_thing')
    check('a missing page says so', err and 'no page' in text, text)
    t0 = time.time()
    m.wiki(topic='blast_furnace')
    check('a repeat comes from the cache (under 0.5 s)', time.time() - t0 < 0.5, time.time() - t0)
    # A fresh cache file for a page the wiki doesn't have: served while its parser version is current, fetched again
    # (and found missing) when the version is older or absent.
    version = int(re.search(r'const WIKI_PARSER = (\d+);', open(SERVER).read()).group(1))
    probe = os.path.join(os.path.expanduser('~'), '.mc2p', 'wiki', 'zzz_cache_probe.json')
    page = {'title': 'Cache Probe', 'infobox': '', 'intro': 'from the cache', 'sections': [], 'url': 'probe',
            'fetched': time.time() * 1000}
    try:
        for label, parser, cached in [('current', version, True), ('older', version - 1, False), ('absent', None, False)]:
            with open(probe, 'w') as f:
                json.dump(dict(page, **({'parser': parser} if parser is not None else {})), f)
            text, err = m.wiki(topic='zzz_cache_probe')
            check('cache with the %s parser version %s' % (label, 'is used' if cached else 'is fetched again'),
                  (not err and 'from the cache' in text) if cached else (err and 'no page' in text), text[:120])
    finally:
        os.remove(probe)


def lines_with(text, *words):
    return [l for l in text.split('\n') if all(w in l for w in words)]


def case_tables(m):
    """Tables one row per line and recipe grids as text (since 2026-12-12). A plain text pass glues a hidden calculator digit onto Iron Ore's
    breaking times ("11.15" for 1.15 s) and drops recipe grids."""
    text, err = m.wiki(topic='iron_ore', section='obtaining')
    stone = [l for l in text.split('\n') if l.startswith('Stone |')]
    print('    iron ore, stone pickaxe row: %s' % (stone[:1],))
    check('iron ore breaking time: "Stone | 1.15 | 1.7" on one line', not err and stone and '1.15' in stone[0] and '1.7' in stone[0],
          lines_with(text, 'Stone')[:3])
    check('iron ore breaking time: no "11.15", "115" or "- (JE)"', '11.15' not in text and ' 115' not in text
          and '\n115' not in text and '- (JE)' not in text, [l for l in text.split('\n') if '11' in l][:4])
    check('iron ore breaking time: the header row on one line', lines_with(text, 'Block | Iron Ore | Deepslate Iron Ore'),
          text[:400])
    text, err = m.wiki(topic='iron_ore', section='usage')
    got = lines_with(text, 'Iron Ore', 'Deepslate Iron Ore', 'fuel', '-> Iron Ingot')
    print('    iron ore smelting: %s' % (got[:1],))
    check('iron ore smelting grid: ore + any fuel -> Iron Ingot on one line', not err and got, text[-400:])
    text, err = m.wiki(topic='furnace', section='usage')
    i = text.find('Smelting recipe')
    after = text[i:].split('\n')[1] if i >= 0 else ''
    print('    furnace smelting recipe: %s' % after)
    check('furnace: the smelting recipe grid shows under its heading', not err and '->' in after, text[i:i + 200])
    got = lines_with(text, 'Blast Furnace |', 'Smooth Stone', '-> Blast Furnace')
    check('furnace: crafting ingredient rows on one line', got, text[text.find('Crafting ingredient'):][:500])
    text, err = m.wiki(topic='blast_furnace', section='obtaining')
    got = lines_with(text, 'Iron Ingot', 'Furnace', 'Smooth Stone', '-> Blast Furnace')
    print('    blast furnace crafting: %s' % (got[:1],))
    check('blast furnace crafting: Iron Ingot, Furnace and Smooth Stone -> Blast Furnace on one line', not err and got,
          text[-500:])


def aim(pitch):
    act('[face north] + [pitch] %d' % pitch)
    time.sleep(0.3)


def look_case(m, label, want, pitch):
    aim(pitch)
    text, err = m.wiki(topic='look')
    first = text.split('\n')[0]
    print('    %s: %s' % (label, first[:160]))
    check('look at %s: %s' % (label, want), not err and first.startswith('Under your crosshair: ' + want) and
          ('Minecraft Wiki: ' + want) in text, first)


def case_look(m):
    """The crosshair's block (in reach), a zombie 10 blocks off (beyond reach), water below, and the sky."""
    stage()
    d('execute in minecraft:overworld run tp {m} -105.5 121 -41.5', 0.5)
    d('kill @e[type=zombie,tag=wiki_t]', 0.2)
    # Control: the same aim with nothing placed lands somewhere else.
    aim(0)
    text, _ = m.wiki(topic='look')
    check('control: no blast furnace before one is placed', 'Blast Furnace' not in text.split('\n')[0], text.split('\n')[0])
    d('setblock -106 122 -45 blast_furnace[facing=south]', 0.5)
    look_case(m, 'a block at eye height', 'Blast Furnace', 0)
    d('setblock -106 122 -45 air', 0.3)
    d('summon zombie -105.5 121 -52.5 {NoAI:1b,Tags:["wiki_t"],PersistenceRequired:1b}', 0.8)
    look_case(m, 'a zombie 11 blocks off', 'Zombie', 0)
    d('kill @e[type=zombie,tag=wiki_t]', 0.3)
    d('fill -107 120 -46 -105 120 -43 water', 0.5)  # a sunken pool, held in by the floor around it
    look_case(m, 'a pool below', 'Water', 35)
    d('fill -107 120 -46 -105 120 -43 stone', 0.3)
    aim(-70)
    text, err = m.wiki(topic='look')
    check('look at the sky: nothing there', err and 'nothing under your crosshair' in text, text)
    aim(0)


if __name__ == '__main__':
    m = Mcp()
    try:
        case_offline_parts(m)
        case_tables(m)
        if '--no-game' not in sys.argv:
            case_look(m)
    finally:
        m.close()
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
