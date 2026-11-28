package com.menorah.hdfull

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HDFullPlugin : Plugin() {
    override fun load(context: Context) {
        val sessionStore = AndroidHDFullSessionStore(context)
        val provider = HDFullProvider(context, sessionStore)

        openSettings = { ctx ->
            HDFullSettingsDialog.show(ctx, sessionStore) {
                provider.clearCaches()
            }
        }

        registerMainAPI(provider)
        registerExtractorAPI(HDFullPowVideoExtractor())
        registerExtractorAPI(HDFullPowVideoOrgExtractor())
        registerExtractorAPI(HDFullStreamplayExtractor())
        registerExtractorAPI(HDFullVidmolyExtractor())
        registerExtractorAPI(HDFullVidmolyMeExtractor())
        registerExtractorAPI(HDFullVidmolyToExtractor())
        registerExtractorAPI(HDFullMixDropExtractor())
        registerExtractorAPI(HDFullMixDropCoExtractor())
        registerExtractorAPI(HDFullMixDropAgExtractor())
        registerExtractorAPI(HDFullStreamTapeExtractor())
        registerExtractorAPI(HDFullStreamTapeToExtractor())
    }
}
