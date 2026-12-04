package com.leaseting.parkingterminal.di

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.leaseting.parkingterminal.BuildConfig
import com.leaseting.parkingterminal.core.network.BearerAuthInterceptor
import com.leaseting.parkingterminal.core.network.UnauthorizedInterceptor
import com.leaseting.parkingterminal.data.auth.DefaultAuthRepository
import com.leaseting.parkingterminal.data.auth.local.EncryptedSessionStore
import com.leaseting.parkingterminal.data.auth.local.SessionCipher
import com.leaseting.parkingterminal.data.auth.remote.AuthApi
import com.leaseting.parkingterminal.data.nfc.H10sCardReader
import com.leaseting.parkingterminal.data.parking.DefaultParkingRepository
import com.leaseting.parkingterminal.data.parking.remote.ParkingApi
import com.leaseting.parkingterminal.data.printing.H10sStubPrinter
import com.leaseting.parkingterminal.domain.auth.AuthRepository
import com.leaseting.parkingterminal.domain.card.CardReader
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.printing.StubPrinter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "session")

/**
 * The application's object graph, wired by hand.
 *
 * The terminal has one dependency chain — HTTP client, session store,
 * repository — and reading it top to bottom is worth more here than the
 * indirection an annotation processor would add. `AppContainer` is created once
 * by [com.leaseting.parkingterminal.ParkingTerminalApplication] and
 * lives as long as the process.
 */
interface AppContainer {
    val authRepository: AuthRepository
    val parkingRepository: ParkingRepository
    val stubPrinter: StubPrinter
    val cardReader: CardReader

    /**
     * Binds the vendor print service. Called once from
     * [com.leaseting.parkingterminal.ParkingTerminalApplication]: the binding is
     * process-wide and the SDK exposes no way to undo it.
     */
    fun bindPrinter()

    /**
     * Android delivers NFC tags to a resumed activity and nowhere else, so
     * [com.leaseting.parkingterminal.MainActivity] drives the reader from its
     * lifecycle.
     */
    fun startCardReader(activity: Activity)

    fun stopCardReader(activity: Activity)

    fun onCardIntent(intent: Intent)
}

class DefaultAppContainer(context: Context) : AppContainer {

    /**
     * Outlives any one screen: the session flow has to stay warm while the
     * guard moves between them, and sign-out has to finish even if the screen
     * that asked for it is gone.
     */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val json = Json {
        // leaseting-api grows fields the terminal does not read yet, and a new
        // one must never turn into a parse failure at a gate.
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private val sessionStore = EncryptedSessionStore(
        dataStore = context.applicationContext.dataStore,
        cipher = SessionCipher(keyAlias = SESSION_KEY_ALIAS),
        json = json,
    )

    /**
     * Built on first use, not with the graph. The graph is built on the main
     * thread before the first frame, and setting up TLS and the platform trust
     * store is the most expensive thing in it. Warmed on an IO thread below, so
     * the first request does not pay for it either.
     */
    private val okHttpClient by lazy {
        OkHttpClient.Builder()
            // OkHttp calls interceptors off the main thread, DataStore serves the
            // cached value after its first read, and the store decrypts an entry
            // once, so this touches neither disk nor the Keystore per request.
            .addInterceptor(BearerAuthInterceptor { runBlocking { sessionStore.currentSession()?.token } })
            .addInterceptor(UnauthorizedInterceptor { applicationScope.launch { sessionStore.clear() } })
            .apply {
                if (BuildConfig.DEBUG) {
                    addInterceptor(
                        HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BODY },
                    )
                }
            }
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    init {
        // Ready by the time the stored session is decrypted and the shift check goes out.
        applicationScope.launch(Dispatchers.IO) { okHttpClient }
    }

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        // A factory rather than the client, so building Retrofit does not build OkHttp.
        .callFactory { request -> okHttpClient.newCall(request) }
        .addConverterFactory(json.asConverterFactory(JSON_MEDIA_TYPE.toMediaType()))
        .build()

    override val authRepository: AuthRepository = DefaultAuthRepository(
        authApi = retrofit.create(AuthApi::class.java),
        sessionStore = sessionStore,
        ioDispatcher = Dispatchers.IO,
        externalScope = applicationScope,
    )

    override val parkingRepository: ParkingRepository = DefaultParkingRepository(
        parkingApi = retrofit.create(ParkingApi::class.java),
        json = json,
        ioDispatcher = Dispatchers.IO,
        // The shift belongs to whoever is signed in, so the repository watches
        // the session rather than waiting to be told a guard has gone.
        sessionState = authRepository.sessionState,
        externalScope = applicationScope,
    )

    private val h10sPrinter = H10sStubPrinter(
        context = context.applicationContext,
        ioDispatcher = Dispatchers.IO,
    )

    override val stubPrinter: StubPrinter = h10sPrinter

    override fun bindPrinter() = h10sPrinter.bind()

    private val h10sCardReader = H10sCardReader(context.applicationContext)

    override val cardReader: CardReader = h10sCardReader

    override fun startCardReader(activity: Activity) = h10sCardReader.start(activity)

    override fun stopCardReader(activity: Activity) = h10sCardReader.stop(activity)

    override fun onCardIntent(intent: Intent) = h10sCardReader.onIntent(intent)

    private companion object {
        const val SESSION_KEY_ALIAS = "leaseting_parking_terminal_session"
        const val JSON_MEDIA_TYPE = "application/json"

        /**
         * Gate networks are slow and occasionally absent. Long enough to ride out
         * a bad minute, short enough that a guard is not left holding a spinner.
         */
        const val TIMEOUT_SECONDS = 20L
    }
}
