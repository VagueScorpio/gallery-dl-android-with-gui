package com.gallerydl.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.gallerydl.android.ui.GalleryDlApp
import com.gallerydl.android.ui.GalleryDlViewModel
import com.gallerydl.android.ui.theme.GalleryDLTheme

class MainActivity : ComponentActivity() {

    private val viewModel: GalleryDlViewModel by viewModels {
        val repo = (application as GalleryDlApplication).container.repository
        GalleryDlViewModel.Factory(repo)
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // App works gracefully even if optional permissions are declined.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestRuntimePermissionsIfNeeded()
        handleIncomingIntent(intent)

        setContent {
            GalleryDLTheme {
                GalleryDlApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /**
     * Collects shared text/URLs across all standard and OEM Share Sheet extras
     * (Chrome, Samsung Internet, Firefox, Reddit, X, etc.).
     */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val chunks = mutableListOf<String>()
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { chunks += it }
        intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { chunks += it }
        intent.getStringExtra(Intent.EXTRA_HTML_TEXT)?.let { chunks += it }
        intent.getStringArrayListExtra(Intent.EXTRA_TEXT)?.let { chunks += it }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i)
                item.text?.toString()?.let { chunks += it }
                item.uri?.toString()?.let { chunks += it }
            }
        }

        val combined = chunks.filter { it.isNotBlank() }.joinToString("\n")
        if (combined.isNotBlank()) {
            viewModel.handleSharedText(combined)
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_SUBJECT)
            intent.removeExtra(Intent.EXTRA_HTML_TEXT)
            intent.clipData = null
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val toRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                toRequest += Manifest.permission.POST_NOTIFICATIONS
            }
        }
        // Android 8.0–9.0 (API 26–28) need WRITE_EXTERNAL_STORAGE for public gallery export
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                toRequest += Manifest.permission.WRITE_EXTERNAL_STORAGE
            }
        }
        if (toRequest.isNotEmpty()) {
            permissionsLauncher.launch(toRequest.toTypedArray())
        }
    }
}
