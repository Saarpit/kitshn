package de.kitshn.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.network.ktor3.KtorNetworkFetcherFactory
import de.kitshn.SettingsViewModel
import de.kitshn.api.tandoor.TandoorClient
import de.kitshn.api.tandoor.TandoorCredentials
import de.kitshn.api.tandoor.TandoorTimeoutSettings
import de.kitshn.api.tandoor.reqAny
import de.kitshn.offline.TandoorResponseCache
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Owns the currently-active Tandoor session: the [TandoorClient] and its
 * persisted credentials.
 * [client] is a state to provide recomposition on change
 */
private val OFFLINE_PROBE_INTERVAL = 15.seconds

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TandoorSession(
    private val settings: SettingsViewModel,
    networkObserver: NetworkObserver,
    private val scope: CoroutineScope,
    private val responseCache: TandoorResponseCache? = null,
) {
    var client: TandoorClient? by mutableStateOf(null)

    val isSignedIn: Boolean get() = client != null

    /**
     * `true` iff the device has connectivity AND the last Tandoor call wasn't a
     * transport failure. HTTP 4xx/5xx don't flip this — the server is reachable,
     * it just refused. Used to gate destructive operations like delete().
     */
    val isOnline: StateFlow<Boolean> =
        combine(
            networkObserver.isConnected,
            snapshotFlow { client }.flatMapLatest { it?.lastCallSucceeded ?: flowOf(true) },
        ) { connected, callOk -> connected && callOk }
            .stateIn(scope, SharingStarted.Eagerly, true)

    init {
        // While offline, views are served from the response cache without touching the
        // network, so nothing would notice the server coming back. Probe it regularly.
        scope.launch {
            while(isActive) {
                delay(OFFLINE_PROBE_INTERVAL)
                val current = client ?: continue
                if(current.lastCallSucceeded.value) continue
                try {
                    current.reqAny("/server-settings/current/", HttpMethod.Get)
                } catch(e: CancellationException) {
                    throw e
                } catch(_: Exception) {
                    // still offline, reqAny already reported the failure
                }
            }
        }
    }

    private fun attach(client: TandoorClient): TandoorClient {
        client.responseCache = responseCache
        return client
    }

    suspend fun loadPersistedCredentials(): TandoorCredentials? =
        settings.getTandoorCredentials.first()

    /** Get client from prior saved credentials */
    fun hydrate(credentials: TandoorCredentials) {
        if (client == null) {
            val newClient = attach(TandoorClient(credentials))
            client = newClient
            updateCoilImageLoader(newClient)
        }
    }

    /** Completed sign-in new client and persist credentials */
    fun signIn(client: TandoorClient, credentials: TandoorCredentials) {
        this.client = attach(client)
        settings.saveTandoorCredentials(credentials)
        updateCoilImageLoader(client)
    }

    fun updateCredentials(credentials: TandoorCredentials) {
        val newClient = attach(TandoorClient(credentials))
        client = newClient
        settings.saveTandoorCredentials(credentials)
        updateCoilImageLoader(newClient)
    }

    /**
     * Applies new timeout settings to [client]. If this replaces the HTTP clients,
     * the image loader is rebuilt too, otherwise it would keep using the closed
     * client and no image request would reach the server anymore.
     */
    fun configureTimeouts(client: TandoorClient, settings: TandoorTimeoutSettings) {
        if(client.configureTimeouts(settings)) updateCoilImageLoader(client)
    }

    /** Drop client and wipe persisted credentials */
    @OptIn(DelicateCoilApi::class)
    fun signOut() {
        client = null
        settings.saveTandoorCredentials(null)
        // cached recipes etc. belong to the signed-out account
        responseCache?.let { cache -> scope.launch { cache.clear() } }
        // setSafe can only be used once and we *need* to clear / replace it here
        SingletonImageLoader.setUnsafe { context -> ImageLoader(context) }
    }

    @OptIn(DelicateCoilApi::class, ExperimentalCoilApi::class)
    private fun updateCoilImageLoader(client: TandoorClient) {
        val httpClient = client.httpClient
        // setSafe can only be used once, but we can update mtls later on. Disk Cache should persist
        SingletonImageLoader.setUnsafe { context ->
            ImageLoader.Builder(context)
                .components { add(KtorNetworkFetcherFactory(httpClient = httpClient)) }
                .build()
        }
    }
}
