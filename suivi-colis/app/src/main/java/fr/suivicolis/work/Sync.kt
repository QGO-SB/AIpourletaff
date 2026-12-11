package fr.suivicolis.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.suivicolis.MainActivity
import fr.suivicolis.R
import fr.suivicolis.data.Parcel
import fr.suivicolis.data.ParcelRepository
import fr.suivicolis.data.ParcelStatus
import fr.suivicolis.data.Settings
import fr.suivicolis.detect.TrackingExtractor
import fr.suivicolis.sources.EmailScanner
import fr.suivicolis.sources.SmsScanner
import fr.suivicolis.tracking.LaPosteTracker
import fr.suivicolis.tracking.SeventeenTracker
import fr.suivicolis.tracking.TrackResult
import fr.suivicolis.tracking.TrackingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object Notifier {
    const val CHANNEL_UPDATES = "updates"
    const val CHANNEL_NEW = "new_parcels"
    const val EXTRA_PARCEL_ID = "parcel_id"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_UPDATES, "Suivi des colis", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Changements de statut de vos colis (en livraison, livré…)"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_NEW, "Nouveaux colis détectés", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Colis trouvés automatiquement dans vos e-mails ou SMS"
            }
        )
    }

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openIntent(context: Context, p: Parcel): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_PARCEL_ID, p.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context, p.id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun post(context: Context, channel: String, id: Int, title: String, text: String, p: Parcel) {
        if (!canNotify(context)) return
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openIntent(context, p))
            .setAutoCancel(true)
            .setPriority(
                if (channel == CHANNEL_UPDATES) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT
            )
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
        }
    }

    fun statusChanged(context: Context, p: Parcel) {
        val emoji = when (p.status) {
            ParcelStatus.DELIVERED -> "✅ "
            ParcelStatus.OUT_FOR_DELIVERY -> "🚚 "
            ParcelStatus.AVAILABLE_FOR_PICKUP -> "📍 "
            ParcelStatus.FAILED_ATTEMPT, ParcelStatus.EXCEPTION -> "⚠️ "
            else -> "📦 "
        }
        val text = listOfNotNull(p.statusText, p.events.firstOrNull()?.location).joinToString(" — ")
        post(context, CHANNEL_UPDATES, p.id.hashCode(), "$emoji${p.status.label} · ${p.label}", text.ifBlank { p.status.label }, p)
    }

    fun manyNewParcels(context: Context, parcels: List<Parcel>) {
        if (!canNotify(context)) return
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(context, 0x5151, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = parcels.take(6).joinToString("\n") { it.label } + if (parcels.size > 6) "\n…" else ""
        val n = NotificationCompat.Builder(context, CHANNEL_NEW)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("${parcels.size} colis détectés")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(0x5151, n)
        } catch (_: SecurityException) {
        }
    }

    fun newParcel(context: Context, p: Parcel) {
        val what = p.number?.let { "${p.carrier.displayName} · $it" } ?: "Suivi via le lien du marchand"
        post(context, CHANNEL_NEW, p.id.hashCode() xor 0x5a5a, "Nouveau colis détecté", "${p.label}\n$what", p)
    }
}

/** Logique commune à la synchro automatique (WorkManager) et au bouton « Actualiser ». */
object SyncEngine {
    private val mutex = Mutex()

    data class Summary(val newParcels: Int, val updated: Int, val errors: List<String>)

    suspend fun run(context: Context): Summary = mutex.withLock {
        withContext(Dispatchers.IO) { doRun(context.applicationContext) }
    }

    private suspend fun doRun(context: Context): Summary {
        ParcelRepository.init(context)
        val settings = Settings(context)
        val errors = ArrayList<String>()
        var newCount = 0

        // 1. Récupération des colis commandés (e-mails, SMS)
        val discovered = ArrayList<Parcel>()
        if (settings.emailConfigured) {
            try {
                discovered += EmailScanner(settings).scan()
            } catch (e: Exception) {
                errors += "E-mail : ${e.message}"
            }
        }
        if (settings.smsEnabled) {
            try {
                discovered += SmsScanner.scan(context, settings)
            } catch (e: Exception) {
                errors += "SMS : ${e.message}"
            }
        }
        val added = discovered.filter { ParcelRepository.addIfNew(it) }
        newCount = added.size
        // Au-delà de 3 nouveaux colis (première analyse de la boîte mail), une seule notification récapitulative
        if (added.size <= 3) added.forEach { Notifier.newParcel(context, it) } else Notifier.manyNewParcels(context, added)

        // 2. Mise à jour du suivi
        var updated = 0
        val now = System.currentTimeMillis()
        val toRefresh = ParcelRepository.parcels.value.filter {
            it.number != null && (!it.isDelivered || (it.deliveredAt ?: now) > now - 24 * 3600 * 1000L)
        }
        for (p in toRefresh) {
            val res = refresh(context, settings, p)
            if (res.changed) updated++
            val err = res.error
            if (err != null && err !in errors) errors.add(err)
            delay(250)
        }
        settings.lastSync = System.currentTimeMillis()
        settings.lastSyncError = errors.firstOrNull()
        return Summary(newCount, updated, errors)
    }

    data class RefreshResult(val changed: Boolean, val error: String?)

    /** Interroge le transporteur pour un colis et notifie en cas de nouveauté. */
    suspend fun refresh(context: Context, settings: Settings, p: Parcel, notify: Boolean = true): RefreshResult =
        withContext(Dispatchers.IO) {
            val number = p.number ?: return@withContext RefreshResult(false, null)
            val laPosteKey = settings.laPosteKey
            val seventeenKey = settings.seventeenKey
            var registered = p.registered17
            var result: TrackResult? = null
            var error: String? = null

            val laPosteFirst = laPosteKey.isNotBlank() &&
                (p.carrier == fr.suivicolis.data.Carrier.LAPOSTE || p.carrier == fr.suivicolis.data.Carrier.CHRONOPOST ||
                    TrackingExtractor.isLaPosteFormat(number))
            if (laPosteFirst) {
                try {
                    result = LaPosteTracker(laPosteKey).track(number)
                } catch (e: TrackingException) {
                    error = e.message
                } catch (e: Exception) {
                    error = "La Poste : ${e.message}"
                }
            }
            if (result == null && seventeenKey.isNotBlank()) {
                try {
                    val t = SeventeenTracker(seventeenKey)
                    if (!registered) registered = t.register(number)
                    result = try {
                        t.track(number)
                    } catch (e: TrackingException) {
                        if (e.notFound) {
                            registered = t.register(number)
                            t.track(number)
                        } else throw e
                    }
                    error = null
                } catch (e: TrackingException) {
                    error = e.message
                } catch (e: Exception) {
                    error = "17TRACK : ${e.message}"
                }
            }
            if (result == null && error == null) {
                error = "Ajoutez une clé API (17TRACK ou La Poste) dans les réglages pour le suivi automatique"
            }

            val current = ParcelRepository.get(p.id) ?: return@withContext RefreshResult(false, error)
            val checkedAt = System.currentTimeMillis()
            if (result == null) {
                ParcelRepository.update(current.copy(lastChecked = checkedAt, error = error, registered17 = registered))
                return@withContext RefreshResult(false, error)
            }

            // On ne remplace pas un historique connu par une réponse vide (API momentanément muette)
            val events = if (result.events.isEmpty() && current.events.isNotEmpty()) current.events else result.events
            val status = if (result.status == ParcelStatus.UNKNOWN && current.status != ParcelStatus.UNKNOWN &&
                current.status != ParcelStatus.LINK_ONLY
            ) current.status else result.status
            val newest = events.firstOrNull()
            val changed = status != current.status ||
                (newest != null && (current.lastEventTime == null || newest.time > current.lastEventTime))

            val updated = current.copy(
                status = status,
                statusText = result.statusText ?: newest?.description ?: current.statusText,
                events = events,
                lastEventTime = newest?.time ?: current.lastEventTime,
                lastChecked = checkedAt,
                error = null,
                registered17 = registered,
                carrier = if (current.carrier == fr.suivicolis.data.Carrier.UNKNOWN) result.carrier ?: current.carrier else current.carrier,
                deliveredAt = if (status.finished) current.deliveredAt ?: checkedAt else null,
            )
            ParcelRepository.update(updated)
            // Premier suivi d'un colis importé (ex. vieux e-mails) : on ne notifie que si l'événement est récent,
            // pour éviter une rafale de « Livré » sur des colis reçus il y a des semaines.
            val firstCheck = current.lastChecked == null
            val recent = newest != null && newest.time > checkedAt - 24 * 3600 * 1000L
            if (changed && notify && (newest != null || status != ParcelStatus.UNKNOWN) && (!firstCheck || recent)) {
                Notifier.statusChanged(context, updated)
            }
            RefreshResult(changed, null)
        }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            SyncEngine.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC = "suivi_colis_periodique"
        private const val ONE_SHOT = "suivi_colis_immediat"

        private val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context, replace: Boolean = false) {
            val minutes = Settings(context).intervalMinutes.toLong().coerceAtLeast(15)
            val req = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC,
                if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
