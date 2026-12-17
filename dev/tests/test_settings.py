"""The settings screen's effects (since 2026-12-15): the lead mannequin's name and skin, the chat name it answers to, the
bridge's status, refusals of bad values, and the MCP server's instructions naming it.

    python3 -I dev/tests/test_settings.py [case ...]

Dev client running with a mannequin bound (dev/up.sh), any agent session idle. Puts the settings back at the end.
"""
import json, os, subprocess, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from t import b  # noqa: E402
from test_adv_phase0 import check, reply  # noqa: E402
import test_adv_phase0 as P  # noqa: E402

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')


def entity(path):
    return reply('data get entity {m} ' + path, 'commands.data.entity.query')


def cursor():
    return b('/events', {}).get('cursor', 0)


def case_name():
    """The name tag, the bridge's status and the chat name follow the setting."""
    r = b('/dev/settings', {'name': 'Gemini'})
    check('settings: saved', r.get('name') == 'Gemini', r)
    time.sleep(1.0)
    tag = entity('CustomName')
    check('name: the mannequin is called Gemini', 'Gemini' in tag, tag)
    st = b('/status', {})
    check('name: the status says Gemini', st.get('name') == 'Gemini', st.get('name'))
    cur = cursor()
    b('/dev/type', {'text': 'gemini, look north'})
    b('/dev/type', {'text': 'claude, look south'})
    time.sleep(0.6)
    ev = b('/events', {'since': cur, 'wait': 0})
    ins = [i.get('text') for i in ev.get('instructions', [])]
    check('chat: "gemini, ..." is an instruction', 'look north' in ins, ins)
    check('chat: "claude, ..." is not', 'look south' not in ins, ins)


def case_skins():
    """Each kind of skin reaches the mannequin's profile; Default resets it after a change."""
    b('/dev/settings', {'skin': {'kind': 'built_in', 'builtIn': 'alex', 'slim': True}})
    time.sleep(1.0)
    p = entity('profile')
    check('skin: built-in Alex, slim', 'slim/alex' in p and 'slim' in p, p)
    b('/dev/settings', {'skin': {'kind': 'player', 'player': 'Notch'}})
    time.sleep(1.0)
    p = entity('profile')
    check('skin: a player name', 'Notch' in p, p)
    b('/dev/settings', {'skin': {'kind': 'default'}})
    time.sleep(1.0)
    p = entity('profile')
    check('skin: Default resets it', 'Notch' not in p and 'alex' not in p, p)


def case_refusals():
    """A name that could break a command, or a username the game wouldn't accept, is refused and changes nothing."""
    before = b('/dev/settings', {})
    for name in ('bad"name', 'x' * 17, ' lead', ''):
        r = b('/dev/settings', {'name': name})
        check('refused name %r' % name, 'error' in r, r)
    r = b('/dev/settings', {'skin': {'kind': 'player', 'player': 'no spaces'}})
    check('refused username with a space', 'error' in r, r)
    after = b('/dev/settings', {})
    check('nothing changed', before == after, (before, after))


def case_server():
    """The MCP server's instructions name the agent from ~/.mc2p/config.json, which the setting writes."""
    b('/dev/settings', {'name': 'Grok'})
    init = json.dumps({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize',
                       'params': {'protocolVersion': '2025-06-18', 'capabilities': {}, 'clientInfo': {'name': 'test', 'version': '0'}}})
    # The server keeps running after its first answer (it polls the game), so read one line and stop it.
    proc = subprocess.Popen(['node', os.path.join(ROOT, 'mcp', 'server.mjs'), '--no-wiki'], stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True)
    try:
        proc.stdin.write(init + '\n')
        proc.stdin.flush()
        text = json.loads(proc.stdout.readline())['result']['instructions']
    finally:
        proc.kill()
    check('server: you\'re called Grok', "you're called Grok" in text, text[:300])
    check('server: chat lines start with "Grok, "', 'starting with "Grok, "' in text, text[:500])
    check('server: no "claude, " left', 'claude, ' not in text.lower(), text[:500])


def case_colors():
    """Each preset name has its own chat color; any other name gets aqua; a custom color overrides both; a bad one is
    refused; "" goes back to the name's own."""
    want = {'Claude': '#D97757', 'ChatGPT': '#74AA9C', 'Gemini': '#3388FF', 'Grok': '#121212', 'Pixel': '#55FFFF'}
    for name, color in want.items():
        r = b('/dev/settings', {'name': name, 'color': ''})
        check('color: %s is %s' % (name, color), r.get('tagColor') == color, r.get('tagColor'))
    r = b('/dev/settings', {'color': '#12ab9f'})
    check('color: a custom one, normalized', r.get('tagColor') == '#12AB9F' and r.get('color') == '#12AB9F', r)
    r = b('/dev/settings', {'color': '12AB9G'})
    check('color: not hex is refused', 'error' in r, r)
    r = b('/dev/settings', {'color': ''})
    check('color: back to the name\'s own', r.get('tagColor') == '#55FFFF' and r.get('color') == '', r)


def case_name_tag():
    """"Name tag: Chat color" draws the mannequin's name in the chat color; off puts it back to a plain (white) name."""
    b('/dev/settings', {'name': 'Gemini', 'color': '', 'colorNameTag': True})
    time.sleep(1.0)
    tag = entity('CustomName')
    check('name tag: Gemini in #3388FF', 'Gemini' in tag and '#3388FF' in tag.upper(), tag)
    b('/dev/settings', {'color': '#FF55AA'})
    time.sleep(1.0)
    tag = entity('CustomName')
    check('name tag: follows a custom color', '#FF55AA' in tag.upper(), tag)
    b('/dev/settings', {'colorNameTag': False, 'color': ''})
    time.sleep(1.0)
    tag = entity('CustomName')
    check('name tag: off is plain again', 'Gemini' in tag and 'color' not in tag, tag)


CASES = [case_name, case_skins, case_colors, case_name_tag, case_refusals, case_server]

if __name__ == '__main__':
    want = sys.argv[1:]
    saved = b('/dev/settings', {})
    try:
        for c in CASES:
            if not want or c.__name__[5:] in want:
                print('==', c.__name__[5:])
                c()
    finally:
        # back to how it was
        b('/dev/settings', {'name': saved.get('name', 'Claude'), 'skin': {'kind': 'default'}, 'color': saved.get('color', ''),
                            'colorNameTag': saved.get('colorNameTag', False)})
    print('PASSED %d of %d' % (sum(1 for _, ok in P.results if ok), len(P.results)))
