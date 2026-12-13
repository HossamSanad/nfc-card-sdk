package io.github.hossamsanad.cardkit.demo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hossamsanad.cardkit.android.NfcCardReader

/** Test tags, so UI tests do not depend on wording. */
object Tags {
    const val READ_SIMULATED = "read-simulated"
    const val CARD_LABEL = "card-label"
    const val TRACE_COMMAND = "trace-command"
    const val KEY_STATUS = "key-status"
    const val KEY_RESULT = "key-result"
    const val VERIFIER_URL = "verifier-url"
}

private val Mono = FontFamily.Monospace

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(viewModel: MainViewModel, nfc: NfcCardReader.Availability) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val card by viewModel.card.collectAsStateWithLifecycle()
    val key by viewModel.key.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("CardKit Demo", fontWeight = FontWeight.SemiBold) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = CardKitColors.Background),
                )
                PrimaryTabRow(selectedTabIndex = tab, containerColor = CardKitColors.Background) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Card") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Device key") })
                }
            }
        },
    ) { padding ->
        when (tab) {
            0 -> CardScreen(card, nfc, viewModel::readSimulatedCard, padding)
            else -> KeyScreen(key, viewModel::createKey, viewModel::deleteKey, viewModel::enrollAndProve, padding)
        }
    }
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = CardKitColors.Surface,
        border = BorderStroke(1.dp, CardKitColors.Outline),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = CardKitColors.TextMuted,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

// Card

@Composable
private fun CardScreen(
    state: CardUiState,
    nfc: NfcCardReader.Availability,
    onReadSimulated: () -> Unit,
    padding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Panel {
                Text(
                    when (nfc) {
                        NfcCardReader.Availability.READY -> "Hold a contactless card to the back of the phone."
                        NfcCardReader.Availability.DISABLED -> "NFC is switched off. Turn it on in the system settings to read a card."
                        NfcCardReader.Availability.UNSUPPORTED -> "This device has no NFC. The simulated card works everywhere."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = onReadSimulated, modifier = Modifier.testTag(Tags.READ_SIMULATED)) {
                    Text("Read simulated card")
                }
            }
        }

        state.error?.let { message ->
            item { Text(message, color = CardKitColors.Error, style = MaterialTheme.typography.bodyMedium) }
        }

        state.label?.let { label ->
            item {
                Panel {
                    Text(state.source.orEmpty(), style = MaterialTheme.typography.labelMedium, color = CardKitColors.TextMuted)
                    Text(
                        label,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag(Tags.CARD_LABEL),
                    )
                }
            }
        }

        for (section in state.sections) {
            item { SectionTitle(section.title) }
            item {
                Panel {
                    if (section.raw != null) {
                        Text("Not BER-TLV", style = MaterialTheme.typography.labelSmall, color = CardKitColors.TextMuted)
                        Hex(section.raw, CardKitColors.Text)
                    }
                    section.rows.forEach { TlvRowView(it) }
                }
            }
        }

        if (state.trace.isNotEmpty()) {
            item { SectionTitle("Protocol trace · ${state.trace.size} exchanges") }
            items(state.trace) { TraceEntryView(it) }
        }
    }
}

@Composable
private fun Hex(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp, color = color, modifier = modifier)
}

@Composable
private fun TlvRowView(row: TlvRow) {
    Row(Modifier.padding(start = (row.depth * 14).dp, top = 3.dp, bottom = 3.dp)) {
        Text(
            row.tag,
            fontFamily = Mono,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = CardKitColors.Accent,
            modifier = Modifier.width(60.dp),
        )
        Column {
            row.name?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CardKitColors.Text) }
            row.value?.let { Hex(it, CardKitColors.TextMuted) }
        }
    }
}

@Composable
private fun TraceEntryView(entry: TraceEntry) {
    Panel {
        Row {
            Text("»", fontFamily = Mono, fontSize = 12.sp, color = CardKitColors.Command, modifier = Modifier.width(18.dp))
            Hex(entry.command, CardKitColors.Command, Modifier.testTag(Tags.TRACE_COMMAND))
        }
        Row(Modifier.padding(top = 4.dp)) {
            Text("«", fontFamily = Mono, fontSize = 12.sp, color = CardKitColors.Response, modifier = Modifier.width(18.dp))
            Hex(entry.response, CardKitColors.Response)
        }
        Text(
            "%.2f ms".format(entry.millis),
            style = MaterialTheme.typography.labelSmall,
            color = CardKitColors.TextMuted,
            modifier = Modifier.align(Alignment.End),
        )
    }
}

// Device key

@Composable
private fun KeyScreen(
    state: KeyUiState,
    onCreate: () -> Unit,
    onDelete: () -> Unit,
    onProve: (String) -> Unit,
    padding: PaddingValues,
) {
    // 10.0.2.2 is the development machine as seen from the Android emulator.
    var url by rememberSaveable { mutableStateOf("http://10.0.2.2:8080") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Panel {
                Text(
                    if (state.exists) "Key ready" else "No key yet",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag(Tags.KEY_STATUS),
                )
                Text(
                    "An EC P-256 signing key generated inside the Android Keystore. The private key cannot leave it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CardKitColors.TextMuted,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (state.exists) {
                    Spacer(Modifier.height(12.dp))
                    Fact("Protection", state.securityLevel.orEmpty())
                    Fact("Attestation", if (state.chainLength == 1) "1 certificate" else "${state.chainLength} certificates")
                    Fact("SHA-256 of public key", state.fingerprint.orEmpty() + " …")
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.exists) {
                        OutlinedButton(onClick = onDelete, enabled = !state.busy) { Text("Delete key") }
                    } else {
                        Button(onClick = onCreate, enabled = !state.busy) { Text("Create key") }
                    }
                }
            }
        }

        item { SectionTitle("Prove possession to a verifier") }
        item {
            Panel {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Verifier address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag(Tags.VERIFIER_URL),
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { onProve(url) }, enabled = !state.busy) { Text("Enrol and prove") }
                    if (state.busy) CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                }
                state.result?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp).testTag(Tags.KEY_RESULT),
                    )
                }
            }
        }
    }
}

@Composable
private fun Fact(name: String, value: String) {
    Column(Modifier.padding(vertical = 3.dp)) {
        Text(name, style = MaterialTheme.typography.labelSmall, color = CardKitColors.TextMuted)
        Hex(value, CardKitColors.Text)
    }
}
