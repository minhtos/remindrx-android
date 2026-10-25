package com.minhtos.remindrx

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.minhtos.remindrx.ui.AppNav
import com.minhtos.remindrx.ui.theme.RemindRxTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { RemindRxTheme { AppNav() } }
    }

    override fun onStart() {
        super.onStart()
        // Self-heal: re-arm the 7-day window on every launch (covers revoked/changed exact-alarm permission).
        val alarms = (application as RemindRxApp).graph.alarms
        lifecycleScope.launch { alarms.rebuildAll() }
    }
}
