package fr.suivicolis.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.suivicolis.data.Carrier
import fr.suivicolis.data.Parcel
import fr.suivicolis.data.ParcelRepository
import fr.suivicolis.data.Settings
import fr.suivicolis.detect.TrackingExtractor
import fr.suivicolis.sources.EmailScanner
import fr.suivicolis.sources.ParcelFactory
import fr.suivicolis.work.SyncEngine
import fr.suivicolis.work.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data class Detail(val id: String) : Screen
    data object Prefs : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val settings = Settings(app)

    init {
        ParcelRepository.init(app)
    }

    val parcels: StateFlow<List<Parcel>> = ParcelRepository.parcels
    val syncing = MutableStateFlow(false)
    val refreshing = MutableStateFlow<Set<String>>(emptySet())
    val message = MutableStateFlow<String?>(null)
    var screen by mutableStateOf<Screen>(Screen.Home)

    fun openParcel(id: String) {
        screen = Screen.Detail(id)
    }

    fun consumeMessage() {
        message.value = null
    }

    fun refreshAll() {
        if (syncing.value) return
        syncing.value = true
        viewModelScope.launch {
            try {
                val s = SyncEngine.run(getApplication())
                val parts = ArrayList<String>()
                if (s.newParcels > 0) parts += "${s.newParcels} nouveau(x) colis"
                if (s.updated > 0) parts += "${s.updated} mise(s) à jour"
                if (parts.isEmpty()) parts += "Aucune nouveauté"
                message.value = parts.joinToString(", ") + (s.errors.firstOrNull()?.let { "\n⚠️ $it" } ?: "")
            } catch (e: Exception) {
                message.value = "Erreur : ${e.message}"
            } finally {
                syncing.value = false
            }
        }
    }

    fun refreshOne(id: String) {
        val p = ParcelRepository.get(id) ?: return
        viewModelScope.launch {
            refreshing.value = refreshing.value + id
            try {
                val r = SyncEngine.refresh(getApplication(), settings, p, notify = false)
                message.value = r.error ?: if (r.changed) "Suivi mis à jour" else "Pas de nouvel événement"
            } finally {
                refreshing.value = refreshing.value - id
            }
        }
    }

    fun guessCarrier(number: String): Carrier =
        TrackingExtractor.guessCarrier(TrackingExtractor.normalize(number)) ?: Carrier.UNKNOWN

    fun addManual(number: String, label: String, carrier: Carrier) {
        val n = TrackingExtractor.normalize(number)
        if (n.length < 5) {
            message.value = "Numéro de suivi invalide"
            return
        }
        val p = ParcelFactory.create(n, carrier, label.ifBlank { "Colis $n" }, "manuel")
        if (ParcelRepository.addIfNew(p, force = true)) {
            message.value = "Colis ajouté"
            refreshOne(p.id)
        } else {
            message.value = "Ce colis est déjà suivi"
        }
    }

    fun importSharedText(text: String) {
        val found = TrackingExtractor.extract(text)
        if (found.isEmpty()) {
            message.value = "Aucun numéro de suivi trouvé dans le texte partagé"
            return
        }
        val label = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.length < 80 }
            ?: "Colis partagé"
        var added = 0
        for (f in found) {
            if (ParcelRepository.addIfNew(ParcelFactory.create(f.number, f.carrier, label, "partage"), force = true)) {
                added++
                refreshOne(f.number)
            }
        }
        message.value = if (added > 0) "$added colis ajouté(s)" else "Colis déjà suivi(s)"
        if (found.size == 1) screen = Screen.Detail(found[0].number)
    }

    fun rename(id: String, label: String) {
        ParcelRepository.update(id) { it.copy(label = label.ifBlank { it.label }) }
    }

    fun delete(id: String) {
        ParcelRepository.delete(id)
        screen = Screen.Home
        message.value = "Colis supprimé"
    }

    fun saveSettings(
        emailEnabled: Boolean,
        email: String,
        password: String,
        host: String,
        days: Int,
        sms: Boolean,
        laPosteKey: String,
        seventeenKey: String,
        interval: Int,
    ) {
        val accountChanged = email.trim() != settings.emailAddress || host.trim() != settings.imapHost
        settings.emailEnabled = emailEnabled
        settings.emailAddress = email
        if (password.isNotBlank()) settings.emailPassword = password
        settings.imapHost = host
        settings.scanDays = days
        settings.smsEnabled = sms
        settings.laPosteKey = laPosteKey
        settings.seventeenKey = seventeenKey
        val intervalChanged = interval != settings.intervalMinutes
        settings.intervalMinutes = interval
        if (accountChanged) settings.resetEmailCursor()
        if (intervalChanged) SyncWorker.schedule(getApplication(), replace = true)
        message.value = "Réglages enregistrés"
        screen = Screen.Home
        refreshAll()
    }

    /** Teste la connexion mail et relance une analyse complète de la période choisie. */
    fun rescanEmail(email: String, password: String, host: String, days: Int) {
        if (syncing.value) return
        syncing.value = true
        viewModelScope.launch {
            try {
                settings.emailEnabled = true
                settings.emailAddress = email
                if (password.isNotBlank()) settings.emailPassword = password
                settings.imapHost = host
                settings.scanDays = days
                settings.resetEmailCursor()
                val found = withContext(Dispatchers.IO) { EmailScanner(settings).scan() }
                var added = 0
                found.forEach { if (ParcelRepository.addIfNew(it)) added++ }
                message.value = "Connexion réussie : ${found.size} colis trouvé(s) dans les e-mails, $added nouveau(x)"
            } catch (e: Exception) {
                message.value = "E-mail : ${e.message}"
            } finally {
                syncing.value = false
            }
            if (added()) refreshAll()
        }
    }

    private fun added(): Boolean = parcels.value.any { it.lastChecked == null && it.number != null }
}
