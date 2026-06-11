package com.example.hcseeder

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Single-screen seeder app.
 *
 * Flow on launch:
 *   1. Check that Health Connect is available.
 *   2. Check/request the WRITE permissions for the record types in seed.json.
 *   3. Once granted, enable the "Seed Data" button.
 *   4. Tapping it parses the bundled JSON, writes every record, and reports the count.
 */
class MainActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var seedButton: Button
    private lateinit var client: HealthConnectClient

    private val permissions = HealthConnectSeeder.PERMISSIONS

    // The Health Connect permission contract. The system returns the set of permissions the
    // user actually granted; we only proceed if ALL of ours are present.
    // Explicit type is required: the lambda references `requestPermissions` (to re-prompt),
    // which would otherwise make the property's type recursively self-dependent.
    private val requestPermissions: ActivityResultLauncher<Set<String>> =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            if (granted.containsAll(permissions)) {
                onPermissionsReady()
            } else {
                // Don't crash if the user declined — let them retry from the button.
                setStatus(getString(R.string.status_need_permissions))
                seedButton.text = getString(R.string.btn_grant)
                seedButton.isEnabled = true
                seedButton.setOnClickListener { requestPermissions.launch(permissions) }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusText = findViewById(R.id.statusText)
        seedButton = findViewById(R.id.seedButton)
        seedButton.isEnabled = false

        // Step 1: is Health Connect usable here? On Android 14 (API 34) it is part of the
        // framework, so a Pixel emulator at API 34+ reports SDK_AVAILABLE with no extra install.
        when (HealthConnectClient.getSdkStatus(this)) {
            HealthConnectClient.SDK_AVAILABLE -> {
                client = HealthConnectClient.getOrCreate(this)
                checkPermissions()
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                setStatus(getString(R.string.status_update_required))
            else ->
                setStatus(getString(R.string.status_unavailable))
        }
    }

    // Step 2: if permissions are already granted, go straight to ready; otherwise prompt.
    private fun checkPermissions() {
        lifecycleScope.launch {
            val granted = client.permissionController.getGrantedPermissions()
            if (granted.containsAll(permissions)) {
                onPermissionsReady()
            } else {
                setStatus(getString(R.string.status_requesting))
                requestPermissions.launch(permissions)
            }
        }
    }

    // Step 3: enable seeding.
    private fun onPermissionsReady() {
        setStatus(getString(R.string.status_ready))
        seedButton.text = getString(R.string.btn_seed)
        seedButton.isEnabled = true
        seedButton.setOnClickListener { seed() }
    }

    // Step 4: parse + write, off the main thread, reporting progress and a final count.
    private fun seed() {
        seedButton.isEnabled = false
        lifecycleScope.launch {
            try {
                val seeder = HealthConnectSeeder(client, assets)
                val total = withContext(Dispatchers.IO) {
                    seeder.seed { message -> runOnUiThread { setStatus(message) } }
                }
                setStatus(getString(R.string.status_done, total))
            } catch (e: Exception) {
                setStatus(getString(R.string.status_error, e.message ?: e.toString()))
            } finally {
                seedButton.isEnabled = true
            }
        }
    }

    private fun setStatus(text: String) {
        statusText.text = text
    }
}
