package com.example.kalanim

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

data class PackageQuota(
    val name: String = "",
    val minutes: Int? = null,
    val sms: Int? = null,
    val mb: Int? = null,
    val expiry: LocalDateTime? = null,
    val isGift: Boolean = false,
) {
    val hasAnyQuota get() = minutes != null || sms != null || mb != null || expiry != null
}

data class ParsedSms(
    val balanceTl: Double? = null,
    val pkg: PackageQuota? = null,
) {
    val hasAnyData get() = balanceTl != null || (pkg != null && pkg.hasAnyQuota)
}

data class Status(
    val balanceTl: Double? = null,
    val minutes: Int? = null,
    val sms: Int? = null,
    val mb: Int? = null,
    val expiry: LocalDateTime? = null,
    val gifts: List<PackageQuota> = emptyList(),
) {
    val hasPackage get() = minutes != null || sms != null || mb != null || expiry != null
    val hasAnyData get() = balanceTl != null || hasPackage || gifts.isNotEmpty()

    /**
     * Yeni gelen (other) değerler varsa önceliklidir ve eskinin üzerine yazar.
     * Yeni gelen değer null ise mevcut değer korunur.
     */
    fun merge(other: Status) = Status(
        balanceTl = other.balanceTl ?: this.balanceTl,
        minutes = other.minutes ?: this.minutes,
        sms = other.sms ?: this.sms,
        mb = other.mb ?: this.mb,
        expiry = other.expiry ?: this.expiry,
        gifts = if (other.gifts.isNotEmpty()) other.gifts else this.gifts,
    )
}

class QueryCollector {
    private val seenBodies = mutableSetOf<String>()
    private val messages = mutableListOf<ParsedSms>()

    var gotBalance: Boolean = false
        private set
    var gotMainPackage: Boolean = false
        private set
    var gotAnyPackage: Boolean = false
        private set

    fun add(sender: String, body: String): Boolean {
        val normalized = body.trim().replace(Regex("""\s+"""), " ")
        if (normalized.isEmpty() || normalized in seenBodies) return false

        val parsed = Parser.parseMessage(body, sender)
        if (!parsed.hasAnyData) return false

        seenBodies.add(normalized)
        messages.add(parsed)

        if (parsed.balanceTl != null) gotBalance = true
        if (parsed.pkg != null) {
            gotAnyPackage = true
            if (!parsed.pkg.isGift) gotMainPackage = true
        }
        return true
    }

    fun nextWaitMs(settleMs: Long = 4_000L, partialMs: Long = 12_000L): Long =
        if (gotBalance && gotMainPackage) settleMs else partialMs

    fun buildStatus(): Status = Parser.aggregate(messages)
}

object Parser {
    private val ic = setOf(RegexOption.IGNORE_CASE)
    private val icDotAll = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    private val trLocale = Locale("tr", "TR")

    private val tlRe = Regex("""(?:(\d+(?:[.,]\d+)*)\s*TL\s+bakiye|bakiye[^\d\n]{1,25}?(\d+(?:[.,]\d+)*)\s*TL)""", ic)
    private val smsRe = Regex("""(\d+)\s+adet[^,.]*?SMS""", ic)
    private val minRe = Regex("""(\d+)\s+dakika""", ic)
    private val mbRe = Regex("""(\d+(?:[.,]\d+)?)\s*MB""", ic)
    private val gbRe = Regex("""(\d+(?:[.,]\d+)?)\s*GB""", ic)
    private val dateRe = Regex("""(\d{2}\.\d{2}\.\d{4})\s+(\d{2}:\d{2})""")
    private val dateFmt = DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm")
    private val outFmt = DateTimeFormatter.ofPattern("d MMMM EEEE 'saat' HH:mm", trLocale)

    private val headerPackageRe = Regex("""^(.*?)\s*paketiniz""", icDotAll)
    private val headerDateRe = Regex("""^(.*?)\s*(?:tarihine\s+kadar|kullanabilece[gğ]iniz)""", icDotAll)

    private val quotaAfterUseRe = Regex("""kullanabilece[gğ]iniz\s*(.+)$""", icDotAll)
    private val quotaAfterDateRe = Regex("""tarihine\s+kadar\s*(.+)$""", icDotAll)
    private val quotaAfterPkgRe = Regex("""paketiniz\w*\s*(.+)$""", icDotAll)

    private val giftKeywords = listOf(
        "sil supur",
        "silsupur",
        "hediye",
        "bonus",
        "bedava",
        "kampanya",
        "gunluk",
        "haftalik",
        "saatlik",
        "gece",
        "sosyal",
        "youtube",
        "whatsapp",
        "instagram",
        "facebook",
        "tiktok",
        "eba",
        "ek paket",
        "ek internet",
    )

    private fun normalizeTr(s: String): String =
        s.lowercase(trLocale)
            .replace('ı', 'i')
            .replace('ğ', 'g')
            .replace('ü', 'u')
            .replace('ş', 's')
            .replace('ö', 'o')
            .replace('ç', 'c')

    private fun extractPackageHeader(body: String): String =
        headerPackageRe.find(body)?.groupValues?.get(1)
            ?: headerDateRe.find(body)?.groupValues?.get(1)
            ?: ""

    private fun extractQuotaText(body: String): String =
        quotaAfterUseRe.find(body)?.groupValues?.get(1)
            ?: quotaAfterDateRe.find(body)?.groupValues?.get(1)
            ?: quotaAfterPkgRe.find(body)?.groupValues?.get(1)
            ?: body

    /** Tek bir Bimcell / Türk Telekom operatör SMS'ini bakiye ve paket olarak ayrıştırır. */
    fun parseMessage(body: String, sender: String = ""): ParsedSms {
        val isOperator = body.contains("B001", ignoreCase = true) ||
            sender.contains("5555") ||
            sender.contains("BIM", ignoreCase = true) ||
            sender.contains("TELEKOM", ignoreCase = true)
        if (!isOperator) return ParsedSms()

        val tl = tlRe.find(body)?.let { m ->
            val v = m.groupValues[1].ifEmpty { m.groupValues[2] }
            toDouble(v)
        }
        val expiry = dateRe.findAll(body).mapNotNull { toDate(it.groupValues[1], it.groupValues[2]) }.minOrNull()
        val quotaText = extractQuotaText(body)
        val minutes = sum(minRe, quotaText)
        val sms = sum(smsRe, quotaText)
        val mb = sumMb(quotaText)

        val pkg = if (minutes != null || sms != null || mb != null || expiry != null) {
            val header = extractPackageHeader(body).trim()
            val normHeader = normalizeTr(header)
            val isGift = giftKeywords.any { normHeader.contains(it) }
            PackageQuota(
                name = header,
                minutes = minutes,
                sms = sms,
                mb = mb,
                expiry = expiry,
                isGift = isGift,
            )
        } else {
            null
        }

        return ParsedSms(balanceTl = tl, pkg = pkg)
    }

    /** Birden fazla ayrıştırılmış SMS'i ana paket ve hediye/ek paketler olarak birleştirir. */
    fun aggregate(messages: List<ParsedSms>): Status {
        val balanceTl = messages.mapNotNull { it.balanceTl }.lastOrNull()
        val allPkgs = messages.mapNotNull { it.pkg }.filter { it.hasAnyQuota }
        val (gifts, regulars) = allPkgs.partition { it.isGift }

        val sortedRegulars = regulars.sortedWith(
            compareByDescending<PackageQuota> { if (it.minutes != null || it.sms != null) 1 else 0 }
                .thenByDescending { it.expiry ?: LocalDateTime.MIN }
                .thenByDescending { (it.mb ?: 0) + (it.minutes ?: 0) + (it.sms ?: 0) }
        )

        val mainPkg = sortedRegulars.firstOrNull()
        val secondaryPkgs = gifts + sortedRegulars.drop(1)
        val dedupedGifts = secondaryPkgs.distinctBy { listOf(it.minutes, it.sms, it.mb, it.expiry) }

        return Status(
            balanceTl = balanceTl,
            minutes = mainPkg?.minutes,
            sms = mainPkg?.sms,
            mb = mainPkg?.mb,
            expiry = mainPkg?.expiry,
            gifts = dedupedGifts,
        )
    }

    /** Bimcell / Türk Telekom operatör cevaplarını işler. */
    fun parse(body: String, sender: String = ""): Status =
        aggregate(listOf(parseMessage(body, sender)))

    private fun sum(re: Regex, s: String): Int? {
        val m = re.findAll(s).toList()
        return if (m.isEmpty()) null else m.sumOf { it.groupValues[1].toIntOrNull() ?: 0 }
    }

    private fun sumMb(s: String): Int? {
        val mbMatches = mbRe.findAll(s).toList()
        val gbMatches = gbRe.findAll(s).toList()
        if (mbMatches.isEmpty() && gbMatches.isEmpty()) return null

        val mbTotal = mbMatches.sumOf { toDouble(it.groupValues[1])?.toInt() ?: 0 }
        val gbTotal = gbMatches.sumOf { ((toDouble(it.groupValues[1]) ?: 0.0) * 1024).toInt() }
        return mbTotal + gbTotal
    }

    private fun toDouble(s: String): Double? {
        val t = when {
            s.contains(',') -> s.replace(".", "").replace(',', '.')
            s.count { it == '.' } > 1 -> s.replace(".", "")
            else -> s
        }
        return t.toDoubleOrNull()
    }

    private fun toDate(d: String, t: String): LocalDateTime? =
        try { LocalDateTime.parse("$d $t", dateFmt) } catch (e: Exception) { null }

    private fun fmt(d: Double, decimals: Int): String =
        if (d == Math.floor(d)) d.toLong().toString()
        else String.format(trLocale, "%.${decimals}f", d)

    private fun internet(mb: Int): String =
        if (mb >= 1024) "${fmt(Math.round(mb / 1024.0 * 10) / 10.0, 1)} gigabayt internet"
        else "$mb megabayt internet"

    fun summary(s: Status, now: LocalDateTime = LocalDateTime.now()): String {
        val lines = mutableListOf<String>()
        s.balanceTl?.let { lines += "Hattında ${fmt(it, 2)} lira bakiye var." }

        val hak = mutableListOf<String>()
        s.minutes?.let { hak += "$it dakika konuşma" }
        s.sms?.let { hak += "$it SMS" }
        s.mb?.let { hak += internet(it) }
        if (hak.isNotEmpty()) lines += "Kalan hakların: " + hak.joinToString(", ") + "."

        s.expiry?.let {
            val days = ChronoUnit.DAYS.between(now.toLocalDate(), it.toLocalDate())
            val left = when {
                days < 0 -> "Süresi dolmuş görünüyor."
                days == 0L -> "Bugün bitiyor."
                days == 1L -> "Yarın bitiyor."
                else -> "$days gün kaldı."
            }
            lines += "Paket sonu: ${it.format(outFmt)}. $left"
        }

        for (g in s.gifts) {
            val days = g.expiry?.let { ChronoUnit.DAYS.between(now.toLocalDate(), it.toLocalDate()) }
            if (days != null && days < 0) continue

            val whenPrefix = when {
                days == 0L -> "bugün bitecek "
                days == 1L -> "yarın bitecek "
                days != null && days > 1L -> "$days gün içinde bitecek "
                else -> ""
            }

            if (g.mb != null && g.minutes == null && g.sms == null) {
                val amt = internet(g.mb).removeSuffix(" internet")
                lines += "Ayrıca ${whenPrefix}$amt hediye internetin var."
            } else {
                val parts = mutableListOf<String>()
                g.minutes?.let { parts += "$it dakika konuşma" }
                g.sms?.let { parts += "$it SMS" }
                g.mb?.let { parts += internet(it) }
                if (parts.isNotEmpty()) {
                    lines += "Ayrıca ${whenPrefix}${parts.joinToString(", ")} hediye hakkın var."
                }
            }
        }

        return lines.joinToString("\n")
    }
}
