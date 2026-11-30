package com.dreamsofts.neodm.downloads

/**
 * URL pattern expansion (Phase 3.14, T099, FR-3.14-08).
 *
 * Expands one numeric range `[N-M]` in a URL pattern into the
 * individual URLs — `file[01-20].jpg` becomes 20 downloads. The
 * zero-padding of the bounds is preserved (`01`–`20` stays two
 * digits); an unpadded range (`[1-20]`) stays unpadded.
 *
 * The cap is 100 URLs: a pattern that would produce more is rejected
 * with the count, so the UI can say "150 URLs — too many" instead of
 * silently queueing a flood or silently truncating it. Multiple ranges
 * multiply (Cartesian product) under the same cap. A reversed range
 * (`[20-01]`) is rejected with count 0 (an invalid pattern, not an
 * empty download list).
 */
object PatternExpander {

    /** Maximum URLs one pattern may produce (FR-3.14-08). */
    const val MAX_URLS = 100

    /** The expansion outcome. */
    sealed interface Result {
        /** The pattern expands to exactly these URLs, in order. */
        data class Expanded(val urls: List<String>) : Result

        /**
         * The pattern is rejected. [count] is the number of URLs it
         * would have produced (0 = invalid range).
         */
        data class Rejected(val count: Int) : Result
    }

    private val RANGE_REGEX = Regex("""\[(\d+)-(\d+)\]""")

    /** Expands [pattern]. Never throws. */
    fun expand(pattern: String): Result {
        val matches = RANGE_REGEX.findAll(pattern).toList()
        if (matches.isEmpty()) return Result.Expanded(listOf(pattern))
        val ranges = matches.map { match ->
            val startText = match.groupValues[1]
            val endText = match.groupValues[2]
            val start = startText.toLongOrNull() ?: return Result.Rejected(0)
            val end = endText.toLongOrNull() ?: return Result.Rejected(0)
            if (start > end) return Result.Rejected(0)
            val width = maxOf(startText.length, endText.length)
            Range(start, end, width)
        }
        var total = 1L
        for (range in ranges) {
            total *= (range.end - range.start + 1)
            if (total > MAX_URLS) return Result.Rejected(total.toInt().coerceAtMost(Int.MAX_VALUE))
        }
        // Split the pattern into literal parts + ranges, then walk the
        // Cartesian product in order (first range varies slowest).
        val parts = mutableListOf<String>()
        val rangeList = mutableListOf<Range>()
        var cursor = 0
        for ((i, match) in matches.withIndex()) {
            parts.add(pattern.substring(cursor, match.range.first))
            rangeList.add(ranges[i])
            cursor = match.range.last + 1
        }
        parts.add(pattern.substring(cursor))
        val urls = ArrayList<String>(total.toInt())
        fun walk(index: Int, current: StringBuilder) {
            if (index == rangeList.size) {
                urls.add(current.toString() + parts[index])
                return
            }
            val range = rangeList[index]
            var n = range.start
            while (n <= range.end) {
                val next = StringBuilder(current).append(parts[index])
                    .append(n.toString().padStart(range.width, '0'))
                walk(index + 1, next)
                n++
            }
        }
        walk(0, StringBuilder())
        return Result.Expanded(urls)
    }

    private data class Range(val start: Long, val end: Long, val width: Int)
}
