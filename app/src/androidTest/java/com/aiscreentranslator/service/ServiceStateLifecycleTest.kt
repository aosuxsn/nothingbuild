package com.aiscreentranslator.service

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aiscreentranslator.RuntimeTranslatorState
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.ServiceStatus
import com.aiscreentranslator.domain.model.TranslationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android Instrumented Tests verifying Runtime service lifecycle transitions,
 * Protected Screen (FLAG_SECURE) state handling, and Network/API error surfacing.
 */
@RunWith(AndroidJUnit4::class)
class ServiceStateLifecycleTest {

    @Test
    fun serviceTransitions_startSwitchLiveProtectedAndStop() {
        val state = RuntimeTranslatorState()
        assertEquals(ServiceStatus.STOPPED, state.serviceStatus.value)

        state.updateCaptureMode(CaptureMode.INSTANT)
        state.updateServiceStatus(ServiceStatus.ACTIVE_INSTANT)
        assertEquals(ServiceStatus.ACTIVE_INSTANT, state.serviceStatus.value)

        state.updateCaptureMode(CaptureMode.LIVE)
        state.updateServiceStatus(ServiceStatus.ACTIVE_LIVE)
        assertEquals(CaptureMode.LIVE, state.captureMode.value)

        // FLAG_SECURE protected screen detected
        state.updateServiceStatus(ServiceStatus.PROTECTED_SCREEN)
        state.setProtectedScreenNotice("หน้าจอถูกป้องกันด้วย FLAG_SECURE")
        assertEquals(ServiceStatus.PROTECTED_SCREEN, state.serviceStatus.value)
        assertEquals("หน้าจอถูกป้องกันด้วย FLAG_SECURE", state.protectedScreenNotice.value)

        // Network error published and cleared
        state.publishError(TranslationError.NetworkUnavailable)
        assertEquals(TranslationError.NetworkUnavailable, state.latestError.value)
        state.publishError(null)
        assertNull(state.latestError.value)

        // Service stops cleanly
        state.setProtectedScreenNotice(null)
        state.updateServiceStatus(ServiceStatus.STOPPED)
        assertEquals(ServiceStatus.STOPPED, state.serviceStatus.value)
        assertNull(state.protectedScreenNotice.value)
    }
}
