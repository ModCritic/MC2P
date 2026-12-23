#!/usr/bin/env python3
"""Every tool description the MCP server gives stays short enough to arrive whole. Claude Code cuts one off at 16,384
characters (seen 2026-12-23 in the requests it sent), and the end of the action help was lost that way for a day.
No game needed: python3 -I dev/tests/test_help_length.py"""
import json
import os
import subprocess
import sys

LIMIT = 16000
server = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'mcp', 'server.mjs')
asks = [{'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {'protocolVersion': '2025-06-18', 'capabilities': {}, 'clientInfo': {'name': 'test', 'version': '1'}}},
        {'jsonrpc': '2.0', 'method': 'notifications/initialized'}, {'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list'}]
p = subprocess.Popen(['node', sys.argv[1] if len(sys.argv) > 1 else server], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
p.stdin.write(''.join(json.dumps(a) + '\n' for a in asks))
p.stdin.flush()
tools = []
for line in p.stdout:
    m = json.loads(line)
    if m.get('id') == 2:
        tools = m['result']['tools']
        break
p.kill()
bad = 0
for t in tools:
    n = len(t['description'])
    ok = n <= LIMIT
    bad += not ok
    if n > 3000 or not ok:
        print('%-22s %s %d characters (at most %d)' % (t['name'], 'PASS' if ok else 'FAIL', n, LIMIT))
print('%d/%d passed' % (len(tools) - bad, len(tools)))
sys.exit(1 if bad or not tools else 0)
