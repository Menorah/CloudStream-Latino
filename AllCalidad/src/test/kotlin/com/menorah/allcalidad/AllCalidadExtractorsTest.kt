package com.menorah.allcalidad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllCalidadExtractorsTest {

    /**
     * Vector clásico del empaquetado Dean Edwards: la carga útil usa las claves `0..3`
     * que el diccionario reemplaza por `alert`, `hello`, `from` y `packer`.
     */
    private val classicPacked = """
        eval(function(p,a,c,k,e,d){e=function(c){return(c<a?'':e(parseInt(c/a)))+((c=c%a)>35?String.fromCharCode(c+29):c.toString(36))};if(!''.replace(/^/,String)){while(c--){d[e(c)]=k[c]||e(c)}k=[function(e){return d[e]}];e=function(){return'\\w+'};c=1};while(c--){if(k[c]){p=p.replace(new RegExp('\\b'+e(c)+'\\b','g'),k[c])}}return p}('0("1 2 3");',10,4,'alert|hello|from|packer'.split('|')))
    """.trimIndent()

    @Test
    fun unpacksDeanEdwardsPayload() {
        val unpacked = AllCalidadPacker.unpackAll(classicPacked)
        assertEquals(1, unpacked.size)
        assertEquals("""alert("hello from packer");""", unpacked.first().trim())
        assertTrue(AllCalidadPacker.unpackAll("<html>sin empaquetar</html>").isEmpty())
    }

    @Test
    fun parsesVimeosSourcesAndSubtitles() {
        val html = """
            <html><body><script>
            var jw = new Player();
            jw.setup({sources:[{file:"https://p5.vimeos.zip/hls/oal7xdj7st0c/master.m3u8?e=1796&srv=p5&t=1"}],
              tracks:[{file:"https://p5.vimeos.zip/subs/es.vtt",label:"Spanish",kind:"captions"},
                      {file:"https://p5.vimeos.zip/subs/en.vtt",label:"English",kind:"captions"},
                      {file:"https://vimeos.net/empty.srt",label:"Upload captions",kind:"captions"}]});
            </script></body></html>
        """.trimIndent()
        val parsed = AllCalidadVimeosParser.parse(html, "https://vimeos.net/embed-oal7xdj7st0c.html")
        assertEquals(1, parsed.streams.size)
        assertEquals(
            "https://p5.vimeos.zip/hls/oal7xdj7st0c/master.m3u8?e=1796&srv=p5&t=1",
            parsed.streams.first(),
        )
        assertEquals(listOf("Spanish", "English"), parsed.subtitles.map { it.first })
        assertFalse(parsed.subtitles.any { it.second.contains("empty.srt") })
    }

    @Test
    fun parsesVimeosRelativePlaylists() {
        val html = """<script>player.src("/hls/abc/master.m3u8");</script>"""
        val parsed = AllCalidadVimeosParser.parse(html, "https://vimeos.net/embed-abc.html")
        assertEquals(listOf("https://vimeos.net/hls/abc/master.m3u8"), parsed.streams)
    }

    @Test
    fun stripsBrokenCfTokensAndBuildsMirrors() {
        assertEquals(
            "https://vimeos.net/embed-oal7xdj7st0c.html",
            AllCalidadVimeosParser.stripCfParam("https://vimeos.net/embed-oal7xdj7st0c.html?cf=eyJhbGciOi.payload.sig"),
        )
        assertEquals(
            "https://vimeos.net/embed-oal7xdj7st0c.html?x=1",
            AllCalidadVimeosParser.stripCfParam("https://vimeos.net/embed-oal7xdj7st0c.html?cf=token&x=1"),
        )
        assertEquals("https://vimeos.net/embed-abc.html", AllCalidadVimeosParser.stripCfParam("https://vimeos.net/embed-abc.html"))

        val mirrors = AllCalidadVimeosParser.buildMirrorCandidates(
            "https://p8.vimeos.zip/hls/abc/master.m3u8?srv=p9&t=1",
        )
        assertTrue(mirrors.contains("https://p9.vimeos.zip/hls/abc/master.m3u8?srv=p9&t=1"))
        assertTrue(mirrors.first().startsWith("https://p8.vimeos.zip/"))
    }

    @Test
    fun derivesQualityFromServerLabels() {
        assertEquals(1080, qualityValueFor("Dual 1080p"))
        assertEquals(720, qualityValueFor("HD 720p"))
        assertEquals(2160, qualityValueFor("4K"))
        assertEquals(240, qualityValueFor("CAM"))
        assertEquals(1080, qualityValueFor(null))
    }

    @Test
    fun unwrapsVideoappIframes() {
        val html = """
            <div id="app"></div>
            <iframe id="frame" src="https://vimeos.net/embed-oal7xdj7st0c.html?cf=eyJhbGciOiJIUzI1NiJ9.cGF5.bG9hZA"></iframe>
        """.trimIndent()
        val target = AllCalidadVideoappParser.findTarget(html)
        assertEquals("https://vimeos.net/embed-oal7xdj7st0c.html?cf=eyJhbGciOiJIUzI1NiJ9.cGF5.bG9hZA", target)
        assertEquals(
            "https://vimeos.net/embed-oal7xdj7st0c.html",
            AllCalidadVimeosParser.stripCfParam(target!!),
        )

        assertNull(AllCalidadVideoappParser.findTarget("<html><body>Contenido no disponible.</body></html>"))
    }
}
