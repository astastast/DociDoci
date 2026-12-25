#!/bin/sh
#
# Installs the DocFetcher server edition as a systemd service on Ubuntu/Debian.
#
# Run this from inside the unpacked server distribution:
#     sudo ./install-ubuntu.sh [--host 0.0.0.0] [--port 28835]
#
# --host   interface to bind to (default: 127.0.0.1, i.e. local only).
#          Use 0.0.0.0 to accept connections from the network - only do this
#          behind a firewall or reverse proxy; the server has no authentication.
# --port   TCP port to listen on (default: 28835).
#
# Uninstall with ./uninstall-ubuntu.sh.

set -eu

APP_DIR=/opt/docfetcher-server
DATA_DIR=/var/lib/docfetcher-server
SERVICE_USER=docfetcher
SERVICE_NAME=docfetcher-server
UNIT_FILE=/etc/systemd/system/${SERVICE_NAME}.service

HOST=""
PORT=""
while [ $# -gt 0 ]; do
	case "$1" in
		--host) HOST="$2"; shift 2 ;;
		--port) PORT="$2"; shift 2 ;;
		--host=*) HOST="${1#*=}"; shift ;;
		--port=*) PORT="${1#*=}"; shift ;;
		-h|--help) sed -n '2,20p' "$0"; exit 0 ;;
		*) echo "Unknown option: $1" >&2; exit 2 ;;
	esac
done

if [ "$(id -u)" -ne 0 ]; then
	echo "This script must be run as root (use sudo)." >&2
	exit 1
fi

SRC=$(cd "$(dirname "$0")" && pwd)

# Fail before touching the system when run from the source tree (dist/server)
# instead of a built distribution.
if [ ! -f "$SRC/docfetcher.jar" ]; then
	echo "ERROR: docfetcher.jar not found in $SRC" >&2
	echo "This script must be run from a BUILT server distribution, not from" >&2
	echo "the source tree's dist/server folder. Build it first (needs Python 3.12+" >&2
	echo "and a JDK 21: sudo apt install python3 openjdk-21-jdk-headless):" >&2
	echo "    cd <DocFetcher source folder>" >&2
	echo "    python3 build.py server" >&2
	echo "    cd build/docfetcher-server && sudo ./install-ubuntu.sh" >&2
	exit 1
fi

# --- Java -------------------------------------------------------------------
if ! command -v java >/dev/null 2>&1; then
	if command -v apt-get >/dev/null 2>&1; then
		echo "Java not found - installing openjdk-21-jre-headless..."
		apt-get update
		apt-get install -y openjdk-21-jre-headless
	else
		echo "Java (21+) is required but was not found. Install a JRE and retry." >&2
		exit 1
	fi
fi

# --- Service user ---------------------------------------------------------
if ! id "$SERVICE_USER" >/dev/null 2>&1; then
	echo "Creating system user '$SERVICE_USER'..."
	useradd --system --home-dir "$APP_DIR" --shell /usr/sbin/nologin "$SERVICE_USER"
fi

# --- Program files -------------------------------------------------------
echo "Installing program files to $APP_DIR ..."
mkdir -p "$APP_DIR"
if [ "$SRC" != "$APP_DIR" ]; then
	if command -v rsync >/dev/null 2>&1; then
		rsync -a --delete "$SRC"/ "$APP_DIR"/
	else
		cp -a "$SRC"/. "$APP_DIR"/
	fi
fi
chown -R root:root "$APP_DIR"
# Explicit modes so the service user can always traverse/read, regardless of
# root's umask (a restrictive umask is what causes "status=200/CHDIR").
chmod 755 "$APP_DIR"
find "$APP_DIR" -type d -exec chmod 755 {} +
find "$APP_DIR" -type f -exec chmod 644 {} +
chmod 755 "$APP_DIR"/*.sh

if [ ! -f "$APP_DIR/docfetcher.jar" ]; then
	echo "ERROR: $APP_DIR/docfetcher.jar is missing - the copy from '$SRC' failed." >&2
	echo "Run this script from inside a built server distribution (build/docfetcher-server)." >&2
	exit 1
fi

mkdir -p "$DATA_DIR"
chown -R "$SERVICE_USER":"$SERVICE_USER" "$DATA_DIR"
chmod 750 "$DATA_DIR"

# --- Optional host / port override (written to the server-only file) --------
CONF="$APP_DIR/server-conf.txt"
touch "$CONF"
# Add a newline at the end if it is missing, or the first setting would be
# appended to the last comment.
sed -i -e '$a\' "$CONF"
if [ -n "$HOST" ]; then
	sed -i '/^[[:space:]]*#*[[:space:]]*WebServerHost[[:space:]]*=/d' "$CONF"
	printf 'WebServerHost = %s\n' "$HOST" >> "$CONF"
	echo "Set WebServerHost = $HOST"
fi
if [ -n "$PORT" ]; then
	sed -i '/^[[:space:]]*#*[[:space:]]*WebServerPort[[:space:]]*=/d' "$CONF"
	printf 'WebServerPort = %s\n' "$PORT" >> "$CONF"
	echo "Set WebServerPort = $PORT"
fi

# --- systemd unit -------------------------------------------------------
echo "Installing systemd unit $UNIT_FILE ..."
install -m 644 "$APP_DIR/docfetcher-server.service" "$UNIT_FILE"
systemctl daemon-reload
systemctl enable "$SERVICE_NAME"
systemctl restart "$SERVICE_NAME" || true

sleep 2
LISTEN_HOST=${HOST:-127.0.0.1}
LISTEN_PORT=${PORT:-28835}
echo
if systemctl is-active --quiet "$SERVICE_NAME"; then
	echo "DocFetcher server installed and started."
	echo "  Web UI:   http://${LISTEN_HOST}:${LISTEN_PORT}/"
	echo "  Status:   systemctl status $SERVICE_NAME"
	echo "  Logs:     journalctl -u $SERVICE_NAME -f"
	echo "  Indexes:  $DATA_DIR"
	echo
	echo "Point the web UI at document folders the '$SERVICE_USER' user can read."
else
	echo "The service was installed but is not running. Recent log:" >&2
	journalctl -u "$SERVICE_NAME" -n 25 --no-pager >&2 || true
	exit 1
fi
