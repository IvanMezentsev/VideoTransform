package com.example.app

import android.app.Application
import com.example.app.processing.OpenCvRuntime

class VideoTransformApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        OpenCvRuntime.initialize()
    }
}
