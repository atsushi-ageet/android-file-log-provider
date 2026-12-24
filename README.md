[![Maven Central](https://maven-badges.herokuapp.com/maven-central/com.ageet.filelogprovider/provider/badge.svg)](https://maven-badges.herokuapp.com/maven-central/com.ageet.filelogprovider/provider)

# FileLogProvider

## Choosing the logger process

The provider writes the log files. By default, it runs in the dedicated process `:log`.

### Dedicated process

Use the default for apps that have more than one process. Android also calls `Application.onCreate()` in the logger process. Skip the initialization of the app there:

```kotlin
override fun onCreate() {
    super.onCreate()
    FileLogProvider.initialize(this)
    if (FileLogProvider.isLoggerProcess(this)) return
    // Initialize the app here
}
```

### Same process as the app

Use this for apps that have only one process. The app starts faster, because Android does not start a second process. Remove the `android:process` attribute in the manifest of the app:

```xml
<provider
    android:name="com.ageet.filelogprovider.FileLogProvider"
    android:authorities="${applicationId}.provider.file_log"
    tools:remove="android:process" />
```

Do not skip the initialization with `isLoggerProcess()` in this case. It returns `true` in the main process, because the main process is the logger process.

## Log directory

The log files are in the `log` directory in `Context.getFilesDir()`. Set the `logFileDir` meta-data of the provider to change the directory:

| `logFileDir` | Directory |
|---|---|
| Not set | `log` in `Context.getFilesDir()` |
| `logs` | `logs` in `Context.getFilesDir()` |
| `{external-path}logs` | `Context.getExternalFilesDir("logs")`, or a directory in `Context.getFilesDir()` if the external storage is not available |
| `{no-backup-path}logs` | `logs` in `Context.getNoBackupFilesDir()`, or `logs` in `Context.getFilesDir()` on Android 4.4 and earlier |

With `provider-directboot`, `Context.getFilesDir()` and `Context.getNoBackupFilesDir()` are the directories in the device-protected storage (`Context.createDeviceProtectedStorageContext()`).

On Android 9 and earlier, other apps that have the storage permission can read the files in the external storage.

Up to version 0.2.1, the default was `Context.getExternalFilesDir("log")`. If your app does not set `logFileDir`, the log files that already exist stay in that directory. The library does not list or delete them. Set `logFileDir` to `{external-path}log` to keep the previous directory.

If you change `logFileDir` in an app that is already released, the log files that already exist stay in the previous directory. The library does not list or delete them.

## Log file names

The current log file is `<logFileBaseName>.<logFileExt>`. The backup files have a number, and 1 is the newest. Set the `logFileBackupSeparator` meta-data of the provider to change the text before the number:

| `logFileBackupSeparator` | Backup files |
|---|---|
| Not set | `application_1.log`, `application_2.log`, ... |
| `.` | `application.1.log`, `application.2.log`, ... |

The separator must not be empty and must not contain digits or `/`. Otherwise, the provider throws an exception when it starts.

If you change the separator in an app that is already released, the backup files that have the previous names stay in the directory. The library does not list or delete them.

## Deleting log files

The app can delete the files that `FileLogProvider.loadFiles()` returns with `File.delete()`, also while the library writes logs. The library creates the current log file again at the next write. The numbers of the other backup files do not change until the next rotation.

If a rotation runs while the app deletes the files, some backup files can remain. The app can delete them in the same way.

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
