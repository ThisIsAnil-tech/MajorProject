package com.guardiantour.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.guardiantour.app.AppContainer

private data class Tab(val icon: String, val label: String)

private val TABS = listOf(Tab("🏠", "Safety Hub"), Tab("⚡", "Risk"), Tab("🕸️", "Mesh"), Tab("⚙️", "Settings"))

/** Bottom navigation like the prototype (Safety Hub · Mesh Net), plus Risk and Settings. */
@Composable
fun MainTabs(c: AppContainer, onContacts: () -> Unit, initialTab: Int = 0) {
    val g = LocalGt.current
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> HomeScreen(c, onContacts)
                1 -> RiskScreen(c)
                2 -> MeshScreen(c)
                else -> SettingsScreen(c, onContacts = onContacts)
            }
        }
        HorizontalDivider(color = g.border)
        NavigationBar(containerColor = g.surface) {
            TABS.forEachIndexed { i, t ->
                NavigationBarItem(
                    selected = tab == i,
                    onClick = { tab = i },
                    icon = { Text(t.icon, fontSize = 20.sp) },
                    label = { Text(t.label, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedTextColor = g.primary, unselectedTextColor = g.textSecondary, indicatorColor = g.chip,
                    ),
                )
            }
        }
    }
}
