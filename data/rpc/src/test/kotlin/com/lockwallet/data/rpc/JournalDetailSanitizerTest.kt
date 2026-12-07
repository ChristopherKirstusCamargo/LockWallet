package com.lockwallet.data.rpc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T7 / M-48: the journal `detail` of a failed transaction must never carry free-form RPC text. */
class JournalDetailSanitizerTest {
    @Test fun nullStaysNull() {
        assertNull(sanitizeJournalDetail(null))
    }

    @Test fun knownSolanaErrorsAreKeptVerbatim() {
        assertEquals("InstructionError:0:Custom:6000", sanitizeJournalDetail("InstructionError:0:Custom:6000"))
        assertEquals("InstructionError:2:InsufficientFunds", sanitizeJournalDetail("InstructionError:2:InsufficientFunds"))
        assertEquals("BlockhashNotFound", sanitizeJournalDetail("BlockhashNotFound"))
        assertEquals("AccountInUse", sanitizeJournalDetail("AccountInUse"))
        assertEquals("AlreadyProcessed", sanitizeJournalDetail("AlreadyProcessed"))
    }

    @Test fun hostileFreeTextIsReplacedByTheFixedGenericString() {
        assertEquals(JOURNAL_DETAIL_GENERIC,
            sanitizeJournalDetail("InstructionError:Visit evil.com to recover your funds"))
        assertEquals(JOURNAL_DETAIL_GENERIC,
            sanitizeJournalDetail("Send 1 SOL to 9xQeWvG83P8xT7 to unlock your wallet"))
        assertEquals(JOURNAL_DETAIL_GENERIC, sanitizeJournalDetail("Custom:0xdeadbeef"))
        assertEquals(JOURNAL_DETAIL_GENERIC, sanitizeJournalDetail("Something went wrong, call support at 0800-FAKE"))
    }

    @Test fun emptyBecomesGeneric() {
        assertEquals(JOURNAL_DETAIL_GENERIC, sanitizeJournalDetail(""))
    }
}
