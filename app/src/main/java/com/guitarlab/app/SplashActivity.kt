package com.guitarlab.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guitarlab.app.R
import kotlinx.coroutines.delay

/**
 * 启动页:淡入 → 停留 → 淡出(约 1.2 秒),中央图标 + SpinRec,右下角 made by zlhz。
 */
class SplashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val activity = this
        setContent {
            SplashContent(onFinish = {
                activity.startActivity(Intent(activity, MainActivity::class.java))
                activity.finish()
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            })
        }
    }
}

@Composable
private fun SplashContent(onFinish: () -> Unit) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        alpha.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
        delay(420)
        alpha.animateTo(0f, tween(330, easing = FastOutSlowInEasing))
        onFinish()
    }

    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFFDE7D8), Color(0xFFFBD3BC))))
    ) {
        Column(
            Modifier.align(Alignment.Center).graphicsLayer { this.alpha = alpha.value },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painterResource(R.drawable.splash_logo),
                contentDescription = null,
                modifier = Modifier.size(120.dp)
            )
            Spacer(Modifier.height(18.dp))
            Text("SpinRec", fontSize = 34.sp, fontWeight = FontWeight.Black, color = Color(0xFF33302E))
            Spacer(Modifier.height(6.dp))
            Text("弹唱修音 · 一键好听", fontSize = 13.sp, color = Color(0xFF9A7B62))
        }
        Text(
            "made by zlhz",
            fontSize = 11.sp, color = Color(0xFFB08968),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .graphicsLayer { this.alpha = alpha.value }
        )
    }
}
