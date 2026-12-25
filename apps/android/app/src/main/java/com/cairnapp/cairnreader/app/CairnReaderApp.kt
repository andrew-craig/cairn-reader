package com.cairnapp.cairnreader.app

import android.app.Application
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.lifecycle.ProcessLifecycleOwner
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.KeystoreSessionStorage
import com.cairnapp.cairnreader.services.ServerConfig
import com.cairnapp.cairnreader.services.SystemService
import com.cairnapp.cairnreader.store.AppDatabase
import com.cairnapp.cairnreader.store.FeedCache
import java.io.File
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * The composition root: builds the services once. [MainActivity] hands them to the screens, as
 * parameters; nothing below this is a global or is constructed inside a composable.
 */
class CairnReaderApp : Application() {
    lateinit var server: ServerConfig
        private set
    lateinit var sessionModel: SessionModel
        private set
    lateinit var connectivity: Connectivity
        private set
    lateinit var systemService: SystemService
        private set
    lateinit var localNetworkAccess: LocalNetworkAccess
        private set

    override fun onCreate() {
        super.onCreate()
        val scope = MainScope()
        server = ServerConfig(
            PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }) {
                preferencesDataStoreFile("server")
            },
        )
        localNetworkAccess = LocalNetworkAccess(server)
        val client = HTTPClient(server)
        val auth = AuthService(
            client, KeystoreSessionStorage(File(filesDir, "session")), deviceID = { AuthService.androidID(this) },
        )
        systemService = SystemService(client)
        connectivity = Connectivity(this)
        sessionModel = SessionModel(auth, scope) { user, sessionAuth ->
            UserSession(
                user, sessionAuth, isOnline = { connectivity.isOnline.value },
                AppDatabase(this, AppDatabase.file(this, user.id)), FeedCache(FeedCache.file(this, user.id)),
            )
        }
        scope.launch { sessionModel.start() }
        SyncTrigger(connectivity.isOnline, ProcessLifecycleOwner.get().lifecycle) {
            sessionModel.session?.let { session -> session.start { session.sync.run() } }
        }.start(scope)
    }
}
