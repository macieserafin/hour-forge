# Rolling back

## The new version misbehaves, the migrations were backward compatible

Most releases (see [deploy](deploy.md), expand/contract): go back to the previous version, keep the database. Deploy the
previous commit with the deployment script; it printed that commit after the deployment, and
`/var/lib/hourforge-deploy/history.log` lists every deployment:

```bash
sudo /opt/hourforge/deploy/deploy.sh <previous commit SHA>
```

The script requires build attestations for the target release. It takes a backup and switches both the images and
the repository files back. For an older release that predates attestations, use the references recorded when it was
last running and check out the matching commit:

```bash
# Set the image variables in .env to the recorded references, then check out the previous commit.
docker compose up -d --no-build
```

`migrate` does nothing for an older version (its migrations are all applied). The old API starts on the newer schema
and does not use what the new version added.

When a deployment fails its checks, the script rolls back the images and files by itself and prints the backup
snapshot taken before it; continue below only if the previous version does not start on the new schema.

## The migration cannot be undone

When a migration is marked `-- irreversible:` ([deploy](deploy.md#migrations-that-cannot-be-undone)), or the old
version does not start on the new schema (Hibernate stops it with "Schema validation" in `docker compose logs backend`),
restore the backup taken just before the deployment, then start the previous images:

```bash
docker compose stop backend backup
docker compose run --rm --no-deps restore <snapshot-id>   # the snapshot taken just before the deployment
docker compose run --rm --no-deps postgres-init
```

Before reopening, follow the access review in [Backups and restoring](restore.md#restore-into-the-live-database).
Changes made between the deployment and the restore are lost. List snapshots with
`docker compose run --rm --entrypoint restic backup snapshots`.
