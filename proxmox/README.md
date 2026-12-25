# DocFetcher Server on Proxmox VE

`docfetcher.sh` sets up a search page for folders that live on a Proxmox VE
node. It works like the [community-scripts](https://community-scripts.org/)
installers, but doesn't depend on them.

```
Proxmox node            LXC (Debian 13, unprivileged)
/tank            ──ro──▶  /documents/tank
                          /opt/docfetcher-server      program (systemd service)
                          /var/lib/docfetcher-server  search indexes
```

## Install

Run on the node, as root (web interface: *node → Shell*):

```sh
bash -c "$(curl -fsSL https://raw.githubusercontent.com/astastast/DocFetcher/main/proxmox/docfetcher.sh)"
```

The wizard asks for the root folder with your documents and checks that the
service can read everything in it, see [Read access](#read-access). The defaults
are 2 cores, 2 GB RAM, an 8 GB disk and DHCP; choose *Advanced settings* to
change them. The program is compiled during the installation.

Nothing is indexed automatically. When the script is done, open the address it
prints, go to the *Indexes* tab and add the folders you want to search in. Enter
the paths as they are inside the container: `/tank` on the node is
`/documents/tank` there, so `/tank/contracts` becomes
`/documents/tank/contracts`.

### Without the wizard

For unattended installs, e.g. from Ansible, set `var_folders` and redirect the
input. Several root folders are separated by `:`. `docfetcher.sh --help` lists all
variables.

```sh
curl -fsSLO https://raw.githubusercontent.com/astastast/DocFetcher/main/proxmox/docfetcher.sh
var_folders=/tank var_ip=192.168.1.50/24 var_gateway=192.168.1.1 \
  bash docfetcher.sh </dev/null
```

### From a local copy

To install a version that isn't on GitHub, e.g. with uncommitted changes, run on
your computer:

```sh
cd DocFetcher
tar -czf /tmp/docfetcher-src.tar.gz --exclude=./.git --exclude=./build --exclude=./out .
scp /tmp/docfetcher-src.tar.gz proxmox/docfetcher.sh root@NODE:/root/
ssh -t root@NODE bash /root/docfetcher.sh --source /root/docfetcher-src.tar.gz
```

For a private fork, set `var_repo=USER/REPO` and `GITHUB_TOKEN`.

## Read access

The container is unprivileged, and the service runs as user 900 in it, which is
user 100900 on the node. So it can only read files that are readable for
everyone. If the service can't read some files, the wizard offers to add an ACL
entry for that user (`var_acl=yes` in unattended installs). If the root folder
itself can't be read, the installation stops. To add the entry by hand, on the
node:

```sh
setfacl -R -m u:100900:rX -m d:u:100900:rX /tank
```

On ZFS the dataset must allow ACLs first:
`zfs set acltype=posixacl xattr=sa tank`.

New files inherit the entry. Files *moved* into the folder from the same file
system keep their old permissions, so repeat the command if they are missing
from the search.

## Security

DocFetcher Server has **no login**. Anyone who can reach the port can read the
documents and delete indexes (never the documents, which are mounted
read-only). Restrict access with the Proxmox firewall, or put a reverse proxy
with a login in front of it.

For a search-only server, add this line to
`/opt/docfetcher-server/server-conf.txt` in the container and restart the
service:

```properties
WebAllowIndexEditing = false
```

## Maintenance

`CTID` is the ID of the LXC. Run `pct enter CTID` on the node to get a shell in
the container.

| Task | How |
|------|-----|
| Update DocFetcher | See [Update](#update) |
| Update Debian and Java | In the container: `apt update && apt upgrade` |
| Change the port | In the container: edit `/opt/docfetcher-server/server-conf.txt`, then `systemctl restart docfetcher-server` |
| Change update interval, memory | In the container: edit `/etc/docfetcher-server.env`, then `systemctl restart docfetcher-server` |
| Show the log | In the container: `journalctl -u docfetcher-server -f` |
| Add a root folder | On the node: `pct set CTID -mp1 /mnt/scans,mp=/documents/scans,ro=1` (use the next free `mp` number), then `pct reboot CTID` |
| Uninstall | On the node: `pct stop CTID; pct destroy CTID`. Your documents are not touched. |

### Update

On the node:

```sh
bash -c "$(curl -fsSL https://raw.githubusercontent.com/astastast/DocFetcher/main/proxmox/docfetcher.sh)" docfetcher --update CTID
```

Indexes and settings are kept. If the build fails, the old version keeps
running. To update from a local copy, add `--source FILE`.

### Indexing

Indexes are created in the web interface. All of them are updated when the server
starts and then every 60 minutes; only new and changed files are read. *Update*
in the web interface does it at once. If an indexed folder is empty, it is skipped
and its index is kept, in case the disk behind it is just not mounted.

## Troubleshooting

| Symptom | Cause / fix |
|---------|-------------|
| Files are missing | Usually permissions, see [Read access](#read-access). |
| A subfolder is empty in the container | It is a file system of its own (e.g. a ZFS child dataset). Proxmox doesn't pass those on; add it as a separate root folder. |
| `pct create` fails with "unsupported debian version" | The Proxmox packages are too old for Debian 13. Update the node: `apt update && apt full-upgrade`. |
| `OutOfMemoryError` in the log | Give the LXC more memory, and raise `-Xmx` in `/etc/docfetcher-server.env` to about half of it. |
| Migration to another node fails | The folder only exists on this node. Bind mounts can't be migrated. |
