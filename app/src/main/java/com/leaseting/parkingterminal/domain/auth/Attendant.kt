package com.leaseting.parkingterminal.domain.auth

/** The signed-in parking attendant. Identity only: no session token reaches the UI. */
data class Attendant(
    val id: String,
    val name: String,
    val email: String,
    /** Permission codes from `GET /users/me`, as of the last sign-in. */
    val permissions: Set<String> = emptySet(),
) {
    val canAdministerPasses: Boolean
        get() = ADMINISTER_PASSES in permissions

    private companion object {
        const val ADMINISTER_PASSES = "parking_passes:administer"
    }
}
