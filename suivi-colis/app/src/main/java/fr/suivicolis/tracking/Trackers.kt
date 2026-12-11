package fr.suivicolis.tracking

import fr.suivicolis.data.Carrier
import fr.suivicolis.data.ParcelStatus
import fr.suivicolis.data.TrackingEvent
import fr.suivicolis.data.optStringOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

data class TrackResult(
    val status: ParcelStatus,
    val statusText: String?,
    val events: List<TrackingEvent>,
    val carrier: Carrier? = null,
)

class TrackingException(message: String, val notFound: Boolean = false) : Exception(message)

internal object Http {
    fun request(url: String, method: String, headers: Map<String, String>, body: String? = null): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "SuiviColis-Android")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } catch (e: IOException) {
            throw TrackingException("Réseau indisponible : ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }
}

internal fun parseTime(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    return try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try {
            LocalDateTime.parse(value.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (e2: Exception) {
            null
        }
    }
}

/**
 * API officielle La Poste « Suivi v2 » (Colissimo, Chronopost, Lettre suivie).
 * Clé gratuite sur https://developer.laposte.fr
 */
class LaPosteTracker(private val apiKey: String) {

    fun track(number: String): TrackResult {
        val url = "https://api.laposte.fr/suivi/v2/idships/" + URLEncoder.encode(number, "UTF-8") + "?lang=fr_FR"
        val (code, body) = Http.request(url, "GET", mapOf("X-Okapi-Key" to apiKey))
        when (code) {
            200, 207 -> Unit
            401, 403 -> throw TrackingException("Clé API La Poste refusée")
            404 -> throw TrackingException("Numéro inconnu de La Poste", notFound = true)
            400 -> throw TrackingException("Numéro non reconnu par La Poste", notFound = true)
            429 -> throw TrackingException("Trop de requêtes La Poste, réessai plus tard")
            else -> throw TrackingException("Erreur La Poste ($code)")
        }
        return parse(body)
    }

    companion object {
        fun parse(body: String): TrackResult {
            val root = JSONObject(body)
            val shipment = root.optJSONObject("shipment")
                ?: throw TrackingException(root.optString("returnMessage", "Réponse La Poste vide"), notFound = true)
            val arr = shipment.optJSONArray("event") ?: JSONArray()
            val events = (0 until arr.length()).mapNotNull { i ->
                val e = arr.getJSONObject(i)
                val t = parseTime(e.optStringOrNull("date")) ?: return@mapNotNull null
                TrackingEvent(t, e.optString("label"), null) to e.optString("code")
            }.sortedByDescending { it.first.time }

            val lastCode = events.firstOrNull()?.second.orEmpty()
            var status = when {
                lastCode.startsWith("DI") -> ParcelStatus.DELIVERED
                lastCode.startsWith("AG") -> ParcelStatus.AVAILABLE_FOR_PICKUP
                lastCode.startsWith("MD") -> ParcelStatus.OUT_FOR_DELIVERY
                lastCode.startsWith("ND") -> ParcelStatus.FAILED_ATTEMPT
                lastCode.startsWith("PB") || lastCode.startsWith("RE") -> ParcelStatus.EXCEPTION
                lastCode.startsWith("DR") -> ParcelStatus.INFO_RECEIVED
                events.isEmpty() -> ParcelStatus.UNKNOWN
                else -> ParcelStatus.IN_TRANSIT
            }
            if (shipment.optBoolean("isFinal") && status != ParcelStatus.EXCEPTION) status = ParcelStatus.DELIVERED

            val product = shipment.optString("product").lowercase()
            val carrier = when {
                product.contains("chronopost") -> Carrier.CHRONOPOST
                product.isNotEmpty() -> Carrier.LAPOSTE
                else -> null
            }
            return TrackResult(status, events.firstOrNull()?.first?.description, events.map { it.first }, carrier)
        }
    }
}

/**
 * API 17TRACK v2.2 : plus de 2 000 transporteurs, détection automatique.
 * Clé gratuite (quota mensuel) sur https://api.17track.net
 */
class SeventeenTracker(private val apiKey: String) {
    private val base = "https://api.17track.net/track/v2.2/"

    /** Inscrit le numéro (une seule fois par colis). Retourne true si inscrit ou déjà inscrit. */
    fun register(number: String): Boolean {
        val body = JSONArray().put(JSONObject().put("number", number)).toString()
        val (code, text) = Http.request(base + "register", "POST", mapOf("17token" to apiKey), body)
        checkHttp(code)
        val root = JSONObject(text)
        checkApi(root)
        val data = root.optJSONObject("data") ?: return false
        if ((data.optJSONArray("accepted")?.length() ?: 0) > 0) return true
        val rejected = data.optJSONArray("rejected")
        if (rejected != null && rejected.length() > 0) {
            val err = rejected.getJSONObject(0).optJSONObject("error")
            val errCode = err?.optInt("code") ?: 0
            if (errCode == -18019901) return true // déjà inscrit
            throw TrackingException("17TRACK : " + (err?.optString("message") ?: "numéro refusé"), notFound = true)
        }
        return false
    }

    fun track(number: String): TrackResult {
        val body = JSONArray().put(JSONObject().put("number", number)).toString()
        val (code, text) = Http.request(base + "gettrackinfo", "POST", mapOf("17token" to apiKey), body)
        checkHttp(code)
        return parse(text)
    }

    private fun checkHttp(code: Int) {
        when (code) {
            in 200..299 -> Unit
            401 -> throw TrackingException("Clé API 17TRACK refusée")
            429 -> throw TrackingException("Quota 17TRACK atteint, réessai plus tard")
            else -> throw TrackingException("Erreur 17TRACK ($code)")
        }
    }

    companion object {
        internal fun checkApi(root: JSONObject) {
            val c = root.optInt("code", 0)
            if (c != 0) {
                val msg = root.optJSONObject("data")?.optJSONArray("errors")?.optJSONObject(0)?.optString("message")
                throw TrackingException("17TRACK : " + (msg ?: "erreur $c"))
            }
        }

        fun parse(text: String): TrackResult {
            val root = JSONObject(text)
            checkApi(root)
            val data = root.optJSONObject("data") ?: throw TrackingException("Réponse 17TRACK vide")
            val accepted = data.optJSONArray("accepted")
            if (accepted == null || accepted.length() == 0) {
                val err = data.optJSONArray("rejected")?.optJSONObject(0)?.optJSONObject("error")
                val errCode = err?.optInt("code") ?: 0
                // -18019902 : pas encore inscrit / -18019909 : pas encore de données
                if (errCode == -18019902) throw TrackingException("17TRACK : numéro non inscrit", notFound = true)
                // Numéro inscrit mais le transporteur n'a encore rien publié
                return TrackResult(
                    ParcelStatus.UNKNOWN,
                    err?.optStringOrNull("message") ?: "En attente des premières informations du transporteur",
                    emptyList(),
                )
            }
            val item = accepted.getJSONObject(0)
            val info = item.optJSONObject("track_info")
                ?: return TrackResult(ParcelStatus.UNKNOWN, null, emptyList())

            val statusStr = info.optJSONObject("latest_status")?.optString("status").orEmpty()
            val status = when (statusStr) {
                "InfoReceived" -> ParcelStatus.INFO_RECEIVED
                "InTransit" -> ParcelStatus.IN_TRANSIT
                "OutForDelivery" -> ParcelStatus.OUT_FOR_DELIVERY
                "AvailableForPickup" -> ParcelStatus.AVAILABLE_FOR_PICKUP
                "DeliveryFailure" -> ParcelStatus.FAILED_ATTEMPT
                "Delivered" -> ParcelStatus.DELIVERED
                "Exception" -> ParcelStatus.EXCEPTION
                "Expired" -> ParcelStatus.EXPIRED
                else -> ParcelStatus.UNKNOWN
            }

            val events = ArrayList<TrackingEvent>()
            var carrierName: String? = null
            val providers = info.optJSONObject("tracking")?.optJSONArray("providers") ?: JSONArray()
            for (p in 0 until providers.length()) {
                val prov = providers.getJSONObject(p)
                if (carrierName == null) carrierName = prov.optJSONObject("provider")?.optStringOrNull("name")
                val evs = prov.optJSONArray("events") ?: continue
                for (i in 0 until evs.length()) {
                    val e = evs.getJSONObject(i)
                    val t = parseTime(e.optStringOrNull("time_utc")) ?: parseTime(e.optStringOrNull("time_iso")) ?: continue
                    val loc = e.optStringOrNull("location")
                    events += TrackingEvent(t, e.optString("description"), loc)
                }
            }
            val sorted = events.distinctBy { it.time to it.description }.sortedByDescending { it.time }
            val latest = info.optJSONObject("latest_event")?.optStringOrNull("description")
            return TrackResult(status, sorted.firstOrNull()?.description ?: latest, sorted, carrierFromName(carrierName))
        }

        private fun carrierFromName(name: String?): Carrier? {
            val n = name?.lowercase() ?: return null
            return when {
                "chronopost" in n -> Carrier.CHRONOPOST
                "colissimo" in n || "la poste" in n || "laposte" in n -> Carrier.LAPOSTE
                "ups" in n -> Carrier.UPS
                "dhl" in n -> Carrier.DHL
                "fedex" in n || "tnt" in n -> Carrier.FEDEX
                "dpd" in n -> Carrier.DPD
                "gls" in n -> Carrier.GLS
                "mondial" in n -> Carrier.MONDIAL_RELAY
                "colis priv" in n -> Carrier.COLIS_PRIVE
                "relais colis" in n -> Carrier.RELAIS_COLIS
                "amazon" in n -> Carrier.AMAZON
                "cainiao" in n || "aliexpress" in n -> Carrier.CAINIAO
                else -> null
            }
        }
    }
}
