package com.example.calm.browser

import org.junit.Assert.*
import org.junit.Test

class UrlCleanerTest {

    @Test
    fun testNonHttpUrls() {
        assertEquals("ftp://x", UrlCleaner.clean("ftp://x"))
        assertEquals("javascript:void(0)", UrlCleaner.clean("javascript:void(0)"))
        assertEquals("", UrlCleaner.clean(""))
    }

    @Test
    fun testNoQueryUrl() {
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com"))
        assertEquals("https://example.com/path", UrlCleaner.clean("https://example.com/path"))
    }

    @Test
    fun testExactParamRemoval() {
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?from=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?fbclid=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?ved=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?si=1"))
    }

    @Test
    fun testPrefixParamRemoval() {
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?utm_source=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?spm_id_from=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?share_token=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?tt_from=1"))
        assertEquals("http://example.com", UrlCleaner.clean("http://example.com?ad_click=1"))
    }

    @Test
    fun testKeptParamsPreserved() {
        assertEquals("http://example.com?p=1", UrlCleaner.clean("http://example.com?p=1&from=2"))
        assertEquals("http://example.com?id=1", UrlCleaner.clean("http://example.com?id=1&fbclid=2"))
        assertEquals("http://example.com?vid=1", UrlCleaner.clean("http://example.com?vid=1&ved=2"))
        assertEquals("http://example.com?t=1", UrlCleaner.clean("http://example.com?t=1&si=2"))
        assertEquals("http://example.com?page=1", UrlCleaner.clean("http://example.com?page=1&spm_id_from=2"))
    }

    @Test
    fun testDomainNormalization() {
        assertEquals("https://example.com/a", UrlCleaner.clean("https://m.example.com/a"))
        assertEquals("https://example.com/x", UrlCleaner.clean("https://wap.example.com/x?utm_source=y"))
    }

    @Test
    fun testFragmentPreserved() {
        assertEquals("http://example.com#anchor", UrlCleaner.clean("http://example.com#anchor"))
        assertEquals("http://example.com?a=1#anchor", UrlCleaner.clean("http://example.com?a=1&from=2#anchor"))
    }

    @Test
    fun testMixedRealBilibiliUrl() {
        val input = "https://www.bilibili.com/video/BV17x411w7KC?spm_id_from=888.7806956.0.0&vd_source=123&p=1"
        val expected = "https://www.bilibili.com/video/BV17x411w7KC?p=1"
        assertEquals(expected, UrlCleaner.clean(input))
    }

    @Test
    fun testIsDirty() {
        assertTrue(UrlCleaner.isDirty("http://example.com?from=1"))
        assertFalse(UrlCleaner.isDirty("http://example.com"))
        assertTrue(UrlCleaner.isDirty("http://example.com?utm_source=1&spm_id_from=2"))
        assertFalse(UrlCleaner.isDirty("http://example.com?p=1"))
    }
}
