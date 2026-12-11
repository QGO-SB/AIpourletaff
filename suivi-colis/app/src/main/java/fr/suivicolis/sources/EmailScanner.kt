package fr.suivicolis.sources

import android.text.Html
import com.sun.mail.imap.IMAPFolder
import fr.suivicolis.data.Carrier
import fr.suivicolis.data.Parcel
import fr.suivicolis.data.ParcelStatus
import fr.suivicolis.data.Settings
import fr.suivicolis.detect.TrackingExtractor
import java.util.Date
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/** Parcourt la boîte mail (IMAP) à la recherche d'e-mails d'expédition. */
class EmailScanner(private val settings: Settings) {

    class EmailException(message: String) : Exception(message)

    private val shippingSubject = Regex(
        "(?i)(exp[ée]di|envoy[ée]|en route|en chemin|livr|colis|suivi|track|shipped|shipping|shipment|dispatch|" +
            "on its way|on the way|delivery|delivered|arriv|est parti|achemin|pris en charge|point relais|retrait|" +
            "package|parcel|out for delivery|votre commande .* (?:part|quitt))"
    )
    private val strongShippingSubject = Regex(
        "(?i)(a été expédi|est expédi|expédiée?s?|shipped|dispatched|en route|en chemin|est parti|on its way|en cours de livraison|out for delivery)"
    )
    private val orderNumber = Regex("""(?i)(?:commande|order)\s*(?:n[°º]|no\.?|#|num[ée]ro)?\s*:?\s*#?([0-9A-Z][0-9A-Z-]{5,24})""")

    /** Retourne les colis trouvés dans les nouveaux e-mails. */
    fun scan(): List<Parcel> {
        val address = settings.emailAddress
        val password = settings.emailPassword
        if (address.isBlank() || password.isBlank()) throw EmailException("Adresse ou mot de passe manquant")

        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", settings.imapHost)
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.connectiontimeout", "20000")
            put("mail.imaps.timeout", "60000")
            put("mail.imaps.partialfetch", "false")
        }
        val session = Session.getInstance(props)
        val store = session.getStore("imaps")
        try {
            store.connect(settings.imapHost, address, password)
        } catch (e: AuthenticationFailedException) {
            throw EmailException(
                "Connexion refusée. Pour Gmail, utilisez un « mot de passe d'application » (et non votre mot de passe habituel)."
            )
        } catch (e: Exception) {
            throw EmailException("Connexion impossible au serveur ${settings.imapHost} : ${e.message}")
        }

        val results = ArrayList<Parcel>()
        try {
            val folder = store.getFolder("INBOX") as IMAPFolder
            folder.open(Folder.READ_ONLY)
            try {
                val uidValidity = folder.uidValidity
                val accountKey = "$address@${settings.imapHost}"
                val lastUid = settings.imapLastUid
                val incremental = settings.imapUidValidity == uidValidity && lastUid > 0 &&
                    settings.imapAccountScanned == accountKey

                val messages: Array<Message> = if (incremental) {
                    folder.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID)
                        .filterNotNull()
                        .filter { folder.getUID(it) > lastUid }
                        .toTypedArray()
                } else {
                    val since = Date(System.currentTimeMillis() - settings.scanDays * 24L * 3600 * 1000)
                    folder.search(ReceivedDateTerm(ComparisonTerm.GE, since))
                }

                val fp = FetchProfile().apply {
                    add(FetchProfile.Item.ENVELOPE)
                    add(UIDFolder.FetchProfileItem.UID)
                }
                folder.fetch(messages, fp)

                var maxUid = lastUid
                // Les plus récents d'abord, limité pour ne pas surcharger le téléphone
                for (msg in messages.sortedByDescending { it.receivedDate ?: Date(0) }.take(400)) {
                    val uid = folder.getUID(msg)
                    if (uid > maxUid) maxUid = uid
                    try {
                        results += analyze(msg)
                    } catch (e: Exception) {
                        // E-mail illisible : on l'ignore
                    }
                }
                if (messages.isEmpty() && maxUid <= 0) {
                    maxUid = folder.uidNext - 1
                }
                settings.imapUidValidity = uidValidity
                settings.imapLastUid = maxOf(maxUid, lastUid)
                settings.imapAccountScanned = accountKey
            } finally {
                folder.close(false)
            }
        } finally {
            try {
                store.close()
            } catch (_: Exception) {
            }
        }
        return results.distinctBy { it.id }
    }

    private fun analyze(msg: Message): List<Parcel> {
        val subject = msg.subject.orEmpty()
        val from = msg.from?.firstOrNull() as? InternetAddress
        val sender = from?.personal?.takeIf { it.isNotBlank() }
            ?: from?.address?.substringAfter('@')?.substringBeforeLast('.')?.replaceFirstChar { it.uppercase() }
            ?: "E-mail"
        val senderText = "${from?.personal.orEmpty()} ${from?.address.orEmpty()}"
        val carrierSender = TrackingExtractor.carrierHint(senderText) != null

        if (!shippingSubject.containsMatchIn(subject) && !carrierSender) return emptyList()

        val sb = StringBuilder()
        val urls = ArrayList<String>()
        readPart(msg, sb, urls, depth = 0)
        val text = "$subject\n$senderText\n$sb"

        val label = buildLabel(sender, subject)
        val time = msg.receivedDate?.time ?: System.currentTimeMillis()
        val found = TrackingExtractor.extract(text, urls)
        if (found.isNotEmpty()) {
            return found.map { f -> ParcelFactory.create(f.number, f.carrier, label, "e-mail", time) }
        }

        // Pas de numéro, mais un e-mail d'expédition avec un lien de suivi (ex. Amazon)
        if (strongShippingSubject.containsMatchIn(subject)) {
            val link = urls.firstOrNull { TrackingExtractor.looksLikeTrackingLink(it) } ?: return emptyList()
            val order = orderNumber.find(subject)?.groupValues?.get(1)
                ?: orderNumber.find(sb)?.groupValues?.get(1)
            val key = "url:" + ((order ?: (sender + subject)).lowercase().hashCode().toUInt().toString(16))
            return listOf(
                Parcel(
                    id = key,
                    number = null,
                    carrier = Carrier.UNKNOWN,
                    label = label,
                    source = "e-mail",
                    trackingUrl = link.replace("&amp;", "&"),
                    addedAt = time,
                    status = ParcelStatus.LINK_ONLY,
                    statusText = "Pas de numéro de suivi dans l'e-mail : ouvrez le lien du marchand",
                )
            )
        }
        return emptyList()
    }

    private fun buildLabel(sender: String, subject: String): String {
        val s = subject.replace(Regex("\\s+"), " ").trim()
        val label = if (s.isEmpty()) sender else "$sender · $s"
        return if (label.length > 90) label.take(87) + "…" else label
    }

    private fun readPart(p: Part, sb: StringBuilder, urls: MutableList<String>, depth: Int) {
        if (depth > 6 || sb.length > 200_000) return
        when {
            p.isMimeType("text/plain") -> sb.append(p.content as? String ?: "").append('\n')
            p.isMimeType("text/html") -> {
                val html = p.content as? String ?: return
                HREF.findAll(html).forEach { urls += it.groupValues[1] }
                sb.append(htmlToText(html)).append('\n')
            }
            p.isMimeType("multipart/*") -> {
                val mp = p.content as? Multipart ?: return
                for (i in 0 until mp.count) readPart(mp.getBodyPart(i), sb, urls, depth + 1)
            }
            p.isMimeType("message/rfc822") -> (p.content as? Part)?.let { readPart(it, sb, urls, depth + 1) }
        }
    }

    private fun htmlToText(html: String): String {
        val stripped = html
            .replace(Regex("(?is)<(style|script|head)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</td>"), "$0\n")
        @Suppress("DEPRECATION")
        return Html.fromHtml(stripped, Html.FROM_HTML_MODE_LEGACY).toString()
    }

    companion object {
        private val HREF = Regex("""(?i)href\s*=\s*["']([^"']+)["']""")
    }
}

object ParcelFactory {
    fun create(number: String, carrier: Carrier, label: String, source: String, time: Long = System.currentTimeMillis()) =
        Parcel(
            id = number,
            number = number,
            carrier = carrier,
            label = label,
            source = source,
            addedAt = time,
        )
}
