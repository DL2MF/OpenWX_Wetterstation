package de.phoenixsdr.platform

/**
 * Logging for shared code, same calls as android.util.Log. The platform sets
 * [sink] (Android: android.util.Log; Windows: the log file + console).
 */
object Log {
    const val DEBUG = 3
    const val INFO = 4
    const val WARN = 5
    const val ERROR = 6

    @Volatile
    var sink: (level: Int, tag: String, msg: String, t: Throwable?) -> Unit = { level, tag, msg, t ->
        System.err.println("${"?VDIWE".getOrElse(level - 1) { '?' }}/$tag: $msg")
        t?.printStackTrace()
    }

    fun d(tag: String, msg: String): Int { sink(DEBUG, tag, msg, null); return 0 }
    fun i(tag: String, msg: String): Int { sink(INFO, tag, msg, null); return 0 }
    fun w(tag: String, msg: String): Int { sink(WARN, tag, msg, null); return 0 }
    fun w(tag: String, msg: String, t: Throwable?): Int { sink(WARN, tag, msg, t); return 0 }
    fun e(tag: String, msg: String): Int { sink(ERROR, tag, msg, null); return 0 }
    fun e(tag: String, msg: String, t: Throwable?): Int { sink(ERROR, tag, msg, t); return 0 }
}
