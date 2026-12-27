package com.animesr.player.data

import java.util.Locale

/**
 * Smart anime & downloaded-video filename cleaner and series batch-renamer.
 *
 * - Non-destructive display cleanup (`cleanDisplayTitle`) makes messy downloads
 *   instantly readable across Home, Continue Watching, Folders, Network, and Player.
 * - `suggestCleanBaseName` generates safe, conflict-free filenames for real on-disk
 *   batch renaming (preserving playback progress via MediaRepository.renameVideo).
 */
object MediaNameCleaner {

    enum class BatchPattern(val label: String) {
        EP_CN("剧名 第01集"),
        EP_EN("剧名 E01"),
        DASH("剧名 - 01")
    }

    private val siteJunkRegexes = listOf(
        // Common video-site / download-manager suffixes & prefixes
        Regex("""(?i)\s*[-–—|_·]\s*H動漫[/／]裏番[/／]線上看.*$"""),
        Regex("""(?i)\s*[-–—|_·]\s*H动漫[/／]里番[/／]在线看.*$"""),
        Regex("""(?i)\s*[-–—|_·]?\s*Hanime1(?:\.me)*"""),
        Regex("""(?i)^(?:線上看|在线看|高清在线|免费观看)\s*[-–—|_·:]\s*"""),
        Regex("""(?i)\s*[-–—|_]\s*(?:哔哩哔哩|bilibili|YouTube|櫻花動漫|樱花动漫|AGE動漫|age动漫|巴哈姆特動畫瘋).*$"""),
        Regex("""(?i)\.(?:me|com|net|tv|cc|org)(?=\s*[-–—_\d]*$)""")
    )

    private val mediaExtRegex = Regex("""(?i)\.(?:mp4|mkv|webm|mov|avi|flv|ts|m2ts|m4v|wmv|rmvb|m3u8|mpd)$""")

    // Technical / fansub tags inside [...] or (...) that clutter titles
    private val techBracketRegex = Regex(
        """(?i)[\[\(（【]\s*(?:""" +
            """\d{3,4}[pPkK]|4K|8K|2K|UHD|FHD|HD|BD|BDRip|BDMV|WebRip|WEB-DL|WEBRip|DVDRip|HDTV|RAW|""" +
            """HEVC|AVC|H\.?264|H\.?265|x264|x265|AV1|VP9|10bit|8bit|Hi10P|HDR10?\+?|SDR|Dolby|""" +
            """AAC|FLAC|AC3|DTS|OPUS|MP3|2\.0|5\.1|""" +
            """中文字幕|简繁内封|简繁外挂|简体中文|繁体中文|繁體中文|雙語|双语|中日双语|中日雙語|""" +
            """CHS|CHT|BIG5|GB|JP|JAP|JPN|ENG|SUB|RAW|UNCENSORED|无修|無修|修正|完结|完結""" +
            """)(?:\s*[/+&_\-\s]\s*(?:""" +
            """\d{3,4}[pPkK]|4K|HEVC|AVC|H\.?264|H\.?265|x264|x265|AV1|10bit|8bit|AAC|FLAC|""" +
            """CHS|CHT|GB|BIG5|JP|ENG|BDRip|WebRip|WEB-DL|中文字幕|简繁|简体|繁体|双语|无修|無修""" +
            """))*\s*[\]\)）】]"""
    )

    // Standalone trailing tech tokens after dots/spaces (e.g. .1080p.WEB-DL.x264.AAC)
    private val trailingTechTokenRegex = Regex(
        """(?i)(?:[\s._\-]+(?:2160p|1080p|720p|480p|4K|BDRip|BDMV|WEB-DL|WebRip|HDTV|x264|x265|H\.?264|H\.?265|HEVC|AV1|10bit|8bit|AAC|FLAC|CHS|CHT))+$"""
    )

    // Hash-like cache folder names (e.g. 0_1_3854c4811b29)
    private val hashFolderRegex = Regex("""^\d+_\d+_[0-9a-fA-F]{6,}$""")

    /**
     * Clean, human-friendly display title (without file extension).
     * Never returns blank — falls back safely to a clean version of the original base name.
     */
    fun cleanDisplayTitle(rawName: String): String {
        val base = mediaExtRegex.replace(rawName.trim(), "").trim()
        if (base.isBlank()) return rawName
        return cleanCore(base)
    }

    /**
     * Clean filename base (without extension) suitable for real on-disk renaming.
     * Sanitizes illegal filesystem characters and trims cleanly.
     */
    fun suggestCleanBaseName(rawName: String): String {
        val cleaned = cleanDisplayTitle(rawName)
        val safe = cleaned
            .replace(Regex("""[\\/:*?"<>|\r\n]+"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim(' ', '.', '-', '_')
        return safe.ifBlank { rawName.substringBeforeLast('.').trim() }
    }

    /**
     * Friendly label for directory names (turns opaque hash cache dirs like `0_1_3854c4811b29`
     * into readable `缓存 #1` while keeping real folder names intact).
     */
    fun cleanFolderLabel(folderName: String): String {
        if (hashFolderRegex.matches(folderName)) {
            val parts = folderName.split('_')
            val idx = parts.getOrNull(1)?.toIntOrNull()
            return if (idx != null) "缓存目录 #$idx" else "缓存目录"
        }
        return folderName
    }

    fun isHashFolder(folderName: String): Boolean = hashFolderRegex.matches(folderName)

    /**
     * Generate a numbered batch filename (without extension) for a series rename.
     */
    fun formatSeriesName(seriesTitle: String, index1Based: Int, pattern: BatchPattern, padDigits: Int = 2): String {
        val cleanSeries = seriesTitle
            .replace(Regex("""[\\/:*?"<>|\r\n]+"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        val num = index1Based.toString().padStart(padDigits.coerceAtLeast(2), '0')
        return when (pattern) {
            BatchPattern.EP_CN -> "$cleanSeries 第${num}集"
            BatchPattern.EP_EN -> "$cleanSeries E$num"
            BatchPattern.DASH -> "$cleanSeries - $num"
        }
    }

    private fun cleanCore(base: String): String {
        var s = base

        // 1. Special handling for `線上看 - Hanime1.me-8` / `線上看 - Hanime1.me-1.me` style names
        val hanimeIndexMatch = Regex("""(?i)^(?:線上看|在线看)\s*[-–—]\s*Hanime1\.me[-_\s]*([\d]+(?:\s*[-_]\s*\d+)?)(?:\.me)?$""")
            .matchEntire(s)
        if (hanimeIndexMatch != null) {
            val num = hanimeIndexMatch.groupValues[1].replace(Regex("""\s+"""), "")
            return "Hanime1 · #$num"
        }

        // 2. Strip site junk prefixes/suffixes
        for (re in siteJunkRegexes) {
            s = re.replace(s, "")
        }

        // 3. Strip technical brackets ([1080p], [中文字幕], [HEVC], etc.)
        s = techBracketRegex.replace(s, " ")

        // 4. Strip leading fansub group tag like `[LoliHouse] ` ONLY if substantial title remains
        val withoutLeadingGroup = s.replace(Regex("""^\[[^\]]{1,24}\]\s*"""), "")
        if (withoutLeadingGroup.trim().length >= 3) {
            s = withoutLeadingGroup
        }

        // 5. Strip trailing technical tokens (.1080p.x265.AAC)
        s = trailingTechTokenRegex.replace(s, "")

        // 6. Normalize Japanese/Chinese episode brackets `【第10話】` -> ` 第10話`
        s = s.replace(Regex("""【(第?\d+[話话集期季]|OVA\s*\d*|SP\s*\d*)】"""), " $1 ")

        // 7. Convert dot/underscore separators when there are no spaces (e.g. Anime.Name.S01E02)
        if (!s.contains(' ') && (s.count { it == '.' } >= 2 || s.count { it == '_' } >= 2)) {
            s = s.replace('.', ' ').replace('_', ' ')
        }

        // 8. Clean stray punctuation & duplicate whitespace
        s = s
            .replace(Regex("""[\[\(（【]\s*[\]\)）】]"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim(' ', '-', '–', '—', '_', '|', '·', '.')

        // Safety fallback: if cleanup stripped everything meaningful, preserve original base
        return if (s.length >= 2) s else base
    }
}
