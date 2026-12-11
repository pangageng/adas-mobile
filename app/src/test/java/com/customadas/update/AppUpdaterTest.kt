package com.customadas.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdaterTest {
    private fun rel(tag: String, apk: String?, draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"assets":[${if (apk == null) "" else """{"name":"$apk","size":123,"browser_download_url":"https://x/$apk"}"""}]}"""

    @Test
    fun picksHighestPhoneBuildWithApk() {
        val json = "[" + listOf(rel("phone-7", "a7.apk"), rel("phone-12", "a12.apk"), rel("phone-13", null),
            rel("phone-20", "a20.apk", draft = true), rel("v1.10.0", "lajur.apk")).joinToString(",") + "]"
        val r = AppUpdater.newest(json)!!
        assertEquals(12, r.build)
        assertEquals("https://x/a12.apk", r.apkUrl)
    }

    @Test
    fun noReleases_null() = assertNull(AppUpdater.newest("[]"))
}
