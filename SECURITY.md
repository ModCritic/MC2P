# Security

## Reporting a problem

Please report security problems privately, through this repository's **Security** tab ("Report a vulnerability"), not
in a public issue. Say which version you ran (the jar's name says it, for example `mc2p-0.1.0+26.4.jar`), what you did,
and what happened. Only the latest release gets fixes.

## What (MC)²P trusts, and what it doesn't

- **The bridge.** The mod listens on `127.0.0.1` only, so nothing on your network can reach it. Every request needs a
  token that's new each time the game starts, kept in `~/.mc2p/bridge.json`, which only your user account can read.
  Requests from web pages (anything with an `Origin` header) are refused. Any program running as your user can read
  that token and drive the mannequin: that's the boundary.
- **The agent's commands.** The agent can run game commands only while your player is in creative mode, and some it can
  never run, such as killing or clearing players. On a server it acts with your permissions.
- **Chat.** Only lines typed on your own keyboard that start with the agent's name reach it as instructions. Everything
  else in chat, on signs and in books is something it saw, and it's told never to act because someone other than you
  asked. That's an instruction to an AI, not a guarantee: a language model can be talked into things, so don't let it
  play where you wouldn't trust its judgment.
- **The network.** The MCP server fetches Minecraft Wiki pages when asked (`MC2P_WIKI=off` turns that off), and the
  setup skill downloads the release jar from GitHub after asking, checking its SHA-256. A skin set to a player's name is
  looked up by the game from Mojang's servers, as any player's skin is. (MC)²P sends nothing else anywhere.

Reports about those boundaries are welcome, and so are reports about anything that lets text from the game or a web page
make the agent act without you.

Problems in Minecraft, Fabric or your AI client belong with those projects.
