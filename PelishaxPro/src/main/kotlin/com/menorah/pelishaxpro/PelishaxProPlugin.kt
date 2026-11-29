package com.menorah.pelishaxpro

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PelishaxProPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PelishaxProProvider())
        registerExtractorAPI(PelishaxStreamWishExtractor())
        registerExtractorAPI(PelishaxVsembedExtractor())
        registerExtractorAPI(PelishaxFlaswishExtractor())
        registerExtractorAPI(PelishaxHlswishExtractor())
        registerExtractorAPI(PelishaxStreamWishSiteExtractor())
        registerExtractorAPI(PelishaxPlayerWishExtractor())
        registerExtractorAPI(PelishaxHglinkExtractor())
        registerExtractorAPI(PelishaxMedixiruExtractor())
        registerExtractorAPI(PelishaxVidHideExtractor())
        registerExtractorAPI(PelishaxCallistaniseExtractor())
        registerExtractorAPI(PelishaxVidHideProExtractor())
        registerExtractorAPI(PelishaxVidHidePreExtractor())
        registerExtractorAPI(PelishaxPeytonepreExtractor())
        registerExtractorAPI(PelishaxSmoothpreExtractor())
        registerExtractorAPI(PelishaxRyderjetExtractor())
        registerExtractorAPI(PelishaxByseExtractor())
        registerExtractorAPI(PelishaxByseSxExtractor())
        registerExtractorAPI(PelishaxFilemoonExtractor())
        registerExtractorAPI(PelishaxFilemoonToExtractor())
        registerExtractorAPI(PelishaxVidmolyExtractor())
        registerExtractorAPI(PelishaxVidmolyToExtractor())
        registerExtractorAPI(PelishaxVidmolyMeExtractor())
        registerExtractorAPI(PelishaxVidmolyNetExtractor())
        registerExtractorAPI(PelishaxVidaraExtractor())
        registerExtractorAPI(PelishaxVidaraSoExtractor())
        registerExtractorAPI(PelishaxVidaraCcExtractor())
        registerExtractorAPI(PelishaxSufgbvaExtractor())
        registerExtractorAPI(PelishaxOkRuExtractor())
        registerExtractorAPI(PelishaxMediafireExtractor())
    }
}
