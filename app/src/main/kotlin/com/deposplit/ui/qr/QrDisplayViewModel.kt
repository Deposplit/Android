package com.deposplit.ui.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deposplit.R
import com.deposplit.driven_ports.RelaySettings
import com.deposplit.driving_ports.Identity
import com.deposplit.value_objects.IdentityIntegrity
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class QrDisplayViewModel(private val auth: Identity, private val relaySettings: RelaySettings) : ViewModel() {

    data class UiState(
        val frames: List<Bitmap> = emptyList(),
        @StringRes val error: Int? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        generate()
    }

    private fun generate() {
        viewModelScope.launch(Dispatchers.Default) {
            runCatching {
                // The QR is the one path by which a broken identity reaches another person's
                // phone, and the public keys survive a restore that the private ones do not — so
                // a code encoded here would scan cleanly and name an identity nobody can use.
                // The launch gate should have caught that already; this is the second lock.
                require(auth.integrity() == IdentityIntegrity.INTACT) { "identity is not usable" }
                val verifyKey = requireNotNull(auth.verifyKey()) { "no verify key" }
                val encKey = requireNotNull(auth.encKey()) { "no enc key" }
                val payload = encodeQrPayload(auth.pseudonym(), verifyKey, encKey, relaySettings.getDefaultRelayBaseUrl())
                QrFrames.split(payload).map(::toBitmap)
            }.onSuccess { frames ->
                _uiState.value = UiState(frames = frames)
            }.onFailure {
                _uiState.value = UiState(error = R.string.qr_display_error_fallback)
            }
        }
    }

    // One pixel per module, which the screen scales up: asking for no size at all gives the smallest.
    private fun toBitmap(frame: String): Bitmap {
        val modules = QRCodeWriter().encode(frame, BarcodeFormat.QR_CODE, 0, 0)
        val pixels = IntArray(modules.width * modules.height) { i ->
            if (modules[i % modules.width, i / modules.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, modules.width, modules.height, Bitmap.Config.ARGB_8888)
    }
}
