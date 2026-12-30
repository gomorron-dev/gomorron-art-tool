package dev.gomorron.arttool

import android.app.Application
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraXConfig
import kotlin.system.exitProcess

class ArtToolApp : Application(), CameraXConfig.Provider {
    /** Only the rear camera matters here, so a faulty front camera must not stop the app from tracing. */
    override fun getCameraXConfig(): CameraXConfig = CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
        .setAvailableCamerasLimiter(CameraSelector.DEFAULT_BACK_CAMERA)
        .setMinimumLoggingLevel(Log.WARN)
        .build()

    override fun onCreate() {
        super.onCreate()
        // The recovery screen lives in its own process and must not try to recover itself.
        if (getProcessName() != packageName) return
        Thread.setDefaultUncaughtExceptionHandler { _, error ->
            Log.e("ArtTool", "Unexpected error", error)
            try {
                startActivity(
                    Intent(this, RecoveryActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra(RecoveryActivity.DETAILS, error.stackTraceToString().take(6000)),
                )
            } catch (e: Throwable) {
                Log.e("ArtTool", "Could not open the recovery screen", e)
            }
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }
}
