package com.leaseting.parkingterminal.ui

import com.leaseting.parkingterminal.data.parking.DefaultParkingRepository
import com.leaseting.parkingterminal.data.parking.remote.ParkingApi
import com.leaseting.parkingterminal.domain.auth.Attendant
import com.leaseting.parkingterminal.domain.auth.AuthRepository
import com.leaseting.parkingterminal.domain.auth.SessionState
import com.leaseting.parkingterminal.domain.auth.SignInResult
import com.leaseting.parkingterminal.domain.card.CardReader
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.printing.EntryStub
import com.leaseting.parkingterminal.domain.printing.ExitReceipt
import com.leaseting.parkingterminal.domain.printing.PrintResult
import com.leaseting.parkingterminal.domain.printing.StubPrinter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.rules.ExternalResource
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

/**
 * A working gate with a faked API: the real repository, over real HTTP, against
 * the bodies in `docs/api-needs.md`.
 *
 * Responses are served in the order they are enqueued. [open] has already used
 * one for the shift.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeGate : ExternalResource() {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val server = MockWebServer()

    val printer = FakeStubPrinter()
    val cardReader = FakeCardReader()
    lateinit var repository: ParkingRepository
        private set

    override fun before() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.start()
    }

    override fun after() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    /** Opens the shift every transaction hangs off. */
    suspend fun open() {
        repository = DefaultParkingRepository(
            parkingApi = Retrofit.Builder()
                .baseUrl(server.url("/api/v1/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(ParkingApi::class.java),
            json = json,
            ioDispatcher = Dispatchers.Unconfined,
            sessionState = MutableStateFlow(SessionState.Restoring),
            externalScope = CoroutineScope(Dispatchers.Unconfined),
        )
        respond(SHIFT_JSON)
        repository.refreshShift()
        takeRequest()
    }

    fun respond(data: String) = server.enqueue(
        MockResponse().setBody("""{"statusCode":200,"message":"Success","data":$data}"""),
    )

    fun refuse(code: Int, message: String) = server.enqueue(
        MockResponse().setResponseCode(code)
            .setBody("""{"statusCode":$code,"message":"$message"}"""),
    )

    /** The next request the API received. Fails, rather than hangs, when none arrives. */
    fun takeRequest(): RecordedRequest =
        checkNotNull(server.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "No request reached the API"
        }

    val requestCount: Int
        get() = server.requestCount

    fun signedIn(vararg permissions: String): AuthRepository = object : AuthRepository {
        override val sessionState = MutableStateFlow<SessionState>(
            SessionState.SignedIn(
                Attendant("user-1", "Ana Reyes", "ana@example.com", permissions.toSet()),
            ),
        )

        override suspend fun signIn(email: String, password: String) = SignInResult.Success

        override suspend fun signOut() = Unit
    }

    companion object {
        const val PASS_ID = "pass-1"

        private const val REQUEST_TIMEOUT_SECONDS = 5L

        const val SHIFT_JSON = """
            {
              "id": "shift-1",
              "status": "OPEN",
              "openedAt": "2026-11-30T00:00:00.000Z",
              "terminalId": "term-1",
              "terminalName": "Basement Gate",
              "propertyId": "prop-1",
              "propertyName": "Chugasco"
            }
        """

        const val CATALOG_JSON = """
            {
              "terminals": [],
              "vehicleTypes": [{ "id": "veh-1", "name": "Car", "isArchived": false }]
            }
        """

        /** A session as every session route returns it. */
        fun sessionJson(
            passId: String? = null,
            status: String = "OPEN",
            fee: String? = null,
        ) = """
            {
              "id": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "status": "$status",
              "entryAt": "2026-11-30T01:20:00.000Z",
              "terminalName": "Basement Gate",
              "vehicleTypeName": "Car",
              "ratePlanName": null,
              "feeAmount": ${fee.quoted()},
              "amountTendered": ${fee.quoted()},
              "changeGiven": ${fee?.let { "0.00" }.quoted()},
              "entryAttendantDisplayName": "Ana Reyes",
              "passId": ${passId.quoted()}
            }
        """

        fun String?.quoted(): String = this?.let { "\"$it\"" } ?: "null"
    }
}

class FakeStubPrinter : StubPrinter {
    val stubs = mutableListOf<EntryStub>()
    val receipts = mutableListOf<ExitReceipt>()

    override val isReady = true

    override suspend fun printEntryStub(stub: EntryStub): PrintResult {
        stubs += stub
        return PrintResult.Sent
    }

    override suspend fun printExitReceipt(receipt: ExitReceipt): PrintResult {
        receipts += receipt
        return PrintResult.Sent
    }
}

class FakeCardReader : CardReader {
    override val isReady = MutableStateFlow(true)
    override val taps = MutableSharedFlow<String>(extraBufferCapacity = 1)

    fun tap(cardUid: String) {
        taps.tryEmit(cardUid)
    }
}
