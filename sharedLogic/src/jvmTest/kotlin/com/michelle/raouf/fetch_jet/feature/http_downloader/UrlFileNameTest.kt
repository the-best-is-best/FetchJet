package com.michelle.raouf.fetch_jet.feature.http_downloader

import kotlin.test.Test
import kotlin.test.assertEquals

class UrlFileNameTest {

    @Test
    fun aPercentEncodedNameIsRead() {
        assertEquals("ملف أول.zip", urlFileName("https://a.com/d/%D9%85%D9%84%D9%81%20%D8%A3%D9%88%D9%84.zip?x=1"))
        assertEquals("测试.bin", urlFileName("https://a.com/%E6%B5%8B%E8%AF%95.bin#part"))
        assertEquals("a+b.pdf", urlFileName("https://a.com/a+b.pdf"))
    }

    @Test
    fun anEncodedSlashDoesNotLeaveTheName() {
        assertEquals("x.exe", urlFileName("https://a.com/..%2F..%5Cx.exe"))
    }

    @Test
    fun bytesThatAreNotUtf8StayAsTheyAre() {
        assertEquals("%E3%E1%DD.rar", urlFileName("https://a.com/%E3%E1%DD.rar"))
        assertEquals("100%.txt", urlFileName("https://a.com/100%.txt"))
    }
}
