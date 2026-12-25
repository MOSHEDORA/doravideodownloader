package com.cliptube.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cliptube.mobile.state.HostState

private data class NavTab(val label: String, val icon: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipTubeRoot() {
    val tabs = remember {
        listOf(
            NavTab("Bot Host", Icons.Rounded.Router),
            NavTab("Download", Icons.Rounded.Download),
            NavTab("Files", Icons.Rounded.Folder),
            NavTab("Settings", Icons.Rounded.Settings)
        )
    }
    var selectedTab by remember { mutableIntStateOf(0) }
    val sharedUrl by HostState.sharedUrl.collectAsStateWithLifecycle()

    LaunchedEffect(sharedUrl) {
        if (!sharedUrl.isNullOrBlank()) {
            selectedTab = 1
        }
    }

    Scaffold(
        containerColor = CtColors.Bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CtColors.Bg),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Brush.linearGradient(listOf(CtColors.BrandRed, CtColors.BrandCoral))),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("Clip", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = CtColors.Text)
                        Text("Tube", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = CtColors.BrandRed)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "HOST",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = CtColors.Muted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(CtColors.CardAlt)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = CtColors.Card, tonalElevation = 0.dp) {
                tabs.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color.White,
                            selectedTextColor = CtColors.BrandCoral,
                            indicatorColor = CtColors.BrandRed,
                            unselectedIconColor = CtColors.Muted,
                            unselectedTextColor = CtColors.Muted
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> HostScreen(onOpenFiles = { selectedTab = 2 })
                1 -> DownloaderScreen(onOpenFiles = { selectedTab = 2 })
                2 -> FilesScreen()
                3 -> SettingsScreen()
            }
        }
    }
}
