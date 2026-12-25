#!/bin/sh

# Launcher for the DocFetcher server edition.
#
# Run this from a built server distribution (build/docfetcher-server/, produced
# by "python build.py server"), NOT from the source tree.
#
# Java: uses $JAVA_HOME/bin/java if JAVA_HOME is set, otherwise "java" from
# PATH. A JRE/JDK 21 or newer is required.
#
# JVM options can be overridden with the DOCFETCHER_JAVA_OPTS environment
# variable, e.g. `DOCFETCHER_JAVA_OPTS="-Xmx4g" ./docfetcher-server.sh` to give
# the server more memory for large indexes.

script=$(readlink -f "$0" 2>/dev/null || realpath "$0")
dir=$(dirname "$script")
cd "$dir"

if [ ! -f "$dir/docfetcher.jar" ]; then
	echo "ERROR: docfetcher.jar was not found next to this script." >&2
	echo "Run 'python build.py server' and launch this script from" >&2
	echo "the build/docfetcher-server/ folder it creates." >&2
	exit 1
fi

JAVA=java
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
	JAVA="$JAVA_HOME/bin/java"
fi

# A UTF-8 locale is required so the JVM can read non-ASCII file/folder names
# (sun.jnu.encoding). Without it such files are silently skipped when indexing.
: "${LANG:=C.UTF-8}"
: "${LC_ALL:=C.UTF-8}"
export LANG LC_ALL

cp="docfetcher.jar"
for f in lib/*.jar; do
	cp="$cp:$f"
done

: "${DOCFETCHER_JAVA_OPTS:=-Xmx1g -Xss2m}"

# Word splitting of DOCFETCHER_JAVA_OPTS is intentional.
exec "$JAVA" $DOCFETCHER_JAVA_OPTS \
	--enable-native-access=ALL-UNNAMED \
	-Dfile.encoding=UTF-8 \
	-Djava.library.path=lib \
	-cp ".:lang:web:$cp" \
	net.sourceforge.docfetcher.server.Main "$@"
