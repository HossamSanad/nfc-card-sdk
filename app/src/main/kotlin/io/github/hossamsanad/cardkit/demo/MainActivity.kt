package io.github.hossamsanad.cardkit.demo

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.hossamsanad.cardkit.android.NfcCardReader

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private lateinit var reader: NfcCardReader
    private var nfc by mutableStateOf(NfcCardReader.Availability.UNSUPPORTED)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bars get light icons whatever the system theme.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        reader = NfcCardReader(this)
        setContent {
            CardKitTheme {
                App(viewModel = viewModel, nfc = nfc)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The user may have switched NFC on or off while the app was in the background.
        nfc = reader.availability
        reader.start(
            listener = viewModel.traceListener,
            onFailure = viewModel::onReadFailure,
        ) { channel ->
            viewModel.scan("NFC card", channel)
        }
    }

    override fun onPause() {
        super.onPause()
        reader.stop()
    }
}
