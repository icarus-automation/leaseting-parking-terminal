# What the terminal needs from `leaseting-api`

Every route the terminal calls, with the shape it is coded against. Paths are
under `/api/v1`.

| Route | Status |
| --- | --- |
| [`GET /parking-passes/card-check`](#get-parking-passescard-check) | **New** |
| [`PUT /parking-passes/:id/card`](#put-parking-passesidcard) | **New** |
| [`POST /parking/sessions`](#post-parkingsessions) | **Change**: takes and returns `passId` |
| [`GET /parking/sessions/:id/fee-preview`](#get-parkingsessionsidfee-preview) | **Change**: best rate and every live plan's quote |
| [`POST /parking/sessions/:id/exit`](#post-parkingsessionsidexit) | **Change**: chosen plan, non-cash payment |
| [`GET /parking/shifts/:id/payment-destinations`](#get-parkingshiftsidpayment-destinations) | **New** |
| [`GET /users/me`](#get-usersme) | **Change**: who holds `parking_passes:administer` |
| [`GET /parking-passes/plate-check`](#get-parking-passesplate-check) | Exists |
| [`GET /parking/sessions`](#get-parkingsessions) | Exists |
| [`GET /parking/sessions/by-code/:code`](#get-parkingsessionsby-codecode) | Exists |
| [`GET /parking/catalog`](#get-parkingcatalog) | Exists |
| [`POST /parking/shifts`](#post-parkingshifts) | Exists |
| [`GET /parking/shifts/current`](#get-parkingshiftscurrent) | Exists |
| [`GET /parking/shifts/:id/summary`](#get-parkingshiftsidsummary) | **Change**: non-cash by destination |
| [`POST /parking/shifts/:id/declare`](#post-parkingshiftsiddeclare) | Exists |
| [`POST /auth/sign-in/email`](#post-authsign-inemail) | Exists |
| [`POST /auth/sign-out`](#post-authsign-out) | Exists |

Rules that hold for all of them:

- **Auth** is a Better Auth session token in `Authorization: Bearer <token>`.
  "Parking audience" means a `parking_attendant` session.
- Responses outside `/auth` are wrapped as
  `{ "statusCode": 200, "message": "Success", "data": … }`. The response
  examples below show `data` only.
- Error bodies carry a `message` written for the guard. The terminal shows it
  as it is.
- Fields listed under "Response" are the ones the terminal reads. Others are
  ignored.
- The API decides whether a pass is valid (`paidUntil` plus grace days) and what
  a stay costs. The terminal displays the answer. It sends no fee, waive or
  discount field. The one pricing input it sends is `ratePlanId`, naming a plan
  the API itself quoted, when the guard switches away from the best rate.

**Card UID.** `cardUid` is the 4-byte UID of a MIFARE Classic 1K card as 8
uppercase hex characters with no separators, first byte first, in the order
`android.nfc.Tag.getId()` returns them: bytes `49 0F A7 79` are `490FA779`. The
vendor's `nfc-reader` sample labels this order "ID (reversed hex)". A UID stored
from any other reader has to use the same order or it will not match.

**Deploy order.** The API rejects unknown body fields
(`forbidNonWhitelisted`), so an entry that carries `passId` gets a 400 until
`POST /parking/sessions` accepts it. Deploy the API first. Entries without a
pass send no `passId` and are not affected.

The same holds for non-cash exits: `method`, `destinationId`, `referenceLast4`
and `reference` get a 400 from an API that predates them, and
`/payment-destinations` a 404, which the exit screen shows as "Couldn't load
non-cash options" while cash keeps working. A cash exit at the best rate sends
only `shiftId` and `amountTendered`, the body every version accepts. Deploy the
API before installing a terminal build that offers non-cash.

---

## `GET /parking-passes/card-check`

**New.** Looks up the pass a tapped card is linked to. Same answer as
`plate-check`, plus the pass plate.

**Auth:** parking audience, limited to the attendant's properties.

**Query**

| Field | Type | Notes |
| --- | --- | --- |
| `propertyId` | UUID | The property of the open shift. |
| `cardUid` | string | `^[0-9A-F]{8}$` |

**Response**

| Field | Type | Notes |
| --- | --- | --- |
| `reason` | `valid` \| `lapsed` \| `none` | `none` for a card that is not linked, a pass that has ended, or a pass at another property. |
| `passId` | UUID \| null | Null when `none`. |
| `plateDisplay` | string \| null | The pass plate, shown to the attendant and sent as `plateNumber` on entry. |
| `holderName` | string \| null | |
| `paidUntil` | `YYYY-MM-DD` \| null | |

An unknown card is a 200 with `reason: "none"`, not a 404, so the terminal can
tell it apart from a missing route.

```json
{
  "cardUid": "490FA779",
  "reason": "valid",
  "valid": true,
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11",
  "plateDisplay": "ABC 1234",
  "holderName": "Maria Santos",
  "paidUntil": "2026-12-31"
}
```

## `PUT /parking-passes/:id/card`

**New.** Links a card to a pass and replaces any card already on that pass.

**Auth:** permission `parking_passes:administer`, limited to the caller's
properties. The route must also allow the parking audience, because
`AudienceGuard` turns a parking session away from a route that only declares a
permission.

**Request**

| Field | Type | Notes |
| --- | --- | --- |
| `cardUid` | string | `^[0-9A-F]{8}$` |

```json
{ "cardUid": "490FA779" }
```

**Response**

| Field | Type | Notes |
| --- | --- | --- |
| `passId` | UUID | |
| `cardUid` | string | The card now on the pass. |

```json
{
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11",
  "cardUid": "490FA779"
}
```

**Errors:** 403 without the permission. 404 for an unknown pass. 409 when the
pass has ended, or when the card is already on a different open pass (a card
identifies one pass). Linking the card a pass already has is a 200.

## `POST /parking/sessions`

**Change.** Accepts an optional `passId` and returns it.

**Auth:** parking audience, with the caller's own open shift.

**Request**

| Field | Type | Notes |
| --- | --- | --- |
| `shiftId` | UUID | |
| `vehicleTypeId` | UUID | |
| `plateNumber` | string, 2–16 | |
| `passId` | UUID, optional | **New.** Sent only when a check answered `valid`. Absent for a lapsed pass or no pass. |

The API checks the pass again: it must be open, valid today, at the shift's
property and on this plate. Otherwise it answers 409 with a `message`, and no
stay is created.

```json
{
  "shiftId": "e064b93a-e56e-4659-976a-0c857943cbdf",
  "vehicleTypeId": "7eec3942-82af-42d4-b2d9-c03d5fa07de3",
  "plateNumber": "ABC 1234",
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11"
}
```

**Response**, shared by every route that returns a session:

| Field | Type | Notes |
| --- | --- | --- |
| `id` | UUID | |
| `ticketCode` | string | |
| `plateNumber` | string | |
| `status` | `OPEN` \| `PAID` \| `VOID` | |
| `entryAt` | ISO-8601 | |
| `exitAt` | ISO-8601 \| null | |
| `terminalName` | string | |
| `vehicleTypeName` | string | |
| `ratePlanName` | string \| null | |
| `feeAmount` | decimal string \| null | |
| `amountTendered` | decimal string \| null | |
| `changeGiven` | decimal string \| null | |
| `entryAttendantDisplayName` | string | |
| `exitAttendantDisplayName` | string \| null | |
| `passId` | UUID \| null | **New.** Set on a pass stay. The screen and the stub say "Monthly pass" from this field. |
| `paymentMethod` | `CASH` \| `ONLINE` | **New.** `CASH` until paid. Absent from an older API: read as cash. |
| `paymentDestinationName` | string \| null | **New.** Where a non-cash exit was paid. Printed as "Paid via". |
| `paymentReferenceLast4` | string \| null | **New.** The last 4 of the payer's reference, in capitals. Printed as "Ref (last 4)". |

```json
{
  "id": "4014e947-6166-4a29-bde5-5a661997f7d2",
  "ticketCode": "A3KD9MPQ",
  "plateNumber": "ABC 1234",
  "status": "OPEN",
  "entryAt": "2026-11-30T01:20:00.000Z",
  "exitAt": null,
  "terminalName": "Basement Gate",
  "vehicleTypeName": "Car",
  "ratePlanName": null,
  "feeAmount": null,
  "amountTendered": null,
  "changeGiven": null,
  "entryAttendantDisplayName": "Ana Reyes",
  "exitAttendantDisplayName": null,
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11"
}
```

## `GET /parking/sessions/:id/fee-preview`

**Change.** Every live (non-archived) rate plan that prices the stay's vehicle
type is quoted, and the cheapest is the best rate. `ratePlanName` and
`feeAmount` are the best rate when no `ratePlanId` is asked for, which is how
the terminal asks. A stay covered by its pass is quoted at `0.00` with no plans.

**Auth:** parking audience, limited to the attendant's properties.

**Query:** `ratePlanId` (UUID, optional) prices the stay at that plan instead.
The terminal does not send it: `quotes` already carries every plan's price.

**Response**

| Field | Type | Notes |
| --- | --- | --- |
| `sessionId` | UUID | |
| `ticketCode` | string | |
| `plateNumber` | string | |
| `vehicleTypeName` | string | |
| `entryAt` | ISO-8601 | |
| `quotedAt` | ISO-8601 | |
| `stayMinutes` | integer | |
| `billedMinutes` | integer | `0` when the pass covers the stay. |
| `graceMinutes` | integer | |
| `ratePlanId` | UUID \| null | **New.** The plan `feeAmount` is priced on. Null when the pass covers the stay. |
| `ratePlanName` | string \| null | Null when the pass covers the stay. |
| `feeAmount` | decimal string | `"0.00"` when the pass covers the stay. |
| `passId` | UUID \| null | Set on a pass stay, whatever it costs. |
| `bestRate` | `{ ratePlanId, ratePlanName, feeAmount }` \| null | **New.** The cheapest live plan. Null when the pass covers the stay. |
| `quotes` | array of the same | **New.** Every live plan that prices the stay, cheapest first. Empty when the pass covers the stay. |

The exit screen shows "Best rate: Daily ₱1,200.00" and the other `quotes` as
one tap each. Switching changes the fee on screen to that quote's `feeAmount`;
the device does no arithmetic of its own. An API without `bestRate` shows the
one plan it charged, as before.

The terminal shows "Monthly pass" and no cash step only when `passId` is set
**and** `feeAmount` is zero. A pass stay the API prices above zero goes through
the normal fee flow. A covered stay must not need a rate plan price.

```json
{
  "sessionId": "4014e947-6166-4a29-bde5-5a661997f7d2",
  "ticketCode": "A3KD9MPQ",
  "plateNumber": "ABC 1234",
  "vehicleTypeName": "Car",
  "entryAt": "2026-11-27T00:00:00.000Z",
  "quotedAt": "2026-11-29T22:00:00.000Z",
  "stayMinutes": 4200,
  "billedMinutes": 4320,
  "graceMinutes": 0,
  "ratePlanId": "5d1f0e2a-3c1b-4d7e-9a51-0b6c2f8e4a10",
  "ratePlanName": "Daily",
  "feeAmount": "1200.00",
  "passId": null,
  "bestRate": { "ratePlanId": "5d1f0e2a-3c1b-4d7e-9a51-0b6c2f8e4a10", "ratePlanName": "Daily", "feeAmount": "1200.00" },
  "quotes": [
    { "ratePlanId": "5d1f0e2a-3c1b-4d7e-9a51-0b6c2f8e4a10", "ratePlanName": "Daily", "feeAmount": "1200.00" },
    { "ratePlanId": "8a3e6b4c-1f2d-4e5a-9b7c-2d4f6a8b0c12", "ratePlanName": "Every 7 days", "feeAmount": "2000.00" },
    { "ratePlanId": "c7b9d1e3-5f4a-4b6c-8d2e-1a3c5e7f9b24", "ratePlanName": "Hourly", "feeAmount": "3500.00" }
  ]
}
```

## `POST /parking/sessions/:id/exit`

**Change.** Charges the best rate unless the guard switched to another quoted
plan, and takes a non-cash payment to one of the property's payment
destinations. Prices a pass stay the same way as the preview and returns
`passId`.

**Auth:** parking audience, with the caller's own open shift.

**Request**

| Field | Type | Notes |
| --- | --- | --- |
| `shiftId` | UUID | |
| `amountTendered` | decimal string | Cash handed over; `"0"` for a covered pass stay. For a non-cash payment, the quoted fee: the payer sends exactly that. |
| `ratePlanId` | UUID, optional | Sent only when the guard switched away from the best rate. Absent: the best rate at the moment of collection. |
| `method` | `ONLINE`, optional | Sent only for a non-cash payment. Absent: cash. |
| `destinationId` | UUID | Non-cash only, required. From `/payment-destinations`. |
| `referenceLast4` | string | Non-cash only, required. Exactly 4 letters or digits, in capitals. |
| `reference` | string, optional | Non-cash only. The payer's whole reference; it must end in `referenceLast4`, ignoring spaces and dashes. |

The API prices the stay again here. It answers 400, and the terminal reads the
quote again keeping what the guard entered, when:

- the cash is short of the fee;
- a non-cash `amountTendered` no longer equals the fee ("The fee is now …");
- there is nothing to collect on a non-cash exit ("Record the exit as cash");
- the destination is missing, or the last 4 is missing or not 4 letters or
  digits, or `reference` does not end in it.

If the pass no longer covers a pass stay, the API answers 400 as for any short
tender, and the terminal shows the normal fee flow.

An exit charged above the best rate is recorded as switched
(`ratePlanOverridden`) and lands in the audit log under the attendant. Its
non-cash amount never counts towards the shift's expected cash.

```json
{
  "shiftId": "513060b3-41b0-4277-a7e7-19af0732749f",
  "amountTendered": "3500.00",
  "ratePlanId": "c7b9d1e3-5f4a-4b6c-8d2e-1a3c5e7f9b24",
  "method": "ONLINE",
  "destinationId": "0b8d2f4a-6c1e-4f3b-9a5d-7e2c4a6b8d10",
  "referenceLast4": "K9X2",
  "reference": "1029 3847 K9X2"
}
```

**Response:** the session fields above. A covered pass stay closes as `PAID`
with a `feeAmount` of `"0.00"`.

```json
{
  "id": "4014e947-6166-4a29-bde5-5a661997f7d2",
  "ticketCode": "A3KD9MPQ",
  "plateNumber": "ABC 1234",
  "status": "PAID",
  "entryAt": "2026-11-30T01:20:00.000Z",
  "exitAt": "2026-11-30T09:45:00.000Z",
  "terminalName": "Basement Gate",
  "vehicleTypeName": "Car",
  "ratePlanName": null,
  "feeAmount": "0.00",
  "amountTendered": "0.00",
  "changeGiven": "0.00",
  "entryAttendantDisplayName": "Ana Reyes",
  "exitAttendantDisplayName": "Rico Delgado",
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11"
}
```

## `GET /users/me`

**Change.** The route already returns `permissions`. What is missing is an
account that can both sign in to the terminal and hold
`parking_passes:administer`.

The terminal accepts the `parking` audience only, and the API gives every
`parking_attendant` an empty `permissions` list. Until that changes, "Link card"
stays hidden for every account that can sign in. The API needs to grant
`parking_passes:administer` to the parking accounts that should link cards.

**Auth:** any signed-in account.

**Response**

| Field | Type | Notes |
| --- | --- | --- |
| `id` | UUID | |
| `name` | string | Fallback for `displayName`. |
| `displayName` | string | |
| `email` | string | |
| `organizationRole` | string \| null | |
| `audience` | `staff` \| `resident` \| `parking` | Only `parking` is let in. |
| `permissions` | string[] | Read at sign-in and kept with the session, so a change takes effect at the next sign-in. The API still checks the link call itself. |

```json
{
  "id": "8ea440ae-2f17-48c6-a29d-a30d1ca81eec",
  "name": "Ana Reyes",
  "displayName": "Ana Reyes",
  "email": "attendant@example.com",
  "organizationRole": "parking_attendant",
  "audience": "parking",
  "permissions": ["parking_passes:administer"]
}
```

## `GET /parking-passes/plate-check`

Exists. Called for every typed plate before the stay is created.

**Auth:** parking audience, limited to the attendant's properties.

**Query:** `propertyId` (UUID, the property of the open shift), `plate` (string,
up to 20).

**Response:** `reason` (`valid` | `lapsed` | `none`), `passId`, `holderName` and
`paidUntil` (`YYYY-MM-DD`), the last three null when `none`.

```json
{
  "plateKey": "ABC1234",
  "reason": "lapsed",
  "valid": false,
  "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11",
  "holderName": "Maria Santos",
  "paidUntil": "2026-10-31"
}
```

## `GET /parking/sessions`

Exists. Vehicles still in the park.

**Auth:** parking audience, limited to the attendant's properties.

**Query:** `terminalId` (UUID) or `plate` (string, up to 16), both optional.

**Response:** an array of the [session fields](#post-parkingsessions).

```json
[
  {
    "id": "4014e947-6166-4a29-bde5-5a661997f7d2",
    "ticketCode": "A3KD9MPQ",
    "plateNumber": "ABC 1234",
    "status": "OPEN",
    "entryAt": "2026-11-30T01:20:00.000Z",
    "terminalName": "Basement Gate",
    "vehicleTypeName": "Car",
    "entryAttendantDisplayName": "Ana Reyes",
    "passId": "0f5b2c1e-6a55-4a53-9a0e-2f7b3a1f7d11"
  }
]
```

## `GET /parking/sessions/by-code/:code`

Exists. Finds a stay by its 8-character stub code.

**Auth:** parking audience, limited to the attendant's properties.

**Response:** the [session fields](#post-parkingsessions).

```json
{
  "id": "4014e947-6166-4a29-bde5-5a661997f7d2",
  "ticketCode": "A3KD9MPQ",
  "plateNumber": "ABC 1234",
  "status": "OPEN",
  "entryAt": "2026-11-30T01:20:00.000Z",
  "terminalName": "Basement Gate",
  "vehicleTypeName": "Car",
  "entryAttendantDisplayName": "Ana Reyes",
  "passId": null
}
```

## `GET /parking/catalog`

Exists. Terminals and vehicle types for the pickers.

The terminal keeps this answer for up to five minutes, and reads it again when a
session starts and when a shift opens. A terminal or vehicle type edited in the
web client reaches a working handheld within five minutes.

**Auth:** parking audience.

**Response:** `terminals[]` with `id`, `name`, `isActive`, `propertyId`,
`propertyName`, `propertyIsArchived`, and `vehicleTypes[]` with `id`, `name`,
`isArchived`.

```json
{
  "terminals": [
    {
      "id": "1d5efef9-880a-4e38-9a66-3c3dc59ac344",
      "name": "Basement Gate",
      "isActive": true,
      "propertyId": "b7a0d7a5-3c0e-4c4b-8a53-0d1f5c2f6a90",
      "propertyName": "Chugasco",
      "propertyIsArchived": false
    }
  ],
  "vehicleTypes": [
    { "id": "7eec3942-82af-42d4-b2d9-c03d5fa07de3", "name": "Car", "isArchived": false }
  ]
}
```

## `POST /parking/shifts`

Exists. Opens a shift, or returns the one already held on that terminal.

**Auth:** parking audience.

**Request:** `terminalId` (UUID).

```json
{ "terminalId": "1d5efef9-880a-4e38-9a66-3c3dc59ac344" }
```

**Response:** `id`, `status` (`OPEN` | `DECLARED` | `CONFIRMED`), `openedAt`,
`terminalId`, `terminalName`, `propertyId`, `propertyName`, `expectedCash` and
`declaredCash` (decimal string or null). The terminal now reads `propertyId`,
which the pass checks need.

```json
{
  "id": "e064b93a-e56e-4659-976a-0c857943cbdf",
  "status": "OPEN",
  "openedAt": "2026-11-30T00:00:00.000Z",
  "terminalId": "1d5efef9-880a-4e38-9a66-3c3dc59ac344",
  "terminalName": "Basement Gate",
  "propertyId": "b7a0d7a5-3c0e-4c4b-8a53-0d1f5c2f6a90",
  "propertyName": "Chugasco",
  "expectedCash": null,
  "declaredCash": null
}
```

## `GET /parking/shifts/current`

Exists. The caller's open shift, or `data: null`.

**Auth:** parking audience.

**Response:** the [shift fields](#post-parkingshifts).

```json
{
  "id": "e064b93a-e56e-4659-976a-0c857943cbdf",
  "status": "OPEN",
  "openedAt": "2026-11-30T00:00:00.000Z",
  "terminalId": "1d5efef9-880a-4e38-9a66-3c3dc59ac344",
  "terminalName": "Basement Gate",
  "propertyId": "b7a0d7a5-3c0e-4c4b-8a53-0d1f5c2f6a90",
  "propertyName": "Chugasco",
  "expectedCash": null,
  "declaredCash": null
}
```

## `GET /parking/shifts/:id/summary`

**Change.** `expectedCash` is the drawer alone. Exits paid to a payment
destination are listed apart in `nonCash` and never part of it. A covered pass
exit adds nothing to either.

**Auth:** parking audience, the caller's own shift.

**Response:** `shiftId`, `entryCount`, `paidExitCount`, `expectedCash` (decimal
string), and **new** `nonCashTotal` (decimal string) and `nonCash`: one line per
destination, highest amount first, with `destinationId`, `destinationName`,
`exits` and `amount`. An API without them reads as no non-cash.

The end-of-shift screen shows the non-cash lines apart from the count, and the
guard declares the drawer only.

```json
{
  "shiftId": "e064b93a-e56e-4659-976a-0c857943cbdf",
  "entryCount": 24,
  "paidExitCount": 19,
  "expectedCash": "1850.00",
  "nonCashTotal": "650.00",
  "nonCash": [
    { "destinationId": "0b8d2f4a-6c1e-4f3b-9a5d-7e2c4a6b8d10", "destinationName": "GCash 0917", "exits": 3, "amount": "450.00" },
    { "destinationId": "3e5a7c9b-1d2f-4a6b-8c0d-2f4e6a8c0b13", "destinationName": "Maya 0918", "exits": 1, "amount": "200.00" }
  ]
}
```

## `GET /parking/shifts/:id/payment-destinations`

**New.** Where the shift's property takes non-cash payments: the enabled
payment destinations, as staff set them up in the web client. Empty when it
takes none, and the exit screen then offers cash only.

**Auth:** parking audience, the caller's own open shift. 409 once the shift is
declared.

**Response:** an array of `id`, `displayName`, `type`, `providerName`. The
terminal shows `displayName`.

```json
[
  { "id": "0b8d2f4a-6c1e-4f3b-9a5d-7e2c4a6b8d10", "displayName": "GCash 0917", "type": "EWALLET", "providerName": "GCash" }
]
```

## `POST /parking/shifts/:id/declare`

Exists. Ends the shift with the guard's count of the drawer. A supervisor then
counts it again and verifies it in the web client; the declared amount never
changes.

**Auth:** parking audience, the caller's own shift.

**Request:** `declaredCash` (decimal string), `note` (string, optional).

```json
{ "declaredCash": "1830.00", "note": "Short by 20" }
```

**Response:** the [shift fields](#post-parkingshifts).

```json
{
  "id": "e064b93a-e56e-4659-976a-0c857943cbdf",
  "status": "DECLARED",
  "openedAt": "2026-11-30T00:00:00.000Z",
  "terminalId": "1d5efef9-880a-4e38-9a66-3c3dc59ac344",
  "terminalName": "Basement Gate",
  "propertyId": "b7a0d7a5-3c0e-4c4b-8a53-0d1f5c2f6a90",
  "propertyName": "Chugasco",
  "expectedCash": "1850.00",
  "declaredCash": "1830.00"
}
```

## `POST /auth/sign-in/email`

Exists. Not wrapped in the envelope.

**Auth:** none.

**Request:** `email`, `password`.

```json
{ "email": "attendant@example.com", "password": "********" }
```

**Response:** the session token, in the `set-auth-token` header or as `token` in
the body.

```json
{ "redirect": false, "token": "<session token>" }
```

## `POST /auth/sign-out`

Exists. Not wrapped in the envelope. No request body.

**Auth:** the session being ended.

**Response:** ignored.

```json
{ "success": true }
```
