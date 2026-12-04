package com.menorah.pelicinehd

import android.app.Activity
import android.os.Bundle
import android.widget.FrameLayout

/** Actividad vacía de la APK de pruebas para validar el WebView visible del diálogo. */
class PCHDTestActivity : Activity() {
    lateinit var container: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this)
        setContentView(container)
    }
}
