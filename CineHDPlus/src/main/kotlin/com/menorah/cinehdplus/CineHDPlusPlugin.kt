package com.menorah.cinehdplus

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CineHDPlusPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(CineHDPlusProvider())
        registerExtractorAPI(CineHDVoeExtractor())
        registerExtractorAPI(CineHDVoeCaseySeeExtractor())
        registerExtractorAPI(CineHDMixDropExtractor())
        registerExtractorAPI(CineHDMixDropClickExtractor())
        registerExtractorAPI(CineHDMixDropToExtractor())
        registerExtractorAPI(CineHDStreamTapeExtractor())
        registerExtractorAPI(CineHDStreamTapeComExtractor())
    }
}
