package fr.suivicolis.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

enum class Carrier(val displayName: String, private val urlTemplate: String) {
    LAPOSTE("La Poste / Colissimo", "https://www.laposte.fr/outils/suivre-vos-envois?code={n}"),
    CHRONOPOST("Chronopost", "https://www.chronopost.fr/tracking-no-cms/suivi-page?listeNumerosLT={n}"),
    UPS("UPS", "https://www.ups.com/track?loc=fr_FR&tracknum={n}"),
    DHL("DHL", "https://www.dhl.com/fr-fr/home/suivi.html?tracking-id={n}"),
    FEDEX("FedEx", "https://www.fedex.com/fedextrack/?trknbr={n}"),
    DPD("DPD", "https://trace.dpd.fr/fr/trace/{n}"),
    GLS("GLS", "https://gls-group.com/FR/fr/suivi-colis/?match={n}"),
    MONDIAL_RELAY("Mondial Relay", "https://www.mondialrelay.fr/suivi-de-colis/?NumeroExpedition={n}"),
    COLIS_PRIVE("Colis Privé", "https://www.colisprive.com/moncolis/pages/detailColis.aspx?numColis={n}"),
    RELAIS_COLIS("Relais Colis", "https://www.relaiscolis.com/suivi-de-colis/index/tracking/?valeur={n}"),
    AMAZON("Amazon Logistics", "https://track.amazon.fr/tracking/{n}"),
    CAINIAO("Cainiao (AliExpress)", "https://global.cainiao.com/detail.htm?mailNoList={n}"),
    UNKNOWN("Transporteur inconnu", "https://t.17track.net/fr#nums={n}");

    fun trackingUrl(number: String): String =
        urlTemplate.replace("{n}", URLEncoder.encode(number, "UTF-8"))

    companion object {
        fun fromName(name: String?): Carrier =
            entries.firstOrNull { it.name == name } ?: UNKNOWN
    }
}

enum class ParcelStatus(val label: String, val finished: Boolean = false) {
    UNKNOWN("En attente d'informations"),
    INFO_RECEIVED("Étiquette créée"),
    IN_TRANSIT("En transit"),
    OUT_FOR_DELIVERY("En cours de livraison"),
    AVAILABLE_FOR_PICKUP("Disponible au point de retrait"),
    FAILED_ATTEMPT("Échec de livraison"),
    EXCEPTION("Problème / retour"),
    EXPIRED("Suivi expiré", finished = true),
    DELIVERED("Livré", finished = true),
    LINK_ONLY("Suivi sur le site du marchand");

    companion object {
        fun fromName(name: String?): ParcelStatus =
            entries.firstOrNull { it.name == name } ?: UNKNOWN
    }
}

data class TrackingEvent(
    val time: Long,
    val description: String,
    val location: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("time", time)
        .put("description", description)
        .put("location", location ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = TrackingEvent(
            time = o.optLong("time"),
            description = o.optString("description"),
            location = o.optStringOrNull("location"),
        )
    }
}

data class Parcel(
    /** Identifiant stable : numéro de suivi normalisé, ou "url:<hash>" pour un suivi par lien. */
    val id: String,
    val number: String?,
    val carrier: Carrier,
    val label: String,
    val source: String,
    val trackingUrl: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val status: ParcelStatus = ParcelStatus.UNKNOWN,
    val statusText: String? = null,
    val lastEventTime: Long? = null,
    val lastChecked: Long? = null,
    val events: List<TrackingEvent> = emptyList(),
    val error: String? = null,
    val registered17: Boolean = false,
    val deliveredAt: Long? = null,
) {
    val isDelivered: Boolean get() = status.finished

    fun webUrl(): String? = trackingUrl ?: number?.let { carrier.trackingUrl(it) }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("number", number ?: JSONObject.NULL)
        .put("carrier", carrier.name)
        .put("label", label)
        .put("source", source)
        .put("trackingUrl", trackingUrl ?: JSONObject.NULL)
        .put("addedAt", addedAt)
        .put("status", status.name)
        .put("statusText", statusText ?: JSONObject.NULL)
        .put("lastEventTime", lastEventTime ?: JSONObject.NULL)
        .put("lastChecked", lastChecked ?: JSONObject.NULL)
        .put("events", JSONArray().apply { events.forEach { put(it.toJson()) } })
        .put("error", error ?: JSONObject.NULL)
        .put("registered17", registered17)
        .put("deliveredAt", deliveredAt ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Parcel {
            val ev = o.optJSONArray("events") ?: JSONArray()
            return Parcel(
                id = o.getString("id"),
                number = o.optStringOrNull("number"),
                carrier = Carrier.fromName(o.optStringOrNull("carrier")),
                label = o.optString("label"),
                source = o.optString("source"),
                trackingUrl = o.optStringOrNull("trackingUrl"),
                addedAt = o.optLong("addedAt"),
                status = ParcelStatus.fromName(o.optStringOrNull("status")),
                statusText = o.optStringOrNull("statusText"),
                lastEventTime = o.optLongOrNull("lastEventTime"),
                lastChecked = o.optLongOrNull("lastChecked"),
                events = (0 until ev.length()).map { TrackingEvent.fromJson(ev.getJSONObject(it)) },
                error = o.optStringOrNull("error"),
                registered17 = o.optBoolean("registered17"),
                deliveredAt = o.optLongOrNull("deliveredAt"),
            )
        }
    }
}

fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

fun JSONObject.optLongOrNull(key: String): Long? =
    if (!has(key) || isNull(key)) null else optLong(key)
