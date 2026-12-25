package de.kontoklar.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun UnsavedChangesNotice(store: LocalData) {
    val scope = rememberCoroutineScope()
    if (!store.writeFailed) return
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Deine letzten Änderungen sind nicht gespeichert") },
        text = {
            Text(
                "KontoKlar konnte sie nicht auf das Gerät schreiben, zum Beispiel weil der Speicher voll ist. Du siehst sie noch, aber sie gehen verloren, wenn die App beendet wird.\n\n" +
                    "Gib Speicher frei und versuche es dann erneut."
            )
        },
        confirmButton = { TextButton(onClick = { scope.launch(Dispatchers.IO) { store.flush() } }) { Text("Erneut versuchen") } },
        dismissButton = { TextButton(onClick = { store.writeFailed = false }) { Text("Später") } }
    )
}
