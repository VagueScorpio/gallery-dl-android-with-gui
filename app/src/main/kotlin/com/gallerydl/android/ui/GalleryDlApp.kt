package com.gallerydl.android.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.gallerydl.android.ui.screens.DownloadScreen
import com.gallerydl.android.ui.screens.GalleryScreen
import com.gallerydl.android.ui.screens.QueueScreen
import com.gallerydl.android.ui.screens.SettingsScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryDlApp(
    viewModel: GalleryDlViewModel,
    modifier: Modifier = Modifier,
) {
    val selectedTab by viewModel.selectedTab.collectAsState()
    val jobs by viewModel.jobs.collectAsState()
    val media by viewModel.media.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    val activeJobsCount = remember(jobs) { jobs.count { it.status.isActive } }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val title = when (selectedTab) {
        AppTab.DOWNLOAD -> "GalleryDL"
        AppTab.QUEUE -> "Download Queue"
        AppTab.GALLERY -> "Saved Gallery"
        AppTab.SETTINGS -> "Auth & Settings"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = title,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == AppTab.DOWNLOAD,
                    onClick = { viewModel.selectTab(AppTab.DOWNLOAD) },
                    icon = { Icon(Icons.Default.Download, contentDescription = "Download") },
                    label = { Text("Download") },
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.QUEUE,
                    onClick = { viewModel.selectTab(AppTab.QUEUE) },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (activeJobsCount > 0) {
                                    Badge { Text("$activeJobsCount") }
                                }
                            },
                        ) {
                            Icon(Icons.Default.Queue, contentDescription = "Queue")
                        }
                    },
                    label = { Text("Queue") },
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.GALLERY,
                    onClick = { viewModel.selectTab(AppTab.GALLERY) },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (media.isNotEmpty()) {
                                    Badge { Text("${media.size.coerceAtMost(999)}") }
                                }
                            },
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = "Gallery")
                        }
                    },
                    label = { Text("Gallery") },
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.SETTINGS,
                    onClick = { viewModel.selectTab(AppTab.SETTINGS) },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                )
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        when (selectedTab) {
            AppTab.DOWNLOAD -> DownloadScreen(viewModel = viewModel, modifier = contentModifier)
            AppTab.QUEUE -> QueueScreen(viewModel = viewModel, modifier = contentModifier)
            AppTab.GALLERY -> GalleryScreen(viewModel = viewModel, modifier = contentModifier)
            AppTab.SETTINGS -> SettingsScreen(viewModel = viewModel, modifier = contentModifier)
        }
    }
}
