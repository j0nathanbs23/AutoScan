package com.autoscan.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraUiStateTest {

    @Test
    fun lensTogglesBetweenBackAndFront() {
        assertEquals(Lens.FRONT, Lens.BACK.toggled())
        assertEquals(Lens.BACK, Lens.FRONT.toggled())
    }

    @Test
    fun twoLensTogglesReturnToTheStart() {
        assertEquals(Lens.BACK, Lens.BACK.toggled().toggled())
    }

    @Test
    fun firstLaunchAsksForPermission() {
        assertEquals(
            PermissionState.ASK,
            resolvePermissionState(granted = false, askedOnce = false, showRationale = false)
        )
    }

    @Test
    fun grantedPermissionShowsTheCamera() {
        assertEquals(
            PermissionState.GRANTED,
            resolvePermissionState(granted = true, askedOnce = false, showRationale = false)
        )
    }

    @Test
    fun deniedWithRationaleAsksAgain() {
        assertEquals(
            PermissionState.ASK,
            resolvePermissionState(granted = false, askedOnce = true, showRationale = true)
        )
    }

    @Test
    fun deniedWithoutRationaleOpensSettings() {
        assertEquals(
            PermissionState.DENIED,
            resolvePermissionState(granted = false, askedOnce = true, showRationale = false)
        )
    }

    @Test
    fun torchTurnsOffWhenTheCameraHasNoFlash() {
        assertFalse(torchAfterCameraChange(currentTorch = true, hasFlash = false))
        assertFalse(torchAfterCameraChange(currentTorch = false, hasFlash = true))
    }

    @Test
    fun torchStaysOnWhenTheNewCameraHasAFlash() {
        assertTrue(torchAfterCameraChange(currentTorch = true, hasFlash = true))
    }
}
