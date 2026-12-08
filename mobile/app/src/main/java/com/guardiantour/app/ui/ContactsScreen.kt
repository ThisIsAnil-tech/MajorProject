package com.guardiantour.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer
import com.guardiantour.app.data.ContactDto
import kotlinx.coroutines.launch

const val MAX_CONTACTS = 5

@Composable
private fun ContactRow(ct: ContactDto, onRemove: () -> Unit) {
    val g = LocalGt.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.bg).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(g.chip), contentAlignment = Alignment.Center) {
            Text(ct.name.trim().take(1).uppercase().ifEmpty { "?" }, color = g.primary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(ct.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = g.text)
            Text(listOf(ct.phone, ct.relation).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = g.textSecondary)
        }
        TextButton(onClick = onRemove) { Text("Remove", color = g.danger) }
    }
}

@Composable
fun ContactsScreen(c: AppContainer, onBack: (() -> Unit)? = null) {
    val g = LocalGt.current
    Column(Modifier.fillMaxSize().background(g.bg)) {
        SubPageHeader("Emergency contacts", onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { ContactsContent(c) }
    }
}

/** The contact list and the add form (used by the Contacts page and the Settings tab). */
@Composable
fun ContactsContent(c: AppContainer) {
    val g = LocalGt.current
    var contacts by remember { mutableStateOf<List<ContactDto>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("+91") }
    var relation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun explain(e: Throwable) = if (c.api.isNetworkError(e)) "Cannot reach the server (${c.session.serverUrl}). Check Settings → Custom." else e.message

    suspend fun load() {
        runCatching { c.api.contacts() }.onSuccess { contacts = it; error = null }.onFailure { error = explain(it) }
        loaded = true
    }
    LaunchedEffect(Unit) { load() }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        run {
            GtCard("👥 Your contacts", badge = { Badge("${contacts.size} / $MAX_CONTACTS", if (contacts.isEmpty()) Tone.WARN else Tone.NEUTRAL) }) {
                Hint("They get an SMS with your location when an SOS is sent, and another when it is resolved.")
                when {
                    !loaded -> Hint("Loading…")
                    contacts.isEmpty() -> Hint("No contacts yet. Add at least one person who should hear from you in an emergency.", color = g.warning)
                    else -> contacts.forEach { ct ->
                        ContactRow(ct) { scope.launch { runCatching { c.api.deleteContact(ct.id!!) }; load() } }
                    }
                }
            }

            GtCard("➕ Add a contact") {
                GtField(name, { name = it }, "Name")
                GtField(phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' } }, "Phone (with country code)", keyboard = KeyboardType.Phone)
                GtField(relation, { relation = it }, "Relation (optional, e.g. mother)")
                error?.let { Hint(it, color = g.danger) }
                Button(
                    enabled = name.isNotBlank() && phone.length > 8 && contacts.size < MAX_CONTACTS,
                    onClick = {
                        scope.launch {
                            runCatching { c.api.addContact(ContactDto(name = name.trim(), phone = phone, relation = relation.trim())) }
                                .onSuccess { name = ""; phone = "+91"; relation = ""; load() }
                                .onFailure { error = explain(it) }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (contacts.size >= MAX_CONTACTS) "Limit of $MAX_CONTACTS reached" else "Add contact") }
            }
        }
    }
}
