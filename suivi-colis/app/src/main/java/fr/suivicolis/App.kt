package fr.suivicolis

import android.app.Application
import fr.suivicolis.data.ParcelRepository
import fr.suivicolis.work.Notifier
import fr.suivicolis.work.SyncWorker

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ParcelRepository.init(this)
        Notifier.createChannels(this)
        SyncWorker.schedule(this)
    }
}
