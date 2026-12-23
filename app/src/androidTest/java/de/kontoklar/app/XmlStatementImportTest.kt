package de.kontoklar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Unit tests bring their own XML parser. This one runs with the parser of the phone. */
@RunWith(AndroidJUnit4::class)
class XmlStatementImportTest {
    @Test fun readsACamtStatement() {
        val statement = """<?xml version="1.0" encoding="UTF-8"?>
            <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08"><BkToCstmrStmt><Stmt>
              <Acct><Id><IBAN>DE02120300000000202051</IBAN></Id></Acct>
              <Ntry><NtryRef>ENTRY-1</NtryRef><Amt Ccy="EUR">119.00</Amt><CdtDbtInd>CRDT</CdtDbtInd><BookgDt><Dt>2026-09-14</Dt></BookgDt>
                <NtryDtls><TxDtls><RltdPties><Dbtr><Pty><Nm>Musterkunde GmbH</Nm></Pty></Dbtr></RltdPties><RmtInf><Ustrd>Rechnung RE-2026-0042</Ustrd></RmtInf></TxDtls></NtryDtls>
              </Ntry>
            </Stmt></BkToCstmrStmt></Document>""".trimIndent()

        val booking = parseCamt053(statement.byteInputStream()).transactions.single()

        assertEquals(listOf("Musterkunde GmbH", "Rechnung RE-2026-0042", "2026-09-14", 11_900L), listOf(booking.counterparty, booking.description, booking.date, booking.amountCents))
    }
}
