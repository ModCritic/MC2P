#!/bin/bash
S="$(cd "$(dirname "$0")" && pwd)"
# MC2P_BRIDGE_FILE points at a different {port, token, pid} file, as in mcp/server.mjs.
F="${MC2P_BRIDGE_FILE:-$HOME/.mc2p/bridge.json}"
python3 -I "$S/b.py" /despawn > /dev/null 2>&1
P=$(python3 -I -c "import json,sys;print(json.load(open(sys.argv[1]))['pid'])" "$F" 2>/dev/null) || exit 0
# A stale file, or one copied from another machine, can hold the pid of some other process: only stop a java one.
case "$(ps -p "$P" -o comm= 2>/dev/null)" in
  *java) ;;
  *) echo "pid $P in $F is not a running game"; exit 0 ;;
esac
kill $P 2>/dev/null; for i in $(seq 1 30); do kill -0 $P 2>/dev/null || break; sleep 1; done
kill -0 $P 2>/dev/null && echo "still running" || echo "game stopped"
rm -f "$F"
