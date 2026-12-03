package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals

class DirectMediaCookiesTest {
    @Test
    fun cookiesOfTheFormatBecomeACookieHeader() {
        val cookies = "ttwid=1%7Cab; Domain=.tiktok.com; Path=/; Secure; Expires=1827000000; " +
                "tt_csrf_token=Xy; Domain=.tiktok.com; Path=/; Secure; " +
                "tt_chain_token=\"tYw==\"; Domain=.tiktok.com; Path=/; Secure; Expires=1811000000"
        assertEquals("ttwid=1%7Cab; tt_csrf_token=Xy; tt_chain_token=tYw==", DirectMediaResolver.cookieHeader(cookies))
        assertEquals("", DirectMediaResolver.cookieHeader(null))
    }

    @Test
    fun theResolvedStreamCarriesTheCookies() {
        val json = """{"title":"t","duration":5,"url":"https://v.example/v.mp4","ext":"mp4","protocol":"https",""" +
                """"vcodec":"h264","acodec":"aac","http_headers":{"User-Agent":"u"},"cookies":"tt_chain_token=abc; Domain=.example; Path=/"}"""
        val headers = DirectMediaResolver.parse(json)!!.streams.single().headers
        assertEquals("tt_chain_token=abc", headers["Cookie"])
        assertEquals("u", headers["User-Agent"])
    }
}
