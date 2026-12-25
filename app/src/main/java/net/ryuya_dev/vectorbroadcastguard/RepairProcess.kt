package net.ryuya_dev.vectorbroadcastguard

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val REPAIR_TIMEOUT_MS = 8_000L
private const val MAX_OUTPUT_CHARS = 256 * 1024

internal data class ProcessRunResult(
    val exitCode: Int?,
    val output: String,
    val ioError: IOException? = null,
    val truncated: Boolean = false,
) {
    val timedOut: Boolean get() = exitCode == null
}

/** 標準エラーを標準出力に統合したプロセスへスクリプトを渡し、終了と出力を回収する。 */
internal fun runProcessWithInput(
    process: Process,
    stdinBytes: ByteArray,
    timeoutMs: Long = REPAIR_TIMEOUT_MS,
): ProcessRunResult {
    fun cleanup(action: () -> Unit) {
        runCatching(action).onFailure { logWarning("REPAIR_PROCESS_CLEANUP_FAILED", it) }
    }

    try {
        // 読み取りが終了しない場合も、それまでに受信した完了行を安全に取り出す。
        val output = StringBuffer()
        var truncated = false
        var readError: IOException? = null
        val readerThread = thread(name = "VectorRepairOutput", isDaemon = true) {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(8192)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        // 保存上限を超えても、子プロセスの書き込みを止めないよう最後まで読む。
                        val keep = minOf(count, MAX_OUTPUT_CHARS - output.length)
                        if (keep > 0) output.append(buffer, 0, keep)
                        if (keep < count) truncated = true
                    }
                }
            } catch (error: IOException) {
                readError = error
            }
        }

        var writeError: IOException? = null
        try {
            process.outputStream.use {
                it.write(stdinBytes)
                it.flush()
            }
        } catch (error: IOException) {
            // 子プロセスが先に入力を閉じた場合も、終了コードと診断出力を回収する。
            writeError = error
        }

        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(500, TimeUnit.MILLISECONDS)
            cleanup { process.inputStream.close() }
            readerThread.interrupt()
            readerThread.join(500)
            return ProcessRunResult(null, output.toString(), truncated = true)
        }

        readerThread.join(2_000)
        if (readerThread.isAlive) {
            readerThread.interrupt()
            return ProcessRunResult(process.exitValue(), output.toString(), IOException("Repair output did not reach EOF"), true)
        }
        // 読み取りスレッドの終了後にだけ、そのスレッドが書き込んだ値を参照する。
        return ProcessRunResult(process.exitValue(), output.toString(), writeError ?: readError, truncated)
    } finally {
        cleanup { process.outputStream.close() }
        cleanup { process.inputStream.close() }
        cleanup { process.errorStream.close() }
        cleanup { if (process.isAlive) process.destroyForcibly() }
    }
}
