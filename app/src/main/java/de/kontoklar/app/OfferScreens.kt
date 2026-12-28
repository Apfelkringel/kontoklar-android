package de.kontoklar.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.time.LocalDate

private data class OfferLineInput(val description: String, val amount: String)

@Composable
fun OfferManagerDialog(
    offers: List<Offer>,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Offer) -> Unit,
    onDelete: (Offer) -> Unit,
    onMarkSent: (Offer) -> Unit,
    onAccept: (Offer) -> Unit,
    onReject: (Offer) -> Unit,
    onConvert: (Offer) -> Unit,
    onShare: (Offer) -> Unit
) {
    ListDialog(
        title = "Angebote",
        intro = "Erstelle Angebote, verfolge die Rückmeldung und übernimm angenommene Angebote als Rechnungsentwurf.",
        addLabel = "Angebot erstellen",
        onAdd = onAdd,
        onDismiss = onDismiss,
        emptyText = if (offers.isEmpty()) "Noch keine Angebote" else null,
        emptyIcon = Icons.Default.ReceiptLong
    ) {
        items(offers, key = Offer::id) { offer ->
            val status = offerStatus(offer)
            ListEntry {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Block)) {
                    Column(Modifier.weight(1f)) {
                        Text(offer.customer, color = Ink, fontWeight = FontWeight.Bold)
                        Text("${offer.number} · gültig bis ${formatDate(offer.validUntil)}", color = Muted, fontSize = 12.sp)
                    }
                    Text(status, color = if (status == "Angenommen") Forest else Muted, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                Text(offerLines(offer).joinToString(" · ") { it.description }, color = Ink, fontSize = 13.sp, maxLines = 2)
                Text(formatEuro(offer.amountCents), color = Ink, fontWeight = FontWeight.Bold)
                EntryActions(icons = {
                    IconButton(onClick = { onShare(offer) }) { Icon(Icons.Default.PictureAsPdf, "Angebotsentwurf teilen", tint = Forest) }
                    if (offer.status == "Entwurf") IconButton(onClick = { onEdit(offer) }) { Icon(Icons.Default.Edit, "Bearbeiten", tint = Forest) }
                    IconButton(onClick = { onDelete(offer) }) { Icon(Icons.Default.DeleteOutline, "Löschen", tint = MaterialTheme.colorScheme.error) }
                }) {
                    when {
                        offer.status == "Entwurf" -> TextButton(onClick = { onMarkSent(offer) }) { ButtonLabel(Icons.Default.Send, "Versendet") }
                        status == "Versendet" -> {
                            TextButton(onClick = { onReject(offer) }) { ButtonLabel(Icons.Default.ThumbDown, "Absagen") }
                            Button(onClick = { onAccept(offer) }) { ButtonLabel(Icons.Default.CheckCircle, "Annehmen") }
                        }
                        offer.status == "Angenommen" && offer.convertedInvoiceId == null -> Button(onClick = { onConvert(offer) }) { ButtonLabel(Icons.Default.ReceiptLong, "Rechnung") }
                        offer.convertedInvoiceId != null -> Text("Rechnung erstellt", color = Forest, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun OfferEditorDialog(
    offer: Offer,
    customers: List<Customer>,
    products: List<Product>,
    onDismiss: () -> Unit,
    onSave: (Offer) -> Unit
) {
    var customer by remember(offer.id) { mutableStateOf(offer.customer) }
    var selectedCustomer by remember(offer.id) { mutableStateOf(customers.firstOrNull { it.id == offer.customerId }) }
    val offerLineInputs = remember(offer.id) {
        mutableStateListOf<OfferLineInput>().apply {
            addAll(offerLines(offer).map { OfferLineInput(it.description, if (offer.amountCents > 0) formatEuro(it.amountCents) else "") })
            if (offer.amountCents <= 0) clear().also { add(OfferLineInput("", "")) }
        }
    }
    var date by remember(offer.id) { mutableStateOf(offer.date.ifBlank { LocalDate.now().toString() }) }
    var validUntil by remember(offer.id) { mutableStateOf(offer.validUntil.ifBlank { LocalDate.now().plusDays(30).toString() }) }
    var menuExpanded by remember { mutableStateOf(false) }
    var productMenuExpanded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (offer.number.isBlank()) "Neues Angebot" else "Angebot bearbeiten", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            FormColumn {
                if (customers.isNotEmpty()) Box {
                    OutlinedTextField(
                        customer,
                        { value -> customer = value; selectedCustomer = customers.firstOrNull { it.name.equals(value, true) } },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Kunde") }, singleLine = true,
                        trailingIcon = { IconButton(onClick = { menuExpanded = true }) { Icon(Icons.Default.ArrowDropDown, "Kunden auswählen") } }
                    )
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        MenuEntries(customers.filter { customerName -> customerName.name.contains(customer, true) || customer.isBlank() }) { saved ->
                            DropdownMenuItem(text = { Text(saved.name) }, onClick = { customer = saved.name; selectedCustomer = saved; menuExpanded = false })
                        }
                    }
                } else OutlinedTextField(customer, { customer = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Kunde") }, singleLine = true)
                if (products.isNotEmpty()) Box {
                    OutlinedButton(onClick = { productMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                        ButtonLabel(Icons.Default.Inventory2, "Aus Produktkatalog übernehmen")
                    }
                    DropdownMenu(expanded = productMenuExpanded, onDismissRequest = { productMenuExpanded = false }) {
                        MenuEntries(products) { product ->
                            DropdownMenuItem(
                                text = { Column { Text(product.name); Text(formatEuro(product.unitPriceCents), color = Muted, fontSize = 12.sp) } },
                                onClick = {
                                    val line = OfferLineInput(product.description.ifBlank { product.name }, formatEuro(product.unitPriceCents))
                                    if (offerLineInputs.size == 1 && offerLineInputs[0].description.isBlank() && offerLineInputs[0].amount.isBlank()) offerLineInputs[0] = line
                                    else if (offerLineInputs.size < 20) offerLineInputs.add(line)
                                    productMenuExpanded = false
                                    error = null
                                }
                            )
                        }
                    }
                }
                Text("Angebotspositionen · Bruttobetrag je Position", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                offerLineInputs.forEachIndexed { index, line ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Tight)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.Tight)) {
                            OutlinedTextField(line.description, { value -> offerLineInputs[index] = line.copy(description = value); error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Position ${index + 1} · Leistung") }, singleLine = true)
                            OutlinedTextField(line.amount, { value -> offerLineInputs[index] = line.copy(amount = value); error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Betrag (€)") }, singleLine = true, keyboardOptions = MoneyKeyboard)
                        }
                        if (offerLineInputs.size > 1) IconButton(onClick = { offerLineInputs.removeAt(index); error = null }) { Icon(Icons.Default.DeleteOutline, "Position entfernen", tint = Muted) }
                    }
                }
                OutlinedButton(onClick = {
                    if (offerLineInputs.size < 20) offerLineInputs.add(OfferLineInput("", ""))
                    error = null
                }, modifier = Modifier.fillMaxWidth(), enabled = offerLineInputs.size < 20) {
                    ButtonLabel(Icons.Default.Add, "Position hinzufügen (${offerLineInputs.size}/20)")
                }
                DateField(date, { date = it }, "Angebotsdatum", Modifier.fillMaxWidth())
                DateField(validUntil, { validUntil = it }, "Gültig bis", Modifier.fillMaxWidth())
                Text("Das PDF wird als Entwurf markiert und ist noch kein rechtsgültiges Angebot.", color = Muted, fontSize = 12.sp)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val lines = offerLineInputs.map { InvoiceLine(it.description.trim(), parseEuroCents(it.amount) ?: 0L) }
                val total = runCatching { lines.fold(0L) { sum, line -> Math.addExact(sum, line.amountCents) } }.getOrNull()
                val parsedDate = runCatching { LocalDate.parse(date) }.getOrNull()
                val parsedValid = runCatching { LocalDate.parse(validUntil) }.getOrNull()
                when {
                    customer.isBlank() -> error = "Bitte gib einen Kunden an."
                    lines.any { it.description.isBlank() } -> error = "Bitte beschreibe jede Angebotsposition."
                    lines.any { it.amountCents <= 0 } -> error = "Bitte gib für jede Position einen gültigen positiven Betrag an."
                    total == null || total <= 0 -> error = "Die Summe der Angebotspositionen muss positiv und gültig sein."
                    parsedDate == null || parsedValid == null || parsedValid.isBefore(parsedDate) -> error = "Bitte prüfe Angebotsdatum und Gültigkeitsdatum."
                    else -> onSave(offer.copy(customer = customer.trim(), customerId = selectedCustomer?.id, customerAddress = selectedCustomer?.postalAddress.orEmpty(), customerEmail = selectedCustomer?.email.orEmpty(), description = lines.joinToString(" · ") { it.description }, amountCents = total, date = date, validUntil = validUntil, lines = lines))
                }
            }) { Text("Angebot speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}
