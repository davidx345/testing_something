package com.ambient.android.platform

import android.os.Handler
import android.os.Looper
import com.ambient.android.shell.AdbShellTransport
import com.ambient.android.shell.ShellResult
import io.flutter.plugin.common.MethodChannel
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class DartAdbTransport(private val channel: MethodChannel) : AdbShellTransport {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var connected = false
    override fun isConnected(): Boolean = connected
    override fun execute(command: String): ShellResult {
        if (!connected) throw IOException("Flutter ADB shell is disconnected")
        check(Looper.myLooper() != Looper.getMainLooper()) { "Shell execution cannot block the UI thread" }
        val future = CompletableFuture<ShellResult>()
        main.post {
            channel.invokeMethod("exec", mapOf("command" to command), object : MethodChannel.Result {
                override fun success(result: Any?) {
                    val map = result as? Map<*, *>
                    val code = map?.get("exitCode") as? Number
                    val output = map?.get("output") as? String
                    if (code == null || output == null) future.completeExceptionally(IOException("Malformed Dart shell result"))
                    else future.complete(ShellResult(code.toInt(), output))
                }
                override fun error(code: String, message: String?, details: Any?) { future.completeExceptionally(IOException("$code: $message")) }
                override fun notImplemented() { future.completeExceptionally(IOException("Dart shell handler unavailable")) }
            })
        }
        return try { future.get(30, TimeUnit.SECONDS) } catch (exception: Exception) {
            if (exception is InterruptedException) Thread.currentThread().interrupt()
            close()
            throw IOException("Flutter ADB execution failed: ${exception.cause?.message ?: exception.message}", exception)
        }
    }
    override fun close() { connected = false; main.post { channel.invokeMethod("disconnect", null) } }
}
