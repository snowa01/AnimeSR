package com.animesr.player.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.animesr.player.BuildConfig
import com.animesr.player.ui.theme.CinemaColors

private data class CreditItem(val name: String, val license: String)

@Composable
fun AboutTab(screenWidthDp: Int) {
    val credits = remember {
        listOf(
            CreditItem("libmpv / FFmpeg", "LGPL / GPL"),
            CreditItem("Anime4K", "MIT"),
            CreditItem("CfL_Prediction & AMD FidelityFX CAS", "MIT"),
            CreditItem("Jetpack Compose & Jsoup", "Apache-2.0"),
            CreditItem("Bangumi API & KazumiRules", "开源")
        )
    }

    val dividerBrush = remember(CinemaColors.IsDark) {
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color(0x558A94A6), Color.Transparent)
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(bottom = 84.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "AnimeSR+",
                color = CinemaColors.TextPrimary,
                fontSize = if (screenWidthDp >= 720) 48.sp else 40.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.6).sp
            )
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .mirrorGlass(GlassLevel.Chip, cornerRadius = 10.dp)
                    .padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME}",
                    color = CinemaColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }

            Spacer(Modifier.height(34.dp))
            Box(
                modifier = Modifier
                    .width(220.dp)
                    .height(0.75.dp)
                    .background(dividerBrush)
            )
            Spacer(Modifier.height(32.dp))

            Text(
                text = "开源致谢",
                color = CinemaColors.TextMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.4.sp
            )
            Spacer(Modifier.height(18.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                credits.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = item.name,
                            color = CinemaColors.TextSecondary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = item.license,
                            color = CinemaColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}
