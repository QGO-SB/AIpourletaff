package fr.suivicolis

import fr.suivicolis.data.Carrier
import fr.suivicolis.data.ParcelStatus
import fr.suivicolis.detect.TrackingExtractor
import fr.suivicolis.tracking.LaPosteTracker
import fr.suivicolis.tracking.SeventeenTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingExtractorTest {

    private fun numbers(text: String, urls: List<String> = emptyList()) =
        TrackingExtractor.extract(text, urls).associate { it.number to it.carrier }

    @Test fun colissimoInEmail() {
        val r = numbers("Bonjour, votre commande n° 402-1234567-1234567 a été expédiée par Colissimo.\nNuméro de suivi : 6A12345678901")
        assertEquals(Carrier.LAPOSTE, r["6A12345678901"])
        assertTrue("le numéro de commande ne doit pas être pris pour un suivi", r.keys.none { it.startsWith("402") })
    }

    @Test fun chronopostS10WithHint() {
        // XY + 8 chiffres + clé + FR ; clé calculée pour 12345678 -> 5
        val r = numbers("Chronopost : votre colis XY123456785FR sera livré demain")
        assertEquals(Carrier.CHRONOPOST, r["XY123456785FR"])
    }

    @Test fun invalidS10Rejected() {
        assertTrue(!TrackingExtractor.isValidS10("XY123456789FR"))
        assertTrue(TrackingExtractor.isValidS10("XY123456785FR"))
    }

    @Test fun upsAndAmazon() {
        val r = numbers("Tracking: 1Z999AA10123456784 / Amazon Logistics TBA123456789012")
        assertEquals(Carrier.UPS, r["1Z999AA10123456784"])
        assertEquals(Carrier.AMAZON, r["TBA123456789012"])
    }

    @Test fun mondialRelaySms() {
        val r = numbers("Mondial Relay : votre colis n° 12345678 est disponible au Point Relais TABAC DU CENTRE. Code de retrait 4521")
        assertEquals(Carrier.MONDIAL_RELAY, r["12345678"])
    }

    @Test fun trackingLinkInHtml() {
        val r = numbers(
            "Suivre mon colis",
            listOf("https://trace.dpd.fr/fr/trace/250123456789012", "https://www.example.com/unsubscribe?id=99887766554433"),
        )
        assertEquals(Carrier.DPD, r["250123456789012"])
        assertEquals(1, r.size)
    }

    @Test fun phoneNumbersIgnored() {
        val r = numbers("Service client : 0612345678. Suivi : 0612345678")
        assertTrue(r.isEmpty())
    }

    @Test fun laPosteParse() {
        val json = """{"returnCode":200,"shipment":{"idShip":"6A12345678901","product":"Colissimo","isFinal":false,
            "event":[{"code":"PC1","label":"Pris en charge","date":"2026-12-09T10:00:00+01:00"},
                     {"code":"MD2","label":"En cours de livraison","date":"2026-12-11T08:00:00+01:00"}]}}"""
        val r = LaPosteTracker.parse(json)
        assertEquals(ParcelStatus.OUT_FOR_DELIVERY, r.status)
        assertEquals("En cours de livraison", r.statusText)
        assertEquals(2, r.events.size)
    }

    @Test fun seventeenParse() {
        val json = """{"code":0,"data":{"accepted":[{"number":"1Z999AA10123456784","track_info":{
            "latest_status":{"status":"Delivered"},
            "tracking":{"providers":[{"provider":{"name":"UPS"},"events":[
              {"time_utc":"2026-12-10T15:00:00Z","description":"Delivered","location":"Paris"},
              {"time_utc":"2026-12-09T09:00:00Z","description":"In transit","location":"Lyon"}]}]}}}],"rejected":[]}}"""
        val r = SeventeenTracker.parse(json)
        assertEquals(ParcelStatus.DELIVERED, r.status)
        assertEquals(Carrier.UPS, r.carrier)
        assertEquals("Paris", r.events.first().location)
    }
}
