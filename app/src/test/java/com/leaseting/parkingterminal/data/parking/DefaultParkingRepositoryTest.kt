package com.leaseting.parkingterminal.data.parking

import com.leaseting.parkingterminal.data.parking.remote.ParkingApi
import com.leaseting.parkingterminal.domain.auth.Attendant
import com.leaseting.parkingterminal.domain.auth.SessionState
import com.leaseting.parkingterminal.domain.parking.ExitPayment
import com.leaseting.parkingterminal.domain.parking.ParkingFailure
import com.leaseting.parkingterminal.domain.parking.ParkingPass
import com.leaseting.parkingterminal.domain.parking.ParkingRepository
import com.leaseting.parkingterminal.domain.parking.ParkingResult
import com.leaseting.parkingterminal.domain.parking.ParkingSessionStatus
import com.leaseting.parkingterminal.domain.parking.PaymentDestination
import com.leaseting.parkingterminal.domain.parking.PaymentMethod
import com.leaseting.parkingterminal.domain.parking.RateQuote
import com.leaseting.parkingterminal.domain.parking.ShiftState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/**
 * The gate loop, driven through real HTTP.
 *
 * The cases that matter here are the ones that decide money and paper: that the
 * terminal sends the shift it actually holds, that it never invents a fee, and
 * that a rejection from leaseting-api reaches the guard in the API's own words
 * rather than as a shrug.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultParkingRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var parkingApi: ParkingApi

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        parkingApi = Retrofit.Builder()
            .baseUrl(server.url("/api/v1/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ParkingApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `reports no shift when the attendant holds none`() = runTest {
        server.enqueue(envelope("null"))
        val repository = repository()

        val result = repository.refreshShift()

        assertTrue(result is ParkingResult.Success)
        assertNull((result as ParkingResult.Success).value)
        assertEquals(ShiftState.None, repository.shiftState.value)
    }

    @Test
    fun `restores the shift a restarted handheld already holds`() = runTest {
        server.enqueue(envelope(OPEN_SHIFT_JSON))
        val repository = repository()

        repository.refreshShift()

        val state = repository.shiftState.value
        assertTrue(state is ShiftState.Open)
        assertEquals("shift-1", (state as ShiftState.Open).shift.id)
        assertEquals("Basement", state.shift.terminalName)
    }

    @Test
    fun `a declared shift is not somewhere transactions can be recorded`() = runTest {
        server.enqueue(envelope(OPEN_SHIFT_JSON.replace("\"OPEN\"", "\"DECLARED\"")))
        val repository = repository()

        repository.refreshShift()

        assertEquals(ShiftState.None, repository.shiftState.value)
    }

    @Test
    fun `opening a shift publishes it to every screen`() = runTest {
        server.enqueue(envelope(OPEN_SHIFT_JSON))
        server.enqueue(envelope(CATALOG_JSON))
        val repository = repository()

        repository.openShift("term-1")

        assertTrue(repository.shiftState.value is ShiftState.Open)
        assertEquals("""{"terminalId":"term-1"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `records an entry against the shift the terminal holds`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(OPEN_SESSION_JSON))

        val result = repository.recordEntry(vehicleTypeId = "veh-1", plateNumber = " abc 1234 ")

        assertTrue(result is ParkingResult.Success)
        assertEquals("A3KD9MPQ", (result as ParkingResult.Success).value.ticketCode)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"shiftId\":\"shift-1\""))
        assertTrue(body.contains("\"vehicleTypeId\":\"veh-1\""))
        // Trimmed, and sent as typed: the API owns the rest of the normalising.
        assertTrue(body.contains("\"plateNumber\":\"abc 1234\""))
    }

    @Test
    fun `refuses to record anything without an open shift`() = runTest {
        val repository = repository()

        val result = repository.recordEntry(vehicleTypeId = "veh-1", plateNumber = "ABC 1234")

        assertEquals(ParkingFailure.Conflict, (result as ParkingResult.Failure).reason)
        // Nothing was sent: a stub with no shift to hang off is not a request
        // worth making.
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `links a stay to the pass it was given`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(OPEN_SESSION_JSON.replace("\"id\"", "\"passId\": \"pass-1\", \"id\"")))

        val result = repository.recordEntry("veh-1", "ABC 1234", passId = "pass-1")

        assertEquals("pass-1", (result as ParkingResult.Success).value.passId)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"passId\":\"pass-1\""))
    }

    /** The API refuses fields it does not know, so an ordinary entry must not grow one. */
    @Test
    fun `sends no pass field on an ordinary entry`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(OPEN_SESSION_JSON))

        val result = repository.recordEntry("veh-1", "ABC 1234")

        assertNull((result as ParkingResult.Success).value.passId)
        assertTrue(!server.takeRequest().body.readUtf8().contains("passId"))
    }

    @Test
    fun `checks a plate at the property of the open shift`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            envelope(
                """{"plateKey":"ABC1234","reason":"lapsed","valid":false,"passId":"pass-1",
                "holderName":"Maria Santos","paidUntil":"2026-10-31"}""",
            ),
        )

        val pass = (repository.checkPlate(" ABC 1234 ") as ParkingResult.Success).value

        assertEquals(
            ParkingPass("pass-1", false, "ABC 1234", "Maria Santos", LocalDate.of(2026, 10, 31)),
            pass,
        )
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/v1/parking-passes/plate-check", url.encodedPath)
        assertEquals("prop-1", url.queryParameter("propertyId"))
        assertEquals("ABC 1234", url.queryParameter("plate"))
    }

    @Test
    fun `treats a pass answer it does not know as no pass`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope("""{"reason":"suspended","passId":"pass-1"}"""))

        assertNull((repository.checkPlate("ABC 1234") as ParkingResult.Success).value)
    }

    @Test
    fun `looks a card up by its uid`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            envelope(
                """{"cardUid":"490FA779","reason":"valid","valid":true,"passId":"pass-1",
                "plateDisplay":"ABC 1234","holderName":"Maria Santos","paidUntil":"2026-12-31"}""",
            ),
        )

        val pass = (repository.checkCard("490FA779") as ParkingResult.Success).value

        assertEquals(
            ParkingPass("pass-1", true, "ABC 1234", "Maria Santos", LocalDate.of(2026, 12, 31)),
            pass,
        )
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/v1/parking-passes/card-check", url.encodedPath)
        assertEquals("prop-1", url.queryParameter("propertyId"))
        assertEquals("490FA779", url.queryParameter("cardUid"))
    }

    @Test
    fun `answers a card that is not a 4 byte uid without asking the API`() = runTest {
        val repository = repositoryWithOpenShift()
        val requests = server.requestCount

        val checked = repository.checkCard("04A1B2C3D4E5F6")
        val linked = repository.linkCard("pass-1", "04A1B2C3D4E5F6")

        assertNull((checked as ParkingResult.Success).value)
        assertEquals(ParkingFailure.Rejected, (linked as ParkingResult.Failure).reason)
        assertEquals(requests, server.requestCount)
    }

    @Test
    fun `puts a card on a pass`() = runTest {
        val repository = repository()
        server.enqueue(envelope("""{"passId":"pass-1","cardUid":"490FA779"}"""))

        val result = repository.linkCard("pass-1", "490FA779")

        assertTrue(result is ParkingResult.Success)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/parking-passes/pass-1/card", request.path)
        assertEquals("""{"cardUid":"490FA779"}""", request.body.readUtf8())
    }

    @Test
    fun `scopes the in-park list to the terminal being worked`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope("[]"))

        repository.openSessions()

        val path = server.takeRequest().path.orEmpty()
        assertTrue(path.contains("terminalId=term-1"))
    }

    @Test
    fun `searches for a plate across every gate`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope("[$OPEN_SESSION_JSON]"))

        val result = repository.openSessions(plate = " 1234 ")

        assertTrue(result is ParkingResult.Success)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(path.contains("plate=1234"))
        // A stub lost on a vehicle that entered elsewhere still has to be found.
        assertTrue(!path.contains("terminalId"))
    }

    @Test
    fun `resolves a scanned code through the dash and case a stub is printed with`() = runTest {
        val repository = repository()
        server.enqueue(envelope(OPEN_SESSION_JSON))

        repository.findByTicketCode("a3kd-9mpq\n")

        assertTrue(server.takeRequest().path.orEmpty().endsWith("/parking/sessions/by-code/A3KD9MPQ"))
    }

    @Test
    fun `answers a malformed scan without asking the API`() = runTest {
        val repository = repository()

        val result = repository.findByTicketCode("!!")

        assertEquals(ParkingFailure.NotFound, (result as ParkingResult.Failure).reason)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `takes the fee from the API rather than computing one`() = runTest {
        val repository = repository()
        server.enqueue(envelope(FEE_QUOTE_JSON))

        val result = repository.previewFee("sess-1")

        val quote = (result as ParkingResult.Success).value
        assertEquals(BigDecimal("150.00"), quote.feeAmount)
        assertEquals(150, quote.stayMinutes)
        assertEquals(15, quote.graceMinutes)
        assertEquals("Hourly", quote.ratePlanName)
        // An API from before best rate quotes the one plan it charges.
        assertNull(quote.bestRate)
        assertTrue(quote.quotes.isEmpty())
    }

    @Test
    fun `reads the best rate and every other live plan off the preview`() = runTest {
        val repository = repository()
        server.enqueue(envelope(BEST_RATE_QUOTE_JSON))

        val quote = (repository.previewFee("sess-1") as ParkingResult.Success).value

        assertEquals("Daily", quote.ratePlanName)
        assertEquals(BigDecimal("1200.00"), quote.feeAmount)
        assertEquals(RateQuote("plan-daily", "Daily", BigDecimal("1200.00")), quote.bestRate)
        assertEquals(listOf("Daily", "Every 7 days", "Hourly"), quote.quotes.map { it.ratePlanName })
        assertEquals(BigDecimal("3500.00"), quote.quotes.last().feeAmount)
    }

    @Test
    fun `asks for the payment destinations of the shift it holds`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            envelope("""[{"id":"dest-1","displayName":"GCash 0917","type":"EWALLET","providerName":"GCash"}]"""),
        )

        val destinations = (repository.paymentDestinations() as ParkingResult.Success).value

        assertEquals(listOf(PaymentDestination("dest-1", "GCash 0917", "GCash")), destinations)
        assertEquals("/api/v1/parking/shifts/shift-1/payment-destinations", server.takeRequest().path)
    }

    @Test
    fun `sends a cash exit at the best rate as every API version accepts it`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(PAID_SESSION_JSON))

        val paid = (repository.payExit("sess-1", ExitPayment.Cash(BigDecimal("200"))) as ParkingResult.Success).value

        assertEquals("""{"shiftId":"shift-1","amountTendered":"200"}""", server.takeRequest().body.readUtf8())
        // A session from an API that predates non-cash exits was paid in cash.
        assertEquals(PaymentMethod.CASH, paid.paymentMethod)
        assertNull(paid.paymentDestinationName)
    }

    @Test
    fun `sends the switched plan and the non-cash proof, never a fee`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(NON_CASH_SESSION_JSON))

        val result = repository.payExit(
            sessionId = "sess-1",
            payment = ExitPayment.NonCash(
                amount = BigDecimal("3500.00"),
                destinationId = "dest-1",
                referenceLast4 = "K9X2",
                reference = "  1029 3847 K9X2 ",
            ),
            ratePlanId = "plan-hourly",
        )

        assertEquals(
            """{"shiftId":"shift-1","amountTendered":"3500.00","ratePlanId":"plan-hourly",""" +
                """"method":"ONLINE","destinationId":"dest-1","referenceLast4":"K9X2",""" +
                """"reference":"1029 3847 K9X2"}""",
            server.takeRequest().body.readUtf8(),
        )
        val paid = (result as ParkingResult.Success).value
        assertEquals(PaymentMethod.ONLINE, paid.paymentMethod)
        assertEquals("GCash 0917", paid.paymentDestinationName)
        assertEquals("K9X2", paid.paymentReferenceLast4)
        assertEquals("Hourly", paid.ratePlanName)
    }

    @Test
    fun `keeps the shift's non-cash apart from the drawer`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            envelope(
                """
                {"shiftId":"shift-1","entryCount":24,"paidExitCount":19,"expectedCash":"1850.00",
                "nonCashTotal":"650.00","nonCash":[
                {"destinationId":"dest-1","destinationName":"GCash 0917","exits":3,"amount":"450.00"},
                {"destinationId":"dest-2","destinationName":"Maya 0918","exits":1,"amount":"200.00"}]}
                """,
            ),
        )

        val summary = (repository.shiftSummary() as ParkingResult.Success).value

        assertEquals(BigDecimal("1850.00"), summary.expectedCash)
        assertEquals(BigDecimal("650.00"), summary.nonCashTotal)
        assertEquals(listOf("GCash 0917" to 3, "Maya 0918" to 1), summary.nonCash.map { it.destinationName to it.exits })
        assertEquals(BigDecimal("450.00"), summary.nonCash.first().amount)
    }

    @Test
    fun `reads a summary from before non-cash exits as all cash`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope("""{"shiftId":"shift-1","entryCount":2,"paidExitCount":1,"expectedCash":"150.00"}"""))

        val summary = (repository.shiftSummary() as ParkingResult.Success).value

        assertEquals(BigDecimal("150.00"), summary.expectedCash)
        assertEquals(0, summary.nonCashTotal.signum())
        assertTrue(summary.nonCash.isEmpty())
    }

    @Test
    fun `posts cash against the API fee and never sends a fee of its own`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(PAID_SESSION_JSON))

        val result = repository.payExit("sess-1", ExitPayment.Cash(BigDecimal("200")))

        val paid = (result as ParkingResult.Success).value
        assertEquals(ParkingSessionStatus.PAID, paid.status)
        assertEquals(BigDecimal("50.00"), paid.changeGiven)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"shiftId\":\"shift-1\""))
        assertTrue(body.contains("\"amountTendered\":\"200\""))
        assertTrue(!body.contains("feeAmount"))
    }

    /**
     * The receipt names whoever the API recorded as collecting, which is not
     * always whoever booked the vehicle in. A shift change mid-stay is exactly
     * when those two differ, and the paper has to show the second one.
     */
    @Test
    fun `carries both attendant names off a paid exit`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(PAID_SESSION_JSON))

        val paid = (repository.payExit("sess-1", ExitPayment.Cash(BigDecimal("200"))) as ParkingResult.Success).value

        assertEquals("Ana Reyes", paid.entryAttendantName)
        assertEquals("Rico Delgado", paid.exitAttendantName)
    }

    @Test
    fun `has no collecting attendant while the stay is still open`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(OPEN_SESSION_JSON))

        val open = (repository.recordEntry("veh-1", "ABC 1234") as ParkingResult.Success).value

        assertEquals("Ana Reyes", open.entryAttendantName)
        assertNull(open.exitAttendantName)
    }

    @Test
    fun `passes the API's own rejection through to the guard`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"statusCode":400,"message":"Cash tendered is less than the 150.00 fee","error":"Bad Request"}""",
            ),
        )

        val result = repository.payExit("sess-1", ExitPayment.Cash(BigDecimal("100")))

        val failure = result as ParkingResult.Failure
        assertEquals(ParkingFailure.Rejected, failure.reason)
        assertEquals("Cash tendered is less than the 150.00 fee", failure.message)
    }

    @Test
    fun `flattens a validation error list into one line`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"statusCode":400,"message":["plateNumber must be longer","shiftId must be a UUID"],"error":"Bad Request"}""",
            ),
        )

        val result = repository.recordEntry("veh-1", "A")

        assertEquals(
            "plateNumber must be longer shiftId must be a UUID",
            (result as ParkingResult.Failure).message,
        )
    }

    @Test
    fun `reads a double collection as a conflict, not a failure to retry`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """{"statusCode":409,"message":"This stub has already been paid","error":"Conflict"}""",
            ),
        )

        val result = repository.payExit("sess-1", ExitPayment.Cash(BigDecimal("200")))

        assertEquals(ParkingFailure.Conflict, (result as ParkingResult.Failure).reason)
    }

    @Test
    fun `reports an unreachable gate as unreachable`() = runTest {
        val repository = repository()
        server.enqueue(MockResponse().apply { socketPolicy = SocketPolicy.DISCONNECT_AT_START })

        val result = repository.previewFee("sess-1")

        assertEquals(ParkingFailure.Unreachable, (result as ParkingResult.Failure).reason)
    }

    @Test
    fun `declaring closes the shift on the handheld`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(DECLARED_SHIFT_JSON))

        val result = repository.declareShift(BigDecimal("1830"), "  short by 20  ")

        val shift = (result as ParkingResult.Success).value
        assertEquals(BigDecimal("1850.00"), shift.expectedCash)
        assertEquals(BigDecimal("1830.00"), shift.declaredCash)
        assertEquals(ShiftState.None, repository.shiftState.value)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"declaredCash\":\"1830\""))
        assertTrue(body.contains("\"note\":\"short by 20\""))
    }

    @Test
    fun `drops the shift when the session ends`() = runTest {
        val sessionState = MutableStateFlow<SessionState>(
            SessionState.SignedIn(
                com.leaseting.parkingterminal.domain.auth.Attendant("u1", "Guard", "g@x.com"),
            ),
        )
        server.enqueue(envelope(OPEN_SHIFT_JSON))
        val repository = repository(sessionState)
        repository.refreshShift()
        assertTrue(repository.shiftState.value is ShiftState.Open)

        // Covers the involuntary kind too: UnauthorizedInterceptor clears the
        // session on a revoked token, and the till must not survive it.
        sessionState.value = SessionState.SignedOut

        assertEquals(ShiftState.Unknown, repository.shiftState.value)
    }

    // --- What is kept between calls, and what never is

    @Test
    fun `serves the catalog from memory for five minutes`() = runTest {
        val clock = TestTimeSource()
        val repository = repository(timeSource = clock)
        server.enqueue(envelope(CATALOG_JSON))
        server.enqueue(envelope(CATALOG_JSON))

        repository.loadCatalog()
        clock += 4.minutes
        val remembered = repository.loadCatalog()

        assertEquals(1, server.requestCount)
        assertEquals("Basement", (remembered as ParkingResult.Success).value.terminals.single().name)

        clock += 1.minutes
        repository.loadCatalog()

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `asks the API for the catalog when told to refresh`() = runTest {
        val repository = repository()
        server.enqueue(envelope(CATALOG_JSON))
        server.enqueue(envelope(CATALOG_JSON))

        repository.loadCatalog()
        repository.loadCatalog(refresh = true)

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `keeps no catalog the API failed to send`() = runTest {
        val repository = repository()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(envelope(CATALOG_JSON))

        assertTrue(repository.loadCatalog() is ParkingResult.Failure)
        assertTrue(repository.loadCatalog() is ParkingResult.Success)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `screens that ask for the catalog together share one request`() = runTest {
        val repository = repository()
        // Two answers queued, so a second request would be counted rather than hang.
        server.enqueue(envelope(CATALOG_JSON))
        server.enqueue(envelope(CATALOG_JSON))

        val first = async { repository.loadCatalog() }
        val second = async { repository.loadCatalog() }

        assertTrue(first.await() is ParkingResult.Success)
        assertTrue(second.await() is ParkingResult.Success)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `reads the catalog again when a shift starts`() = runTest {
        val repository = repository()
        server.enqueue(envelope(CATALOG_JSON))
        repository.loadCatalog()
        server.takeRequest()

        server.enqueue(envelope(OPEN_SHIFT_JSON))
        server.enqueue(envelope(CATALOG_JSON))
        repository.openShift("term-1")

        assertTrue(server.takeRequest().path.orEmpty().endsWith("/parking/shifts"))
        // In the background, so waited for rather than assumed.
        val refresh = server.takeRequest(5, TimeUnit.SECONDS)
        assertTrue(refresh?.path.orEmpty().endsWith("/parking/catalog"))

        // That read is the one the gate's screens are then served.
        repository.loadCatalog()
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `forgets the catalog when the session ends`() = runTest {
        val sessionState = MutableStateFlow<SessionState>(
            SessionState.SignedIn(Attendant("u1", "Guard", "g@x.com")),
        )
        val repository = repository(sessionState)
        server.enqueue(envelope(CATALOG_JSON))
        server.enqueue(envelope(CATALOG_JSON))
        repository.loadCatalog()

        // The next guard to sign in may work for another organization.
        sessionState.value = SessionState.SignedOut
        repository.loadCatalog()

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `asks the API about a pass every time, however recently it said valid`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(passCheck(reason = "valid", paidUntil = "2026-12-31")))
        server.enqueue(envelope(passCheck(reason = "lapsed", paidUntil = "2026-09-06")))

        val first = (repository.checkPlate("ABC 1234") as ParkingResult.Success).value
        val second = (repository.checkPlate("ABC 1234") as ParkingResult.Success).value

        assertTrue(first!!.isValid)
        // The pass lapsed between two visits. The second answer is the one that counts.
        assertFalse(second!!.isValid)
        assertEquals(2, server.requestCount - SHIFT_REQUESTS)
    }

    @Test
    fun `asks the API about a card every time, however recently it said valid`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope(passCheck(reason = "valid", paidUntil = "2026-12-31")))
        server.enqueue(envelope(passCheck(reason = "lapsed", paidUntil = "2026-09-06")))

        val first = (repository.checkCard("490FA779") as ParkingResult.Success).value
        val second = (repository.checkCard("490FA779") as ParkingResult.Success).value

        assertTrue(first!!.isValid)
        assertFalse(second!!.isValid)
        assertEquals(2, server.requestCount - SHIFT_REQUESTS)
    }

    @Test
    fun `asks the API for the fee every time`() = runTest {
        val repository = repository()
        server.enqueue(envelope(FEE_QUOTE_JSON))
        server.enqueue(envelope(FEE_QUOTE_JSON.replace("150.00", "200.00")))

        val first = (repository.previewFee("sess-1") as ParkingResult.Success).value
        val second = (repository.previewFee("sess-1") as ParkingResult.Success).value

        assertEquals(BigDecimal("150.00"), first.feeAmount)
        // The stay crossed into the next billing increment in between.
        assertEquals(BigDecimal("200.00"), second.feeAmount)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `asks the API for the vehicles in the park every time`() = runTest {
        val repository = repositoryWithOpenShift()
        server.enqueue(envelope("[$OPEN_SESSION_JSON]"))
        server.enqueue(envelope("[]"))

        val first = (repository.openSessions() as ParkingResult.Success).value
        val second = (repository.openSessions() as ParkingResult.Success).value

        assertEquals(1, first.size)
        // It left by another gate in between.
        assertTrue(second.isEmpty())
        assertEquals(2, server.requestCount - SHIFT_REQUESTS)
    }

    private fun TestScope.repository(
        sessionState: MutableStateFlow<SessionState> = MutableStateFlow(SessionState.Restoring),
        timeSource: TimeSource = TimeSource.Monotonic,
    ): ParkingRepository = DefaultParkingRepository(
        parkingApi = parkingApi,
        json = json,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        sessionState = sessionState,
        externalScope = TestScope(UnconfinedTestDispatcher(testScheduler)),
        timeSource = timeSource,
    )

    /** What plate-check and card-check answer for a pass. */
    private fun passCheck(reason: String, paidUntil: String) = """
        {"reason":"$reason","valid":${reason == "valid"},"passId":"pass-1",
        "plateDisplay":"ABC 1234","holderName":"Maria Santos","paidUntil":"$paidUntil"}
    """

    /** A repository that already holds shift-1 at term-1, as a working gate does. */
    private suspend fun TestScope.repositoryWithOpenShift(): ParkingRepository {
        server.enqueue(envelope(OPEN_SHIFT_JSON))
        return repository().also {
            it.refreshShift()
            server.takeRequest()
        }
    }

    private fun envelope(data: String) = MockResponse()
        .setResponseCode(200)
        .setBody("""{"statusCode":200,"message":"Success","data":$data}""")

    private companion object {
        /** The one request [repositoryWithOpenShift] makes before a test starts. */
        const val SHIFT_REQUESTS = 1

        const val CATALOG_JSON = """
            {
              "terminals": [
                {
                  "id": "term-1",
                  "name": "Basement",
                  "isActive": true,
                  "propertyId": "prop-1",
                  "propertyName": "Brickstone",
                  "propertyIsArchived": false
                }
              ],
              "vehicleTypes": [{ "id": "veh-1", "name": "Car", "isArchived": false }]
            }
        """

        const val OPEN_SHIFT_JSON = """
            {
              "id": "shift-1",
              "status": "OPEN",
              "openedAt": "2026-09-07T06:00:00.000Z",
              "terminalId": "term-1",
              "terminalName": "Basement",
              "propertyId": "prop-1",
              "propertyName": "Brickstone"
            }
        """

        const val DECLARED_SHIFT_JSON = """
            {
              "id": "shift-1",
              "status": "DECLARED",
              "openedAt": "2026-09-07T06:00:00.000Z",
              "terminalId": "term-1",
              "terminalName": "Basement",
              "propertyId": "prop-1",
              "propertyName": "Brickstone",
              "expectedCash": "1850.00",
              "declaredCash": "1830.00"
            }
        """

        const val OPEN_SESSION_JSON = """
            {
              "id": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "status": "OPEN",
              "entryAt": "2026-09-07T02:00:00.000Z",
              "terminalName": "Basement",
              "vehicleTypeName": "Car",
              "entryAttendantDisplayName": "Ana Reyes",
              "exitAttendantDisplayName": null
            }
        """

        const val PAID_SESSION_JSON = """
            {
              "id": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "status": "PAID",
              "entryAt": "2026-09-07T02:00:00.000Z",
              "exitAt": "2026-09-07T04:30:00.000Z",
              "terminalName": "Basement",
              "vehicleTypeName": "Car",
              "ratePlanName": "Hourly",
              "feeAmount": "150.00",
              "amountTendered": "200.00",
              "changeGiven": "50.00",
              "entryAttendantDisplayName": "Ana Reyes",
              "exitAttendantDisplayName": "Rico Delgado"
            }
        """

        const val NON_CASH_SESSION_JSON = """
            {
              "id": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "status": "PAID",
              "entryAt": "2026-09-07T02:00:00.000Z",
              "exitAt": "2026-09-09T22:00:00.000Z",
              "terminalName": "Basement",
              "vehicleTypeName": "Car",
              "ratePlanName": "Hourly",
              "feeAmount": "3500.00",
              "amountTendered": "3500.00",
              "changeGiven": "0.00",
              "entryAttendantDisplayName": "Ana Reyes",
              "exitAttendantDisplayName": "Rico Delgado",
              "ratePlanOverridden": true,
              "paymentMethod": "ONLINE",
              "paymentDestinationId": "dest-1",
              "paymentDestinationName": "GCash 0917",
              "paymentReferenceLast4": "K9X2",
              "paymentReference": "1029 3847 K9X2"
            }
        """

        /** A 70-hour stay: Daily is the best rate, and two dearer plans are quoted. */
        const val BEST_RATE_QUOTE_JSON = """
            {
              "sessionId": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "vehicleTypeName": "Car",
              "entryAt": "2026-09-07T00:00:00.000Z",
              "quotedAt": "2026-09-09T22:00:00.000Z",
              "stayMinutes": 4200,
              "billedMinutes": 4320,
              "graceMinutes": 0,
              "ratePlanId": "plan-daily",
              "ratePlanName": "Daily",
              "feeAmount": "1200.00",
              "bestRate": { "ratePlanId": "plan-daily", "ratePlanName": "Daily", "feeAmount": "1200.00" },
              "quotes": [
                { "ratePlanId": "plan-daily", "ratePlanName": "Daily", "feeAmount": "1200.00" },
                { "ratePlanId": "plan-weekly", "ratePlanName": "Every 7 days", "feeAmount": "2000.00" },
                { "ratePlanId": "plan-hourly", "ratePlanName": "Hourly", "feeAmount": "3500.00" }
              ],
              "ratePlanOverridden": false,
              "passId": null
            }
        """

        const val FEE_QUOTE_JSON = """
            {
              "sessionId": "sess-1",
              "ticketCode": "A3KD9MPQ",
              "plateNumber": "ABC 1234",
              "vehicleTypeName": "Car",
              "entryAt": "2026-09-07T02:00:00.000Z",
              "quotedAt": "2026-09-07T04:30:00.000Z",
              "stayMinutes": 150,
              "billedMinutes": 135,
              "graceMinutes": 15,
              "ratePlanName": "Hourly",
              "feeAmount": "150.00"
            }
        """
    }
}
