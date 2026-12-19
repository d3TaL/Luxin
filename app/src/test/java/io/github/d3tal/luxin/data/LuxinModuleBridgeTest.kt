package io.github.d3tal.luxin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuxinModuleBridgeTest {

    @Test
    fun `module supports direct import when protocol v1 or Luxin action is declared`() {
        val v1 = LuxinModuleInfo(
            packageName = "com.appsample.export",
            activityName = "com.appsample.export.MainActivity",
            action = AppsampleModuleContract.ACTION_IMPORT_APPSAMPLE,
            versionName = "1.1.0-luxin",
            versionCode = 2L,
            protocolVersion = 1
        )
        assertTrue(v1.supportsDirectImport)

        val legacyWithoutMeta = LuxinModuleInfo(
            packageName = "com.appsample.export",
            activityName = "com.appsample.export.MainActivity",
            action = AppsampleModuleContract.LEGACY_ACTION_EXPORT,
            versionName = "1.0.0",
            versionCode = 1L,
            protocolVersion = 0
        )
        assertFalse(legacyWithoutMeta.supportsDirectImport)
    }

    @Test
    fun `contract action and extras match Luxin-appsample-module protocol v1`() {
        assertEquals("io.github.d3tal.luxin.module.ACTION_IMPORT_APPSAMPLE", AppsampleModuleContract.ACTION_IMPORT_APPSAMPLE)
        assertEquals("luxin.extra.DARK_THEME", AppsampleModuleContract.EXTRA_DARK_THEME)
        assertEquals("luxin.extra.IMPORT_MODE", AppsampleModuleContract.EXTRA_IMPORT_MODE)
        assertEquals("luxin.extra.PROTOCOL_VERSION", AppsampleModuleContract.EXTRA_PROTOCOL_VERSION)
        assertEquals(1, AppsampleModuleContract.PROTOCOL_VERSION)
        assertNull(LuxinModuleBridge.extractResultUri(null))
    }

    @Test
    fun `wish module contract matches luxin-wish-exporter protocol v1`() {
        assertEquals("io.github.d3tal.luxin.module.ACTION_FETCH_WISH_URL", WishModuleContract.ACTION_FETCH_WISH_URL)
        assertEquals("luxin.extra.WISH_URL", WishModuleContract.EXTRA_WISH_URL)
        assertEquals("luxin.extra.API_ENDPOINT", WishModuleContract.EXTRA_API_ENDPOINT)
        assertEquals("luxin.extra.DARK_THEME", WishModuleContract.EXTRA_DARK_THEME)
        assertEquals(1, WishModuleContract.PROTOCOL_VERSION)
        assertNull(LuxinModuleBridge.extractWishResult(null))

        val wishMod = LuxinModuleInfo(
            packageName = "io.github.d3tal.luxin.module.wish",
            activityName = "io.github.d3tal.luxin.wish.MainActivity",
            action = WishModuleContract.ACTION_FETCH_WISH_URL,
            versionName = "0.1.0-luxin",
            versionCode = 1L,
            protocolVersion = 1
        )
        assertTrue(wishMod.supportsDirectImport)
    }
}
