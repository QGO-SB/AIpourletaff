package fr.suivicolis.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Stockage des colis dans un fichier JSON privé de l'appli. */
object ParcelRepository {
    private lateinit var file: File
    private val _parcels = MutableStateFlow<List<Parcel>>(emptyList())
    val parcels: StateFlow<List<Parcel>> = _parcels.asStateFlow()
    private val ignored = HashSet<String>()
    private val lock = Any()

    fun init(context: Context) = synchronized(lock) {
        if (::file.isInitialized) return@synchronized
        file = File(context.applicationContext.filesDir, "parcels.json")
        load()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("parcels") ?: JSONArray()
            _parcels.value = (0 until arr.length()).map { Parcel.fromJson(arr.getJSONObject(it)) }
            val ign = root.optJSONArray("ignored") ?: JSONArray()
            for (i in 0 until ign.length()) ignored += ign.getString(i)
        } catch (e: Exception) {
            file.renameTo(File(file.parentFile, "parcels.corrupt.json"))
        }
    }

    private fun save(list: List<Parcel>) {
        val root = JSONObject()
            .put("parcels", JSONArray().apply { list.forEach { put(it.toJson()) } })
            .put("ignored", JSONArray().apply { ignored.forEach { put(it) } })
        val tmp = File(file.parentFile, "parcels.json.tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(file)
        _parcels.value = list
    }

    fun get(id: String): Parcel? = _parcels.value.firstOrNull { it.id == id }

    fun contains(id: String): Boolean = synchronized(lock) { get(id) != null || id in ignored }

    /** Ajoute le colis s'il n'est ni déjà présent ni supprimé auparavant. Retourne true si ajouté. */
    fun addIfNew(p: Parcel, force: Boolean = false): Boolean = synchronized(lock) {
        if (get(p.id) != null) return false
        if (!force && p.id in ignored) return false
        ignored -= p.id
        save(listOf(p) + _parcels.value)
        true
    }

    fun update(p: Parcel) = synchronized(lock) {
        save(_parcels.value.map { if (it.id == p.id) p else it })
    }

    fun update(id: String, transform: (Parcel) -> Parcel) = synchronized(lock) {
        save(_parcels.value.map { if (it.id == id) transform(it) else it })
    }

    /** Supprime le colis et retient son identifiant pour ne pas le ré-importer. */
    fun delete(id: String) = synchronized(lock) {
        ignored += id
        save(_parcels.value.filterNot { it.id == id })
    }
}
