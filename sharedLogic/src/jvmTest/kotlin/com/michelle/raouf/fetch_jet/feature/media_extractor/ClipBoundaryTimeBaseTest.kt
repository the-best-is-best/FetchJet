package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertTrue

class ClipBoundaryTimeBaseTest {
    @Test
    fun firstFrameProbeUsesSupportedDemuxerTimeBase() {
        for (format in listOf("mp4", "webm")) {
            val args = probeVideoOutput(format)
            assertTrue("-enc_time_base:v demux " in args, args)
            assertTrue("-f framehash" in args, args)
        }
    }
}
