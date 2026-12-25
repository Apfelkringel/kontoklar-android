package de.kontoklar.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val MEGABYTE = 1_000_000L

/** Shows a screen of its own and returns true as long as the device has no room to move the old lists. */
@Composable
internal fun spaceIsMissing(store: LocalData): Boolean {
    var missing by remember { mutableStateOf(store.missingSpace()) }
    val space = missing ?: return false
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Zu wenig freier Speicher", style = MaterialTheme.typography.headlineSmall)
            Text(
                "KontoKlar ordnet deine Daten einmalig neu. Dafür braucht die App etwa ${(space.needed + MEGABYTE - 1) / MEGABYTE} MB freien Speicher." +
                    if (space.free < space.needed) " Frei sind gerade ${space.free / MEGABYTE} MB." else ""
            )
            Text("Es gehen keine Daten verloren. Mach auf deinem Gerät Platz und versuche es dann noch einmal.")
            Button(onClick = { missing = store.missingSpace() }, Modifier.fillMaxWidth()) { Text("Erneut versuchen") }
        }
    }
    return true
}
