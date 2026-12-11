package fr.suivicolis.sources

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import fr.suivicolis.data.Parcel
import fr.suivicolis.data.ParcelRepository
import fr.suivicolis.data.Settings
import fr.suivicolis.detect.TrackingExtractor
import fr.suivicolis.work.Notifier
import fr.suivicolis.work.SyncWorker

private val SMS_CONTEXT = Regex(
    "(?i)(colis|suivi|livr|track|parcel|package|exp[ée]di|relais|retrait|chronopost|colissimo|la ?poste|dpd|gls|ups|dhl|fedex|mondial|amazon)"
)

object SmsScanner {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun parcelsFromSms(sender: String, body: String, time: Long): List<Parcel> {
        if (!SMS_CONTEXT.containsMatchIn(body)) return emptyList()
        val label = "SMS · " + (TrackingExtractor.carrierHint(body)?.displayName ?: sender)
        return TrackingExtractor.extract(body).map { ParcelFactory.create(it.number, it.carrier, label, "SMS", time) }
    }

    /** Lit les SMS reçus depuis la dernière analyse (ou depuis N jours la première fois). */
    fun scan(context: Context, settings: Settings): List<Parcel> {
        if (!hasPermission(context)) return emptyList()
        val since = settings.lastSmsScan.takeIf { it > 0 }
            ?: (System.currentTimeMillis() - settings.scanDays * 24L * 3600 * 1000)
        val now = System.currentTimeMillis()
        val out = ArrayList<Parcel>()
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} > ?",
            arrayOf(since.toString()),
            "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            var n = 0
            while (c.moveToNext() && n < 2000) {
                n++
                val address = c.getString(0).orEmpty()
                val body = c.getString(1).orEmpty()
                val date = c.getLong(2)
                out += parcelsFromSms(address, body, date)
            }
        }
        settings.lastSmsScan = now
        return out.distinctBy { it.id }
    }
}

/** Détecte instantanément un numéro de suivi dans un SMS entrant. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val settings = Settings(context)
        if (!settings.smsEnabled) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (msgs.isEmpty()) return
        val sender = msgs[0].displayOriginatingAddress.orEmpty()
        val body = msgs.joinToString("") { it.messageBody.orEmpty() }
        ParcelRepository.init(context)
        var added = false
        for (p in SmsScanner.parcelsFromSms(sender, body, System.currentTimeMillis())) {
            if (ParcelRepository.addIfNew(p)) {
                Notifier.newParcel(context, p)
                added = true
            }
        }
        if (added) SyncWorker.runNow(context)
    }
}
