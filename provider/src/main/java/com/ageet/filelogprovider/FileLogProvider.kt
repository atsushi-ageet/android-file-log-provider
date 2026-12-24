package com.ageet.filelogprovider

import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.ContentObserver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.*
import android.util.Log
import com.ageet.filelogprovider.LogStrategy.RollingFile.Rotation
import java.io.File
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@SuppressLint("LogNotTimber")
class FileLogProvider : ContentProvider() {
    enum class Status {
        DISABLE,
        CRASH_ONLY,
        ENABLE,
    }

    private val sharedPreferences: SharedPreferences get() = currentContext.getSharedPreferences("FileLogProvider", Context.MODE_PRIVATE)
    private lateinit var logStrategy: LogStrategy.RollingFile
    private var status: Status = Status.DISABLE
    private val providerInfo: ProviderInfo by lazy { getProviderInfo(context!!) }
    private val metaData: Bundle by lazy { providerInfo.metaData ?: Bundle.EMPTY }

    private fun getInternalFilesDir(context: Context, path: String) = File(context.filesDir, path).also { file ->
        if (!file.exists()) file.mkdirs()
    }

    private fun getLogFileDirPath(context: Context, path: String): File = when {
        path.startsWith(PREFIX_EXTERNAL_FILES) -> {
            context.getExternalFilesDir(path.removePrefix(PREFIX_EXTERNAL_FILES))
                    ?: run {
                        Log.w(LOG_TAG, "Could not get external files dir($path)")
                        getInternalFilesDir(context, path)
                    }
        }
        path.startsWith(PREFIX_NO_BACKUP_FILES) -> {
            val dirName = path.removePrefix(PREFIX_NO_BACKUP_FILES)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                File(context.noBackupFilesDir, dirName)
            } else getInternalFilesDir(context, dirName)
        }
        path.isNotBlank() -> getInternalFilesDir(context, path)
        else -> LogStrategy.RollingFile.getDefaultLogDir(context)
    }

    private fun createLogFormatter(context: Context, name: String): LogFormatter {
        val formatterClass = Class.forName(name)
        require(LogFormatter::class.java.isAssignableFrom(formatterClass))
        return formatterClass.getConstructor(Context::class.java).newInstance(context) as LogFormatter
    }

    private val currentContext: Context by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && providerInfo.directBootAware) {
            context!!.createDeviceProtectedStorageContext()
        } else context!!
    }

    private fun getMetaDataRotation() = Rotation(
            maxLogFileSize = (metaData[MetaData.MAX_LOG_FILE_SIZE_IN_MB] as? Number)?.let { it.toFloat() * 1024 * 1024 }?.toLong() ?: LogStrategy.RollingFile.DEFAULT_MAX_LOG_FILE_SIZE,
            maxLogFileBackup = metaData.getInt(MetaData.MAX_LOG_FILE_BACKUP, LogStrategy.RollingFile.DEFAULT_MAX_LOG_FILE_BACKUP)
    )

    private fun getSavedRotation(): Rotation? = sharedPreferences.run {
        if (contains(Column.MAX_LOG_FILE_SIZE) && contains(Column.MAX_LOG_FILE_BACKUP)) {
            Rotation(getLong(Column.MAX_LOG_FILE_SIZE, 0), getInt(Column.MAX_LOG_FILE_BACKUP, 0))
        } else null
    }

    @SuppressLint("ApplySharedPref")
    private fun updateRotation(rotation: Rotation?) {
        sharedPreferences.edit().apply {
            if (rotation != null) {
                putLong(Column.MAX_LOG_FILE_SIZE, rotation.maxLogFileSize)
                putInt(Column.MAX_LOG_FILE_BACKUP, rotation.maxLogFileBackup)
            } else {
                remove(Column.MAX_LOG_FILE_SIZE)
                remove(Column.MAX_LOG_FILE_BACKUP)
            }
        }.commit()
        val newRotation = rotation ?: getMetaDataRotation()
        Log.i(LOG_TAG, "Update rotation to $newRotation")
        logStrategy.setRotation(newRotation)
    }

    override fun onCreate(): Boolean {
        val context = currentContext
        val metaData = metaData
        val initialStatus = metaData.getString(MetaData.INITIAL_STATUS, Status.DISABLE.name)
        val savedRotation = getSavedRotation()
        val (maxLogFileSize, maxLogFileBackup) = savedRotation ?: getMetaDataRotation()
        val logFileDir = getLogFileDirPath(context, metaData.getString(MetaData.LOG_FILE_DIR, ""))
        val logFileBaseName = metaData.getString(MetaData.LOG_FILE_BASE_NAME, LogStrategy.RollingFile.DEFAULT_LOG_FILE_BASE_NAME)
        val logFileExt = metaData.getString(MetaData.LOG_FILE_EXT, LogStrategy.RollingFile.DEFAULT_LOG_FILE_EXT)
        val logFileBackupSeparator = metaData[MetaData.LOG_FILE_BACKUP_SEPARATOR]?.toString() ?: LogStrategy.RollingFile.DEFAULT_LOG_FILE_BACKUP_SEPARATOR
        val logFormatter = metaData.getString(MetaData.LOG_FORMATTER, "").takeIf { it.isNotBlank() }?.let { className ->
            createLogFormatter(context, className)
        } ?: LogFormatter.Default(context)
        status = Status.valueOf(sharedPreferences.getString(Column.STATUS, initialStatus).orEmpty())
        logStrategy = LogStrategy.RollingFile(
                formatter = logFormatter,
                maxLogFileSize = maxLogFileSize,
                maxLogFileBackup = maxLogFileBackup,
                logFileDir = logFileDir,
                logFileBaseName = logFileBaseName,
                logFileExt = logFileExt,
                logFileBackupSeparator = logFileBackupSeparator)
        // Deletes the backup files that remain if the process died between saving and applying the rotation
        savedRotation?.let { logStrategy.setRotation(it) }
        installCrashHandlerForLoggerProcess(context)
        Log.i(LOG_TAG,  "Initialize file log provider("
                    + "processName = ${getProviderInfo(context).processName}, "
                    + "initialStatus = $initialStatus, "
                    + "currentStatus = $status, "
                    + "maxLogFileSize = $maxLogFileSize, "
                    + "maxLogFileBackup = $maxLogFileBackup, "
                    + "logFileBaseName = $logFileBaseName, "
                    + "logFileExt = $logFileExt, "
                    + "logFileBackupSeparator = $logFileBackupSeparator, "
                    + "logFormatter = $logFormatter"
                    + ")"
        )
        return true
    }

    private var isInstalledCrashHandler = false

    private fun installCrashHandlerForLoggerProcess(context: Context) {
        if (!isInstalledCrashHandler) {
            Thread.setDefaultUncaughtExceptionHandler(object : CrashHandler(context, Thread.getDefaultUncaughtExceptionHandler()) {
                override fun log(record: LogRecord) {
                    sendExecutor.shutdownAndAwait()
                    flushLogs(context)
                    writeExecutor.shutdownAndAwait()
                    if (status >= Status.CRASH_ONLY) {
                        logStrategy.printLog(record)
                    }
                }
            })
            isInstalledCrashHandler = true
        }
    }

    private fun ContentValues.toLogRecord(): LogRecord = LogRecord(
            priority = getAsInteger(Column.PRIORITY),
            tag = getAsString(Column.TAG),
            message = getAsString(Column.MESSAGE),
            pid = getAsInteger(Column.PID),
            tid = getAsInteger(Column.TID),
            date = Date(getAsLong(Column.DATE))
    )

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (values == null) {
            return null
        }
        writeExecutor.execute {
            logStrategy.printLog(values.toLogRecord())
        }
        return null
    }

    override fun bulkInsert(uri: Uri, values: Array<out ContentValues>): Int {
        val records = values.map { it.toLogRecord() }
        writeExecutor.execute {
            logStrategy.printLog(records)
        }
        return records.size
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        if (values == null) {
            return 0
        }
        when (matcher.match(uri)) {
            Path.STATUS.code -> {
                writeExecutor.execute {
                    val status = values.getAsString(Column.STATUS)
                    Log.i(LOG_TAG, "Update status to $status")
                    this.status = Status.valueOf(status)
                    sharedPreferences.edit().putString(Column.STATUS, status).apply()
                    val context = currentContext
                    context.contentResolver.notifyChange(Path.STATUS.getContentUri(context), null)
                }
            }
            Path.ROTATION.code -> {
                val maxLogFileSize = values.getAsLong(Column.MAX_LOG_FILE_SIZE)
                val maxLogFileBackup = values.getAsInteger(Column.MAX_LOG_FILE_BACKUP)
                val rotation = if (maxLogFileSize != null && maxLogFileBackup != null) Rotation(maxLogFileSize, maxLogFileBackup) else null
                writeExecutor.execute { updateRotation(rotation) }
            }
        }
        return 1
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        return when (matcher.match(uri)) {
            Path.STATUS.code -> {
                MatrixCursor(arrayOf(Column.STATUS), 1).also { cursor ->
                    cursor.addRow(arrayOf(status.name))
                }
            }
            Path.FILES.code -> {
                val files = logStrategy.logFileList
                MatrixCursor(arrayOf(Column.FILE), files.size).also { cursor ->
                    files.forEach {
                        cursor.addRow(arrayOf(it.absolutePath))
                    }
                }
            }
            else -> null
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("unsupported")

    private val matcher: UriMatcher by lazy { UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(Path.STATUS)
        addURI(Path.FILES)
        addURI(Path.ROTATION)
    }}

    private fun UriMatcher.addURI(paths: Path) = addURI(getAuthority(currentContext), paths.path, paths.code)

    private enum class Path(val path: String, val code: Int) {
        STATUS("status", 1),
        FILES("files", 2),
        ROTATION("rotation", 3);
        fun getContentUri(context: Context) = getContentUri(context, path)
    }

    private object Column {
        const val PRIORITY: String = "priority"
        const val TAG: String = "tag"
        const val DATE: String = "date"
        const val PID: String = "pid"
        const val TID: String = "tid"
        const val MESSAGE: String = "message"
        const val STATUS: String = "status"
        const val FILE: String = "file"
        const val MAX_LOG_FILE_SIZE: String = "maxLogFileSize"
        const val MAX_LOG_FILE_BACKUP: String = "maxLogFileBackup"
    }

    private object MetaData {
        const val INITIAL_STATUS: String = "initialStatus"
        const val MAX_LOG_FILE_SIZE_IN_MB: String = "maxLogFileSizeInMb"
        const val MAX_LOG_FILE_BACKUP: String = "maxLogFileBackup"
        const val LOG_FILE_DIR: String = "logFileDir"
        const val LOG_FILE_BASE_NAME: String = "logFileBaseName"
        const val LOG_FILE_EXT: String = "logFileExt"
        const val LOG_FILE_BACKUP_SEPARATOR: String = "logFileBackupSeparator"
        const val LOG_FORMATTER: String = "logFormatter"
    }

    @Suppress("unused")
    companion object {
        private const val LOG_TAG: String = "FileLogProvider"

        private const val TIMEOUT_CRASH_PROCESSING_IN_SEC: Long = 3
        private const val MAX_LOG_ITEM_SIZE_FOR_TRANSACTION: Int = 1000
        private const val MAX_LOG_MESSAGE_LENGTH: Int = 20000
        private const val PREFIX_EXTERNAL_FILES: String = "{external-path}"
        private const val PREFIX_NO_BACKUP_FILES: String = "{no-backup-path}"
        // Separate executors, because the provider can run in the same process as the sender
        private val sendExecutor: ExecutorService = newSingleThreadExecutor()
        private val writeExecutor: ExecutorService = newSingleThreadExecutor()
        private var contentProviderClient: ContentProviderClient? = null
        private var contentUri: Uri = Uri.EMPTY
        private var contentValues: List<ContentValues> = emptyList()

        // Discards tasks after shutdown, so that logging during crash processing does not throw RejectedExecutionException
        private fun newSingleThreadExecutor(): ExecutorService =
                ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), ThreadPoolExecutor.DiscardPolicy())

        private fun ExecutorService.shutdownAndAwait() {
            shutdown()
            awaitTermination(TIMEOUT_CRASH_PROCESSING_IN_SEC, TimeUnit.SECONDS)
        }

        private fun getAuthority(context: Context): String = "${context.packageName}.provider.file_log"
        private fun getContentUri(context: Context): Uri = Uri.parse("content://${getAuthority(context)}")
        private fun getContentUri(context: Context, path: String): Uri = getContentUri(context).buildUpon().appendPath(path).build()

        private fun getProviderInfo(context: Context): ProviderInfo =
                context.packageManager.getProviderInfo(ComponentName(context, FileLogProvider::class.java), PackageManager.GET_META_DATA)

        private var isInitialized: Boolean = false

        @JvmStatic
        fun initialize(context: Context) {
            if (!isInitialized) {
                isInitialized = true
                context.contentResolver.registerContentObserver(Path.STATUS.getContentUri(context), false, object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        status = loadStatus(context)
                    }
                })
                if (!isLoggerProcess(context)) {
                    Thread.setDefaultUncaughtExceptionHandler(object : CrashHandler(context, Thread.getDefaultUncaughtExceptionHandler()) {
                        override fun log(record: LogRecord) {
                            if (getStatus(context) >= Status.CRASH_ONLY) {
                                sendExecutor.shutdownAndAwait()
                                val crashLog = newContentValues(record.priority, record.tag, record.message, record.pid, record.tid, record.date)
                                addLogs(listOf(crashLog))
                                flushLogs(context)
                            }
                        }
                    })
                }
            }
        }

        @JvmStatic
        fun isLoggerProcess(context: Context): Boolean = context.currentProcessName == getProviderInfo(context).processName

        @JvmStatic
        @JvmOverloads
        fun postLog(context: Context, priority: Int, tag: String, message: String, pid: Int = Process.myPid(), tid: Int = Process.myTid(), date: Date = Date()) {
            if (!isInitialized || getStatus(context) != Status.ENABLE) {
                return
            }
            addLogs(message.chunked(MAX_LOG_MESSAGE_LENGTH).map {
                newContentValues(priority, tag, it, pid, tid, date)
            })
            sendExecutor.execute {
                flushLogs(context)
            }
        }

        private fun addLogs(logs: List<ContentValues>): Unit = synchronized(this) {
            contentValues = contentValues + logs
        }

        private fun pollLogs(): List<ContentValues> = synchronized(this) {
            val logs = this.contentValues
            this.contentValues = emptyList()
            return logs
        }

        private fun newContentValues(priority: Int, tag: String, message: String, pid: Int, tid: Int, date: Date) = ContentValues().also {
            it.put(Column.PRIORITY, priority)
            it.put(Column.TAG, tag)
            it.put(Column.PID, pid)
            it.put(Column.TID, tid)
            it.put(Column.DATE, date.time)
            it.put(Column.MESSAGE, message)
        }

        private fun initContentProviderClientIfNeeded(context: Context) {
            if (contentProviderClient == null) {
                if (contentUri == Uri.EMPTY) {
                    contentUri = getContentUri(context)
                }
                contentProviderClient = context.contentResolver.acquireUnstableContentProviderClient(contentUri)
            }
        }

        private fun closeContentProviderClient() {
            if (Build.VERSION.SDK_INT >= 24) {
                contentProviderClient?.close()
            } else {
                @Suppress("DEPRECATION")
                contentProviderClient?.release()
            }
            contentProviderClient = null
        }

        private fun flushLogs(context: Context) {
            val logs = pollLogs()
            if (logs.isEmpty()) {
                return
            }
            logs.chunked(MAX_LOG_ITEM_SIZE_FOR_TRANSACTION).forEach {
                sendLog(context, it)
            }
        }

        private fun sendLog(context: Context, logs: List<ContentValues>, retry: Boolean = false) {
            initContentProviderClientIfNeeded(context)
            try {
                contentProviderClient?.bulkInsert(contentUri, logs.toTypedArray())
            } catch (e: TransactionTooLargeException) {
                Log.w(LOG_TAG, "TransactionTooLargeException ${logs.size}")
                if (logs.size <= 1) {
                    Log.e(LOG_TAG, "Could not write log because transaction too large")
                    return
                }
                logs.chunked(logs.size / 2).forEach {
                    sendLog(context, it, false)
                }
            } catch (e: DeadObjectException) {
                closeContentProviderClient()
                if (!retry) {
                    sendLog(context, logs, true)
                } else {
                    Log.e(LOG_TAG, "Could not write log because dead content provider")
                }
            }
        }

        @JvmStatic
        fun loadFiles(context: Context): List<File> {
            return context.contentResolver.query(Path.FILES.getContentUri(context), null, null, null, null)?.use { cursor ->
                generateSequence { cursor.takeIf { it.moveToNext() } }
                        .map { File(it.getString(cursor.getColumnIndex(Column.FILE))) }
                        .toList()
            } ?: emptyList()
        }

        private var status: Status? = null

        @JvmStatic
        fun getStatus(context: Context): Status {
            if (status == null) {
                status = loadStatus(context)
            }
            return status ?: Status.DISABLE
        }

        @JvmStatic
        fun setStatus(context: Context, status: Status) {
            FileLogProvider.status = status
            saveStatus(context, status)
        }

        @JvmStatic
        fun enable(context: Context) {
            setStatus(context, Status.ENABLE)
        }

        @JvmStatic
        fun crashOnly(context: Context) {
            setStatus(context, Status.CRASH_ONLY)
        }

        @JvmStatic
        fun disable(context: Context) {
            setStatus(context, Status.DISABLE)
        }

        @JvmStatic
        fun isEnabled(context: Context): Boolean = getStatus(context) == Status.ENABLE

        @JvmStatic
        fun isCrashOnly(context: Context): Boolean = getStatus(context) == Status.CRASH_ONLY

        @JvmStatic
        fun isDisabled(context: Context): Boolean = getStatus(context) == Status.DISABLE

        /**
         * Changes the log rotation at runtime.
         *
         * The values are saved and take precedence over the meta-data in the manifest until [resetRotation] is called.
         * The change is applied asynchronously in the logger process. Backup files that exceed [maxLogFileBackup] are
         * deleted at that time. If the current log file is larger than [maxLogFileSize], it is rotated at the next write.
         *
         * @param maxLogFileSize the size in bytes above which the current log file is rotated. Must be greater than 0.
         * @param maxLogFileBackup the number of backup files, **excluding** the current log file. The total number of files
         * is `maxLogFileBackup + 1`. 0 keeps the current log file without any backup file. Must not be negative.
         * @throws IllegalArgumentException if a value is out of range. Nothing is changed in this case.
         */
        @JvmStatic
        fun setRotation(context: Context, maxLogFileSize: Long, maxLogFileBackup: Int) {
            require(maxLogFileSize > 0) { "maxLogFileSize must be greater than 0: $maxLogFileSize" }
            require(maxLogFileBackup >= 0) { "maxLogFileBackup must not be negative: $maxLogFileBackup" }
            val values = ContentValues()
            values.put(Column.MAX_LOG_FILE_SIZE, maxLogFileSize)
            values.put(Column.MAX_LOG_FILE_BACKUP, maxLogFileBackup)
            context.contentResolver.update(Path.ROTATION.getContentUri(context), values, null, null)
        }

        /**
         * Discards the values saved by [setRotation] and restores the rotation defined by the meta-data in the manifest,
         * or the default values if the meta-data is not defined. The change is applied in the same way as [setRotation].
         */
        @JvmStatic
        fun resetRotation(context: Context) {
            context.contentResolver.update(Path.ROTATION.getContentUri(context), ContentValues(), null, null)
        }

        private fun loadStatus(context: Context): Status {
            return context.contentResolver.query(Path.STATUS.getContentUri(context), null, null, null, null)?.use { cursor ->
                cursor.moveToFirst()
                Status.valueOf(cursor.getString(cursor.getColumnIndex(Column.STATUS)))
            } ?: Status.DISABLE
        }

        private fun saveStatus(context: Context, status: Status) {
            val values = ContentValues()
            values.put(Column.STATUS, status.name)
            context.contentResolver.update(Path.STATUS.getContentUri(context), values, null, null)
        }
    }
}
