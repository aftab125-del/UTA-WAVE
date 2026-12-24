package com.uta.wave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.uta.wave.data.account.AccountManager
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences

/**
 * Floating Liquid Glass top capsule bar for HomeScreen, visually paired with MiniPlayer,
 * surfacing Profile, Time Listened, and Settings only.
 */
@Composable
fun HomeTopFloatingBar(
    onOpenAccount: () -> Unit,
    onOpenListeningSummary: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val userPrefs = remember { UserPreferences.getInstance(context) }
    val settings by userPrefs.settingsFlow.collectAsState()
    val accountManager = remember { AccountManager.getInstance(context) }
    val userProfile by accountManager.profileFlow.collectAsState()
    val localDatabase = remember { LocalDatabase.getInstance(context) }
    val weeklySummary by localDatabase.weeklySummaryFlow.collectAsState()

    val glassConfig = LocalGlassEffectConfig.current
    val isGlassSelected = settings.miniplayerBackgroundStyle == "LIQUID_GLASS" ||
        glassConfig.isEnabledFor(GlassComponent.MINI_PLAYER)
    val useGlass = isGlassSelected && isGlassSupported()

    val adaptiveTextColor = when {
        glassConfig.textColor.isSpecified -> glassConfig.textColor
        useGlass && MaterialTheme.colorScheme.surface.luminance() > 0.5f -> Color.Black
        else -> Color.White
    }
    val chipFillColor = adaptiveTextColor.copy(alpha = 0.09f)
    val chipBorderColor = adaptiveTextColor.copy(alpha = 0.16f)

    val containerModifier = if (useGlass) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .liquidGlass(config = glassConfig, shape = RoundedCornerShape(28.dp))
    } else {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .shadow(
                elevation = 14.dp,
                shape = RoundedCornerShape(28.dp),
                spotColor = Color.Black.copy(alpha = 0.7f)
            )
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xEB0A0A0A), Color(0xF5000000))
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.06f))
                ),
                shape = RoundedCornerShape(28.dp)
            )
    }

    val profileLabel = userProfile.name.trim().takeIf { it.isNotBlank() } ?: "Profile"
    val listenedLabel = "${weeklySummary?.formattedTotalTime ?: "0m"} listened"

    Row(
        modifier = modifier
            .then(containerModifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // 1. Profile pill button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(CircleShape)
                .clickable(onClick = onOpenAccount)
                .padding(start = 2.dp, end = 8.dp, top = 2.dp, bottom = 2.dp)
        ) {
            if (!userProfile.avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = userProfile.avatarUrl,
                    contentDescription = "Profile",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(chipFillColor)
                        .border(1.dp, chipBorderColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AccountCircle,
                        contentDescription = "Profile",
                        tint = adaptiveTextColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = profileLabel,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp
                ),
                color = adaptiveTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp)
            )
        }

        // 2. Time listened + 3. Settings
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(chipFillColor)
                    .border(1.dp, chipBorderColor, CircleShape)
                    .clickable(onClick = onOpenListeningSummary)
                    .padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = "Time Listened",
                    tint = adaptiveTextColor,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = listenedLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    ),
                    color = adaptiveTextColor,
                    maxLines = 1
                )
            }

            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(chipFillColor)
                    .border(1.dp, chipBorderColor, CircleShape)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = adaptiveTextColor,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}
