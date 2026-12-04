package com.leaseting.parkingterminal

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.leaseting.parkingterminal.ui.ParkingTerminalApp
import com.leaseting.parkingterminal.ui.theme.LeasetingParkingTerminalTheme

class MainActivity : ComponentActivity() {

    private val container
        get() = (application as ParkingTerminalApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LeasetingParkingTerminalTheme {
                ParkingTerminalApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        container.startCardReader(this)
    }

    override fun onPause() {
        super.onPause()
        container.stopCardReader(this)
    }

    /** A tapped card arrives here, pausing and resuming the activity around it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        container.onCardIntent(intent)
    }
}
