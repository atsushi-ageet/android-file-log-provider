[![Maven Central](https://maven-badges.herokuapp.com/maven-central/com.ageet.filelogprovider/provider/badge.svg)](https://maven-badges.herokuapp.com/maven-central/com.ageet.filelogprovider/provider)

# FileLogProvider


## Changing the log rotation at runtime

```kotlin
// 10 MB per file, 4 backup files (5 files in total, including the current log file)
FileLogProvider.setRotation(context, 10L * 1024 * 1024, 4)

// Restores the values of the manifest meta-data
FileLogProvider.resetRotation(context)
```

The values are saved and take precedence over the `maxLogFileSizeInMb` and `maxLogFileBackup` meta-data.

## Publishing to Maven Central

1. Update `version` in `gradle.properties` and merge the change into `master`.
2. Run the [Publish to Maven Central](https://github.com/atsushi-ageet/android-file-log-provider/actions/workflows/publish.yml) workflow on `master`.
3. Check the deployment at https://central.sonatype.com/publishing/deployments and press **Publish**. A published version cannot be changed or removed.

Snapshot versions do not need step 3. Before the first snapshot, [enable snapshots](https://central.sonatype.org/publish/publish-portal-snapshots/) for the `com.ageet` namespace in the Portal.

If the workflow fails after the upload started, the uploaded files can remain in the OSSRH Staging API, where the Portal does not show them. Drop them before you run the workflow again. `<token>` is the Base64 encoding of `user:password` of the Portal user token:

```
curl -H "Authorization: Bearer <token>" "https://ossrh-staging-api.central.sonatype.com/manual/search/repositories?ip=any&profile_id=com.ageet"
curl -X DELETE -H "Authorization: Bearer <token>" "https://ossrh-staging-api.central.sonatype.com/manual/drop/repository/<repository key>"
```

The workflow uses these repository secrets:

| Secret | Value |
|---|---|
| `SONATYPE_USER`, `SONATYPE_PASSWORD` | [Central Portal user token](https://central.sonatype.org/publish/generate-portal-token/) |
| `SIGNING_KEY` | ASCII-armored GPG secret key (`gpg --armor --export-secret-keys <key ID>`) |
| `SIGNING_PASSWORD` | Passphrase of the GPG key |
