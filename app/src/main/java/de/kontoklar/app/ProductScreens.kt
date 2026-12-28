package de.kontoklar.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp


@Composable
fun ProductManagerDialog(
    products: List<Product>,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Product) -> Unit,
    onDelete: (Product) -> Unit
) {
    ListDialog(
        title = "Produkte & Dienstleistungen",
        intro = "Speichere häufig angebotene Leistungen und Preise zur schnellen Übernahme in Rechnungen.",
        addLabel = "Katalogeintrag hinzufügen",
        onAdd = onAdd,
        onDismiss = onDismiss,
        emptyText = if (products.isEmpty()) "Katalog ist noch leer" else null,
        emptyIcon = Icons.Default.Inventory2
    ) {
        items(products, key = Product::id) { product ->
            ListEntry {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(product.name, color = Ink, fontWeight = FontWeight.SemiBold)
                        if (product.description.isNotBlank()) Text(product.description, color = Muted, fontSize = 12.sp, maxLines = 2)
                        Text(formatEuro(product.unitPriceCents), color = Forest, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { onEdit(product) }) { Icon(Icons.Default.Edit, "Bearbeiten", tint = Forest) }
                    IconButton(onClick = { onDelete(product) }) { Icon(Icons.Default.DeleteOutline, "Löschen", tint = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
fun ProductEditorDialog(product: Product, onDismiss: () -> Unit, onSave: (Product) -> Unit) {
    var name by remember(product.id) { mutableStateOf(product.name) }
    var description by remember(product.id) { mutableStateOf(product.description) }
    var price by remember(product.id) { mutableStateOf(if (product.unitPriceCents > 0) formatEuro(product.unitPriceCents) else "") }
    var error by remember(product.id) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (product.name.isBlank()) "Katalogeintrag hinzufügen" else "Katalogeintrag bearbeiten", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            FormColumn {
                OutlinedTextField(name, { name = it; error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(description, { description = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Rechnungsbeschreibung (optional)") })
                OutlinedTextField(price, { price = it; error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Preis inkl. USt. (€)") }, singleLine = true, keyboardOptions = MoneyKeyboard)
                Text("Beim Einfügen in eine Rechnung werden Beschreibung und Bruttopreis übernommen. Umsatzsteuer wird im aktuellen Rechnungsentwurf nicht separat berechnet.", color = Muted, fontSize = 12.sp)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cents = parseEuroCents(price)
                when {
                    name.isBlank() -> error = "Bitte gib einen Namen an."
                    cents == null -> error = "Bitte gib einen gültigen positiven Preis an."
                    else -> onSave(product.copy(name = name.trim(), description = description.trim(), unitPriceCents = cents))
                }
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}
