package com.dreamsofts.neodm.browser.adblock

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The compiled form of a set of filter lists (spec 025 Batch C, §7).
 * Rules are grouped by kind so matching is a short walk, not a scan
 * of one flat list. [badFilters] holds the `$badfilter` source texts
 * (rules that disable their twin); [unsupportedLines] counts list
 * lines this engine could not parse (reported, never silently
 * treated as a block).
 */
data class CompiledFilters(
    val domainRules: List<DomainRule> = emptyList(),
    val urlRules: List<UrlPatternRule> = emptyList(),
    val regexRules: List<RegexRule> = emptyList(),
    val cosmeticRules: List<CosmeticRule> = emptyList(),
    val hosts: Set<String> = emptySet(),
    val loadUrlRules: List<LoadUrlRule> = emptyList(),
    val badFilters: Set<String> = emptySet(),
    val unsupportedLines: Int = 0,
    val sourceNames: List<String> = emptyList(),
) {
    val ruleCount: Int get() = domainRules.size + urlRules.size + regexRules.size +
        cosmeticRules.size + hosts.size + loadUrlRules.size

    companion object {
        val EMPTY = CompiledFilters()
    }
}

/**
 * The filter compiler (spec 025 Batch C, §7): parses text lists into
 * [CompiledFilters] and serialises them into NeoDM's OWN binary
 * format (magic `NDMF`, version 1) — the same idea as 1DM's compiled
 * binary (staging file + file locking), but our own layout; 1DM's
 * binary layout was not decoded and is not needed.
 *
 * The binary is written to a staging file (`<name>.tmp`) under an
 * exclusive [FileLock], then atomically moved to the live file, so a
 * reader never sees a half-written compile. Reads take a shared lock.
 */
object FilterCompiler {

    const val MAGIC: Int = 0x4E444D46 // "NDMF"
    const val FORMAT_VERSION: Int = 1

    fun compile(text: String, sourceName: String): CompiledFilters =
        compileAll(listOf(sourceName to text))

    fun compileAll(sources: List<Pair<String, String>>): CompiledFilters {
        val domainRules = mutableListOf<DomainRule>()
        val urlRules = mutableListOf<UrlPatternRule>()
        val regexRules = mutableListOf<RegexRule>()
        val cosmeticRules = mutableListOf<CosmeticRule>()
        val hosts = mutableSetOf<String>()
        val loadUrlRules = mutableListOf<LoadUrlRule>()
        val badFilters = mutableSetOf<String>()
        var unsupported = 0
        for ((sourceName, text) in sources) {
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith('!') || trimmed.startsWith('[')) continue
                val rule = FilterRuleParser.parseLine(trimmed)
                if (rule == null) {
                    unsupported++
                    continue
                }
                when (rule) {
                    is BadFilterMarker -> badFilters += rule.sourceText
                    is DomainRule -> domainRules += rule
                    is UrlPatternRule -> urlRules += rule
                    is RegexRule -> regexRules += rule
                    is CosmeticRule -> cosmeticRules += rule
                    is HostsRule -> hosts += rule.host
                    is LoadUrlRule -> loadUrlRules += rule
                }
            }
        }
        return CompiledFilters(
            domainRules = domainRules, urlRules = urlRules, regexRules = regexRules,
            cosmeticRules = cosmeticRules, hosts = hosts, loadUrlRules = loadUrlRules,
            badFilters = badFilters, unsupportedLines = unsupported,
            sourceNames = sources.map { it.first },
        )
    }

    // ---- Binary format ----

    /** Writes [compiled] to [file] via a staging file + exclusive lock + atomic move. */
    fun writeBinary(compiled: CompiledFilters, file: File) {
        val staging = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(staging).use { fos ->
            val lock = fos.channel.lock()
            try {
                val out = DataOutputStream(fos)
                writeTo(out, compiled)
                out.flush()
            } finally {
                lock.release()
            }
        }
        if (!staging.renameTo(file)) {
            // Fallback for filesystems without atomic rename: copy.
            staging.copyTo(file, overwrite = true)
            staging.delete()
        }
    }

    /** Reads a compiled binary written by [writeBinary]; null when the file is missing or corrupt. */
    fun readBinary(file: File): CompiledFilters? {
        if (!file.exists()) return null
        return try {
            FileInputStream(file).use { fis ->
                val lock = fis.channel.lock(0, Long.MAX_VALUE, true)
                try {
                    readFrom(DataInputStream(fis))
                } finally {
                    lock.release()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeTo(out: DataOutputStream, c: CompiledFilters) {
        out.writeInt(MAGIC)
        out.writeInt(FORMAT_VERSION)
        out.writeInt(c.domainRules.size)
        for (r in c.domainRules) { out.writeByte(1); writeRule(out, r.host, r.isException, r.options, r.sourceText) }
        out.writeInt(c.urlRules.size)
        for (r in c.urlRules) { out.writeByte(2); writeRule(out, r.pattern, r.isException, r.options, r.sourceText) }
        out.writeInt(c.regexRules.size)
        for (r in c.regexRules) { out.writeByte(3); writeRule(out, r.regex.pattern, r.isException, r.options, r.sourceText) }
        out.writeInt(c.cosmeticRules.size)
        for (r in c.cosmeticRules) {
            out.writeByte(4)
            out.writeInt(r.domains.size)
            for (d in r.domains) out.writeUTF(d)
            out.writeUTF(r.selector)
            writeRule(out, "", r.isException, r.options, r.sourceText)
        }
        out.writeInt(c.hosts.size)
        for (h in c.hosts) out.writeUTF(h)
        out.writeInt(c.loadUrlRules.size)
        for (r in c.loadUrlRules) {
            out.writeByte(5)
            out.writeUTF(r.pattern)
            out.writeUTF(r.target)
            writeRule(out, "", r.isException, r.options, r.sourceText)
        }
        out.writeInt(c.badFilters.size)
        for (b in c.badFilters) out.writeUTF(b)
        out.writeInt(c.unsupportedLines)
        out.writeInt(c.sourceNames.size)
        for (s in c.sourceNames) out.writeUTF(s)
    }

    private fun writeRule(out: DataOutputStream, main: String, isException: Boolean, o: RuleOptions, sourceText: String) {
        out.writeUTF(main)
        out.writeBoolean(isException)
        out.writeInt(o.domains.size); for (d in o.domains) out.writeUTF(d)
        out.writeInt(o.notDomains.size); for (d in o.notDomains) out.writeUTF(d)
        out.writeByte(when (o.thirdParty) { null -> -1; true -> 1; false -> 0 })
        out.writeInt(o.types.size); for (t in o.types) out.writeUTF(t.name)
        out.writeInt(o.notTypes.size); for (t in o.notTypes) out.writeUTF(t.name)
        out.writeBoolean(o.matchCase)
        out.writeBoolean(o.important)
        out.writeBoolean(o.redirect != null); if (o.redirect != null) out.writeUTF(o.redirect)
        out.writeBoolean(o.loadUrl != null); if (o.loadUrl != null) out.writeUTF(o.loadUrl)
        out.writeBoolean(o.badFilter)
        out.writeBoolean(o.document)
        out.writeBoolean(o.popup)
        out.writeUTF(sourceText)
    }

    private fun readFrom(input: DataInputStream): CompiledFilters? {
        if (input.readInt() != MAGIC) return null
        if (input.readInt() != FORMAT_VERSION) return null
        val domainRules = mutableListOf<DomainRule>()
        repeat(input.readInt()) {
            input.readByte()
            val (main, ex, o, src) = readRule(input)
            domainRules += DomainRule(main, ex, o, src)
        }
        val urlRules = mutableListOf<UrlPatternRule>()
        repeat(input.readInt()) {
            input.readByte()
            val (main, ex, o, src) = readRule(input)
            urlRules += UrlPatternRule(main, ex, o, src)
        }
        val regexRules = mutableListOf<RegexRule>()
        repeat(input.readInt()) {
            input.readByte()
            val (main, ex, o, src) = readRule(input)
            val regex = try {
                Regex(main, if (o.matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE))
            } catch (_: IllegalArgumentException) {
                return null
            }
            regexRules += RegexRule(regex, ex, o, src)
        }
        val cosmeticRules = mutableListOf<CosmeticRule>()
        repeat(input.readInt()) {
            input.readByte()
            val domainCount = input.readInt()
            val domains = (0 until domainCount).map { input.readUTF() }.toSet()
            val selector = input.readUTF()
            val (_, ex, o, src) = readRule(input)
            cosmeticRules += CosmeticRule(domains, selector, ex, o, src)
        }
        val hostCount = input.readInt()
        val hosts = (0 until hostCount).map { input.readUTF() }.toSet()
        val loadUrlRules = mutableListOf<LoadUrlRule>()
        repeat(input.readInt()) {
            input.readByte()
            val pattern = input.readUTF()
            val target = input.readUTF()
            val (_, ex, o, src) = readRule(input)
            loadUrlRules += LoadUrlRule(pattern, target, ex, o, src)
        }
        val badCount = input.readInt()
        val badFilters = (0 until badCount).map { input.readUTF() }.toSet()
        val unsupported = input.readInt()
        val sourceCount = input.readInt()
        val sources = (0 until sourceCount).map { input.readUTF() }
        return CompiledFilters(
            domainRules = domainRules, urlRules = urlRules, regexRules = regexRules,
            cosmeticRules = cosmeticRules, hosts = hosts, loadUrlRules = loadUrlRules,
            badFilters = badFilters, unsupportedLines = unsupported, sourceNames = sources,
        )
    }

    private fun readRule(input: DataInputStream): RuleFields {
        val main = input.readUTF()
        val isException = input.readBoolean()
        val domainCount = input.readInt()
        val domains = (0 until domainCount).map { input.readUTF() }.toSet()
        val notDomainCount = input.readInt()
        val notDomains = (0 until notDomainCount).map { input.readUTF() }.toSet()
        val thirdParty = when (input.readByte().toInt()) { 1 -> true; 0 -> false; else -> null }
        val typeCount = input.readInt()
        val types = (0 until typeCount).mapNotNull { FilterResourceType.valueOf(input.readUTF()) }.toSet()
        val notTypeCount = input.readInt()
        val notTypes = (0 until notTypeCount).mapNotNull { FilterResourceType.valueOf(input.readUTF()) }.toSet()
        val matchCase = input.readBoolean()
        val important = input.readBoolean()
        val hasRedirect = input.readBoolean()
        val redirect = if (hasRedirect) input.readUTF() else null
        val hasLoadUrl = input.readBoolean()
        val loadUrl = if (hasLoadUrl) input.readUTF() else null
        val badFilter = input.readBoolean()
        val document = input.readBoolean()
        val popup = input.readBoolean()
        val sourceText = input.readUTF()
        return RuleFields(
            main, isException,
            RuleOptions(
                domains = domains, notDomains = notDomains, thirdParty = thirdParty,
                types = types, notTypes = notTypes, matchCase = matchCase,
                important = important, redirect = redirect, loadUrl = loadUrl,
                badFilter = badFilter, document = document, popup = popup,
            ),
            sourceText,
        )
    }

    private data class RuleFields(
        val main: String,
        val isException: Boolean,
        val options: RuleOptions,
        val sourceText: String,
    )
}

/**
 * One compiled generation of a filter set (spec 025 Batch C, §7).
 * A request always uses the last COMPLETED generation — a list
 * update never blocks a request. [generation] is the requested
 * generation, [completedGeneration] the last one that finished
 * compiling (FEATURE_MAP §7: `baseGeneration` /
 * `completedBaseEngineLoadGeneration` and the manual equivalents).
 */
class CompiledFilterStore(
    val name: String,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "neodm-filter-$name").apply { isDaemon = true }
    },
) {
    private val generation = AtomicLong(0)
    private val completedGeneration = AtomicLong(-1)
    private val current = AtomicReference(CompiledFilters.EMPTY)

    /** The generation a compile was last requested for. */
    val requestedGeneration: Long get() = generation.get()

    /** The generation of the rules requests are actually using (-1 = none compiled yet). */
    val completedGenerationValue: Long get() = completedGeneration.get()

    /** The rules requests use right now (the last completed generation). */
    fun current(): CompiledFilters = current.get()

    /**
     * Compiles [sources] off the caller's thread and swaps the
     * generation in when done. [onDone] runs on the compile thread
     * with the new generation number.
     */
    fun compileAsync(sources: List<Pair<String, String>>, onDone: ((Long) -> Unit)? = null) {
        val gen = generation.incrementAndGet()
        executor.execute {
            val compiled = FilterCompiler.compileAll(sources)
            current.set(compiled)
            completedGeneration.set(gen)
            onDone?.invoke(gen)
        }
    }

    /** Synchronous compile (tests / first boot when the binary is missing). */
    fun compileNow(sources: List<Pair<String, String>>): Long {
        val gen = generation.incrementAndGet()
        current.set(FilterCompiler.compileAll(sources))
        completedGeneration.set(gen)
        return gen
    }

    /** Persists the current generation's binary to [file]. */
    fun saveBinary(file: File) {
        FilterCompiler.writeBinary(current.get(), file)
    }

    /** Loads a previously compiled binary as the current generation; false when there is none. */
    fun loadBinary(file: File): Boolean {
        val compiled = FilterCompiler.readBinary(file) ?: return false
        val gen = generation.incrementAndGet()
        current.set(compiled)
        completedGeneration.set(gen)
        return true
    }

    fun shutdown() {
        executor.shutdown()
    }
}
