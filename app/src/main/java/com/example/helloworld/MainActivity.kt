package com.example.helloworld

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.helloworld.ui.theme.HelloWorldTheme
import com.google.gson.GsonBuilder
import kotlinx.coroutines.*
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {

    private lateinit var wifiManager: WifiManager
    private val api = JarvisApiService.create()
    private var isScanning = false
    private val lastRooms = mutableListOf<String>()
    private var scanCount by mutableIntStateOf(0)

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
            Manifest.permission.CHANGE_WIFI_STATE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
        
        val missingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 1)
        }
    }

    private fun scanWifi(): List<ScanResult> {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }

        scanCount++
        @Suppress("DEPRECATION")
        wifiManager.startScan()
        return wifiManager.scanResults
    }

    private fun smooth(room: String): String {
        lastRooms.add(room)
        // Reduced window to 2 for faster response
        if (lastRooms.size > 2) lastRooms.removeAt(0)

        return lastRooms.groupBy { it }
            .maxByOrNull { it.value.size }
            ?.key ?: room
    }

    private fun startContinuousScan(updateUI: (String, List<ScanResult>) -> Unit) {
        isScanning = true
        CoroutineScope(Dispatchers.IO).launch {
            while (isScanning) {
                try {
                    val results = scanWifi()
                    val wifiMap = results.filter { it.level > -85 }.associate { it.BSSID to it.level }

                    if (wifiMap.isNotEmpty()) {
                        val response = api.detectRoom(WifiRequest(wifiMap)).execute()
                        if (response.isSuccessful) {
                            val room = response.body()?.room ?: "Unknown"
                            val stableRoom = smooth(room)
                            withContext(Dispatchers.Main) {
                                updateUI(stableRoom, results)
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            updateUI("Waiting for scan...", results)
                        }
                    }
                    // Reduced delay to 1 second for "immediate" changes
                    delay(1000)
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        updateUI("Error: ${e.message}", emptyList())
                    }
                    delay(2000)
                }
            }
        }
    }

    private fun collectData(roomName: String, wifiList: List<ScanResult>) {
        if (roomName.isEmpty()) {
            Toast.makeText(this, "Please enter a room name", Toast.LENGTH_SHORT).show()
            return
        }

        val wifiMap = wifiList.filter { it.level > -85 }.associate { it.BSSID to it.level }
        if (wifiMap.isEmpty()) {
            Toast.makeText(this, "No wifi data to collect", Toast.LENGTH_SHORT).show()
            return
        }

        val request = CollectRoomRequest(room = roomName, wifi = wifiMap)
        api.collectRoom(request).enqueue(object : Callback<ResponseBody> {
            override fun onResponse(call: Call<ResponseBody>, response: Response<ResponseBody>) {
                if (response.isSuccessful) {
                    Toast.makeText(this@MainActivity, "Data collected for $roomName", Toast.LENGTH_SHORT).show()
                    // Automatically download JSON after successful API call
                    downloadJson(roomName, wifiList)
                } else {
                    Toast.makeText(this@MainActivity, "Failed: ${response.code()}", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onFailure(call: Call<ResponseBody>, t: Throwable) {
                Toast.makeText(this@MainActivity, "Error: ${t.message}", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun downloadJson(roomName: String, wifiList: List<ScanResult>) {
        val name = if (roomName.isEmpty()) "Unknown" else roomName
        val wifiMap = wifiList.filter { it.level > -85 }.associate { it.BSSID to it.level }
        val data = CollectRoomRequest(room = name, wifi = wifiMap)
        
        val gson = GsonBuilder().setPrettyPrinting().create()
        val jsonString = gson.toJson(data)

        try {
            val fileName = "wifi_data_${name}_${System.currentTimeMillis()}.json"
            val file = File(getExternalFilesDir(null), fileName)
            FileOutputStream(file).use { 
                it.write(jsonString.toByteArray()) 
            }
            Toast.makeText(this, "Saved to: ${file.absolutePath}", Toast.LENGTH_LONG).show()
            android.util.Log.d("JARVIS", "JSON saved to: ${file.absolutePath}")
        } catch (e: Exception) {
            Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    @Composable
    fun JarvisScreen() {
        var status by remember { mutableStateOf("Listening for 'Jarvis'") }
        var currentRoom by remember { mutableStateOf("Unknown") }
        var wifiList by remember { mutableStateOf<List<ScanResult>>(emptyList()) }
        var roomInput by remember { mutableStateOf("") }

        Scaffold { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Jarvis Assistant",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Row {
                        IconButton(onClick = { downloadJson(roomInput, wifiList) }) {
                            Icon(Icons.Default.Download, contentDescription = "Download")
                        }
                        IconButton(onClick = {
                            wifiList = scanWifi()
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                
                OutlinedTextField(
                    value = roomInput,
                    onValueChange = { roomInput = it },
                    label = { Text("Room Name") },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { collectData(roomInput, wifiList) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Collect Sample")
                    }
                    
                    Spacer(modifier = Modifier.width(10.dp))
                    
                    Button(
                        onClick = {
                            isScanning = !isScanning
                            if (isScanning) {
                                status = "Tracking active..."
                                startContinuousScan { room, list ->
                                    currentRoom = room
                                    wifiList = list
                                }
                            } else {
                                status = "Tracking stopped"
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isScanning) "Stop Tracking" else "Start Tracking")
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
                
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(text = "Live Detection: $currentRoom", style = MaterialTheme.typography.titleMedium)
                        Text(text = "Total Scans: $scanCount", style = MaterialTheme.typography.bodySmall)
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
                
                Text(
                    text = "Current WiFi Data (to be collected)",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.align(Alignment.Start)
                )
                
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    items(wifiList.sortedByDescending { it.level }) { wifi ->
                        WiFiItem(wifi)
                    }
                }
            }
        }
    }

    @Composable
    fun WiFiItem(wifi: ScanResult) {
        val ssid = if (wifi.SSID.isEmpty()) "Hidden Network" else wifi.SSID
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Row(
                modifier = Modifier
                    .padding(12.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = ssid, style = MaterialTheme.typography.bodyLarge)
                    Text(text = "BSSID: ${wifi.BSSID}", style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    text = "${wifi.level} dBm",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}
