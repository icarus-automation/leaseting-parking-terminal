package com.leaseting.parkingterminal.ui.exit

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.leaseting.parkingterminal.R
import com.leaseting.parkingterminal.domain.parking.FeeQuote
import com.leaseting.parkingterminal.domain.parking.ParkingSession
import com.leaseting.parkingterminal.domain.parking.ParkingSessionStatus
import com.leaseting.parkingterminal.domain.parking.PaymentDestination
import com.leaseting.parkingterminal.domain.parking.PaymentMethod
import com.leaseting.parkingterminal.domain.parking.RateQuote
import com.leaseting.parkingterminal.ui.components.ActionBar
import com.leaseting.parkingterminal.ui.components.CardDivider
import com.leaseting.parkingterminal.ui.components.CardTone
import com.leaseting.parkingterminal.ui.components.ConfirmationHeader
import com.leaseting.parkingterminal.ui.components.DetailRow
import com.leaseting.parkingterminal.ui.components.EmptyState
import com.leaseting.parkingterminal.ui.components.EyebrowLabel
import com.leaseting.parkingterminal.ui.components.LoadingState
import com.leaseting.parkingterminal.ui.components.PrimaryAction
import com.leaseting.parkingterminal.ui.components.ScreenColumn
import com.leaseting.parkingterminal.ui.components.SectionCard
import com.leaseting.parkingterminal.ui.components.TerminalBarAction
import com.leaseting.parkingterminal.ui.components.TerminalScaffold
import com.leaseting.parkingterminal.ui.format.formatAmount
import com.leaseting.parkingterminal.ui.format.formatDuration
import com.leaseting.parkingterminal.ui.format.formatTicketCode
import com.leaseting.parkingterminal.ui.format.formatTime
import com.leaseting.parkingterminal.ui.parking.userMessage
import com.leaseting.parkingterminal.ui.print.PrintState
import com.leaseting.parkingterminal.ui.print.PrintStatusRow
import com.leaseting.parkingterminal.ui.theme.LeasetingParkingTerminalTheme
import com.leaseting.parkingterminal.ui.theme.Sizes
import com.leaseting.parkingterminal.ui.theme.Spacing
import com.leaseting.parkingterminal.ui.theme.extendedColors
import com.leaseting.parkingterminal.ui.theme.motion
import com.leaseting.parkingterminal.ui.theme.swap
import java.math.BigDecimal
import java.time.Instant

/**
 * The money screen: what is owed, how it was paid, what goes back.
 *
 * There is no field for the fee. Every figure is the API's, shown as it stands:
 * the best rate first, and the other live plans as one tap each. The guard's
 * inputs are the plan, how the payer paid, and the cash or reference in hand.
 */
@Composable
fun ExitScreen(
    sessionId: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ExitViewModel = viewModel(factory = ExitViewModel.factory(sessionId)),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Held, so that a keystroke does not hand every card a new set of callbacks.
    val actions = remember(viewModel) {
        ExitActions(
            onCashChange = viewModel::onCashChange,
            onCashPreset = viewModel::onCashPreset,
            onPlanSelected = viewModel::onPlanSelected,
            onPaymentSelected = viewModel::onPaymentSelected,
            onReferenceLast4Change = viewModel::onReferenceLast4Change,
            onReferenceChange = viewModel::onReferenceChange,
            onRetryDestinations = viewModel::loadDestinations,
            onCollect = viewModel::onCollect,
            onRetryQuote = viewModel::loadQuote,
            onReprint = viewModel::printReceipt,
            onFailureShown = viewModel::onFailureShown,
        )
    }

    ExitScreen(
        uiState = uiState,
        actions = actions,
        onDone = onDone,
        modifier = modifier,
    )
}

/** Everything the guard can do on this screen. */
private class ExitActions(
    val onCashChange: (String) -> Unit = {},
    val onCashPreset: (BigDecimal) -> Unit = {},
    val onPlanSelected: (String?) -> Unit = {},
    val onPaymentSelected: (String?) -> Unit = {},
    val onReferenceLast4Change: (String) -> Unit = {},
    val onReferenceChange: (String) -> Unit = {},
    val onRetryDestinations: () -> Unit = {},
    val onCollect: () -> Unit = {},
    val onRetryQuote: () -> Unit = {},
    val onReprint: () -> Unit = {},
    val onFailureShown: () -> Unit = {},
)

@Composable
private fun ExitScreen(
    uiState: ExitUiState,
    actions: ExitActions,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val failureMessage = uiState.failure?.userMessage()
    val screenMotion = motion

    LaunchedEffect(failureMessage) {
        if (failureMessage != null) {
            snackbarHostState.showSnackbar(failureMessage)
            actions.onFailureShown()
        }
    }

    TerminalScaffold(
        title = stringResource(
            if (uiState.isPassExit) R.string.find_title else R.string.exit_title,
        ),
        snackbarHostState = snackbarHostState,
        modifier = modifier,
        actions = {
            TerminalBarAction(text = stringResource(R.string.action_done), onClick = onDone)
        },
        bottomBar = {
            if (uiState.stage == Stage.Collecting) {
                CollectBar(uiState = uiState, onCollect = actions.onCollect)
            }
        },
    ) { innerPadding ->
        ScreenColumn(innerPadding) {
            // Pricing, then collecting, then the receipt. Each replaces the last
            // in place, so the screen never appears to navigate somewhere new
            // while a driver is waiting at the barrier.
            AnimatedContent(
                targetState = uiState.stage,
                // Built when the screen changes, not on every keystroke.
                transitionSpec = { screenMotion.swap() },
                label = "exit",
            ) { stage ->
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.Gutter)) {
                    when (stage) {
                        Stage.Pricing -> LoadingState(
                            message = stringResource(R.string.exit_pricing),
                            fillHeight = false,
                        )

                        Stage.NoQuote -> EmptyState(
                            title = stringResource(R.string.exit_no_quote),
                            body = stringResource(R.string.exit_no_quote_body),
                            actionText = stringResource(R.string.action_retry),
                            onAction = actions.onRetryQuote,
                        )

                        Stage.Collecting -> uiState.quote?.let { quote ->
                            if (uiState.isPassExit) {
                                FeeCard(
                                    quote = quote,
                                    feeDue = uiState.feeDue,
                                    chargedPlanName = uiState.chargedPlanName,
                                )
                            } else {
                                CollectForm(quote = quote, uiState = uiState, actions = actions)
                            }
                        }

                        Stage.Paid -> uiState.paid?.let { paid ->
                            ReceiptCard(
                                session = paid,
                                printState = uiState.printState,
                                onReprint = actions.onReprint,
                            )
                            PrimaryAction(
                                text = stringResource(R.string.exit_next_vehicle),
                                onClick = onDone,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectForm(
    quote: FeeQuote,
    uiState: ExitUiState,
    actions: ExitActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Spacing.Gutter)) {
        // These cards take only what they draw, not the whole state: typing an
        // amount or a reference then leaves them alone.
        FeeCard(
            quote = quote,
            feeDue = uiState.feeDue,
            chargedPlanName = uiState.chargedPlanName,
        )

        val otherQuotes = remember(quote) { uiState.otherQuotes }
        quote.bestRate?.let { best ->
            RateCard(
                best = best,
                otherQuotes = otherQuotes,
                switchedPlan = uiState.switchedPlan,
                isCollecting = uiState.isCollecting,
                onPlanSelected = actions.onPlanSelected,
            )
        }

        SectionCard {
            EyebrowLabel(stringResource(R.string.exit_section_payment))
            PaymentChoice(
                canPayNonCash = uiState.canPayNonCash,
                destinations = uiState.destinations,
                selectedDestinationId = uiState.destinationId.takeIf { uiState.isNonCash },
                destinationsFailed = uiState.destinationsFailed,
                isCollecting = uiState.isCollecting,
                actions = actions,
            )

            if (uiState.isNonCash) {
                NonCashFields(uiState = uiState, actions = actions)
            } else {
                CashFields(uiState = uiState, actions = actions)
            }
        }
    }
}

/**
 * Taking the payment, always in reach: the fee, rate and payment cards are
 * taller than the handheld once the keyboard is up.
 */
@Composable
private fun CollectBar(uiState: ExitUiState, onCollect: () -> Unit, modifier: Modifier = Modifier) {
    ActionBar(modifier = modifier) {
        PrimaryAction(
            text = stringResource(
                when {
                    uiState.isPassExit -> R.string.exit_close_pass
                    uiState.isNonCash -> R.string.exit_confirm_non_cash
                    else -> R.string.exit_collect
                },
            ),
            onClick = onCollect,
            enabled = uiState.canCollect,
            isBusy = uiState.isCollecting,
        )
    }
}

/**
 * The best rate, and every other live plan one tap away. The guard switches only
 * when the payer asks for a particular plan; the API records the switch against
 * the shift either way.
 */
@Composable
private fun RateCard(
    best: RateQuote,
    otherQuotes: List<RateQuote>,
    switchedPlan: RateQuote?,
    isCollecting: Boolean,
    onPlanSelected: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bestLabel = stringResource(R.string.exit_best_rate, best.ratePlanName, formatAmount(best.feeAmount))

    SectionCard(modifier = modifier, verticalSpacing = Spacing.Small) {
        EyebrowLabel(stringResource(R.string.exit_section_rate))

        if (otherQuotes.isEmpty()) {
            Text(text = bestLabel, style = MaterialTheme.typography.titleMedium)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
                verticalArrangement = Arrangement.spacedBy(Spacing.Small),
            ) {
                ChoiceChip(
                    label = bestLabel,
                    selected = switchedPlan == null,
                    enabled = !isCollecting,
                    onClick = { onPlanSelected(null) },
                )
                otherQuotes.forEach { quote ->
                    ChoiceChip(
                        label = "${quote.ratePlanName} ${formatAmount(quote.feeAmount)}",
                        selected = switchedPlan?.ratePlanId == quote.ratePlanId,
                        enabled = !isCollecting,
                        onClick = { onPlanSelected(quote.ratePlanId) },
                    )
                }
            }
        }

        if (switchedPlan != null && switchedPlan.feeAmount > best.feeAmount) {
            Text(
                text = stringResource(R.string.exit_rate_switched),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Cash, or one of the property's payment destinations. Shown only when there is
 * a destination to pick and something to send it.
 */
@Composable
private fun PaymentChoice(
    canPayNonCash: Boolean,
    destinations: List<PaymentDestination>?,
    /** Null while the payer is on cash. */
    selectedDestinationId: String?,
    destinationsFailed: Boolean,
    isCollecting: Boolean,
    actions: ExitActions,
    modifier: Modifier = Modifier,
) {
    when {
        canPayNonCash -> FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
            verticalArrangement = Arrangement.spacedBy(Spacing.Small),
        ) {
            ChoiceChip(
                label = stringResource(R.string.exit_pay_cash),
                selected = selectedDestinationId == null,
                enabled = !isCollecting,
                onClick = { actions.onPaymentSelected(null) },
            )
            destinations.orEmpty().forEach { destination ->
                ChoiceChip(
                    label = destination.displayName,
                    selected = selectedDestinationId == destination.id,
                    enabled = !isCollecting,
                    onClick = { actions.onPaymentSelected(destination.id) },
                )
            }
        }

        destinationsFailed -> TextButton(
            onClick = actions.onRetryDestinations,
            modifier = modifier.height(Sizes.MinimumTouchTarget),
        ) {
            Text(stringResource(R.string.exit_destinations_failed))
        }
    }
}

@Composable
private fun CashFields(uiState: ExitUiState, actions: ExitActions) {
    val fee = uiState.feeDue ?: BigDecimal.ZERO

    OutlinedTextField(
        value = uiState.cashInput,
        onValueChange = actions.onCashChange,
        label = { Text(stringResource(R.string.exit_cash_label)) },
        singleLine = true,
        isError = uiState.isShortTender,
        supportingText = if (uiState.isShortTender) {
            { Text(stringResource(R.string.exit_cash_short)) }
        } else {
            null
        },
        enabled = !uiState.isCollecting,
        shape = MaterialTheme.shapes.small,
        textStyle = MaterialTheme.typography.headlineSmall,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal,
            imeAction = ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth(),
    )

    // The notes a driver actually hands over at a Manila gate, plus the
    // exact fee for the common case where they have counted it out.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
        verticalArrangement = Arrangement.spacedBy(Spacing.Small),
    ) {
        CashChip(
            label = stringResource(R.string.exit_cash_exact),
            onClick = { actions.onCashPreset(fee) },
        )
        CASH_PRESETS
            .filter { it > fee }
            .forEach { amount ->
                CashChip(
                    label = formatAmount(amount),
                    onClick = { actions.onCashPreset(amount) },
                )
            }
    }

    CardDivider()

    AmountRow(
        label = stringResource(R.string.exit_change_label),
        value = formatAmount(uiState.change ?: BigDecimal.ZERO),
        emphasise = true,
    )
}

/**
 * The payer sends exactly the fee, so there is no amount to type. What the guard
 * enters is the proof: the last 4 of the payer's reference, and the whole of it
 * when they want it on record.
 */
@Composable
private fun NonCashFields(uiState: ExitUiState, actions: ExitActions) {
    AmountRow(
        label = stringResource(R.string.exit_amount_sent),
        value = formatAmount(uiState.feeDue ?: BigDecimal.ZERO),
        emphasise = true,
    )

    OutlinedTextField(
        value = uiState.referenceLast4Input,
        onValueChange = actions.onReferenceLast4Change,
        label = { Text(stringResource(R.string.exit_reference_last4_label)) },
        supportingText = { Text(stringResource(R.string.exit_reference_last4_help)) },
        singleLine = true,
        enabled = !uiState.isCollecting,
        shape = MaterialTheme.shapes.small,
        textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = uiState.referenceInput,
        onValueChange = actions.onReferenceChange,
        label = { Text(stringResource(R.string.exit_reference_label)) },
        isError = uiState.isReferenceMismatch,
        supportingText = if (uiState.isReferenceMismatch) {
            { Text(stringResource(R.string.exit_reference_mismatch)) }
        } else {
            null
        },
        singleLine = true,
        enabled = !uiState.isCollecting,
        shape = MaterialTheme.shapes.small,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * The stay and its price. The fee is the largest thing on the screen because it
 * is the one number that has to be read correctly the first time, out loud, to
 * someone in a car.
 */
@Composable
private fun FeeCard(
    quote: FeeQuote,
    feeDue: BigDecimal?,
    chargedPlanName: String,
    modifier: Modifier = Modifier,
) {
    SectionCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Hair)) {
            Text(
                text = quote.plateNumber,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${formatTicketCode(quote.ticketCode)} · ${quote.vehicleTypeName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
        }

        CardDivider()

        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
            DetailRow(stringResource(R.string.exit_detail_in), formatTime(quote.entryAt))
            DetailRow(stringResource(R.string.exit_detail_stay), formatDuration(quote.stayMinutes))
            if (quote.graceMinutes > 0) {
                DetailRow(
                    label = stringResource(R.string.exit_detail_grace),
                    value = formatDuration(quote.graceMinutes),
                    valueColor = MaterialTheme.extendedColors.success,
                )
            }
            // The rate card names the plan when the API sent the best rate. An
            // older API sends only the plan it charged, and that goes here.
            if (!quote.isCoveredByPass && quote.bestRate == null) {
                DetailRow(stringResource(R.string.exit_detail_rate), chargedPlanName)
            }
        }

        CardDivider()

        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Hair)) {
            EyebrowLabel(stringResource(R.string.exit_fee_label))
            Text(
                text = if (quote.isCoveredByPass) {
                    stringResource(R.string.pass_monthly)
                } else {
                    formatAmount(feeDue ?: quote.feeAmount)
                },
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** A one-tap choice: a plan, or how the payer paid. */
@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelLarge) },
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = modifier.height(Sizes.MinimumTouchTarget),
    )
}

@Composable
private fun CashChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    SuggestionChip(
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelLarge) },
        shape = MaterialTheme.shapes.small,
        colors = SuggestionChipDefaults.suggestionChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            labelColor = MaterialTheme.colorScheme.onSurface,
        ),
        border = null,
        modifier = modifier.height(CHIP_HEIGHT),
    )
}

@Composable
private fun AmountRow(
    label: String,
    value: String,
    emphasise: Boolean,
    modifier: Modifier = Modifier,
    valueColor: Color = Color.Unspecified,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.titleMedium)
        Text(
            text = value,
            style = if (emphasise) {
                MaterialTheme.typography.headlineMedium
            } else {
                MaterialTheme.typography.titleMedium
            },
            color = valueColor,
        )
    }
}

/**
 * What was collected, once the API has taken it. The mark draws itself once so
 * a guard can look up from the cash and know the transaction landed.
 */
@Composable
private fun ReceiptCard(
    session: ParkingSession,
    printState: PrintState,
    onReprint: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(modifier = modifier, tone = CardTone.Confirmed) {
        ConfirmationHeader(
            stringResource(
                if (session.isCoveredByPass) R.string.exit_pass_closed else R.string.exit_collected,
            ),
        )
        Text(
            text = session.plateNumber,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        CardDivider()

        when {
            session.isCoveredByPass -> Text(
                text = stringResource(R.string.pass_monthly),
                style = MaterialTheme.typography.headlineMedium,
            )

            session.paymentMethod == PaymentMethod.ONLINE -> Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.Small),
            ) {
                AmountRow(
                    label = stringResource(R.string.exit_fee_label),
                    value = formatAmount(session.feeAmount ?: BigDecimal.ZERO),
                    emphasise = true,
                )
                DetailRow(
                    label = stringResource(R.string.exit_paid_via),
                    value = session.paymentDestinationName.orEmpty(),
                )
                DetailRow(
                    label = stringResource(R.string.exit_reference_last4_short),
                    value = session.paymentReferenceLast4.orEmpty(),
                )
            }

            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                    AmountRow(
                        label = stringResource(R.string.exit_fee_label),
                        value = formatAmount(session.feeAmount ?: BigDecimal.ZERO),
                        emphasise = false,
                    )
                    AmountRow(
                        label = stringResource(R.string.exit_cash_label),
                        value = formatAmount(session.amountTendered ?: BigDecimal.ZERO),
                        emphasise = false,
                    )
                }

                CardDivider()

                AmountRow(
                    label = stringResource(R.string.exit_change_label),
                    value = formatAmount(session.changeGiven ?: BigDecimal.ZERO),
                    emphasise = true,
                )
            }
        }

        CardDivider()

        PrintStatusRow(
            state = printState,
            onReprint = onReprint,
            reprintLabelRes = R.string.exit_reprint,
        )
    }
}

/** The four things this screen can be doing, in the order it does them. */
private enum class Stage { Pricing, NoQuote, Collecting, Paid }

private val ExitUiState.stage: Stage
    get() = when {
        paid != null -> Stage.Paid
        isLoadingQuote -> Stage.Pricing
        quote == null -> Stage.NoQuote
        else -> Stage.Collecting
    }

private val CHIP_HEIGHT = 44.dp

private val CASH_PRESETS = listOf(
    BigDecimal("20"),
    BigDecimal("50"),
    BigDecimal("100"),
    BigDecimal("200"),
    BigDecimal("500"),
    BigDecimal("1000"),
)

private val PREVIEW_QUOTE = FeeQuote(
    sessionId = "s1",
    ticketCode = "A3KD9MPQ",
    plateNumber = "ABC 1234",
    vehicleTypeName = "Car",
    entryAt = Instant.parse("2026-09-07T02:00:00Z"),
    quotedAt = Instant.parse("2026-09-10T00:00:00Z"),
    stayMinutes = 4200,
    billedMinutes = 4320,
    graceMinutes = 0,
    ratePlanName = "Daily",
    feeAmount = BigDecimal("1200.00"),
    ratePlanId = "daily",
    bestRate = RateQuote("daily", "Daily", BigDecimal("1200.00")),
    quotes = listOf(
        RateQuote("daily", "Daily", BigDecimal("1200.00")),
        RateQuote("weekly", "Every 7 days", BigDecimal("2000.00")),
        RateQuote("hourly", "Hourly", BigDecimal("3500.00")),
    ),
)

private val PREVIEW_DESTINATIONS = listOf(
    PaymentDestination("gcash", "GCash 0917", "GCash"),
    PaymentDestination("maya", "Maya 0918", "Maya"),
)

@Preview(showBackground = true, heightDp = 1100)
@Composable
private fun ExitCollectPreview() {
    LeasetingParkingTerminalTheme {
        ExitScreen(
            uiState = ExitUiState(
                isLoadingQuote = false,
                quote = PREVIEW_QUOTE,
                destinations = PREVIEW_DESTINATIONS,
                cashInput = "1500",
            ),
            actions = ExitActions(),
            onDone = {},
        )
    }
}

@Preview(showBackground = true, heightDp = 1100)
@Composable
private fun ExitNonCashPreview() {
    LeasetingParkingTerminalTheme {
        ExitScreen(
            uiState = ExitUiState(
                isLoadingQuote = false,
                quote = PREVIEW_QUOTE,
                selectedPlanId = "hourly",
                destinations = PREVIEW_DESTINATIONS,
                destinationId = "gcash",
                referenceLast4Input = "K9X2",
            ),
            actions = ExitActions(),
            onDone = {},
        )
    }
}

@Preview(showBackground = true, heightDp = 780)
@Composable
private fun ExitReceiptPreview() {
    LeasetingParkingTerminalTheme {
        ExitScreen(
            uiState = ExitUiState(
                isLoadingQuote = false,
                paid = ParkingSession(
                    id = "s1",
                    ticketCode = "A3KD9MPQ",
                    plateNumber = "ABC 1234",
                    status = ParkingSessionStatus.PAID,
                    entryAt = Instant.parse("2026-09-07T02:00:00Z"),
                    exitAt = Instant.parse("2026-09-07T04:30:00Z"),
                    terminalName = "Basement",
                    vehicleTypeName = "Car",
                    ratePlanName = "Hourly",
                    feeAmount = BigDecimal("150.00"),
                    amountTendered = BigDecimal("200.00"),
                    changeGiven = BigDecimal("50.00"),
                    entryAttendantName = "Ana Reyes",
                    exitAttendantName = "Rico Delgado",
                ),
                printState = PrintState.Sent,
            ),
            actions = ExitActions(),
            onDone = {},
        )
    }
}
