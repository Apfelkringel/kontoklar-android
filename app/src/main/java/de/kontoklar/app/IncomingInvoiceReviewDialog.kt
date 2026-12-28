package de.kontoklar.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight

@Composable
fun IncomingInvoiceReviewDialog(
    invoice: ParsedIncomingInvoice,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("E-Rechnung prüfen", fontWeight = FontWeight.Bold) },
        text = {
            FormColumn {
                Fact("Lieferant", invoice.supplier)
                Fact("Rechnungsnummer", invoice.invoiceNumber)
                Fact("Leistung", invoice.description)
                Fact("Bruttobetrag", formatEuro(invoice.amountCents), invoice.vatCents?.let { "Enthaltene Umsatzsteuer: ${formatEuro(it)}" })
                Fact("Rechnungsdatum", formatDate(invoice.date), invoice.dueDate?.let { "Fällig am: ${formatDate(it)}" })
                Text("Datei: ${invoice.sourceName}")
                Text("Prüfe die übernommenen Daten. Beim Übernehmen wird eine Ausgabe angelegt und die Original-XML als Beleg angehängt. Dieses XML kann lokal, ohne Übertragung an einen Server, verarbeitet werden.")
                Text("Unterstützt werden XRechnung-UBL/CII sowie ZUGFeRD- und Factur-X-PDFs mit eingebetteter CII-Rechnung. Die PDF-Datei wird als Originalbeleg gespeichert.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Als Ausgabe übernehmen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
private fun Fact(label: String, value: String, more: String? = null) = Column {
    Text(label, fontWeight = FontWeight.SemiBold)
    Text(value)
    if (more != null) Text(more)
}
