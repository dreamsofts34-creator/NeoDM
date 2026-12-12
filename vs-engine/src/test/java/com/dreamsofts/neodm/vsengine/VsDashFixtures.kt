package com.dreamsofts.neodm.vsengine

/**
 * Shared DASH manifest fixtures for parser and registry tests.
 */
object VsDashFixtures {

    /** Two video representations (720p/1080p, SegmentTemplate Number) + one audio rep. */
    val SEGMENT_TEMPLATE_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2M30S" minBufferTime="PT1.5S">
  <Period duration="PT2M30S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" duration="10000" initialization="init-${'$'}RepresentationID${'$'}.m4s" media="seg-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="v720" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
      <Representation id="v1080" bandwidth="4000000" width="1920" height="1080" codecs="avc1.640028"/>
    </AdaptationSet>
    <AdaptationSet mimeType="audio/mp4" contentType="audio">
      <SegmentTemplate timescale="1000" duration="10000" initialization="init-${'$'}RepresentationID${'$'}.m4s" media="seg-${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="a128" bandwidth="128000" audioSamplingRate="48000" codecs="mp4a.40.2"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** SegmentTemplate with a SegmentTimeline (r repeat) + Time numbering. */
    val SEGMENT_TIMELINE_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT30S" minBufferTime="PT1.5S">
  <Period duration="PT30S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" initialization="init.m4s" media="chunk-${'$'}Time${'$'}.m4s">
        <SegmentTimeline>
          <S t="0" d="10000" r="2"/>
        </SegmentTimeline>
      </SegmentTemplate>
      <Representation id="v720" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** SegmentList with explicit URLs + Initialization. */
    const val SEGMENT_LIST_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT20S" minBufferTime="PT1.5S">
  <Period duration="PT20S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <Representation id="v480" bandwidth="800000" width="854" height="480" codecs="avc1.64001e">
        <SegmentList timescale="1000" duration="10000">
          <Initialization sourceURL="init-v480.m4s"/>
          <SegmentURL media="seg-v480-1.m4s"/>
          <SegmentURL media="seg-v480-2.m4s"/>
        </SegmentList>
      </Representation>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** Progressive file via BaseURL — no segments at all. */
    const val BASE_URL_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT1M0S" minBufferTime="PT1.5S">
  <Period duration="PT1M0S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <Representation id="v1080" bandwidth="4000000" width="1920" height="1080" codecs="avc1.640028">
        <BaseURL>movie-1080p.mp4</BaseURL>
      </Representation>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** Widevine DRM — ContentProtection present. */
    val DRM_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT1M0S" minBufferTime="PT1.5S">
  <Period duration="PT1M0S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
      <SegmentTemplate timescale="1000" duration="10000" initialization="init.m4s" media="seg-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="v720" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** B12 (CP-VS-8, P1-VS-3): live/dynamic manifest — the last `S` repeats forever (`r="-1"`). */
    val LIVE_TIMELINE_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="dynamic" minBufferTime="PT1.5S">
  <Period>
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" initialization="init.m4s" media="chunk-${'$'}Time${'$'}.m4s">
        <SegmentTimeline>
          <S t="0" d="2000" r="-1"/>
        </SegmentTimeline>
      </SegmentTemplate>
      <Representation id="v720" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /**
     * B12 (CP-VS-8, P2-VS-5): two Periods with explicit durations —
     * a 30 s ad on one host, a 600 s main feature on another, the
     * same 720p height in both. The main (longest) period must win.
     * Number-based: 630 s presentation / 10 s segments → 63 each.
     */
    val MULTI_PERIOD_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT10M30S" minBufferTime="PT1.5S">
  <Period duration="PT30S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" duration="10000" initialization="https://ads.example.org/init-ad.m4s" media="https://ads.example.org/ad-seg-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="v720ad" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
  <Period duration="PT600S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" duration="10000" initialization="https://main.example.org/init-main.m4s" media="https://main.example.org/main-seg-${'$'}Number${'$'}.m4s" startNumber="1"/>
      <Representation id="v720main" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /**
     * B12 (CP-VS-8, P2-VS-5): same shape, but the Periods carry no
     * `duration` attribute — the length must come from the timeline
     * runs (ad: 3 × 10 s = 30 s; main: 60 × 10 s = 600 s).
     */
    val MULTI_PERIOD_TIMELINE_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT10M30S" minBufferTime="PT1.5S">
  <Period>
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" initialization="https://ads.example.org/init-ad.m4s" media="https://ads.example.org/ad-chunk-${'$'}Time${'$'}.m4s">
        <SegmentTimeline>
          <S t="0" d="10000" r="2"/>
        </SegmentTimeline>
      </SegmentTemplate>
      <Representation id="v720ad" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
  <Period>
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentTemplate timescale="1000" initialization="https://main.example.org/init-main.m4s" media="https://main.example.org/main-chunk-${'$'}Time${'$'}.m4s">
        <SegmentTimeline>
          <S t="0" d="10000" r="59"/>
        </SegmentTimeline>
      </SegmentTemplate>
      <Representation id="v720main" bandwidth="1500000" width="1280" height="720" codecs="avc1.64001f"/>
    </AdaptationSet>
  </Period>
</MPD>
"""

    /** B12 (CP-VS-8, P2-VS-6): SegmentList on the AdaptationSet, not the Representation. */
    const val SEGMENT_LIST_ON_SET_MPD = """<?xml version="1.0" encoding="UTF-8"?>
<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT20S" minBufferTime="PT1.5S">
  <Period duration="PT20S">
    <AdaptationSet mimeType="video/mp4" contentType="video">
      <SegmentList timescale="1000" duration="10000">
        <Initialization sourceURL="init-v480.m4s"/>
        <SegmentURL media="seg-v480-1.m4s"/>
        <SegmentURL media="seg-v480-2.m4s"/>
      </SegmentList>
      <Representation id="v480" bandwidth="800000" width="854" height="480" codecs="avc1.64001e"/>
    </AdaptationSet>
  </Period>
</MPD>
"""
}
