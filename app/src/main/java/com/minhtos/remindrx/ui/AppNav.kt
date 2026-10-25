package com.minhtos.remindrx.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

private const val TODAY = "today"
private const val MEDS = "meds"
private const val SETTINGS = "settings"
private const val DETAIL = "med/{id}"
private const val ENTRY = "entry?medId={medId}&scan={scan}"
private const val ADD = "entry?scan=true"

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(TODAY, "Today", Icons.Filled.DateRange),
    Tab(MEDS, "Medications", Icons.AutoMirrored.Filled.List),
    Tab(SETTINGS, "Settings", Icons.Filled.Settings),
)

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route

    Scaffold(
        bottomBar = {
            if (route in tabs.map { it.route }) {
                NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(TODAY) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = TODAY, modifier = Modifier.padding(padding)) {
            composable(TODAY) { TodayScreen(onAdd = { nav.navigate(ADD) }) }
            composable(MEDS) { MedicationsScreen(onAdd = { nav.navigate(ADD) }, onOpen = { nav.navigate("med/$it") }) }
            composable(SETTINGS) { SettingsScreen() }
            composable(DETAIL, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                MedicationDetailScreen(id, onEdit = { nav.navigate("entry?medId=$id") }, onDeleted = { nav.popBackStack(MEDS, inclusive = false) })
            }
            composable(
                ENTRY,
                arguments = listOf(
                    navArgument("medId") { type = NavType.LongType; defaultValue = -1L },
                    navArgument("scan") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                val medId = entry.arguments!!.getLong("medId").takeIf { it >= 0 }
                EntryScreen(
                    medicationId = medId,
                    startWithScan = entry.arguments!!.getBoolean("scan"),
                    onDone = { nav.popBackStack(TODAY, inclusive = false) },
                    onCancel = { nav.popBackStack() },
                )
            }
        }
    }
}
