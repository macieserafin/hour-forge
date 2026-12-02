# Deploying a new version

Run on the server. One API instance runs at a time: its background jobs (retention, reminders, weekly reports, the mail
outbox) assume a single instance, so an update has a short interruption, usually under a minute. Sessions are stored in
the database, so nobody is signed out.

The server keeps a clone of this repository (for example `/opt/hourforge`) with its settings in `deploy/.env`,
`deploy/backend.env` and `deploy/monitoring/alertmanager.yml`, which Git ignores. CI publishes the images of every commit
of `main` to GHCR, tagged with the commit SHA.

The public instance sets `HOURFORGE_SEARCH_INDEXING=on` in `deploy/.env`. Without it Caddy marks every page `noindex`
and serves no sitemap, which is the default for [self-hosted instances](../self-hosting.md#settings). The deployment
never changes this line, so set it before the first deployment of a version that reads it.

Caddy builds the sitemap and fills in the public HTML URLs using `HOURFORGE_DOMAIN`. The two home pages and the three
legal documents are listed in the sitemap. Sign-in, account links and application screens return `noindex` even on
public instances. Run the [search visibility checks](search-visibility.md) after deploying changes to those pages.

## With the deployment script

**Read the release notes** first. Then deploy the commit, giving its full SHA:

```bash
sudo /opt/hourforge/deploy/deploy.sh <commit SHA>
```

The script takes only a 40-character SHA of a commit on `main`, and refuses to run while another deployment runs or when
files of the repository on the server were changed by hand. It also compares the migrations of the commit with those of
the deployed one (`/var/lib/hourforge-deploy/deployed-sha`) and, before it changes anything, refuses a commit that
[adds an irreversible migration](#migrations-that-cannot-be-undone) unless you add `--allow-irreversible`, and refuses
for good a commit that changes or removes a migration that is already deployed. It then:

1. **Backs up** the database (`docker compose run --rm backup once`) and prints the snapshot ID. If the backup fails,
   nothing changes.
2. **Switches the repository files** (`compose.yaml`, `Caddyfile`, monitoring) to the commit and checks the `Caddyfile`
   with `caddy validate`.
3. **Sets the image tags** `BACKEND_IMAGE`, `FRONTEND_IMAGE` and `BACKUP_IMAGE` in `.env` to the commit. No other line of
   `.env` changes, and the file is never printed.
4. **Pulls and starts**: `docker compose pull` and `docker compose up -d`, with the monitoring profile when it runs.
   Compose runs `migrate` before it replaces the API. Caddy and Prometheus are recreated when their files changed.
5. **Checks** for up to 5 minutes (`DEPLOY_HEALTH_TIMEOUT`, in seconds) that every service is healthy, the backend,
   frontend and backup run the new images, and `https://<domain>/` and `/api/config` answer.

If a step after the backup fails, the script puts back the previous files and image tags, starts the previous version
and exits with an error. It does not restore the database: it prints the snapshot from step 1 for
[rollback](rollback.md). After a success it writes the commit to `/var/lib/hourforge-deploy/deployed-sha`, adds a line
to `history.log` in the same directory and prints the previous commit, which is the one to deploy to go back.

Running it again for the same commit is safe. The tests of the script (`bash deploy/tests/deploy-test.sh`, run in CI)
use fake `docker` and `curl` commands.

## Automatically after every green commit of `main`

The server can deploy by itself: a systemd timer runs `deploy/auto-deploy.sh` every two and a half minutes. It fetches
`main` and, when its newest commit is new, asks the public GitHub API (no token) whether the `CI` run of that push
passed and checks that the three images of the commit are in GHCR. Then it runs `deploy.sh` with that commit. GitHub
never connects to the server, so no key, port or secret of the server is on GitHub.

- Only the newest commit of `main` is deployed; commits merged in between may be skipped.
- CI still running: it waits and asks again on the next run. CI failed: the commit is not deployed, but GitHub is
  asked again every ten minutes while it is the newest commit, so a re-run that passes (for example after a network
  error in CI) is deployed without a step on the server.
- Every commit is tried once. When `deploy.sh` fails (and rolls back), the commit is recorded in `history.log` and not
  tried again: the next newer commit is, or you deploy by hand. A rollback made by hand stays until a newer commit
  arrives.
- A commit whose migrations [need your approval](#migrations-that-cannot-be-undone) is not deployed. It waits, and the
  alert `DeploymentNeedsApproval` names the commit and the migration. The same happens when the deployed commit is not
  known (no `deployed-sha`, or a commit the repository on the server does not have): the script waits for you instead of
  guessing. A commit that changes or removes a migration that is already deployed is never deployed
  (`DeploymentMigrationChanged`). Every later commit of `main` is compared with the deployed one, so it waits as well
  until you deploy one by hand.
- From the moment it is switched on, **merging a pull request into `main` deploys it to production**. The checks in CI,
  the migration check above and reading the diff before merging are the only gates.

Install it once (as root, repository in `/opt/hourforge`):

```bash
sudo install -m 644 /opt/hourforge/deploy/systemd/hourforge-auto-deploy.service \
  /opt/hourforge/deploy/systemd/hourforge-auto-deploy.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now hourforge-auto-deploy.timer
```

It deploys nothing until the switch file exists:

```bash
sudo install -d -m 755 /etc/hourforge
sudo touch /etc/hourforge/auto-deploy.enabled   # on
sudo rm /etc/hourforge/auto-deploy.enabled      # off: nothing new is deployed, no change in the repository needed
```

What it did and why it waits: `journalctl -u hourforge-auto-deploy`. When a commit changes the unit files, install them
again with the commands above. The script also writes `/var/lib/hourforge-metrics/deploy.prom` (last successful
deployment, the deployed commit, a failed deployment, a green commit that waits, a commit stopped by the migration
check); with the monitoring profile node-exporter reads it and the alerts `DeploymentFailed`, `DeploymentWaiting`,
`DeploymentNeedsApproval` and `DeploymentMigrationChanged` send an e-mail ([monitoring](monitoring.md)).

## By hand (when the script cannot be used)

Run in `deploy/`:

1. Read the release notes and the new migrations, as above.
2. **Back up now**, so the newest copy is from just before the migration:

   ```bash
   docker compose run --rm backup once
   ```

3. **Get the new images**: set `BACKEND_IMAGE`, `FRONTEND_IMAGE` and `BACKUP_IMAGE` in `.env` to the new tag (the commit
   SHA published by CI), switch the repository files to the same commit (`git checkout <sha>`), then
   `docker compose pull`. Building on the server instead: `git pull` and `docker compose build`.
4. **Migrate and restart**:

   ```bash
   docker compose up -d
   ```

   Compose runs `migrate` (with the migration account) before it replaces the API. If a migration fails, PostgreSQL
   rolls it back, Compose stops before touching the running API (the old version keeps working on the old schema) and
   `docker compose logs migrate` says why. A changed `Caddyfile` needs `docker compose up -d --force-recreate caddy`.
5. **Check**: `docker compose ps` shows every service healthy; sign in; the `X-Request-Id` of a request can be found in
   `docker compose logs backend`. Note the previous image tag for a rollback.

## Migrations that keep a rollback possible

Write schema changes in two releases (expand, then contract): first add new columns or tables that the old version
ignores, release; remove or rename only in a later release, once no running version needs the old shape. Migrations
run in a transaction; avoid statements that cannot (for example `CREATE INDEX CONCURRENTLY`) or put them in their own
migration.

Never edit or delete a migration that is already on `main`: Flyway refuses a changed checksum, and both scripts refuse
a commit that changes or removes a migration of the deployed commit. Add a new migration instead.

### Migrations that cannot be undone

A migration after which the previous image no longer works (it drops or renames what the previous version uses, or
changes data so that it cannot be read the old way) is **irreversible**: going back then means restoring the backup.
Mark it on the **first line** of the file, with the reason:

```sql
-- irreversible: drops time_entries.legacy_note, which the previous version still reads
ALTER TABLE time_entries DROP COLUMN legacy_note;
```

A commit that adds such a migration is not deployed by itself. To deploy it, read the migration, then run over the VPN:

```bash
sudo /opt/hourforge/deploy/deploy.sh <commit SHA> --allow-irreversible
```

The script backs up the database first and logs the ID of that snapshot next to the names of the migrations; it is the
one to restore if you need to go back ([rollback](rollback.md#the-migration-cannot-be-undone)). The same flag deploys a
commit when the deployed commit is not known. Going back to an older commit never needs the flag.

The API has a 30-second limit per query (`DB_STATEMENT_TIMEOUT_MS`); migrations run with their own account and have no
such limit.
