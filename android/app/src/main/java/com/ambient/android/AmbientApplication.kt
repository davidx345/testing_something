package com.ambient.android

import android.app.Application
import android.os.Looper
import com.ambient.android.platform.AmbientPlugin
import com.ambient.android.shell.ShellBridge
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor

class AmbientApplication : Application() {
    private var flutterEngine: FlutterEngine? = null
    private lateinit var platform: AmbientPlugin

    @Synchronized fun engine(): FlutterEngine {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Flutter engine must initialize on the main thread" }
        return flutterEngine ?: FlutterEngine(this).also {
            platform = AmbientPlugin()
            it.plugins.add(platform)
            flutterEngine = it
            it.dartExecutor.executeDartEntrypoint(DartExecutor.DartEntrypoint.createDefault())
        }
    }
    fun shellBridge(): ShellBridge { engine(); return ShellBridge(this, platform.transport) }
}
