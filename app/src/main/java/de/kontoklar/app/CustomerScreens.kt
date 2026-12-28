package de.kontoklar.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.People
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp


@Composable
fun CustomerManagerDialog(
    customers: List<Customer>,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Customer) -> Unit,
    onDelete: (Customer) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val visible = customers.filter { customer ->
        listOf(customer.name, customer.email, customer.city).any { it.contains(query, ignoreCase = true) }
    }
    ListDialog(
        title = "Kunden",
        intro = "Gespeicherte Kunden kannst du bei Rechnungen auswählen.",
        addLabel = "Kunden hinzufügen",
        onAdd = onAdd,
        onDismiss = onDismiss,
        emptyText = if (customers.isEmpty()) "Noch keine Kunden" else if (visible.isEmpty()) "Keine Treffer" else null,
        emptyIcon = Icons.Default.People,
        search = { OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Kunden suchen") }, singleLine = true) }
    ) {
        items(visible, key = Customer::id) { customer ->
            ListEntry(onClick = { onEdit(customer) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(customer.name, color = Ink, fontWeight = FontWeight.SemiBold)
                        Text(listOf(customer.email, customer.city).filter(String::isNotBlank).joinToString(" · ").ifBlank { "Keine Kontaktdaten" }, color = Muted, fontSize = 12.sp)
                    }
                    IconButton(onClick = { onEdit(customer) }) { Icon(Icons.Default.Edit, "Bearbeiten", tint = Forest) }
                    IconButton(onClick = { onDelete(customer) }) { Icon(Icons.Default.DeleteOutline, "Löschen", tint = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
fun CustomerEditorDialog(customer: Customer, onDismiss: () -> Unit, onSave: (Customer) -> Unit) {
    var name by remember(customer.id) { mutableStateOf(customer.name) }
    var email by remember(customer.id) { mutableStateOf(customer.email) }
    var street by remember(customer.id) { mutableStateOf(customer.street) }
    var postalCode by remember(customer.id) { mutableStateOf(customer.postalCode) }
    var city by remember(customer.id) { mutableStateOf(customer.city) }
    var taxNumber by remember(customer.id) { mutableStateOf(customer.taxNumber) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (customer.name.isBlank()) "Kunde hinzufügen" else "Kunde bearbeiten", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            FormColumn {
                Text("Kunden-Stammdaten werden lokal auf diesem Gerät gespeichert.", color = Muted, fontSize = 12.sp)
                OutlinedTextField(name, { name = it; error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Name / Unternehmen") }, singleLine = true)
                OutlinedTextField(email, { email = it }, modifier = Modifier.fillMaxWidth(), label = { Text("E-Mail") }, singleLine = true)
                OutlinedTextField(street, { street = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Straße und Hausnummer") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(Space.Near)) {
                    OutlinedTextField(postalCode, { postalCode = it }, modifier = Modifier.weight(1f), label = { Text("PLZ") }, singleLine = true)
                    OutlinedTextField(city, { city = it }, modifier = Modifier.weight(2f), label = { Text("Ort") }, singleLine = true)
                }
                OutlinedTextField(taxNumber, { taxNumber = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Steuernummer / USt-IdNr. (optional)") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank()) error = "Bitte gib einen Namen an."
                else onSave(customer.copy(name = name.trim(), email = email.trim(), street = street.trim(), postalCode = postalCode.trim(), city = city.trim(), taxNumber = taxNumber.trim()))
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

