#!/usr/bin/env bash
#
# DocFetcher Server for Proxmox VE. Run on the PVE node, as root:
#
#   bash -c "$(curl -fsSL https://raw.githubusercontent.com/astastast/DocFetcher/main/proxmox/docfetcher.sh)"
#
# Creates an unprivileged Debian LXC, bind-mounts one or more folders of the
# node into it (read-only) and runs DocFetcher Server in it as a systemd service.
# See proxmox/README.md for updating, unattended installs and troubleshooting.

set -Eeuo pipefail

APP="DocFetcher"
REPO="${var_repo:-astastast/DocFetcher}"
REF="${var_ref:-main}"

# Inside the LXC. The first three are set by dist/server/install-ubuntu.sh.
APP_DIR=/opt/docfetcher-server
SERVICE=docfetcher-server
SERVICE_USER=docfetcher
SERVICE_UID=900 # fixed, so that the ACLs on the node are predictable
ENV_FILE=/etc/docfetcher-server.env

YW=$'\033[33m' GN=$'\033[1;92m' RD=$'\033[01;31m' BL=$'\033[36m' CL=$'\033[m'

usage() {
  cat <<EOF
Usage: docfetcher.sh [--source FILE] [--update CTID]

  --source FILE   install from a local source archive (.tar.gz) instead of
                  downloading it from github.com/$REPO
  --update CTID   update DocFetcher in an existing container
  -h, --help      show this help

Environment variables (preset the wizard, or install without a terminal):
  var_folders         root folder(s) on the node with your documents, separated by
                      ':'. Indexes are created later in the web interface.
  var_ctid var_hostname var_cpu var_ram var_disk var_storage
  var_template_storage var_bridge var_ip var_gateway var_vlan
  var_port            web UI port (default 28835)
  var_interval        minutes between index updates (default 60)
  var_acl=yes         grant the container read access to the folders via ACLs
                      if it can't read them (the wizard asks)
  GITHUB_TOKEN        needed if the GitHub repository is private
EOF
}

header_info() {
  [[ -t 1 && -n "${TERM:-}" ]] && clear
  cat <<"EOF"
    ____             ______     __       __
   / __ \____  _____/ ____/__  / /______/ /_  ___  _____
  / / / / __ \/ ___/ /_  / _ \/ __/ ___/ __ \/ _ \/ ___/
 / /_/ / /_/ / /__/ __/ /  __/ /_/ /__/ / / /  __/ /
/_____/\____/\___/_/    \___/\__/\___/_/ /_/\___/_/

EOF
}

msg_info() { echo -e "  ${YW}…  $1${CL}"; }
msg_ok() { echo -e "  ${GN}✔  $1${CL}"; }
msg_warn() { echo -e "  ${YW}!  $1${CL}"; }
msg_error() { echo -e "  ${RD}✖  $1${CL}" >&2; }
die() {
  msg_error "$1"
  exit 1
}

# --- Error handling ----------------------------------------------------------

LOG=""
TMP=""
CREATED_CTID="" # set once this run has created a container

on_exit() {
  local rc=$?
  trap - EXIT
  [[ -n "$TMP" ]] && rm -rf "$TMP"
  if ((rc != 0)); then
    if [[ -s "$LOG" ]]; then
      msg_error "Failed. Last lines of $LOG:"
      tail -n 25 "$LOG" >&2
    fi
    if [[ -n "$CREATED_CTID" ]]; then
      if [[ $INTERACTIVE == yes ]] && whiptail --title "$APP" --defaultno \
        --yesno "The installation failed. Remove the incomplete container $CREATED_CTID?" 9 60; then
        pct stop "$CREATED_CTID" >/dev/null 2>&1 || true
        pct destroy "$CREATED_CTID" && msg_ok "Removed container $CREATED_CTID"
      else
        msg_warn "Container $CREATED_CTID was kept. Remove it with: pct stop $CREATED_CTID; pct destroy $CREATED_CTID"
      fi
    fi
  elif [[ -n "$LOG" ]]; then
    rm -f "$LOG"
  fi
  exit "$rc"
}

# run DESCRIPTION COMMAND...: runs a command with its output going to the log
run() {
  local desc="$1"
  shift
  msg_info "$desc"
  "$@" >>"$LOG" 2>&1 </dev/null || die "$desc"
  msg_ok "$desc"
}

# --- Dialogs -------------------------------------------------------------------

INTERACTIVE=no
[[ -t 0 && -t 1 ]] && INTERACTIVE=yes

cancelled() {
  msg_warn "Cancelled, nothing was changed."
  exit 0
}

# ask VARIABLE PROMPT: input box, preset with the variable's current value
ask() {
  local -n ref="$1"
  local value
  value=$(whiptail --title "$APP" --inputbox "$2" 11 70 "$ref" 3>&1 1>&2 2>&3) || cancelled
  ref="$value"
}

# --- Folders of the node ---------------------------------------------------------

FOLDERS=()     # paths on the node
MOUNTPOINTS=() # matching paths in the LXC

# Prints what is wrong with the given folder, if anything
folder_problem() {
  if [[ "$1" != /* || "$1" == / ]]; then
    echo "Not an absolute path to a folder: $1"
  elif [[ "$1" == *[,:]* ]]; then
    echo "Commas and colons are not supported in the path: $1"
  elif [[ ! -d "$1" ]]; then
    echo "No such folder on this node: $1"
  fi
}

add_folder() {
  local dir name base n=2 existing
  dir=$(realpath -- "$1")
  for existing in "${FOLDERS[@]}"; do
    [[ "$existing" == "$dir" ]] && return
  done
  name=$(basename -- "$dir")
  base=$name
  while [[ " ${MOUNTPOINTS[*]} " == *" /documents/$name "* ]]; do
    name="$base-$((n++))"
  done
  FOLDERS+=("$dir")
  MOUNTPOINTS+=("/documents/$name")
}

parse_folders() {
  local list dir problem
  IFS=: read -ra list <<<"$1"
  for dir in "${list[@]}"; do
    [[ -n "$dir" ]] || continue
    problem=$(folder_problem "$dir")
    [[ -z "$problem" ]] || die "$problem"
    add_folder "$dir"
  done
}

ask_folders() {
  local dir="" problem
  while true; do
    ask dir "Root folder with your documents on this Proxmox node ($(hostname)). It is mounted into the container read-only.\n\nWhat to index is chosen later in the web interface. Example: /tank"
    problem=$(folder_problem "$dir")
    if [[ -n "$problem" ]]; then
      whiptail --title "$APP" --msgbox "$problem" 9 70
      continue
    fi
    add_folder "$dir"
    dir=""
    whiptail --title "$APP" --defaultno \
      --yesno "Folders:\n\n$(printf '  %s\n' "${FOLDERS[@]}")\n\nAdd another one?" $((11 + ${#FOLDERS[@]})) 70 || break
  done
}

# Proxmox bind mounts are not recursive: file systems mounted below the folder
# (e.g. ZFS child datasets) show up as empty folders in the container.
warn_submounts() {
  local dir sub
  for dir in "${FOLDERS[@]}"; do
    sub=$(findmnt -lno TARGET | D="$dir/" awk 'index($0, ENVIRON["D"]) == 1' | sort -u)
    [[ -n "$sub" ]] || continue
    msg_warn "These are separate file systems and will look empty in the container; add them as folders of their own:"
    sed 's/^/       /' <<<"$sub"
  done
}

# --- Proxmox ---------------------------------------------------------------------

# pick_storage VARIABLE CONTENT PROMPT PREFERRED: sets the variable to a storage
# for that content type, unless it already has a value
pick_storage() {
  local -n ref="$1"
  local list=() items=() s
  [[ -z "$ref" ]] || return 0
  mapfile -t list < <(pvesm status -content "$2" | awk 'NR > 1 && $3 == "active" {print $1}')
  ((${#list[@]})) || die "No active storage for content type '$2' on this node"
  ref="${list[0]}"
  for s in "${list[@]}"; do
    [[ "$s" != "$4" ]] || ref="$s"
    items+=("$s" "$s ($(pvesm status -storage "$s" | awk 'NR == 2 {printf "%s, %.0f GB free", $2, $6 / 1048576}'))")
  done
  if [[ $INTERACTIVE == yes && "$ref" != "$4" ]] && ((${#list[@]} > 1)); then
    ref=$(whiptail --title "$APP" --notags --menu "$3" 16 60 8 "${items[@]}" 3>&1 1>&2 2>&3) || cancelled
  fi
}

fetch_source() { # -> $TMP/src.tar.gz
  if [[ -n "$SOURCE" ]]; then
    [[ -f "$SOURCE" ]] || die "No such file: $SOURCE"
    cp -- "$SOURCE" "$TMP/src.tar.gz"
  else
    msg_info "Downloading $REPO ($REF)"
    # The token goes through a file descriptor to keep it out of the process list
    curl -fsSL --retry 3 -K <([[ -z "${GITHUB_TOKEN:-}" ]] || echo "header = \"Authorization: Bearer $GITHUB_TOKEN\"") \
      -o "$TMP/src.tar.gz" "https://api.github.com/repos/$REPO/tarball/$REF" 2>>"$LOG" ||
      die "Couldn't download the source code. If the repository is private, set GITHUB_TOKEN or use --source."
    msg_ok "Downloaded $REPO ($REF)"
  fi
  # No 'grep -q' here: it would quit early and make tar fail with SIGPIPE
  tar -tzf "$TMP/src.tar.gz" 2>>"$LOG" | grep -E '^(\./|[^/]+/)?build_lib\.py$' >/dev/null ||
    die "Not a DocFetcher source archive (no build_lib.py in it)"
}

wait_for_network() {
  local i
  for ((i = 0; i < 60; i++)); do
    pct exec "$CTID" -- getent hosts deb.debian.org >/dev/null 2>&1 && return
    sleep 1
  done
  echo "The container has no network connection or no working DNS" >&2
  return 1
}

# --- Runs inside the container -----------------------------------------------------

provision_script() {
  cat <<"EOF"
#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C.UTF-8 DEBIAN_FRONTEND=noninteractive
APP_DIR=/opt/docfetcher-server
SERVICE=docfetcher-server
SRC_ARCHIVE=/root/docfetcher-src.tar.gz
BUILD_DIR=/var/tmp/docfetcher-build

install_packages() {
  apt-get update
  apt-get -y dist-upgrade
  # fontconfig and a font are needed by the PDF parser
  apt-get install -y --no-install-recommends \
    ca-certificates curl rsync python3 openjdk-21-jdk-headless fontconfig fonts-dejavu-core
}

# Compiles in a separate directory, so that a failed build changes nothing
build() {
  local src
  rm -rf "$BUILD_DIR"
  mkdir -p "$BUILD_DIR/src"
  tar -xzf "$SRC_ARCHIVE" -C "$BUILD_DIR/src" --no-same-owner
  rm -f "$SRC_ARCHIVE"
  # GitHub archives have a top-level folder
  src=$(find "$BUILD_DIR/src" -maxdepth 2 -name build_lib.py -printf '%h\n' | sed -n 1p)
  cd "$src"
  rm -rf build
  python3 build.py server
  # The build script doesn't fail on every compiler error
  if [[ ! -f build/classes/net/sourceforge/docfetcher/server/Main.class ]]; then
    echo "Compilation failed"
    return 1
  fi
  mv build/docfetcher-server "$BUILD_DIR/out"
}

# deploy [OPTIONS OF install-ubuntu.sh]
deploy() {
  local port i
  # Keep the settings when updating
  [[ ! -f "$APP_DIR/server-conf.txt" ]] || cp "$APP_DIR/server-conf.txt" "$BUILD_DIR/out/"
  sh "$BUILD_DIR/out/install-ubuntu.sh" "$@"
  cd /
  rm -rf "$BUILD_DIR"
  port=$(sed -n 's/^WebServerPort *= *//p' "$APP_DIR/server-conf.txt" | tail -n 1)
  for ((i = 0; i < 90; i++)); do
    curl -fsS "http://127.0.0.1:${port:-28835}/api/health" && return
    sleep 1
  done
  journalctl -u "$SERVICE" -n 40 --no-pager
  return 1
}

"$@"
EOF
}

in_ct() { pct exec "$CTID" -- bash /root/docfetcher-provision.sh "$@"; }

push_files() {
  provision_script >"$TMP/provision.sh" &&
    pct push "$CTID" "$TMP/provision.sh" /root/docfetcher-provision.sh &&
    pct push "$CTID" "$TMP/src.tar.gz" /root/docfetcher-src.tar.gz
}

# --- Read access of the unprivileged container ----------------------------------------

# Prints the first file or folder the service can't read. Checked from inside the
# container, whose users are ordinary, unprivileged users on the node.
first_unreadable() {
  if ! pct exec "$CTID" -- runuser -u "$SERVICE_USER" -- test -r "$1" -a -x "$1" 2>/dev/null; then
    echo "$1"
    return
  fi
  pct exec "$CTID" -- runuser -u "$SERVICE_USER" -- env -C / find "$1" -name lost+found -prune -o ! -type l \( ! -readable -o -type d ! -executable \) -print -quit 2>/dev/null || true
}

ensure_readable() {
  local i dir mp bad uid grant if_no
  uid=$(pct exec "$CTID" -- awk -v id="$SERVICE_UID" 'id >= $1 && id < $1 + $3 {print $2 + id - $1; exit}' /proc/self/uid_map)
  for i in "${!FOLDERS[@]}"; do
    dir=${FOLDERS[i]} mp=${MOUNTPOINTS[i]}
    pct exec "$CTID" -- mountpoint -q "$mp" || die "$dir was not mounted at $mp in the container"
    msg_info "Checking read access to $dir"
    bad=$(first_unreadable "$mp")
    if [[ -z "$bad" ]]; then
      msg_ok "Everything in $dir is readable"
      continue
    fi
    if_no="unreadable files are left out of the search"
    [[ "$bad" != "$mp" ]] || if_no="the installation stops"
    grant=${var_acl:-no}
    if [[ $INTERACTIVE == yes && -z "${var_acl:-}" ]]; then
      whiptail --title "$APP" --yesno "The container can't read some files, for example:\n\n  ${dir}${bad#"$mp"}\n\nGrant it read access to everything in $dir? This adds an ACL entry for user $uid to the files on this node; owners and existing permissions stay the same.\n\nIf you choose No, $if_no." 18 74 && grant=yes
    fi
    if [[ "$grant" == yes ]]; then
      command -v setfacl >/dev/null || run "Installing acl on the node" apt-get install -y acl
      msg_info "Granting read access to $dir"
      if setfacl -R -m "u:$uid:rX" -m "d:u:$uid:rX" -- "$dir" >>"$LOG" 2>&1; then
        msg_ok "Granted read access to $dir"
      else
        msg_warn "Couldn't set ACLs on $dir (on ZFS: zfs set acltype=posixacl xattr=sa <dataset>)"
      fi
      bad=$(first_unreadable "$mp")
    fi
    [[ "$bad" != "$mp" ]] || die "The container has no read access to $dir. Allow it with: setfacl -R -m u:$uid:rX -m d:u:$uid:rX '$dir'"
    [[ -z "$bad" ]] || msg_warn "The container can't read everything in $dir, e.g. ${dir}${bad#"$mp"} (see proxmox/README.md)"
  done
}

# --- Main actions -------------------------------------------------------------------------

show_url() {
  local ip port
  ip=$(pct exec "$CTID" -- hostname -I | awk '{print $1}')
  port=$(pct exec "$CTID" -- sed -n 's/^WebServerPort *= *//p' "$APP_DIR/server-conf.txt" | tail -n 1)
  echo -e "\n  ${GN}$APP is running:${CL} ${BL}http://$ip:${port:-28835}/${CL}"
  echo -e "  ${YW}It has no login: anyone who can reach this address can read the documents.${CL}\n"
}

update() {
  CTID="$1"
  [[ "$(pct status "$CTID" 2>/dev/null)" == "status: running" ]] || die "Container $CTID is not running"
  pct exec "$CTID" -- test -f "$ENV_FILE" || die "$APP was not installed in container $CTID by this script"
  fetch_source
  run "Copying the new version into container $CTID" push_files
  run "Building the new version" in_ct build
  run "Installing the new version" in_ct deploy
  show_url
}

settings() {
  CTID="${var_ctid:-$(pvesh get /cluster/nextid)}"
  HN="${var_hostname:-docfetcher}"
  CPU="${var_cpu:-2}"
  RAM="${var_ram:-2048}"
  DISK="${var_disk:-8}"
  BRIDGE="${var_bridge:-vmbr0}"
  VLAN="${var_vlan:-}"
  IP="${var_ip:-dhcp}"
  GATEWAY="${var_gateway:-}"
  PORT="${var_port:-28835}"
  INTERVAL="${var_interval:-60}"

  if [[ $INTERACTIVE == yes ]]; then
    local mode
    mode=$(whiptail --title "$APP" --notags --menu \
      "This creates a new LXC container with $APP Server.\n\nDefaults: ID $CTID, $CPU cores, $RAM MB RAM, $DISK GB disk, $BRIDGE, IP $IP" 15 74 2 \
      default "Default settings" advanced "Advanced settings" 3>&1 1>&2 2>&3) || cancelled
    [[ -n "${var_folders:-}" ]] || ask_folders
    if [[ "$mode" == advanced ]]; then
      ask CTID "Container ID"
      ask HN "Hostname"
      ask CPU "CPU cores"
      ask RAM "RAM in MB (at least 2048; half of it goes to $APP)"
      ask DISK "Disk size in GB (holds the search indexes, not the documents)"
      ask BRIDGE "Network bridge"
      ask VLAN "VLAN tag (empty = none)"
      ask IP "IPv4 address: 'dhcp' or an address like 192.168.1.50/24"
      [[ "$IP" == dhcp ]] || ask GATEWAY "Gateway"
      ask PORT "Port of the web interface"
      ask INTERVAL "Minutes between index updates (0 = only on startup)"
    fi
  fi
  [[ -z "${var_folders:-}" ]] || parse_folders "$var_folders"
  ((${#FOLDERS[@]})) || die "No folder given. Run this in a terminal or set var_folders (see --help)."

  local name
  for name in CTID CPU RAM DISK PORT INTERVAL; do
    [[ "${!name}" =~ ^(0|[1-9][0-9]*)$ ]] || die "$name must be a number, not '${!name}'"
  done
  [[ -z "$VLAN" || "$VLAN" =~ ^[0-9]+$ ]] || die "The VLAN tag must be a number, not '$VLAN'"
  ((PORT >= 1 && PORT <= 65535)) || die "Invalid port: $PORT"
  ((RAM >= 2048)) || die "At least 2048 MB RAM are needed"
  [[ "$IP" == dhcp || "$IP" =~ ^[0-9.]+/[0-9]+$ ]] || die "The IP must be 'dhcp' or look like 192.168.1.50/24, not '$IP'"
  [[ -e "/sys/class/net/$BRIDGE" ]] || die "Network bridge $BRIDGE doesn't exist on this node"
  pvesh get /cluster/nextid -vmid "$CTID" >/dev/null 2>&1 || die "ID $CTID is invalid or already in use"
}

create_container() {
  local storage="${var_storage:-}" template_storage="${var_template_storage:-}" template net args=() i
  pick_storage storage rootdir "Storage for the container" ""
  pick_storage template_storage vztmpl "Storage for the Debian template" local

  run "Updating the template list" pveam update
  template=$(pveam available -section system | awk '$2 ~ /^debian-13-standard_.*_amd64/ {print $2}' | sort -V | tail -n 1)
  [[ -n "$template" ]] || die "No Debian 13 template available (older versions lack Java 21)"
  if ! pveam list "$template_storage" | awk '{print $1}' | grep -xF "$template_storage:vztmpl/$template" >/dev/null; then
    run "Downloading $template" pveam download "$template_storage" "$template"
  fi

  net="name=eth0,bridge=$BRIDGE,ip=$IP"
  [[ -z "$GATEWAY" || "$IP" == dhcp ]] || net+=",gw=$GATEWAY"
  [[ -z "$VLAN" ]] || net+=",tag=$VLAN"
  for i in "${!FOLDERS[@]}"; do
    args+=("-mp$i" "${FOLDERS[i]},mp=${MOUNTPOINTS[i]},ro=1")
  done

  # systemd in Debian 13 needs nesting for the sandboxing of its services
  run "Creating container $CTID" pct create "$CTID" "$template_storage:vztmpl/$template" \
    -hostname "$HN" -ostype debian -unprivileged 1 -features nesting=1 \
    -cores "$CPU" -memory "$RAM" -swap 512 -rootfs "$storage:$DISK" \
    -net0 "$net" -onboot 1 -tags docfetcher "${args[@]}"
  CREATED_CTID="$CTID"
  run "Starting the container" pct start "$CTID"
}

# Creates the settings of the service. $APP_DIR/server-conf.txt has the host and
# port; everything the server takes from environment variables is in $ENV_FILE.
write_settings() {
  cat >"$TMP/env" <<EOF
# Settings of $APP Server. Apply changes with: systemctl restart $SERVICE
# The port is set in $APP_DIR/server-conf.txt.

# Minutes between updates of all indexes, 0 = only on startup
DOCFETCHER_UPDATE_INTERVAL=$INTERVAL
# -Xmx is the memory limit, about half of the container's memory is a good value
DOCFETCHER_JAVA_OPTS=-Xmx$((RAM / 2))m -Xss2m
EOF
  cat >"$TMP/override.conf" <<EOF
[Service]
EnvironmentFile=$ENV_FILE
# Allow ports below 1024
AmbientCapabilities=CAP_NET_BIND_SERVICE
# Exit code of Java after a normal stop
SuccessExitStatus=143
EOF
  pct exec "$CTID" -- mkdir -p "/etc/systemd/system/$SERVICE.service.d" &&
    pct push "$CTID" "$TMP/env" "$ENV_FILE" &&
    pct push "$CTID" "$TMP/override.conf" "/etc/systemd/system/$SERVICE.service.d/override.conf"
}

install() {
  local i
  settings
  warn_submounts
  fetch_source # first, so that a failed download leaves nothing behind
  create_container
  run "Waiting for the network" wait_for_network
  run "Creating the user $SERVICE_USER" pct exec "$CTID" -- \
    useradd --system --uid "$SERVICE_UID" --home-dir "$APP_DIR" --shell /usr/sbin/nologin "$SERVICE_USER"
  ensure_readable
  run "Copying $APP into the container" push_files
  run "Writing the settings" write_settings
  run "Installing Java and other packages" in_ct install_packages
  run "Building $APP" in_ct build
  run "Starting $APP" in_ct deploy --host 0.0.0.0 --port "$PORT"
  CREATED_CTID=""
  show_url
  echo -e "  Nothing is indexed yet. Open the ${GN}Indexes${CL} tab and add the folders to search in."
  echo -e "  Use the paths inside the container:\n"
  for i in "${!FOLDERS[@]}"; do
    echo -e "    ${FOLDERS[i]}  →  ${BL}${MOUNTPOINTS[i]}${CL}"
  done
  echo
}

main() {
  local action=install update_ctid=""
  SOURCE=""
  while (($#)); do
    case "$1" in
    --source | --update)
      (($# >= 2)) || die "$1 needs a value"
      if [[ "$1" == --source ]]; then SOURCE="$2"; else action=update update_ctid="$2"; fi
      shift 2
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *) die "Unknown option: $1 (see --help)" ;;
    esac
  done

  header_info
  command -v pveversion >/dev/null || die "This script must be run on a Proxmox VE node"
  ((EUID == 0)) || die "This script must be run as root"
  [[ "$(dpkg --print-architecture)" == amd64 ]] || die "Only amd64 nodes are supported"
  [[ -z "$SOURCE" ]] || SOURCE=$(realpath -- "$SOURCE")

  LOG=$(mktemp /tmp/docfetcher-install.XXXXXX.log)
  TMP=$(mktemp -d)
  trap on_exit EXIT
  if [[ "$action" == update ]]; then update "$update_ctid"; else install; fi
}

main "$@"
