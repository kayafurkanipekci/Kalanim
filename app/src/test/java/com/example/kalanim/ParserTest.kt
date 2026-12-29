package com.example.kalanim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ParserTest {

    private val smsSilSupur =
        "Sil Supur Gunluk 10GB Hediye paketinizden 30.12.2026 10:03 tarihine kadar kullanabileceginiz 10240 MB 40 KB  yurt ici internet kullanim hakkiniz bulunmaktadir. B001"

    private val smsBalance =
        "Degerli musterimiz, hattinizda 76 TL bakiyeniz bulunmaktadır. BIMcell uygulamasindan, BIM magazalarindan, kredi karti ile BIMcell musteri hizmetlerinden TL yukleyebilirsiniz. Uygulamadan yuklemek icin tiklayiniz: https://www.bimcell.com.tr/m/mobil/lira_islemlerim. B001"

    private val smsMain =
        "BIMCELL Dost Kucuk paketinizden 28.01.2027 16:29 tarihine kadar kullanabileceginiz 250 adet yurt ici her yone SMS, 750 dakika  yurt ici her yone konusma, 3072 MB 72 KB  yurt ici internet kullanim hakkiniz bulunmaktadir. B001"

    private val now = LocalDateTime.of(2026, 12, 29, 16, 51)

    @Test
    fun userFourMessagesInOrder() {
        val collector = QueryCollector()
        assertTrue(collector.add("5555", smsSilSupur))
        assertTrue(collector.add("5555", smsBalance))
        assertFalse(collector.add("5555", smsSilSupur))
        assertTrue(collector.add("5555", smsMain))

        val status = collector.buildStatus()
        assertEquals(76.0, status.balanceTl!!, 0.001)
        assertEquals(750, status.minutes)
        assertEquals(250, status.sms)
        assertEquals(3072, status.mb)
        assertEquals(LocalDateTime.of(2027, 1, 28, 16, 29), status.expiry)

        assertEquals(1, status.gifts.size)
        assertEquals(10240, status.gifts[0].mb)
        assertEquals(LocalDateTime.of(2026, 12, 30, 10, 3), status.gifts[0].expiry)

        val text = Parser.summary(status, now)
        assertTrue(text, text.contains("Hattında 76 lira bakiye var."))
        assertTrue(text, text.contains("750 dakika konuşma, 250 SMS, 3 gigabayt internet"))
        assertTrue(text, text.contains("30 gün kaldı."))
        assertTrue(text, text.contains("Ayrıca yarın bitecek 10 gigabayt hediye internetin var."))
    }

    @Test
    fun queryCollectorTimingDecisions() {
        val collector = QueryCollector()
        assertTrue(collector.add("5555", smsSilSupur))
        assertTrue(collector.add("5555", smsBalance))

        assertTrue(collector.gotBalance)
        assertFalse(collector.gotMainPackage)
        assertTrue(collector.gotAnyPackage)
        assertEquals(20_000L, collector.nextWaitMs())

        assertFalse(collector.add("5555", smsSilSupur))

        assertTrue(collector.add("5555", smsMain))
        assertTrue(collector.gotMainPackage)
        assertEquals(5_000L, collector.nextWaitMs())
    }

    @Test
    fun reverseArrivalOrderProducesSameStatus() {
        val forward = QueryCollector().apply {
            add("5555", smsSilSupur)
            add("5555", smsBalance)
            add("5555", smsMain)
        }.buildStatus()

        val reverse = QueryCollector().apply {
            add("5555", smsMain)
            add("5555", smsBalance)
            add("5555", smsSilSupur)
        }.buildStatus()

        assertEquals(forward, reverse)
    }

    @Test
    fun packageTitleGbIsNotAddedToRemainingMb() {
        val sms =
            "BIMCELL Dost 5GB paketinizden 28.01.2027 16:29 tarihine kadar kullanabileceginiz 3072 MB yurt ici internet kullanim hakkiniz bulunmaktadir. B001"
        val parsed = Parser.parseMessage(sms, "5555")
        assertEquals(3072, parsed.pkg?.mb)
        assertFalse(parsed.pkg!!.isGift)
    }

    @Test
    fun giftOnlyScenarioKeepsMainPackageNull() {
        val collector = QueryCollector()
        assertTrue(collector.add("5555", smsSilSupur))
        assertTrue(collector.add("5555", smsBalance))

        val status = collector.buildStatus()
        assertEquals(76.0, status.balanceTl!!, 0.001)
        assertNull(status.minutes)
        assertNull(status.sms)
        assertNull(status.mb)
        assertNull(status.expiry)
        assertEquals(1, status.gifts.size)

        val text = Parser.summary(status, now)
        assertTrue(text, text.contains("Hattında 76 lira bakiye var."))
        assertTrue(text, text.contains("Ayrıca yarın bitecek 10 gigabayt hediye internetin var."))
        assertFalse(text, text.contains("Paket sonu:"))
    }

    @Test
    fun expiredGiftIsOmittedFromSummary() {
        val expiredGiftSms =
            "Sil Supur Gunluk 10GB Hediye paketinizden 28.12.2026 10:03 tarihine kadar kullanabileceginiz 10240 MB yurt ici internet kullanim hakkiniz bulunmaktadir. B001"
        val collector = QueryCollector().apply {
            add("5555", expiredGiftSms)
            add("5555", smsBalance)
            add("5555", smsMain)
        }
        val text = Parser.summary(collector.buildStatus(), now)
        assertFalse(text, text.contains("hediye"))
        assertFalse(text, text.contains("Ayrıca"))
    }

    @Test
    fun latestUserSequenceOverwritesCorruptedStoredStatus() {
        val corruptedStored = Status(
            balanceTl = 76.0,
            minutes = 579,
            sms = 250,
            mb = 20480,
            expiry = LocalDateTime.of(2026, 12, 30, 10, 3),
        )
        val latestMain =
            "BIMCELL Dost Kucuk paketinizden 28.01.2027 16:29 tarihine kadar kullanabileceginiz 242 adet yurt ici her yone SMS, 750 dakika  yurt ici her yone konusma, 3072 MB 72 KB  yurt ici internet kullanim hakkiniz bulunmaktadir. B001"

        val collector = QueryCollector().apply {
            add("5555", smsSilSupur)
            add("5555", latestMain)
            add("5555", smsBalance)
        }
        val merged = corruptedStored.merge(collector.buildStatus())

        assertEquals(76.0, merged.balanceTl!!, 0.001)
        assertEquals(750, merged.minutes)
        assertEquals(242, merged.sms)
        assertEquals(3072, merged.mb)
        assertEquals(LocalDateTime.of(2027, 1, 28, 16, 29), merged.expiry)
        assertEquals(1, merged.gifts.size)

        val text = Parser.summary(merged, now)
        assertTrue(text, text.contains("Hattında 76 lira bakiye var."))
        assertTrue(text, text.contains("750 dakika konuşma, 242 SMS, 3 gigabayt internet"))
        assertTrue(text, text.contains("30 gün kaldı."))
        assertTrue(text, text.contains("Ayrıca yarın bitecek 10 gigabayt hediye internetin var."))
    }
}
