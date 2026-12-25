package de.kontoklar.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
internal fun DamagedListsNotice(store: LocalData) {
    var lists by remember { mutableStateOf(store.unconfirmedDamagedLists()) }
    if (lists.isEmpty()) return
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Einige Daten sind beschädigt") },
        text = {
            Text(
                "Nicht mehr lesbar: ${lists.joinToString()}. Das konnte auf Android 8 und 9 beim Speichern großer Listen passieren und ist jetzt behoben.\n\n" +
                    "Die App zeigt diese Listen leer oder unvollständig an. Die beschädigten Daten bleiben auf dem Gerät und werden nicht überschrieben.\n\n" +
                    "Hast du eine ältere Sicherung, stelle sie wieder her." +
                    if ("Bankbuchungen" in lists) " Sonst lies deine Kontoauszüge neu ein." else ""
            )
        },
        confirmButton = { TextButton(onClick = { store.confirmDamagedLists(); lists = emptyList() }) { Text("Verstanden") } }
    )
}
