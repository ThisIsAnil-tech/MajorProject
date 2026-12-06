package com.guardiantour.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.data.ContactDto
import kotlinx.coroutines.launch

@Composable
fun ContactsScreen(c: AppContainer) {
    var contacts by remember { mutableStateOf<List<ContactDto>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var relation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() { runCatching { c.api.contacts() }.onSuccess { contacts = it; error = null }.onFailure { error = it.message } }
    LaunchedEffect(Unit) { load() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Emergency contacts (max 5)", style = MaterialTheme.typography.titleLarge)
        Text("They receive an SMS with your location when an SOS is sent.", style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(contacts, key = { it.id ?: it.phone }) { ct ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(ct.name, style = MaterialTheme.typography.titleMedium)
                            Text("${ct.phone}  ${ct.relation}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { scope.launch { runCatching { c.api.deleteContact(ct.id!!) }; load() } }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove ${ct.name}")
                        }
                    }
                }
            }
        }
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' } }, label = { Text("Phone") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(relation, { relation = it }, label = { Text("Relation (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = name.isNotBlank() && phone.length > 8 && contacts.size < 5,
            onClick = {
                scope.launch {
                    runCatching { c.api.addContact(ContactDto(name = name, phone = phone, relation = relation)) }
                        .onSuccess { name = ""; phone = "+91"; relation = ""; load() }
                        .onFailure { error = it.message }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Add contact") }
    }
}
