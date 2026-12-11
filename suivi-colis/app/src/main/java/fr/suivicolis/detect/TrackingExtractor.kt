package fr.suivicolis.detect

import fr.suivicolis.data.Carrier
import java.net.URLDecoder

/**
 * Repère des numéros de suivi de colis dans un texte libre (e-mail, SMS, texte partagé)
 * et dans les liens qu'il contient.
 */
object TrackingExtractor {

    data class Found(val number: String, val carrier: Carrier)

    // --- Formats reconnaissables sans contexte -------------------------------------------
    private val UPS = Regex("""\b1Z[0-9A-Z]{16}\b""")
    private val S10 = Regex("""\b([A-Z]{2})(\d{8})(\d)([A-Z]{2})\b""")
    private val COLISSIMO = Regex("""\b\d[A-Z]\d{11}\b""")
    private val AMAZON = Regex("""\bTBA\d{12}\b""")
    private val CAINIAO = Regex("""\b(?:LP\d{14}|CNFR\d{9,13}|AEFR\d{9,13})\b""")
    private val YUN = Regex("""\bYT\d{16}\b""")
    private val DHL_ECOM = Regex("""\b(?:JJD\d{10,20}|JVGL\d{10,20}|GM\d{16,20})\b""")

    // --- Numéros annoncés par un libellé ("numéro de suivi : XXX") -----------------------
    private val KEYWORDS = Regex(
        """(?i)(num[ée]ro\s+de\s+(?:suivi|colis|tracking|l[ée]ttre\s+de\s+transport|transport|exp[ée]dition|envoi)""" +
            """|n[°ºo]\.?\s*(?:de\s+)?(?:suivi|colis|tracking|d'?exp[ée]dition|envoi)""" +
            """|(?:colis|envoi|exp[ée]dition)\s+n[°ºo]\.?|code\s+(?:de\s+)?suivi|r[ée]f[ée]rence\s+(?:de\s+|du\s+)?(?:suivi|colis)""" +
            """|suivi\s+(?:de\s+(?:votre\s+)?)?(?:colis|commande|envoi)\s*(?:n[°ºo]\.?)?""" +
            """|lettre\s+de\s+transport|tracking\s*(?:number|no\.?|n[°º]|id|code|#)|track(?:ing)?\s*:|suivi\s*:""" +
            """|sendungsnummer|n[úu]mero\s+de\s+seguimiento|numero\s+di\s+tracciamento|parcel\s*(?:number|no\.?|id))"""
    )
    private val TOKEN = Regex("""[A-Za-z0-9]{8,30}""")

    private val CARRIER_HINTS: List<Pair<Regex, Carrier>> = listOf(
        Regex("""(?i)chronopost""") to Carrier.CHRONOPOST,
        Regex("""(?i)colissimo|la\s?poste""") to Carrier.LAPOSTE,
        Regex("""(?i)mondial\s?relay""") to Carrier.MONDIAL_RELAY,
        Regex("""(?i)relais\s?colis""") to Carrier.RELAIS_COLIS,
        Regex("""(?i)colis\s?priv[ée]""") to Carrier.COLIS_PRIVE,
        Regex("""(?i)\bdpd\b|predict""") to Carrier.DPD,
        Regex("""(?i)\bgls\b""") to Carrier.GLS,
        Regex("""(?i)\bups\b""") to Carrier.UPS,
        Regex("""(?i)\bdhl\b""") to Carrier.DHL,
        Regex("""(?i)fedex|tnt""") to Carrier.FEDEX,
        Regex("""(?i)cainiao|aliexpress""") to Carrier.CAINIAO,
        Regex("""(?i)amazon\s+logistics""") to Carrier.AMAZON,
    )

    // --- Liens de suivi -------------------------------------------------------------------
    private val URL = Regex("""https?://[^\s"'<>()\[\]]+""")
    private val URL_PARAM = Regex(
        """(?i)[?&#](?:code|tracknum|tracknums|trackNumbers?|trackingNumbers?|tracking_number|tracking-id|trackingId|tracking|track|""" +
            """trknbr|listeNumerosLT|NumeroExpedition|numColis|match|parcelNumber|parcel|nums|numbers|awb|piececode|InquiryNumber1|valeur|mailNoList)""" +
            """=([A-Za-z0-9]{8,30})(?=$|[&#])"""
    )
    private val URL_PATH = Regex(
        """(?i)(?:/trace/|/tracking/|/suivi/|/track/|/sendung/|/parcel/)([A-Za-z0-9]{8,30})(?=$|[/?#])"""
    )
    private val URL_CARRIER: List<Pair<Regex, Carrier>> = listOf(
        Regex("""(?i)chronopost\.""") to Carrier.CHRONOPOST,
        Regex("""(?i)laposte\.|colissimo\.""") to Carrier.LAPOSTE,
        Regex("""(?i)ups\.com""") to Carrier.UPS,
        Regex("""(?i)dhl\.""") to Carrier.DHL,
        Regex("""(?i)fedex\.|tnt\.""") to Carrier.FEDEX,
        Regex("""(?i)dpd\.|exapaq""") to Carrier.DPD,
        Regex("""(?i)gls-group|gls\.""") to Carrier.GLS,
        Regex("""(?i)mondialrelay\.""") to Carrier.MONDIAL_RELAY,
        Regex("""(?i)colisprive\.""") to Carrier.COLIS_PRIVE,
        Regex("""(?i)relaiscolis\.""") to Carrier.RELAIS_COLIS,
        Regex("""(?i)cainiao\.""") to Carrier.CAINIAO,
        Regex("""(?i)track\.amazon\.""") to Carrier.AMAZON,
    )
    // Domaines d'où l'on accepte un numéro tiré d'un paramètre générique (évite les faux positifs).
    private val TRACKING_HOST = Regex(
        """(?i)https?://[^/]*(?:track|suivi|trace|17track|parcel|colis|laposte|chronopost|ups\.|dhl|fedex|dpd|gls|mondialrelay|cainiao|relaiscolis|aftership|packlink|boxtal|sendcloud|shipup|narvar|parcellab|ordertracker)"""
    )

    private val NEGATIVE_CONTEXT = Regex("""(?i)(commande|order|facture|invoice|client|customer|t[ée]l[ée]?phone|phone|siret|tva|iban|bic|ref\.?\s*article)""")
    private val POSITIVE_CONTEXT = Regex("""(?i)(suivi|track|colis|parcel|exp[ée]di|lettre de transport|shipment)""")

    fun extract(text: String, extraUrls: Collection<String> = emptyList()): List<Found> {
        val clean = text.replace(' ', ' ').replace(' ', ' ')
        val hint = carrierHint(clean)
        val results = LinkedHashMap<String, Found>()

        fun add(raw: String, carrier: Carrier?) {
            val n = normalize(raw)
            if (!isPlausible(n)) return
            val c = carrier ?: guessCarrier(n) ?: hint ?: Carrier.UNKNOWN
            val existing = results[n]
            if (existing == null || existing.carrier == Carrier.UNKNOWN) results[n] = Found(n, c)
        }

        // 1. Liens
        val urls = LinkedHashSet<String>()
        URL.findAll(clean).forEach { urls += it.value }
        urls += extraUrls
        for (u in urls) for (f in extractFromUrl(u)) add(f.number, f.carrier)

        // 2. Formats forts
        val upper = clean.uppercase()
        UPS.findAll(upper).forEach { add(it.value, Carrier.UPS) }
        S10.findAll(upper).forEach { m ->
            if (isValidS10(m.value)) add(m.value, if (m.value.endsWith("FR")) frenchPostCarrier(m.value, hint) else null)
        }
        COLISSIMO.findAll(upper).forEach { add(it.value, Carrier.LAPOSTE) }
        AMAZON.findAll(upper).forEach { add(it.value, Carrier.AMAZON) }
        CAINIAO.findAll(upper).forEach { add(it.value, Carrier.CAINIAO) }
        YUN.findAll(upper).forEach { add(it.value, null) }
        DHL_ECOM.findAll(upper).forEach { add(it.value, Carrier.DHL) }

        // 3. Numéros introduits par un libellé explicite
        KEYWORDS.findAll(clean).forEach { kw ->
            val window = clean.substring(kw.range.last + 1, minOf(clean.length, kw.range.last + 90))
            val token = TOKEN.findAll(window).firstOrNull { t ->
                val v = t.value
                v.count(Char::isDigit) >= 5 && window.substring(0, t.range.first).count { it == '\n' } <= 2
            } ?: return@forEach
            val before = clean.substring(maxOf(0, kw.range.first - 30), kw.range.first)
            if (NEGATIVE_CONTEXT.containsMatchIn(kw.value) && !POSITIVE_CONTEXT.containsMatchIn(kw.value)) return@forEach
            if (NEGATIVE_CONTEXT.containsMatchIn(before) && !POSITIVE_CONTEXT.containsMatchIn(kw.value)) return@forEach
            add(token.value, null)
        }

        return results.values.toList()
    }

    fun extractFromUrl(rawUrl: String): List<Found> {
        val url = try {
            URLDecoder.decode(rawUrl.replace("&amp;", "&"), "UTF-8")
        } catch (e: Exception) {
            rawUrl
        }
        val carrier = URL_CARRIER.firstOrNull { it.first.containsMatchIn(url) }?.second
        val trustedHost = carrier != null || TRACKING_HOST.containsMatchIn(url)
        if (!trustedHost) return emptyList()
        val out = ArrayList<Found>()
        val candidates = URL_PARAM.findAll(url).map { it.groupValues[1] } + URL_PATH.findAll(url).map { it.groupValues[1] }
        for (c in candidates) {
            val n = normalize(c)
            if (isPlausible(n)) out += Found(n, carrier ?: guessCarrier(n) ?: Carrier.UNKNOWN)
        }
        return out.distinctBy { it.number }
    }

    /** Lien qui ressemble à une page de suivi, même sans numéro exploitable (ex. Amazon). */
    fun looksLikeTrackingLink(url: String): Boolean =
        Regex("""(?i)(progress-tracker|track|suivi|trace|shipment|livraison|delivery)""").containsMatchIn(url) &&
            !Regex("""(?i)(unsubscribe|desinscri|désinscri|privacy|confidentialit|\.png|\.jpg|\.gif|\.css)""").containsMatchIn(url)

    fun normalize(raw: String): String = raw.uppercase().filter { it.isLetterOrDigit() }

    fun guessCarrier(n: String): Carrier? = when {
        UPS.matches(n) -> Carrier.UPS
        COLISSIMO.matches(n) -> Carrier.LAPOSTE
        S10.matches(n) && n.endsWith("FR") -> Carrier.LAPOSTE
        AMAZON.matches(n) -> Carrier.AMAZON
        CAINIAO.matches(n) -> Carrier.CAINIAO
        DHL_ECOM.matches(n) -> Carrier.DHL
        else -> null
    }

    /** Formats que l'API La Poste (Colissimo, Chronopost, Lettre suivie) sait suivre. */
    fun isLaPosteFormat(n: String): Boolean =
        COLISSIMO.matches(n) || (S10.matches(n) && n.endsWith("FR")) || Regex("""[A-Z]{2}\d{9}[A-Z]{2}""").matches(n)

    fun carrierHint(text: String): Carrier? =
        CARRIER_HINTS.firstOrNull { it.first.containsMatchIn(text) }?.second

    private fun frenchPostCarrier(n: String, hint: Carrier?): Carrier =
        if (hint == Carrier.CHRONOPOST) Carrier.CHRONOPOST else Carrier.LAPOSTE

    fun isValidS10(n: String): Boolean {
        val m = S10.matchEntire(n) ?: return false
        val digits = m.groupValues[2]
        val check = m.groupValues[3].toInt()
        val weights = intArrayOf(8, 6, 4, 2, 3, 5, 9, 7)
        val sum = digits.mapIndexed { i, c -> (c - '0') * weights[i] }.sum()
        val expected = when (val r = 11 - sum % 11) {
            10 -> 0
            11 -> 5
            else -> r
        }
        return check == expected
    }

    private fun isPlausible(n: String): Boolean {
        if (n.length < 8 || n.length > 30) return false
        val digits = n.count(Char::isDigit)
        if (digits < 5) return false
        if (n.all { it == n[0] }) return false
        // Numéro de téléphone français
        if (n.length == 10 && n.all(Char::isDigit) && n.startsWith("0")) return false
        if (n.length == 11 && n.startsWith("33") && n.all(Char::isDigit)) return false
        // Dates / heures collées (ex. 20240312)
        if (n.length == 8 && n.all(Char::isDigit) && (n.startsWith("19") || n.startsWith("20"))) return false
        // Trop de lettres pour un numéro de suivi (mots, identifiants hexadécimaux longs)
        if (n.length > 22 && n.any { it in 'A'..'F' } && n.all { it.isDigit() || it in 'A'..'F' }) return false
        return true
    }
}
