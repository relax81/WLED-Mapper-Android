package com.wledmapper.app

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wledmapper.app.text.AppLanguage
import com.wledmapper.app.ui.AppTab
import com.wledmapper.app.ui.MainViewModel
import com.wledmapper.app.ui.RegionsViewModel
import com.wledmapper.app.ui.screens.GridScreen
import com.wledmapper.app.ui.screens.RegionsScreen
import com.wledmapper.app.ui.screens.ScanScreen
import com.wledmapper.app.ui.screens.SetupScreen
import com.wledmapper.app.ui.theme.WledMapperTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val regionsViewModel: RegionsViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLanguage.load(newBase).overrideConfiguration()?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WledMapperTheme {
                MainScreen(viewModel, regionsViewModel)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.persistSettings()
    }
}

private const val TABLET_MIN_WIDTH_DP = 600

@Composable
private fun MainScreen(viewModel: MainViewModel, regionsViewModel: RegionsViewModel) {
    val context = LocalContext.current
    val tab by viewModel.tab.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> cameraGranted = granted }

    LaunchedEffect(Unit) {
        if (!cameraGranted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    // The camera screens are portrait only. On tablets the region editor may be rotated.
    val activity = LocalActivity.current
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP
    LaunchedEffect(tab, isTablet) {
        activity?.requestedOrientation = if (isTablet && tab == AppTab.REGIONS) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it.resolve(context)) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == AppTab.SETUP,
                    onClick = { viewModel.selectTab(AppTab.SETUP) },
                    icon = { Icon(Icons.Filled.Settings, null) },
                    label = { Text(stringResource(R.string.tab_setup)) },
                )
                NavigationBarItem(
                    selected = tab == AppTab.SCAN,
                    onClick = { viewModel.selectTab(AppTab.SCAN) },
                    icon = { Icon(Icons.Filled.CameraAlt, null) },
                    label = { Text(stringResource(R.string.tab_scan)) },
                )
                NavigationBarItem(
                    selected = tab == AppTab.GRID,
                    onClick = { viewModel.selectTab(AppTab.GRID) },
                    icon = { Icon(Icons.Filled.GridOn, null) },
                    label = { Text(stringResource(R.string.tab_grid)) },
                )
                NavigationBarItem(
                    selected = tab == AppTab.REGIONS,
                    onClick = { viewModel.selectTab(AppTab.REGIONS) },
                    icon = { Icon(Icons.Filled.Brush, null) },
                    label = { Text(stringResource(R.string.tab_regions)) },
                )
            }
        },
    ) { innerPadding ->
        val requestCamera = { permissionLauncher.launch(Manifest.permission.CAMERA) }
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
        when (tab) {
            AppTab.SETUP -> SetupScreen(viewModel, cameraGranted, requestCamera, contentModifier)
            AppTab.SCAN -> ScanScreen(viewModel, cameraGranted, requestCamera, contentModifier)
            AppTab.GRID -> GridScreen(viewModel, contentModifier)
            AppTab.REGIONS -> RegionsScreen(viewModel, regionsViewModel, contentModifier)
        }
    }
}
