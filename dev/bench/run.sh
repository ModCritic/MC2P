#!/bin/bash
# Runs ParkourBench with the running dev client's classpath and the sources as they are now (about 5 s, no game needed after).
cd "$(dirname "$0")/../.." || exit 1
J="${JAVA_HOME:?set JAVA_HOME to a JDK 25}/bin"; O=$(mktemp -d); trap 'rm -rf "$O"' EXIT
CP="${BENCH_CP:?a file holding the dev client classpath (from /proc/<pid>/cmdline)}"
"$J/javac" -nowarn -d "$O" -cp "build/classes/java/main:$(cat "$CP")" src/main/java/mc2p/Parkour.java dev/bench/mc2p/ParkourBench.java 2>&1 | grep -E "error|\^"
R="$PWD"; CP=$(realpath "$CP"); cd "$O" || exit 1  # the game's logger writes logs/ where it runs
"$J/java" "$@" -cp "$O:$R/build/classes/java/main:$(cat "$CP")" mc2p.ParkourBench
