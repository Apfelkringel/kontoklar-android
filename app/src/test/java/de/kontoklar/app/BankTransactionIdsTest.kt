package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

/** The expected values come from version 0.84.8. Ids decide whether a booking is already known. Changing them would duplicate every earlier import. */
class BankTransactionIdsTest {
    private fun ids(text: String) = parseBankStatement(ByteArrayInputStream(text.trimIndent().toByteArray())).transactions.map { it.id }

    @Test fun csvIdsStayTheSame() = assertEquals(
        listOf("72dcbedd9e6aeefd27349b1de4de112e7e7dae0941d96e58173671743b3a501b", "c9374ec51af44986ea8046f995acd41cf04d1c180426217361c1e43887f73217"),
        ids("""
            Transaktionstyp;Buchungsdatum;Betrag;Zahlungsempfänger;IBAN;Verwendungszweck;Beschreibung
            Kartenzahlung;16.09.2026;-4,99;Laden;DE89370400440532013000;Einkauf;Snack
            Kartenzahlung;16.09.2026;-4,99;Laden;DE89370400440532013000;Einkauf;Snack
        """)
    )

    @Test fun comdirectCsvIdsStayTheSame() = assertEquals(
        listOf("fcd0594ea5c3867830fbf96cbe32063e303c39cf5351a7019b318a97bafe54ba"),
        ids("""
            "Buchungstag";"Wertstellung (Valuta)";"Vorgang";"Buchungstext";"Umsatz in EUR"
            "15.09.2026";"15.09.2026";"Lastschrift";"Auftraggeber: Stadtwerke Buchungstext: Abschlag";"-87,42"
        """)
    )

    @Test fun tradeRepublicCsvIdsStayTheSame() = assertEquals(
        listOf("da69b4983cbc239a50cbb3dc6ad9ff9730e884bbdf8df7f03ca48836eb4fde89", "d1f97f5253184c8d32ed56c1553bfa945efea531de4a6d514312aae94dde91e2"),
        ids("""
            datetime,date,category,type,asset_class,name,symbol,shares,price,amount,fee,tax,currency,transaction_id,counterparty_name,payment_reference,description
            2026-09-17T10:00:00Z,2026-09-17,TRADING,BUY,STOCK,ETF,IE00B4L5Y983,1,100.00,-100.00,-1.00,,EUR,tr-42,,,Sparplan
            2026-09-17T10:00:00Z,2026-09-17,CASH,TRANSFER,,,,,,5.00,,,EUR,,Erika Beispiel,Ref,Einzahlung
        """)
    )

    @Test fun mt940IdsStayTheSame() = assertEquals(
        listOf("mt940:b630840035dc907cd7a48e4170531981e6d35a06eced22b54abe64e50e967f39", "mt940:4b2f84b0aa071706e3e8dbdd506cda05cadfb44fa518493e5741a483400bf310"),
        ids("""
            :20:STATEMENT
            :25:DE89370400440532013000
            :61:2609170917D12,34NTRFREF-1
            :86:166?00Lastschrift?20SVWZ+Strom
            ?32Stadtwerke
            :61:2609170917C250,00NTRFREF-2
        """)
    )

    @Test fun idsOfUnusualLayoutsStayTheSame() {
        assertEquals(listOf("a8c0f17cfedb16ad1d28fc961175986e856749b6f19af815bf0f97f67e0c4372"), ids("Buchungstag;Betrag;Zahlungsempfänger;Verwendungszweck;Details\n16.09.2026;-12,50;Laden;Einkauf;Filiale Nord"))
        assertEquals(listOf("c48410810f83d477f2c324b4bb9f2069e645df50348ce4e7227757de1822f04b"), ids("Date,Transaction Type,Amount,Name,Description\n2026-09-16,Card,-12.50,Shop,Coffee"))
        assertEquals(listOf("mt940:8661a2e7e32fb10037ca0af2985f32122ed90b8b3ac4537fceee296095abff7e"), ids(":25:DE89370400440532013000\n:61:2609170917C100,NTRFREF-1\n:86:?00Kunde"))
        assertEquals(listOf("08f8b89041b380d232adcdfc19619e740e725b4cd6fa3c9e017206ca35a091c5"), ids("Buchung;Datum;Betrag;Verwendungszweck\nKarte;16.09.2026;-12,50;Einkauf"))
    }

    @Test fun camtIdsStayTheSame() = assertEquals(
        listOf("3da9c80239458e9ffad3872e2161fd3a2441ddc0f932b874ce02627d7fe967f9"),
        ids("""
            <Document><BkToCstmrStmt><Stmt><Acct><Id><IBAN>DE02120300000000202051</IBAN></Id></Acct>
            <Ntry><NtryRef>E1</NtryRef><Amt Ccy="EUR">19.95</Amt><CdtDbtInd>DBIT</CdtDbtInd><BookgDt><Dt>2026-09-15</Dt></BookgDt>
            <NtryDtls><TxDtls><RltdPties><Cdtr><Nm>Laden</Nm></Cdtr></RltdPties><RmtInf><Ustrd>Ordner</Ustrd></RmtInf></TxDtls></NtryDtls></Ntry>
            </Stmt></BkToCstmrStmt></Document>
        """)
    )

    @Test fun comdirectReportIdsWithoutReferenceStayTheSame() = assertEquals(
        "3cbdb06b45da26bde39d534e3049f0047f735b007e830e281bd29d3e19cc3ce0",
        StatementIds().comdirect("DE02200411110123456789", "2026-09-30", 123, "", "Zinsen")
    )
}
