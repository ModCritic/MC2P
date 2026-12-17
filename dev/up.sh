#!/bin/bash
# waits for the dev client's world, then spawns a mannequin; $1 = log file
S="$(cd "$(dirname "$0")" && pwd)"; L=$1; sleep 6
F="${MC2P_BRIDGE_FILE:-$HOME/.mc2p/bridge.json}"
for i in $(seq 1 240); do
  if grep -q -E "has crashed|BUILD FAILED" "$L"; then grep -E "has crashed|Caused by|Mixin" "$L" | head -8; exit 1; fi
  if [ -f "$F" ] && python3 -I "$S/b.py" /status 2>/dev/null | grep -q '"inWorld": true'; then echo "in world after ${i}s"; break; fi
  sleep 1
done
sleep 2; python3 -I "$S/b.py" /spawn '{}' | grep -E '"(x|y|z|message)"'
