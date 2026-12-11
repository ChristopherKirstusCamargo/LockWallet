package com.lockwallet.custody.local

import com.lockwallet.custody.local.keystore.KeySecurityLevel
import com.lockwallet.custody.local.keystore.KeySecurityPolicy
import com.lockwallet.custody.local.pin.Pin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LockWallet 5.XIV custody hardening: LW-05 (hardware-only new keys) and LW-26 (eight-digit date PINs). */
class Hardening514CustodyTest {
    @Test fun newKeysMustBeHardwareBacked() {
        assertTrue(KeySecurityPolicy.acceptableForNewKey(KeySecurityLevel.STRONGBOX))
        assertTrue(KeySecurityPolicy.acceptableForNewKey(KeySecurityLevel.TRUSTED_ENVIRONMENT))
        assertTrue(KeySecurityPolicy.acceptableForNewKey(KeySecurityLevel.UNKNOWN_SECURE))
        assertFalse(KeySecurityPolicy.acceptableForNewKey(KeySecurityLevel.SOFTWARE))
        // Unreadable levels are not refused: introspection quirks must not block vault creation.
        assertTrue(KeySecurityPolicy.acceptableForNewKey(KeySecurityLevel.UNKNOWN))
        assertTrue(KeySecurityPolicy.acceptableForNewKey(null))
    }

    @Test fun eightDigitCalendarDatesAreTrivial() {
        for (p in listOf("25121990", "12251990", "19901225", "01012000", "31122099", "20260704")) {
            assertTrue(p, Pin.isTrivial(p.toCharArray()))
        }
    }

    @Test fun nonDatesOfEightDigitsStayAllowed() {
        for (p in listOf("83917402", "40987321", "93847261", "77310459")) {
            assertFalse(p, Pin.isTrivial(p.toCharArray()))
        }
    }
}

class RuntimeTamperGateTest {
    @Test fun lw12GateBlocksDebuggerOnReleaseAndAnyHook() {
        assertFalse(DeviceSecurityCapabilityManager.runtimeTampered(false, false, emptyList()))
        assertTrue(DeviceSecurityCapabilityManager.runtimeTampered(true, false, emptyList()))
        assertFalse(DeviceSecurityCapabilityManager.runtimeTampered(true, true, emptyList()))
        assertTrue(DeviceSecurityCapabilityManager.runtimeTampered(false, true, listOf("maps:frida")))
        assertTrue(DeviceSecurityCapabilityManager.runtimeTampered(false, false, listOf("class:XposedBridge")))
        assertTrue(DeviceSecurityCapabilityManager.runtimeTampered(false, false, listOf("maps:lsposed")))
        // Weak heuristics stay informational (no false blocks on ordinary rooted/customised devices).
        for (weak in listOf("maps:gadget", "maps:riru", "maps:zygisk", "maps:substrate", "class:MS")) {
            assertFalse(weak, DeviceSecurityCapabilityManager.runtimeTampered(false, false, listOf(weak)))
        }
    }
}
