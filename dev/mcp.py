# drives mcp/server.mjs over stdio like Claude Code would; prints results, saves images
import json, subprocess, sys, base64, os
S = sys.argv[1]; calls = json.loads(sys.argv[2])
p = subprocess.Popen(['node', os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'mcp', 'server.mjs')], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, env=dict(os.environ))
def rpc(i, method, params=None):
    p.stdin.write(json.dumps({"jsonrpc": "2.0", "id": i, "method": method, "params": params or {}}) + "\n"); p.stdin.flush()
    while True:
        m = json.loads(p.stdout.readline())
        if m.get('id') == i: return m
rpc(0, "initialize", {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "test", "version": "0"}})
for n, (name, args) in enumerate(calls, 1):
    r = rpc(n, "tools/call", {"name": name, "arguments": args})['result']
    print(f"===== {name} {json.dumps(args)}  isError={r.get('isError')}")
    for k, c in enumerate(r['content']):
        if c['type'] == 'text': print(c['text'][:1800])
        else:
            f = f"{S}/mcp_{n}_{k}.{'png' if 'png' in c['mimeType'] else 'jpg'}"; open(f, 'wb').write(base64.b64decode(c['data'])); print(f"[image {c['mimeType']} -> {f}]")
p.stdin.close(); p.wait(timeout=5)
