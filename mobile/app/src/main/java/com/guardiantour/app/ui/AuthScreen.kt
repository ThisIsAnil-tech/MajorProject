package com.guardiantour.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.data.LoginReq
import com.guardiantour.app.data.RegisterReq
import kotlinx.coroutines.launch

@Composable
fun AuthScreen(c: AppContainer, onServerSettings: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("GuardianTour", style = MaterialTheme.typography.headlineMedium)
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, onClick = { tab = 0; error = null }, text = { Text("Log in") })
            Tab(tab == 1, onClick = { tab = 1; error = null }, text = { Text("Create account") })
        }
        if (tab == 1) OutlinedTextField(name, { name = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' } }, label = { Text("Phone (with country code)") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            password, { password = it }, label = { Text(if (tab == 1) "Password (min 8 characters)" else "Password") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = !busy,
            onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        val t = if (tab == 0) c.api.login(LoginReq(phone, password)) else c.api.register(RegisterReq(name, phone, password))
                        c.session.signIn(c.api, t)
                    } catch (e: Exception) {
                        error = if (c.api.isNetworkError(e)) "Cannot reach the server (${c.session.serverUrl})." else e.message
                    } finally { busy = false }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { if (busy) CircularProgressIndicator(Modifier.padding(2.dp)) else Text(if (tab == 0) "Log in" else "Create account") }
        TextButton(onClick = onServerSettings) { Text("Server: ${c.session.serverUrl}") }
    }
}
