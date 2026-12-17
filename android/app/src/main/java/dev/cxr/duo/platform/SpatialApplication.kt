package dev.cxr.duo.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import dev.cxr.duo.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}


