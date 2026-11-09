package com.example.app.processing

import android.util.Log
import org.opencv.android.OpenCVLoader

object OpenCvRuntime {
    var isReady: Boolean = false
        private set

    @Suppress("DEPRECATION")
    fun initialize(): Boolean {
        if (isReady) return true
        isReady = try {
            OpenCVLoader.initDebug()
        } catch (error: LinkageError) {
            Log.e("OpenCV", "Native library loading failed", error)
            false
        } catch (error: RuntimeException) {
            Log.e("OpenCV", "Initialization failed", error)
            false
        }
        if (isReady) Log.i("OpenCV", "Initialized successfully")
        else Log.e("OpenCV", "Initialization failed; processing is disabled")
        return isReady
    }
}
