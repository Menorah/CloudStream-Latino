package com.menorah.allcalidad

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AllCalidadPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AllCalidadProvider())
        registerExtractorAPI(AllCalidadVimeosExtractor())
        registerExtractorAPI(AllCalidadVideoappExtractor())
        registerExtractorAPI(AllCalidadGenericExtractor())
    }
}
