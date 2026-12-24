package de.kontoklar.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Keeps only the API access in the encrypted app storage; access number, PIN and TAN are never saved. */
internal class ComdirectCredentialStore(context: Context) {
    private val preferences = SecureLocalPreferences(context.applicationContext)

    /** Unreadable storage counts as empty, so the user can enter the API access again. */
    fun load(): ComdirectCredentials? = runCatching {
        preferences.getString(KEY)?.takeIf(String::isNotBlank)
            ?.let(::JSONObject)?.let { ComdirectCredentials(it.getString("clientId"), it.getString("clientSecret")) }
    }.getOrNull()

    fun save(credentials: ComdirectCredentials) {
        val json = JSONObject().put("clientId", credentials.clientId).put("clientSecret", credentials.clientSecret)
        check(preferences.putString(KEY, json.toString(), commit = true)) { "Die API-Zugangsdaten konnten nicht gespeichert werden." }
    }

    fun delete() {
        check(preferences.putString(KEY, "", commit = true)) { "Die API-Zugangsdaten konnten nicht gelöscht werden." }
    }

    private companion object { const val KEY = "comdirect_api_credentials_v1" }
}

/**
 * One sign-in from the PIN to the saved data. As a ViewModel it survives turning the phone, because a lost
 * TAN request counts towards comdirect's lock. It never writes to saved state, so secrets stay in memory.
 */
internal class ComdirectSession(private val client: ComdirectClient) : ViewModel() {
    @Suppress("unused") // used by the default ViewModel factory
    constructor() : this(ComdirectClient())

    var open by mutableStateOf(false)
    var login by mutableStateOf<ComdirectLogin?>(null)
        private set
    var snapshot by mutableStateOf<LiveBankSnapshot?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    fun signIn(credentials: ComdirectCredentials, accessNumber: String, pin: String, store: ComdirectCredentialStore) = work {
        login = withContext(Dispatchers.IO) { client.start(credentials, accessNumber, pin).also { if (!isActive) client.signOut(it) } }
        store.save(credentials)
    }

    fun download(tan: String) = work {
        val current = login ?: return@work
        snapshot = withContext(Dispatchers.IO) {
            try {
                client.finish(current, tan)
            } finally {
                if (!isActive) client.signOut(current)
            }
        }
    }

    /** Hands the loaded data over and closes. After a failed save the data stays here for another try. */
    fun save(onSnapshot: (LiveBankSnapshot) -> Unit) {
        val loaded = snapshot ?: return
        runCatching { onSnapshot(loaded) }.onSuccess { close() }
            .onFailure { message = it.message ?: "Die Umsätze konnten nicht gespeichert werden." }
    }

    fun close() {
        if (busy) return
        open = false
        signOut()
        login = null
        snapshot = null
        message = null
    }

    /** A running request signs out by itself when it ends. */
    override fun onCleared() {
        if (!busy) signOut()
    }

    /** Outlives this ViewModel, whose own scope is already cancelled when the app closes. */
    private fun signOut() {
        val current = login ?: return
        CoroutineScope(Dispatchers.IO).launch { client.signOut(current) }
    }

    private fun work(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = error.message ?: "comdirect ist gerade nicht erreichbar."
            } finally {
                busy = false
            }
        }
    }
}

/** Login, TAN confirmation and download as one dialog. Typed secrets live in plain `remember`, never in saved state. */
@Composable
internal fun ComdirectDialog(
    session: ComdirectSession,
    credentialStore: ComdirectCredentialStore,
    hasAccounts: Boolean,
    onSnapshot: (LiveBankSnapshot) -> Unit,
    onOpenApiPage: () -> Unit,
    onForget: () -> Unit
) {
    val saved = remember { credentialStore.load() }
    var clientId by remember { mutableStateOf(saved?.clientId.orEmpty()) }
    var clientSecret by remember { mutableStateOf(saved?.clientSecret.orEmpty()) }
    var accessNumber by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var tan by remember { mutableStateOf("") }
    LaunchedEffect(session.snapshot) { session.save(onSnapshot) }

    fun signIn() {
        val enteredPin = pin
        pin = ""
        session.signIn(ComdirectCredentials(clientId.trim(), clientSecret.trim()), accessNumber.trim(), enteredPin, credentialStore)
    }
    fun confirm() {
        val enteredTan = tan
        tan = ""
        if (session.snapshot != null) session.save(onSnapshot) else session.download(enteredTan)
    }

    val busy = session.busy
    val current = session.login
    AlertDialog(
        // A tap beside the dialog must not throw away a TAN request; comdirect counts unused ones.
        onDismissRequest = { if (!busy && current == null) session.close() },
        title = { Text("comdirect abrufen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (current == null) {
                    Text("KontoKlar liest Kontostände, Umsätze und Depot direkt bei comdirect. Zugangsnummer und PIN gehen nur an comdirect und werden nicht gespeichert.", color = Muted, fontSize = 12.sp)
                    SecretField("Zugangsnummer", accessNumber, KeyboardType.Number, hidden = false) { accessNumber = it }
                    SecretField("PIN", pin, KeyboardType.NumberPassword) { pin = it }
                    if (saved == null) {
                        Text("Einmalig brauchst du die kostenlosen API-Zugangsdaten. Du findest sie auf der Website von comdirect.", color = Muted, fontSize = 12.sp)
                        TextButton(onClick = onOpenApiPage) { Text("API-Zugang bei comdirect öffnen") }
                        SecretField("Client-ID", clientId, KeyboardType.Password, hidden = false) { clientId = it }
                        SecretField("Client-Secret", clientSecret, KeyboardType.Password) { clientSecret = it }
                    }
                    // A restored backup brings accounts without API access.
                    if (saved != null || hasAccounts) TextButton(onClick = onForget, enabled = !busy) { Text("comdirect aus KontoKlar entfernen") }
                } else if (current.tanType == ComdirectTanType.PUSH) {
                    Text("Bestätige die Anmeldung jetzt in der photoTAN-App von comdirect. Tippe erst danach auf „Bestätigt“.", color = Ink)
                } else {
                    if (current.tanType == ComdirectTanType.PHOTO) {
                        val image = remember(current) {
                            runCatching { Base64.getMimeDecoder().decode(current.challenge) }.getOrNull()
                                ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                        }
                        if (image != null) Image(image, "photoTAN-Grafik", Modifier.fillMaxWidth())
                        else Text("Die photoTAN-Grafik ist nicht lesbar.", color = Ink)
                    } else Text("comdirect hat eine TAN an ${current.challenge} geschickt.", color = Ink)
                    if (!current.tanAccepted) SecretField("TAN", tan, KeyboardType.Number, hidden = false) { tan = it }
                }
                if (busy) Text("Verbindung mit comdirect …", color = Muted, fontSize = 12.sp)
                session.message?.let { Text(it, color = Ink, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            if (current == null) TextButton(
                onClick = ::signIn,
                enabled = !busy && listOf(accessNumber, pin, clientId, clientSecret).all(String::isNotBlank)
            ) { Text("Anmelden") }
            else TextButton(
                onClick = ::confirm,
                enabled = !busy && (current.tanAccepted || current.tanType == ComdirectTanType.PUSH || tan.isNotBlank())
            ) { Text(if (session.snapshot != null) "Erneut speichern" else if (current.tanAccepted) "Erneut laden" else "Bestätigt") }
        },
        dismissButton = { TextButton(onClick = session::close, enabled = !busy) { Text("Abbrechen") } }
    )
}

@Composable
private fun SecretField(label: String, value: String, keyboard: KeyboardType, hidden: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        // Password keyboards neither learn nor suggest what is typed.
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        visualTransformation = if (hidden) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier = Modifier.fillMaxWidth()
    )
}
