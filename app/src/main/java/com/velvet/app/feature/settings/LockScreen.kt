package com.velvet.app.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.security.AppLock
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LockViewModel @Inject constructor(private val appLock: AppLock) : ViewModel() {
    var error by mutableStateOf(false)
        private set
    fun submit(pin: String) = viewModelScope.launch { error = !appLock.tryPin(pin) }
}

@Composable
fun LockScreen(biometricAvailable: Boolean, onBiometric: () -> Unit, vm: LockViewModel = hiltViewModel()) {
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(biometricAvailable) { if (biometricAvailable) onBiometric() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(32.dp).systemBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("Enter your PIN", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) pin = it },
                singleLine = true,
                isError = vm.error,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                supportingText = { if (vm.error) Text("Wrong PIN") },
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { vm.submit(pin); pin = "" }, enabled = pin.length >= 4) { Text("Unlock") }
            if (biometricAvailable) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onBiometric) {
                    Icon(Icons.Default.Fingerprint, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Use fingerprint / face")
                }
            }
        }
    }
}
