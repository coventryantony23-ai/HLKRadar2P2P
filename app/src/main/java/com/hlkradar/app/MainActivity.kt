package com.hlkradar.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hlkradar.app.remote.Role
import com.hlkradar.app.ui.HlkRadarApp
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: RadarEngine by lazy { RadarEngine.get(application) }
    private val hasPerms = mutableStateOf(false)

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasPerms.value = checkPerms()
            vm.onPermissionsChanged()
        }

    private fun bluetoothPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Bluetooth is required; camera, microphone and notifications are asked for too. */
    private fun requestedPerms(): Array<String> {
        val list = bluetoothPerms().toMutableList()
        list += Manifest.permission.CAMERA
        list += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        return list.toTypedArray()
    }

    private fun checkPerms(): Boolean = bluetoothPerms().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasPerms.value = checkPerms()
        if (!hasPerms.value) permLauncher.launch(requestedPerms())

        // Screen stays on while sensors are connected, or always on a dedicated Phone A.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(vm.states, vm.remote.settings) { st, rs ->
                    st.values.any { it.online } || (rs.role == Role.STATION && rs.dedicated)
                }.collect { on ->
                    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        setContent {
            HlkRadarApp(
                vm = vm,
                hasPermissions = hasPerms.value,
                requestPermissions = { permLauncher.launch(requestedPerms()) },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        hasPerms.value = checkPerms()
        // opening the app is when Android lets us start the background service
        vm.ensureService()
    }
}
