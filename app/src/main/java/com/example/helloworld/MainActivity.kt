package com.example.helloworld

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.helloworld.ui.theme.HelloWorldTheme
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {

    private lateinit var wifiManager: WifiManager
    private val api = JarvisApiService.create()
    private var isScanning = false
    private val lastRooms = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        requestPermissions()

        // Start wake word service
        val intent = Intent(this, WakeWordService::class.java)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }

        enableEdgeToEdge()

        setContent {
            HelloWorldTheme {
                JarvisScreen()
            }
        }
    }

    private fun requestPermissions() {
        val permissions = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_WIFI_STATE,
            Manifest.permission.CHANGE_WIFI_STATE
        )
        
        val missingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 1)
        }
    }

    private fun scanWifi(): Map<String, Int> {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return emptyMap()
        }

        @Suppress("DEPRECATION")
        wifiManager.startScan()
        val results = wifiManager.scanResults
        val wifiMap = mutableMapOf<String, Int>()

        for (result in results) {
            if (result.level > -85) { // filter weak signals
                wifiMap[result.BSSID] = result.level
            }
        }
        return wifiMap
    }

    private fun smooth(room: String): String {
        lastRooms.add(room)
        if (lastRooms.size > 5) lastRooms.removeAt(0)

        return lastRooms.groupBy { it }
            .maxByOrNull { it.value.size }
            ?.key ?: room
    }

    private fun startContinuousScan(updateUI: (String) -> Unit) {
        isScanning = true
        CoroutineScope(Dispatchers.IO).launch {
            while (isScanning) {
                try {
                    val wifi = scanWifi()
                    if (wifi.isNotEmpty()) {
                        val response = api.detectRoom(WifiRequest(wifi)).execute()
                        if (response.isSuccessful) {
                            val room = response.body()?.room ?: "Unknown"
                            val stableRoom = smooth(room)
                            withContext(Dispatchers.Main) {
                                updateUI(stableRoom)
                            }
                        }
                    }
                    delay(5000)
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        updateUI("Error: ${e.message}")
                    }
                    delay(5000)
                }
            }
        }
    }

    @Composable
    fun JarvisScreen() {
        var status by remember { mutableStateOf("Listening for 'Jarvis'") }
        var currentRoom by remember { mutableStateOf("Unknown") }

        Scaffold { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Jarvis Assistant",
                    style = MaterialTheme.typography.headlineMedium
                )

                Spacer(modifier = Modifier.height(20.dp))
                Text(text = status)
                
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Current Room: $currentRoom",
                    style = MaterialTheme.typography.bodyLarge
                )

                Spacer(modifier = Modifier.height(30.dp))

                Row {
                    Button(onClick = {
                        status = "Tracking active..."
                        startContinuousScan { room ->
                            currentRoom = room
                        }
                    }) {
                        Text("Start Tracking")
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Button(onClick = {
                        isScanning = false
                        status = "Tracking stopped"
                    }) {
                        Text("Stop")
                    }
                }
            }
        }
    }
}
