package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Mt940Test {
    @Test fun importsCreditDebitAndAccountLocally() {
        val mt940 = """:20:STATEMENT
:25:DE89370400440532013000
:60F:C260916EUR1000,00
:61:2609170917D12,34NTRFREF-1
:86:?00Stadtwerke GmbH\nVerwendungszweck Energie
:61:2609170917C250,00NTRFREF-2
:86:?00Kunde GmbH
:62F:C260917EUR1237,66
""".trimIndent()

        val parsed = parseMt940(ByteArrayInputStream(mt940.toByteArray()))

        assertEquals(listOf("DE89370400440532013000"), parsed.accountIbans)
        assertEquals(2, parsed.transactions.size)
        assertEquals(-1234L, parsed.transactions[0].amountCents)
        assertEquals(25000L, parsed.transactions[1].amountCents)
        assertTrue(parsed.transactions[0].description.contains("Stadtwerke"))
    }

    @Test fun rejectsMalformedEntry() {
        assertTrue(runCatching { parseMt940(ByteArrayInputStream(":61:260917X1,00".toByteArray())) }.isFailure)
    }

    private fun parse(text: String) = parseMt940(ByteArrayInputStream(text.trimIndent().toByteArray()))

    @Test fun readsReversalsFundsCodesAndGermanSubfields() {
        val parsed = parse("""
            :20:STATEMENT
            :25:37040044/0532013000
            :60F:C260916EUR100,00
            :61:2609170917DR10,00NDDTNONREF//B1
            :86:105?00LASTSCHRIFT?20EREF+RE-7?21SVWZ+Strom Sept?22ember?32Stadtwerke
             GmbH?33 Mitte
            :61:2609170917RC20,00NTRFREF
            :61:2609170917RD5,00NTRFREF
            :62F:C260917EUR75,00
            -
        """)

        assertEquals(listOf(-1_000L, -2_000L, 500L), parsed.transactions.map { it.amountCents })
        assertEquals("Stadtwerke GmbH Mitte", parsed.transactions.first().counterparty)
        assertEquals("LASTSCHRIFT · Strom September", parsed.transactions.first().description)
    }

    @Test fun keepsEqualBookingsAndSeparatesAccounts() {
        val statement = """
            :25:DE89370400440532013000
            :61:260917D3,00NTRFNONREF
            /OCMT/Automat
            :86:Parken
            :61:260917D3,00NTRFNONREF
            /OCMT/Automat
            :86:Parken
            :25:DE02120300000000202051
            :61:260917C1,00NTRFNONREF
        """
        val parsed = parse(statement)

        assertEquals(3, parsed.transactions.map { it.id }.distinct().size)
        assertEquals(parsed.transactions, parse(statement).transactions)
        assertEquals(listOf("DE89370400440532013000", "DE02120300000000202051"), parsed.accountIbans)
        assertEquals("DE02120300000000202051", parsed.transactions.last().accountIban)
        assertEquals("Parken · /OCMT/Automat", parsed.transactions.first().description)
    }

    @Test fun refusesStatementsThatDoNotAddUp() {
        assertTrue(runCatching { parse(":60F:C260916EUR1,00\n:61:260917D3,00NTRF\n:62F:C260917EUR1,00") }.exceptionOrNull()?.message.orEmpty().contains("Endsaldo"))
        assertTrue(runCatching { parse(":60F:C260916EUR1,00\n:61:260917D3,00NTRF") }.exceptionOrNull()?.message.orEmpty().contains("unvollständig"))
        assertTrue(runCatching { parse(":61:260917D3,00NTRF\n:62F:C260917USD90,00") }.isFailure)
    }
}
