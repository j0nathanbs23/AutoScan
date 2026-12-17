package com.autoscan.app.camera

/**
 * Which camera faces the user. Plain Kotlin so the rules are unit testable.
 */
enum class Lens {
    BACK,
    FRONT;

    fun toggled(): Lens = if (this == BACK) FRONT else BACK
}

/**
 * What the permission gate must show.
 */
enum class PermissionState {
    ASK,
    GRANTED,
    DENIED
}

/**
 * Map the Android permission facts to one UI state.
 *
 * @param granted the permission is currently held.
 * @param askedOnce the app has asked at least once in this session.
 * @param showRationale the system says a rationale should be shown.
 */
fun resolvePermissionState(
    granted: Boolean,
    askedOnce: Boolean,
    showRationale: Boolean
): PermissionState = when {
    granted -> PermissionState.GRANTED
    !askedOnce -> PermissionState.ASK
    showRationale -> PermissionState.ASK
    else -> PermissionState.DENIED
}

/**
 * A camera without a flash unit can never hold the torch on.
 */
fun torchAfterCameraChange(currentTorch: Boolean, hasFlash: Boolean): Boolean =
    currentTorch && hasFlash
