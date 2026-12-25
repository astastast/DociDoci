# Installing DocFetcher Server as a service on Ubuntu

This guide installs the DocFetcher server edition as a systemd service on
Ubuntu (22.04 or newer) or Debian. After installation the server starts at
boot, restarts if it crashes, and runs as an unprivileged `docfetcher` user.

What you end up with:

| Item           | Location                                         |
|----------------|--------------------------------------------------|
| Program files  | `/opt/docfetcher-server`                         |
| Indexes        | `/var/lib/docfetcher-server`                     |
| Server config  | `/opt/docfetcher-server/server-conf.txt`         |
| systemd unit   | `/etc/systemd/system/docfetcher-server.service`  |
| Service user   | `docfetcher` (system user, no login shell)       |
| Web UI         | `http://127.0.0.1:28835/` (local only by default) |

## 1. Get the server distribution

The install script runs from inside a **built** server distribution
(`build/docfetcher-server/`). Running `dist/server/install-ubuntu.sh` from the
source tree fails with "docfetcher.jar not found", because the source tree
has no compiled program.

Build it with Python 3.12+ and a JDK 21 (`javac` and `jar` on the `PATH`). You
can build on the Ubuntu machine itself:

```sh
sudo apt install python3 openjdk-21-jdk-headless
cd DocFetcher                 # the source checkout
python3 build.py server       # output: build/docfetcher-server/
cd build/docfetcher-server
sudo ./install-ubuntu.sh
```

Or build elsewhere and copy the folder to the Ubuntu machine, for example:

```sh
tar -czf docfetcher-server.tar.gz -C build docfetcher-server
scp docfetcher-server.tar.gz user@server:
ssh user@server 'tar -xzf docfetcher-server.tar.gz'
```

## 2. Run the installer

On the Ubuntu machine:

```sh
cd docfetcher-server
sudo ./install-ubuntu.sh
```

Options:

- `--host 0.0.0.0` accepts connections from the network. The default,
  `127.0.0.1`, only accepts connections from the same machine. Read
  [Network access](#5-network-access) first: the server has no login.
- `--port 8080` listens on another port. The default is `28835`.

The script:

1. installs `openjdk-21-jre-headless` with `apt` if no `java` is on the `PATH`;
2. creates the `docfetcher` system user;
3. copies the program to `/opt/docfetcher-server` (owned by root, read-only
   for the service);
4. writes `--host` / `--port` to `server-conf.txt`;
5. installs, enables and starts the `docfetcher-server` unit.

If the service doesn't come up, the script prints its last 25 log lines and
exits with an error.

## 3. Check that it runs

```sh
systemctl status docfetcher-server
journalctl -u docfetcher-server -f           # live log
curl http://127.0.0.1:28835/api/health       # {"status":"ok",...}
```

In the startup log, look for this line:

```
Charsets: file.encoding=UTF-8 sun.jnu.encoding=UTF-8 ...
```

If `sun.jnu.encoding` is not `UTF-8`, files and folders with non-ASCII names
are skipped during indexing. The unit sets `LANG=C.UTF-8`, so this only
happens if you've overridden the environment.

## 4. Give the service access to your documents

The server runs as `docfetcher` and can only index folders that user can
read. It never writes to them. You create indexes from the web UI by
entering a folder path that exists on the server.

**Easiest:** keep documents somewhere world-readable, e.g. `/srv/documents`.

**Folders under `/home`:** Ubuntu home directories are private (mode `750`)
by default. Give `docfetcher` read access with ACLs instead of opening them
to everyone:

```sh
sudo apt install acl                                   # if setfacl is missing
sudo setfacl -m u:docfetcher:x /home/alice             # let it pass through the home dir
sudo setfacl -R -m u:docfetcher:rX /home/alice/Documents
sudo setfacl -R -d -m u:docfetcher:rX /home/alice/Documents   # also for new files
```

Check access:

```sh
sudo -u docfetcher ls /home/alice/Documents
```

The unit uses `ProtectHome=read-only`, so `/home` is readable (subject to
the permissions above) but never writable.

**Large folder trees:** the server watches indexed folders with inotify. If
the log reports that watches can't be added, raise the limit:

```sh
echo 'fs.inotify.max_user_watches=524288' | sudo tee /etc/sysctl.d/60-docfetcher.conf
sudo sysctl --system
```

## 5. Network access

The server has **no authentication**. Anyone who can reach the port can
search, read and download the indexed documents, and create or delete
indexes. Before exposing it beyond `127.0.0.1`, pick one of these:

**a) Trusted LAN with a firewall.** Install with `--host 0.0.0.0` and allow
only your subnet:

```sh
sudo ufw allow from 192.168.1.0/24 to any port 28835 proto tcp
```

**b) Reverse proxy with a login (recommended).** Keep the default
`127.0.0.1` and put nginx in front with HTTPS and basic auth:

```sh
sudo apt install nginx apache2-utils
sudo htpasswd -c /etc/nginx/docfetcher.htpasswd alice
```

`/etc/nginx/sites-available/docfetcher`:

```nginx
server {
    listen 80;
    server_name docs.example.com;

    location / {
        auth_basic           "DocFetcher";
        auth_basic_user_file /etc/nginx/docfetcher.htpasswd;
        proxy_pass           http://127.0.0.1:28835;
        proxy_set_header     Host $host;
    }
}
```

```sh
sudo ln -s /etc/nginx/sites-available/docfetcher /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
```

Add HTTPS with `certbot --nginx` (or your own certificate), because basic
auth sends passwords in clear text over plain HTTP.

You can also restrict what the web UI can do (see the next section):
`WebAllowIndexEditing = false` gives a search-only server, and
`WebAllowFileDownload = false` keeps original files from leaving the server.

## 6. Configuration

Server settings go in `/opt/docfetcher-server/server-conf.txt`. Values
there override `program-conf.txt`:

```properties
WebServerHost = 127.0.0.1
WebServerPort = 28835
WebServerThreads = 8
WebAllowIndexEditing = true
WebAllowFileDownload = true
```

Apply changes with:

```sh
sudo systemctl restart docfetcher-server
```

**More memory for large indexes.** The default heap is 1 GB. Use a drop-in
override; it survives upgrades, unlike edits to the installed unit file:

```sh
sudo systemctl edit docfetcher-server
```

```ini
[Service]
Environment="DOCFETCHER_JAVA_OPTS=-Xmx4g -Xss2m"
```

Keep the quotes: without them systemd splits the value at the space.

## 7. Upgrading

Build or download the new server distribution, copy it to the machine, and
run the installer from it again:

```sh
cd docfetcher-server-new
sudo ./install-ubuntu.sh --host 0.0.0.0 --port 28835   # repeat your options
```

Indexes in `/var/lib/docfetcher-server` and `systemctl edit` overrides are
kept. **`/opt/docfetcher-server` is replaced**, including `server-conf.txt`.
The installer re-applies only `--host` and `--port`, so back up any other
settings first and restore them afterwards:

```sh
sudo cp /opt/docfetcher-server/server-conf.txt ~/server-conf.txt.bak
```

## 8. Uninstalling

```sh
cd /opt/docfetcher-server
sudo ./uninstall-ubuntu.sh            # remove the service; keep program files and indexes
sudo ./uninstall-ubuntu.sh --purge    # also delete program files, indexes and the user
```

## Troubleshooting

| Symptom | Cause / fix |
|---------|-------------|
| `status=200/CHDIR` in `systemctl status` | `docfetcher` can't enter `/opt/docfetcher-server`. Re-run the installer, which resets the permissions. |
| `Address already in use` in the log | Another process uses the port. Find it with `sudo ss -ltnp \| grep 28835`, or install with `--port`. |
| Web UI unreachable from other machines | The server binds to `127.0.0.1` by default. See [Network access](#5-network-access). Also check `ufw status`. |
| An index stays empty or misses files | `docfetcher` can't read the folder. Test with `sudo -u docfetcher ls <folder>` and see [section 4](#4-give-the-service-access-to-your-documents). |
| Files with accented or non-Latin names are missing | The locale isn't UTF-8. Check the `Charsets:` line in the log. |
| `OutOfMemoryError` in the log | Raise the heap with `DOCFETCHER_JAVA_OPTS` (see [section 6](#6-configuration)). |
| Changes on disk aren't picked up | Raise the inotify watch limit (see [section 4](#4-give-the-service-access-to-your-documents)). |
