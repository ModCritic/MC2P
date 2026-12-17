import json, sys, base64, urllib.request
import os
# MC2P_AGENT=<name> talks to that agent (several Claude sessions in one game); default the first agent.
_agent = os.environ.get('MC2P_AGENT', 'claude')
# MC2P_BRIDGE_FILE points at a different {port, token} file, as in mcp/server.mjs.
_file = os.environ.get('MC2P_BRIDGE_FILE') or os.path.expanduser('~/.mc2p/bridge.json')
info = json.load(open(_file))  # the first agent's bridge serves every agent
path, body = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else '{}')
out = sys.argv[3] if len(sys.argv) > 3 else None
req = urllib.request.Request(f"http://127.0.0.1:{info['port']}{path}", data=body.encode(), method='POST',
    headers={'Authorization': 'Bearer ' + info['token'], 'Content-Type': 'application/json', 'X-Mc2p-Agent': _agent})
try:
    resp = urllib.request.urlopen(req, timeout=120).read()
except urllib.error.HTTPError as e:
    resp = e.read()
d = json.loads(resp)
img = d.pop('image', None)
if img and out:
    open(out, 'wb').write(base64.b64decode(img['base64']))
    d['image_saved'] = f"{out} {img['width']}x{img['height']} {img['mime']} {len(img['base64'])*3//4} bytes"
print(json.dumps(d, indent=1))
