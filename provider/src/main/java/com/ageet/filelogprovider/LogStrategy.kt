package com.ageet.filelogprovider

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import java.io.*

@SuppressLint("LogNotTimber")
abstract class LogStrategy(val formatter: LogFormatter) {

    abstract val logFileList: List<File>

    open fun printLog(record: LogRecord) {
        printLog(formatter.header(), formatter.format(record))
    }
    open fun printLog(records: List<LogRecord>) {
        printLog(formatter.header(), formatter.format(records))
    }
    abstract fun printLog(header: String, formattedLog: String)

    class RollingFile internal constructor(formatter: LogFormatter,
                                           maxLogFileSize: Long,
                                           maxLogFileBackup: Int,
                                           internal val logFileDir: File,
                                           internal val logFileBaseName: String,
                                           internal val logFileExt: String,
                                           internal val logFileBackupSeparator: String) : LogStrategy(formatter) {

        constructor(context: Context,
                    formatter: LogFormatter,
                    maxLogFileSize: Long = DEFAULT_MAX_LOG_FILE_SIZE,
                    maxLogFileBackup: Int = DEFAULT_MAX_LOG_FILE_BACKUP,
                    logFileDir: File = getDefaultLogDir(context),
                    logFileBaseName: String = DEFAULT_LOG_FILE_BASE_NAME,
                    logFileExt: String = DEFAULT_LOG_FILE_EXT)
                : this(formatter, maxLogFileSize, maxLogFileBackup, logFileDir, logFileBaseName, logFileExt, DEFAULT_LOG_FILE_BACKUP_SEPARATOR)

        init {
            require(logFileBackupSeparator.isNotEmpty() && logFileBackupSeparator.none { it.isDigit() || it == '/' }) {
                "logFileBackupSeparator must not be empty and must not contain digits or '/': \"$logFileBackupSeparator\""
            }
        }

        internal var maxLogFileSize: Long = maxLogFileSize
            private set
        internal var maxLogFileBackup: Int = maxLogFileBackup
            private set

        private val logFile: File by lazy { getIndexedLogFile(0) }
        private val logFileNameRegex = "${Regex.escape(logFileBaseName)}(?:${Regex.escape(logFileBackupSeparator)}(\\d+))?\\.${Regex.escape(logFileExt)}".toRegex()
        private val logFileNameList: List<String> get() = logFileDir.list { _, fileName ->
            fileName.matches(logFileNameRegex)
        }?.toList().orEmpty()
        override val logFileList: List<File> get() = logFileNameList.map { File(logFileDir, it) }

        internal fun setRotation(rotation: Rotation) {
            maxLogFileSize = rotation.maxLogFileSize
            maxLogFileBackup = rotation.maxLogFileBackup
            deleteUnnecessaryFiles()
        }

        override fun printLog(header: String, formattedLog: String) {
            rotateIfNeeded()
            if (!printLogWithResult(logFile, header, formattedLog)) {
                retryPrintLog(logFile, header, formattedLog)
            }
        }

        private fun printLogWithResult(file: File, header: String, formattedLog: String): Boolean = try {
            logFileDir.mkdirs()
            PrintWriter(BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), CHARSET))).use { printWriter ->
                if (file.length() == 0L) {
                    printWriter.println(header)
                }
                printWriter.println(formattedLog)
                !printWriter.checkError()
            }
        } catch (e: IOException) {
            Log.w(LOG_TAG, "printLogWithResult() ${Log.getStackTraceString(e)}")
            false
        }

        private fun retryPrintLog(file: File, header: String, formattedLog: String) {
            (maxLogFileBackup downTo 0).forEach { i ->
                val fileToDelete = getIndexedLogFile(i)
                if (fileToDelete.deleteIfExists()) {
                    Log.d(LOG_TAG, "retryPrintLog() Retry after delete file($fileToDelete)")
                    if (printLogWithResult(file, header, formattedLog)) {
                        Log.d(LOG_TAG, "retryPrintLog() Success")
                        return
                    } else {
                        Log.w(LOG_TAG, "retryPrintLog() Failed")
                    }
                }
            }
        }

        private fun File.deleteIfExists() = if (exists()) {
            delete().also {
                if (!it) Log.w(LOG_TAG, "deleteIfExists() Could not delete file ($this)")
            }
        } else {
            false
        }

        private fun rotateIfNeeded() {
            if (logFile.length() > maxLogFileSize) {
                rotate()
            }
        }

        private fun rotate() {
            Log.d(LOG_TAG, "rotate()")
            deleteUnnecessaryFiles()
            if (maxLogFileBackup <= 0) {
                logFile.deleteIfExists()
                return
            }
            for (i in maxLogFileBackup - 1 downTo 0) {
                var targetFile = getIndexedLogFile(i)
                if (targetFile.exists()) {
                    val nextFile = getIndexedLogFile(i + 1)
                    nextFile.deleteIfExists()
                    targetFile.renameTo(nextFile)
                } else {
                    for (j in i + 2..maxLogFileBackup) {
                        targetFile = getIndexedLogFile(j)
                        if (targetFile.exists()) {
                            targetFile.renameTo(getIndexedLogFile(j - 1))
                        } else {
                            break
                        }
                    }
                }
            }
        }

        private fun deleteUnnecessaryFiles() {
            logFileNameList.mapNotNull { logFileNameRegex.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
                    .filter { it > maxLogFileBackup }
                    .map { getIndexedLogFile(it) }
                    .forEach { unnecessaryFile ->
                        Log.d(LOG_TAG, "Remove unnecessaryFile($unnecessaryFile)")
                        unnecessaryFile.deleteIfExists()
                    }
        }

        private fun getIndexedLogFile(index: Int) = if (index > 0) {
            File(logFileDir, "$logFileBaseName$logFileBackupSeparator$index.$logFileExt")
        } else {
            File(logFileDir, "$logFileBaseName.$logFileExt")
        }

        internal data class Rotation(val maxLogFileSize: Long, val maxLogFileBackup: Int)

        companion object {
            private const val LOG_TAG = "RollingFile"
            private const val CHARSET = "UTF-8"
            internal const val DEFAULT_MAX_LOG_FILE_SIZE = 5 * 1024 * 1024.toLong()
            internal const val DEFAULT_MAX_LOG_FILE_BACKUP = 10
            internal const val DEFAULT_LOG_FILE_DIR_NAME = "log"
            internal const val DEFAULT_LOG_FILE_BASE_NAME = "application"
            internal const val DEFAULT_LOG_FILE_EXT = "log"
            internal const val DEFAULT_LOG_FILE_BACKUP_SEPARATOR = "_"

            internal fun getDefaultLogDir(context: Context) = File(context.filesDir, DEFAULT_LOG_FILE_DIR_NAME)
        }
    }
}
