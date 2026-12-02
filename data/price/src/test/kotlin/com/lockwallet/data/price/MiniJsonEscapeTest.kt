package com.lockwallet.data.price

import org.junit.Assert.assertTrue
import org.junit.Test

class MiniJsonEscapeTest {
    @Test fun rtN02InvalidUnicodeEscapeThrowsJsonException() {
        for (bad in listOf("\"\\uzzzz\"", "\"\\u+123\"", "\"\\u-001\"")) {
            val ex = runCatching { MiniJson.parse(bad) }.exceptionOrNull()
            assertTrue("Expected JsonException for $bad, got $ex", ex is MiniJson.JsonException)
        }
    }
}
