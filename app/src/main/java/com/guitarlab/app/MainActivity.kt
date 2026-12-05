package com.guitarlab.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.guitarlab.app.audio.*
import com.guitarlab.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.abs
import kotlin.math.roundToInt

/** 卡片错峰进场动画:淡入 + 上浮 */
@Composable
fun Modifier.enterStagger(index: Int): Modifier {
    var shown by remember { mutableStateOf(false) }
    val t = remember(index) { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (!shown) {
            shown = true
            delay(index * 70L)
            t.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
        } else {
            t.snapTo(1f)
        }
    }
    return graphicsLayer {
        alpha = t.value
        translationY = (1f - t.value) * 46f
    }
}

// ---------------- 拼多多风配色 ----------------

private val PddRed = Color(0xFFE02E24)
private val PddOrange = Color(0xFFFF6A3D)
private val PddScheme = lightColorScheme(
    primary = PddRed,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFEDEB),
    onPrimaryContainer = PddRed,
    background = Color(0xFFF6F6F6),
    onBackground = Color(0xFF222222),
    surface = Color.White,
    onSurface = Color(0xFF222222),
    surfaceVariant = Color(0xFFF2F2F2),
    onSurfaceVariant = Color(0xFF666666),
    outlineVariant = Color(0xFFEAEAEA),
    error = Color(0xFFD32F2F),
    errorContainer = Color(0xFFFFE9E7),
    onErrorContainer = Color(0xFF8C1D18)
)

/** 修音力度 5 档:(strength 值, 名称, 用途说明——实际修正覆盖率按 sqrt 感知曲线) */
private val STRENGTH_LEVELS = listOf(
    Triple(0.1f, "轻柔润色", "实际修正约 32% 偏差:极轻微润色,几乎保持原声"),
    Triple(0.3f, "自然纠偏", "实际修正约 55% 偏差:音准明显改善且听不出修音痕迹,日常推荐"),
    Triple(0.5f, "标准修音", "实际修正约 71% 偏差:音准扎实,适合出作品"),
    Triple(0.75f, "强力修音", "实际修正约 87% 偏差:接近完全贴准,跑调多时用"),
    Triple(1.0f, "电音效果", "修正 100%:每个音完全钉死在音阶上,经典电音")
)

/** 电音模式浓度档:(maxShift 半音上限, 名称, 用途说明) */
private val ELECTRONIC_LEVELS = listOf(
    Triple(0.5, "轻度电音", "最多修半音:轻微机械感,保留原味"),
    Triple(1.0, "标准DJ", "完全锁死音阶:经典 DJ 电音效果"),
    Triple(2.0, "重度变形", "允许大幅移调:夸张机械感,效果拉满")
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = PddScheme) {
                AppRoot()
            }
        }
    }
}

private enum class Page { HOME, RANGE, MINE, RECORD, PROCESS, ELECTRONIC }

@Composable
fun AppRoot() {
    var page by remember { mutableStateOf(Page.HOME) }
    var pendingFile by remember { mutableStateOf<java.io.File?>(null) }
    var pendingDenoise by remember { mutableIntStateOf(1) }

    // Android 13+ 预测性返回:二级页按系统返回键回到首页,而不是退出应用
    BackHandler(
        enabled = page == Page.RECORD || page == Page.PROCESS || page == Page.ELECTRONIC
    ) { page = Page.HOME }

    AnimatedContent(
        targetState = page,
        transitionSpec = {
            (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 10 })
                .togetherWith(fadeOut(tween(130)))
        },
        label = "pageTransition"
    ) { p ->
        when (p) {
            Page.RECORD -> RecordScreen(
                onBack = { page = Page.HOME },
                onUse = { f -> pendingFile = f; page = Page.PROCESS }
            )
            Page.PROCESS -> ProcessScreen(
                initialFile = pendingFile, mode = "normal", initialDenoise = pendingDenoise,
                onBack = { page = Page.HOME }
            )
            Page.ELECTRONIC -> ProcessScreen(
                initialFile = pendingFile, mode = "electronic", initialDenoise = pendingDenoise,
                onBack = { page = Page.HOME }
            )
            else -> Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    NavigationBar(containerColor = Color.White) {
                        NavigationBarItem(
                            selected = p == Page.HOME, onClick = { page = Page.HOME },
                            icon = { Icon(Icons.Filled.Home, null) }, label = { Text("首页") }
                        )
                        NavigationBarItem(
                            selected = p == Page.RANGE, onClick = { page = Page.RANGE },
                            icon = {
                                BadgedBox(badge = { Badge { Text("新") } }) {
                                    Icon(Icons.Filled.GraphicEq, null)
                                }
                            }, label = { Text("测音域") }
                        )
                        NavigationBarItem(
                            selected = p == Page.MINE, onClick = { page = Page.MINE },
                            icon = { Icon(Icons.Filled.Person, null) }, label = { Text("我的") }
                        )
                    }
                }
            ) { pad ->
                Box(Modifier.padding(pad)) {
                    when (p) {
                        Page.HOME -> HomeScreen(
                            onRecord = { page = Page.RECORD },
                            onProcess = { pendingFile = null; pendingDenoise = 1; page = Page.PROCESS },
                            onNeural = { pendingFile = null; pendingDenoise = 2; page = Page.PROCESS },
                            onRange = { page = Page.RANGE },
                            onElectronic = { pendingFile = null; pendingDenoise = 1; page = Page.ELECTRONIC },
                            onOpenFile = { f -> pendingFile = f; pendingDenoise = 1; page = Page.PROCESS }
                        )
                        Page.RANGE -> RangeTestScreen()
                        Page.MINE -> MineScreen()
                        else -> {}
                    }
                }
            }
        }
    }
}

// ---------------- 通用组件 ----------------

/** 二级页红色顶栏 */
@Composable
fun RedTopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.horizontalGradient(listOf(PddRed, PddOrange)))
            .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("‹ 返回", color = Color.White, fontSize = 14.sp,
            modifier = Modifier.clickable(onClick = onBack)
                .padding(horizontal = 12.dp, vertical = 8.dp))
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun EntryItem(title: String, sub: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(54.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = PddRed, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(sub, fontSize = 11.sp, color = Color.Gray)
    }
}

/** 金刚区彩色入口 */
@Composable
fun KingKong(icon: ImageVector, label: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(46.dp).background(color.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = color, modifier = Modifier.size(24.dp)) }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

/** 公告栏:红徽章 + 轮播 */
@Composable
fun NoticeBar() {
    val notices = listOf(
        "新功能:DeepFilterNet3 神经降噪,清底噪不染色",
        "修音力度 5 档可调,支持自动识别弹唱调性",
        "音域测试:自由唱一段,自动生成音域频谱图",
        "全部功能本地离线处理,音频绝不出手机"
    )
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3200)
            idx = (idx + 1) % notices.size
        }
    }
    Row(
        Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.background(Color(0xFFFFE24A), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp)
        ) { Text("公告", fontSize = 10.sp, color = PddRed, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(4.dp))) {
            AnimatedContent(
                targetState = idx,
                transitionSpec = {
                    (slideInVertically(tween(300)) { it } + fadeIn(tween(300)))
                        .togetherWith(slideOutVertically(tween(300)) { -it } + fadeOut(tween(200)))
                },
                label = "notice"
            ) { i ->
                Text(notices[i], fontSize = 11.sp, color = Color.White, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

/** 拼多多式 CTA 大按钮:红橙渐变 + 金字 */
@Composable
fun CtaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(120), label = "ctaScale")
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .background(
                if (enabled) Brush.horizontalGradient(listOf(PddRed, PddOrange))
                else Brush.horizontalGradient(listOf(Color(0xFFCCCCCC), Color(0xFFBBBBBB))),
                RoundedCornerShape(50)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) Color(0xFFFFE24A) else Color(0xFF888888),
            fontSize = 16.sp, fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun FeatureRow(title: String, desc: String) {
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Check, null, tint = PddRed, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text("$title · ", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(desc, fontSize = 13.sp, color = Color.Gray)
    }
}

// ---------------- 首页 ----------------

@Composable
fun HomeScreen(
    onRecord: () -> Unit,
    onProcess: () -> Unit,
    onNeural: () -> Unit,
    onRange: () -> Unit,
    onElectronic: () -> Unit,
    onOpenFile: (java.io.File) -> Unit
) {
    val ctx = LocalContext.current
    var recent by remember { mutableStateOf<List<java.io.File>>(emptyList()) }
    LaunchedEffect(Unit) {
        recent = ctx.cacheDir.listFiles()
            ?.filter { it.name.startsWith("record_") || it.name.startsWith("input_") }
            ?.sortedByDescending { it.lastModified() }?.take(4) ?: emptyList()
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.background)
    ) {
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(PddRed, PddOrange)))
                .padding(horizontal = 20.dp, vertical = 22.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(34.dp).background(Color.White, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) { Text("S", color = PddRed, fontWeight = FontWeight.Black, fontSize = 20.sp) }
                    Spacer(Modifier.width(10.dp))
                    Text("SpinRec", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text("弹唱修音", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text("让每一次弹唱都好听", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(12.dp))
                NoticeBar()
            }
        }
        Column(Modifier.offset(y = (-16).dp).padding(horizontal = 12.dp)) {
            // 金刚区
            Card(
                Modifier.fillMaxWidth().enterStagger(0), shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Row(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                    KingKong(Icons.Filled.Mic, "录音修音", PddRed, Modifier.weight(1f), onRecord)
                    KingKong(Icons.Filled.Upload, "导入修音", Color(0xFFFF8A3C), Modifier.weight(1f), onProcess)
                    KingKong(Icons.Filled.GraphicEq, "神经降噪", Color(0xFF1E88E5), Modifier.weight(1f), onNeural)
                    KingKong(Icons.Filled.MusicNote, "音域测试", Color(0xFF43A047), Modifier.weight(1f), onRange)
                }
            }
            Spacer(Modifier.height(12.dp))
            // 电音横幅
            Card(
                Modifier.fillMaxWidth().clickable(onClick = onElectronic).enterStagger(1),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Brush.horizontalGradient(listOf(Color(0xFFFF8A3C), Color(0xFFE02E24))))
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(44.dp).background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Filled.MusicNote, null, tint = Color.White) }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text("电音效果", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("一键 DJ 电音,把跑调变成风格", fontSize = 12.sp, color = Color.White.copy(alpha = 0.9f))
                    }
                    Icon(Icons.Filled.ChevronRight, null, tint = Color.White.copy(alpha = 0.8f))
                }
            }
            // 最近处理
            if (recent.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Card(
                    Modifier.fillMaxWidth().enterStagger(2), shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("最近处理", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        recent.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onOpenFile(f) }
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(30.dp)
                                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Filled.Mic, null, tint = PddRed, modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (f.name.startsWith("record_")) "录音 " +
                                                f.name.removePrefix("record_").removeSuffix(".wav")
                                        else "导入 " + f.name.removePrefix("input_").removeSuffix(".m4a"),
                                        fontSize = 13.sp, maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${f.length() / 1024} KB",
                                        fontSize = 11.sp, color = Color.Gray
                                    )
                                }
                                Text("去处理", fontSize = 12.sp, color = PddRed, fontWeight = FontWeight.Bold)
                                Icon(Icons.Filled.ChevronRight, null, tint = Color.LightGray,
                                    modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // 优惠券式免费横幅
            Card(
                Modifier.fillMaxWidth().enterStagger(3), shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Brush.horizontalGradient(listOf(Color(0xFFFFF3E0), Color(0xFFFFE0D9))))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("全部功能免费", fontSize = 15.sp, fontWeight = FontWeight.Black, color = PddRed)
                        Text("无需账号 · 本地处理 · 音频绝不出手机", fontSize = 11.sp, color = Color(0xFF8C5A44))
                    }
                    Box(
                        Modifier.background(Brush.horizontalGradient(listOf(PddRed, PddOrange)),
                            RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("FREE", fontSize = 12.sp, color = Color(0xFFFFE24A), fontWeight = FontWeight.Black) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(
                Modifier.fillMaxWidth().enterStagger(4), shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("核心能力", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    FeatureRow("AI 降噪", "轻量谱减 + DeepFilterNet3 神经双档")
                    FeatureRow("自动修音", "跑调自动吸附到音阶,力度五档可调")
                    FeatureRow("调性识别", "自动听出你弹唱的调,吸附更精准")
                    FeatureRow("音域报告", "最低最高音、跨度、声部区间一目了然")
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---------------- 录音页 ----------------

@Composable
fun RecordScreen(onBack: () -> Unit, onUse: (java.io.File) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var permitted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED)
    }
    var recording by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    var recordedFile by remember { mutableStateOf<java.io.File?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }

    // 录音页屏幕常亮
    val activity = ctx as? android.app.Activity
    DisposableEffect(Unit) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }

    fun startRecording() {
        errorMsg = null; recordedFile = null; seconds = 0; paused = false
        scope.launch(Dispatchers.IO) {
            try {
                val sr = 44100
                val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    errorMsg = "麦克风初始化失败,请检查权限"
                    return@launch
                }
                rec.startRecording()
                recording = true
                val baos = java.io.ByteArrayOutputStream()
                val buf = ShortArray(2048)
                var totalFrames = 0
                while (recording) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        if (paused) continue   // 暂停期间丢弃数据,恢复后无空洞
                        val bytes = ByteArray(n * 2)
                        for (i in 0 until n) {
                            val v = buf[i].toInt()
                            bytes[i * 2] = (v and 0xFF).toByte()
                            bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                        }
                        baos.write(bytes)
                        totalFrames += n
                        if (totalFrames % sr < 2048) seconds = totalFrames / sr
                    }
                }
                rec.stop(); rec.release()
                val bytes = baos.toByteArray()
                val samples = FloatArray(bytes.size / 2) { i ->
                    val lo = bytes[i * 2].toInt() and 0xFF
                    val hi = bytes[i * 2 + 1].toInt()
                    (((hi shl 8) or lo).toShort()) / 32768f
                }
                val f = java.io.File(ctx.cacheDir, "record_${System.currentTimeMillis()}.wav")
                WavWriter.write(samples, sr, f)
                recordedFile = f
            } catch (e: Throwable) {
                errorMsg = e.message ?: e.toString()
                recording = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RedTopBar("录音 · 修音", onBack)
        Column(Modifier.padding(20.dp)) {
            if (!permitted) {
                Button(onClick = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("授权麦克风") }
                Text("录音需要麦克风权限", fontSize = 12.sp, color = Color.Gray,
                    modifier = Modifier.padding(top = 8.dp))
            } else {
                Card(
                    Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp)
                    ) {
                        if (recording) {
                            val pulse by rememberInfiniteTransition(label = "recPulse")
                                .animateFloat(0.25f, 1f,
                                    infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "pulse")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(10.dp)
                                        .graphicsLayer { alpha = pulse }
                                        .background(Color(0xFFE53935), CircleShape)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("REC", color = Color(0xFFE53935), fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        Text(
                            String.format("%02d:%02d", seconds / 60, seconds % 60),
                            fontSize = 48.sp, fontWeight = FontWeight.Bold, color = PddRed
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            when {
                                recording && paused -> "已暂停,点继续接着录"
                                recording -> "正在录音…唱吧"
                                recordedFile != null -> "录音完成(${seconds}秒)"
                                else -> "点击开始,弹唱一段"
                            },
                            fontSize = 13.sp, color = Color.Gray
                        )
                        Spacer(Modifier.height(18.dp))
                        if (recording) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(0.9f)
                            ) {
                                OutlinedButton(
                                    onClick = { paused = !paused },
                                    modifier = Modifier.weight(1f).height(52.dp)
                                ) {
                                    Text(if (paused) "继续录音" else "暂停", fontSize = 15.sp)
                                }
                                Button(
                                    onClick = { recording = false; paused = false },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF555555)),
                                    modifier = Modifier.weight(1f).height(52.dp)
                                ) { Text("停止录音", fontSize = 15.sp) }
                            }
                        } else {
                            Button(
                                onClick = { startRecording() },
                                enabled = !previewing,
                                modifier = Modifier.fillMaxWidth(0.7f).height(52.dp)
                            ) {
                                Text(
                                    if (recordedFile != null) "重新录音" else "开始录音",
                                    fontSize = 16.sp
                                )
                            }
                        }
                    }
                }
            }

            errorMsg?.let {
                Spacer(Modifier.height(12.dp))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text("出错了:$it", color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }

            recordedFile?.let { f ->
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        previewing = true
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val decoded = AudioDecoder.decodeToMono(f.absolutePath, 44100)
                                Player.play(decoded.samples, 44100)
                            }
                            previewing = false
                        }
                    }, modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(if (previewing) "播放中…" else "试听")
                    }
                    CtaButton("用这段去修音 →", onClick = { onUse(f) }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

// ---------------- 处理页 ----------------

@Composable
fun ProcessScreen(initialFile: java.io.File?, mode: String, initialDenoise: Int = 1, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isElectronic = mode == "electronic"

    var fileName by remember { mutableStateOf(initialFile?.name) }
    var cacheFile by remember { mutableStateOf(initialFile) }
    var strength by remember { mutableFloatStateOf(0.5f) }
    var maxShift by remember { mutableStateOf(1.0) }      // 电音模式:最大移调量(半音)
    var scaleMode by remember { mutableIntStateOf(if (isElectronic) -2 else -1) }   // -1 自动半音,-2 自动识别调性,>=0 手动调
    var denoiseMode by remember { mutableIntStateOf(initialDenoise) }  // 0关 1轻量 2神经
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressMsg by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<EnhancementPipeline.Result?>(null) }
    var playhead by remember { mutableStateOf<Float?>(null) }
    var chartMode by remember { mutableStateOf(ChartMode.PITCH) }
    var chartStyle by remember { mutableStateOf(ChartStyle.ECG) }
    var chartColorIdx by remember { mutableIntStateOf(0) }
    var showExportDialog by remember { mutableStateOf(false) }
    var exportName by remember { mutableStateOf("SpinRec") }
    var exportM4a by remember { mutableStateOf(true) }

    fun startPreview(samples: FloatArray, sampleRate: Int) {
        Player.play(samples, sampleRate)
        val token = Player.playToken
        scope.launch(Dispatchers.Default) {
            while (true) {
                if (Player.playToken != token) break
                val s = Player.currentSeconds()
                if (s < 0f) break
                playhead = s
                delay(33)
            }
            if (Player.playToken == token) playhead = null
        }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val f = java.io.File(ctx.cacheDir, "input_${System.currentTimeMillis()}.m4a")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        f.outputStream().use { input.copyTo(it) }
                    }
                    // 清理旧的导入缓存,只留当前文件
                    ctx.cacheDir.listFiles()?.forEach { old ->
                        if (old.name.startsWith("input_") && old.name != f.name) {
                            runCatching { old.delete() }
                        }
                    }
                    cacheFile = f
                    fileName = uri.lastPathSegment
                    result = null; errorMsg = null
                } catch (e: Throwable) {
                    errorMsg = "导入失败:${e.message}"
                }
            }
        }
    }
    val createWav = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri != null && result != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { os ->
                    WavWriter.write(result!!.enhanced, result!!.original.sampleRate, os)
                }
                Toast.makeText(ctx, "已导出 WAV", Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(ctx, "导出失败:${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    val createM4a = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mp4")) { uri ->
        if (uri != null && result != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val tmp = java.io.File(ctx.cacheDir, "export_temp.m4a")
                    M4aEncoder.encodeToFile(result!!.enhanced, result!!.original.sampleRate, tmp)
                    ctx.contentResolver.openOutputStream(uri)?.use { os ->
                        tmp.inputStream().use { it.copyTo(os) }
                    }
                    runCatching { tmp.delete() }
                    Toast.makeText(ctx, "已导出 M4A", Toast.LENGTH_SHORT).show()
                } catch (e: Throwable) {
                    Toast.makeText(ctx, "导出失败:${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RedTopBar(if (isElectronic) "电音效果" else "修音增强", onBack)
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Button(
                        onClick = { pickFile.launch(arrayOf("audio/*")) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text(if (fileName == null) "选择录音文件" else "已选:$fileName") }

                    Spacer(Modifier.height(16.dp))
                    if (isElectronic) {
                        Text("电音浓度", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            ELECTRONIC_LEVELS.forEach { (v, name, _) ->
                                FilterChip(selected = maxShift == v,
                                    onClick = { maxShift = v },
                                    label = { Text(name) })
                            }
                        }
                        Text(
                            ELECTRONIC_LEVELS.first { it.first == maxShift }.third,
                            fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp)
                        )
                    } else {
                        Text("修音力度", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            STRENGTH_LEVELS.forEachIndexed { i, (v, name, _) ->
                                FilterChip(selected = abs(strength - v) < 0.01f,
                                    onClick = { strength = v },
                                    label = { Text(name) })
                            }
                        }
                        Text(
                            "力度 ${(strength * 100).roundToInt()}% · " +
                                    STRENGTH_LEVELS.first { abs(strength - it.first) < 0.01f }.third,
                            fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Text("吸附模式", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        FilterChip(selected = scaleMode == -1, onClick = { scaleMode = -1 },
                            label = { Text("自动半音") })
                        FilterChip(selected = scaleMode == -2, onClick = { scaleMode = -2 },
                            label = { Text("自动识别调性") })
                        val names = arrayOf("C", "D", "E", "F", "G", "A", "B")
                        val pcs = intArrayOf(0, 2, 4, 5, 7, 9, 11)
                        names.forEachIndexed { i, n ->
                            FilterChip(selected = scaleMode == pcs[i], onClick = { scaleMode = pcs[i] },
                                label = { Text("$n 大调") })
                        }
                    }
                    Text(
                        "作用:决定把跑调的音往哪个标准拉。「自动半音」拉到最近的音,通用安全;" +
                                "「自动识别调性」让软件先听出你弹唱的调再吸附到调内;" +
                                "已知调时手动选调最精准",
                        fontSize = 12.sp, color = Color.Gray
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("AI 降噪", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = denoiseMode == 0, onClick = { denoiseMode = 0 },
                            label = { Text("关") })
                        FilterChip(selected = denoiseMode == 1, onClick = { denoiseMode = 1 },
                            label = { Text("轻量") })
                        FilterChip(selected = denoiseMode == 2, onClick = { denoiseMode = 2 },
                            label = { Text("神经·强") })
                    }
                    Text(
                        when (denoiseMode) {
                            0 -> "不降噪,保留原始底噪"
                            1 -> "轻量谱减降噪,速度快,适合底噪不重的录音"
                            else -> "DeepFilterNet3 神经网络降噪,底噪清除最干净;以人声为优化目标,吉他可能略微变薄"
                        },
                        fontSize = 12.sp, color = Color.Gray
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            CtaButton(
                text = if (busy) "处理中…" else if (isElectronic) "开始变电音" else "立即开始修音",
                enabled = cacheFile != null && !busy,
                onClick = {
                    val f = cacheFile ?: return@CtaButton
                    busy = true; progress = 0f; progressMsg = "准备中…"; errorMsg = null; result = null
                    scope.launch(Dispatchers.Default) {
                        try {
                            val scaleSet: Set<Int>? = if (scaleMode >= 0)
                                PitchAnalyzer.MAJOR_STEPS.map { (scaleMode + it) % 12 }.toSet() else null
                            val sr = if (denoiseMode == 2) 48000 else 44100
                            val r = EnhancementPipeline(ctx.applicationContext, sr).process(
                                f.absolutePath,
                                if (isElectronic) 1.0 else strength.toDouble(),
                                scaleSet, denoiseMode,
                                autoKey = scaleMode == -2,
                                maxShift = if (isElectronic) maxShift else 1.0,
                                electronic = isElectronic
                            ) { p, m -> progress = p; progressMsg = m }
                            result = r; busy = false
                        } catch (e: Throwable) {
                            errorMsg = e.message ?: e.toString()
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (busy) {
                Spacer(Modifier.height(12.dp))
                val smoothProgress by animateFloatAsState(
                    targetValue = progress, animationSpec = tween(180), label = "smoothProgress"
                )
                LinearProgressIndicator(progress = { smoothProgress }, modifier = Modifier.fillMaxWidth())
                Text("$progressMsg ${(progress * 100).roundToInt()}%", fontSize = 12.sp,
                    color = Color.Gray, modifier = Modifier.padding(top = 6.dp))
            }

            errorMsg?.let {
                Spacer(Modifier.height(12.dp))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text("处理失败:$it", color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                }
            }

            AnimatedVisibility(
                visible = result != null,
                enter = fadeIn(tween(300)) + expandVertically(tween(320, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(150))
            ) {
                Column {
                    result?.let { r ->
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp)) {
                                Text("音域报告", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Spacer(Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(r.rangeReport.minName, fontSize = 28.sp,
                                        fontWeight = FontWeight.Black, color = PddRed)
                                    Text(" ~ ", fontSize = 16.sp, color = Color.Gray)
                                    Text(r.rangeReport.maxName, fontSize = 28.sp,
                                        fontWeight = FontWeight.Black, color = PddRed)
                                    Spacer(Modifier.width(10.dp))
                                    Box(
                                        Modifier.background(
                                            Brush.horizontalGradient(listOf(PddRed, PddOrange)),
                                            RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("跨度${r.rangeReport.spanSemitones}半音",
                                            fontSize = 10.sp, color = Color(0xFFFFE24A),
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                                val span = r.rangeReport.spanSemitones
                                Text("总跨度:$span 个半音(${span / 12} 个八度 + ${span % 12} 半音)", fontSize = 14.sp)
                                Text("常用中心:${r.rangeReport.medianName} · ${r.rangeReport.voiceType}", fontSize = 14.sp)
                                r.detectedKey?.let {
                                    Text("识别调性:$it", fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                        color = PddRed, modifier = Modifier.padding(top = 4.dp))
                                }
                                Spacer(Modifier.height(8.dp))
                                Text("音准:${r.tuningSummary}", fontSize = 14.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(16.dp)) {
                                Text("声音图表", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Spacer(Modifier.height(8.dp))
                                ChartSettingsRow(
                                    mode = chartMode, style = chartStyle, colorIdx = chartColorIdx,
                                    onMode = { chartMode = it },
                                    onStyle = { chartStyle = it },
                                    onColor = { chartColorIdx = it }
                                )
                                Spacer(Modifier.height(10.dp))
                                ChartBox(
                                    mode = chartMode, style = chartStyle, colorIdx = chartColorIdx,
                                    frames = r.frames, hopSeconds = r.hopSeconds,
                                    samples = r.enhanced, sampleRate = r.original.sampleRate,
                                    playheadSeconds = playhead
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { startPreview(r.original.samples, r.original.sampleRate) },
                                modifier = Modifier.weight(1f).height(48.dp)) { Text("试听原声") }
                            Button(onClick = { startPreview(r.enhanced, r.original.sampleRate) },
                                modifier = Modifier.weight(1f).height(48.dp)) { Text(if (isElectronic) "试听电音后" else "试听修音后") }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = {
                            exportName = "SpinRec_" +
                                    java.text.SimpleDateFormat("MMdd_HHmm", java.util.Locale.CHINA)
                                        .format(java.util.Date())
                            showExportDialog = true
                        }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("导出音频") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        if (showExportDialog && result != null) {
            AlertDialog(
                onDismissRequest = { showExportDialog = false },
                title = { Text("导出音频") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = exportName,
                            onValueChange = { exportName = it },
                            label = { Text("文件名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = exportM4a, onClick = { exportM4a = true },
                                label = { Text("M4A · 体积小") })
                            FilterChip(selected = !exportM4a, onClick = { exportM4a = false },
                                label = { Text("WAV · 无损") })
                        }
                        Text(
                            if (exportM4a) "AAC 128kbps 压缩格式,3 分钟约 1.7MB,适合分享上传(等同 MP3 用途,同码率音质更好)"
                            else "未压缩无损格式,3 分钟约 30MB,适合后期再编辑",
                            fontSize = 11.sp, color = Color.Gray,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showExportDialog = false
                        val safe = exportName.trim()
                            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                            .ifBlank { "SpinRec" }
                        if (exportM4a) createM4a.launch("$safe.m4a")
                        else createWav.launch("$safe.wav")
                    }) { Text("下一步 · 选保存位置") }
                },
                dismissButton = {
                    TextButton(onClick = { showExportDialog = false }) { Text("取消") }
                }
            )
        }
    }
}

// ---------------- 音域测试页(自由演唱,自动频谱分析) ----------------

@Composable
fun RangeTestScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var permitted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED)
    }
    var phase by remember { mutableIntStateOf(0) }   // 0 待开始 1 演唱中 2 分析中 3 完成
    var seconds by remember { mutableIntStateOf(0) }
    var analyzeFrac by remember { mutableFloatStateOf(0f) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<PitchAnalyzer.RangeReport?>(null) }
    var frames by remember { mutableStateOf<List<PitchDetector.FramePitch>>(emptyList()) }
    var hopSec by remember { mutableFloatStateOf(0.032f) }
    var waveSamples by remember { mutableStateOf<FloatArray?>(null) }
    var chartMode by remember { mutableStateOf(ChartMode.PITCH) }
    var chartStyle by remember { mutableStateOf(ChartStyle.ECG) }
    var chartColorIdx by remember { mutableIntStateOf(0) }
    var stopFlag by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }

    fun start() {
        phase = 1; seconds = 0; errorMsg = null
        report = null; frames = emptyList(); stopFlag = false
        scope.launch(Dispatchers.IO) {
            try {
                val (samples, sr) = freeRangeRecord(
                    stop = { stopFlag },
                    onSecond = { seconds = it }
                )
                phase = 2
                val detector = PitchDetector(sr)
                frames = detector.detect(samples) { frac -> analyzeFrac = frac }
                waveSamples = samples
                report = PitchAnalyzer.analyzeRange(frames, sr)
                hopSec = (detector.hopSamplesOut / sr).toFloat()
                phase = 3
            } catch (e: Throwable) {
                errorMsg = e.message ?: e.toString()
                phase = 0
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.background)
            .padding(14.dp)
    ) {
        Text("音域测试", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = PddRed)
        Text(
            when (phase) {
                0 -> "点击开始后随意哼唱或弹唱 20 秒以上,高低音都唱一唱,软件会自动从频谱里分析你的音域"
                1 -> "演唱中…高低音都唱到,唱够 20 秒后点「完成演唱」(最长 2 分钟自动停)"
                2 -> "频谱分析中…${(analyzeFrac * 100).roundToInt()}%"
                else -> "测试完成"
            },
            fontSize = 13.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 10.dp)
        )

        if (!permitted) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Button(onClick = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("授权麦克风") }
                    Text("如果点了没反应,请到系统设置里手动允许麦克风权限",
                        fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 8.dp))
                }
            }
        } else {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp)
                ) {
                    if (phase == 1) {
                        Text(
                            String.format("%02d:%02d", seconds / 60, seconds % 60),
                            fontSize = 48.sp, fontWeight = FontWeight.Bold, color = PddRed
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Button(
                        onClick = {
                            when (phase) {
                                0, 3 -> start()
                                1 -> stopFlag = true
                            }
                        },
                        enabled = phase != 2,
                        colors = if (phase == 1) ButtonDefaults.buttonColors(containerColor = Color(0xFF555555))
                                 else ButtonDefaults.buttonColors(),
                        modifier = Modifier.fillMaxWidth(0.75f).height(50.dp)
                    ) {
                        Text(
                            when (phase) {
                                0 -> "开始演唱"
                                1 -> "完成演唱"
                                2 -> "分析中…"
                                else -> "再测一次"
                            }, fontSize = 16.sp
                        )
                    }
                }
            }
        }

        errorMsg?.let {
            Spacer(Modifier.height(12.dp))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text("出错了:$it", color = MaterialTheme.colorScheme.onErrorContainer,
                    fontSize = 13.sp, modifier = Modifier.padding(12.dp))
            }
        }

        report?.let { r ->
            Spacer(Modifier.height(12.dp))
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("你的音域", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("${r.minName} ~ ${r.maxName}", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = PddRed)
                    val span = r.spanSemitones
                    Text("跨度:$span 个半音(${span / 12} 个八度 + ${span % 12} 半音)", fontSize = 14.sp)
                    Text("常用中心:${r.medianName} · ${r.voiceType}", fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("演唱图表", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Spacer(Modifier.height(8.dp))
                    ChartSettingsRow(
                        mode = chartMode, style = chartStyle, colorIdx = chartColorIdx,
                        onMode = { chartMode = it },
                        onStyle = { chartStyle = it },
                        onColor = { chartColorIdx = it }
                    )
                    Spacer(Modifier.height(10.dp))
                    ChartBox(
                        mode = chartMode, style = chartStyle, colorIdx = chartColorIdx,
                        frames = frames, hopSeconds = hopSec,
                        samples = waveSamples, sampleRate = 16000
                    )
                }
            }
            Text("提示:唱的音越全报告越准;也可以在「修音增强」里导入完整弹唱录音,获得同样的音域分析",
                fontSize = 11.sp, color = Color.Gray, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(20.dp))
    }
}

/** 自由演唱录音:16kHz PCM16,点完成或唱满 120 秒停止,返回 PCM float 与采样率 */
private suspend fun freeRangeRecord(
    stop: () -> Boolean,
    onSecond: (Int) -> Unit
): Pair<FloatArray, Int> {
    val sr = 16000
    val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
    if (rec.state != AudioRecord.STATE_INITIALIZED) {
        rec.release()
        throw IllegalStateException("麦克风初始化失败,请检查权限")
    }
    rec.startRecording()
    val baos = java.io.ByteArrayOutputStream()
    val buf = ShortArray(2048)
    var total = 0
    while (!stop() && total < sr * 120) {
        val n = rec.read(buf, 0, buf.size)
        if (n > 0) {
            val bytes = ByteArray(n * 2)
            for (i in 0 until n) {
                val v = buf[i].toInt()
                bytes[i * 2] = (v and 0xFF).toByte()
                bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            baos.write(bytes)
            total += n
            if (total % sr < 2048) onSecond(total / sr)
        }
    }
    runCatching { rec.stop() }
    rec.release()
    val bytes = baos.toByteArray()
    if (bytes.size < sr * 4) throw IllegalStateException("录音太短,至少唱 2 秒以上")
    val samples = FloatArray(bytes.size / 2) { i ->
        val lo = bytes[i * 2].toInt() and 0xFF
        val hi = bytes[i * 2 + 1].toInt()
        (((hi shl 8) or lo).toShort()) / 32768f
    }
    return Pair(samples, sr)
}

// ---------------- 我的 ----------------

@Composable
fun MineScreen() {
    val ctx = LocalContext.current
    val exportCrash = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            runCatching {
                val crashDir = java.io.File(ctx.filesDir, "crash")
                val latest = crashDir.listFiles()?.maxByOrNull { it.name }
                ctx.contentResolver.openOutputStream(uri)?.use { os ->
                    os.write(latest?.readBytes() ?: "no crash file".toByteArray())
                }
                Toast.makeText(ctx, "已导出,请把这个文件发给开发者", Toast.LENGTH_LONG).show()
            }.onFailure { Toast.makeText(ctx, "导出失败:${it.message}", Toast.LENGTH_LONG).show() }
        }
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.background)
    ) {
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(PddRed, PddOrange)))
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(56.dp).background(Color.White, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) { Text("G", color = PddRed, fontSize = 26.sp, fontWeight = FontWeight.Black) }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("GuitarLab", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("v0.1.0 · 全程本地离线处理", color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
                }
            }
        }
        Column(Modifier.offset(y = (-14).dp).padding(horizontal = 12.dp)) {
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(Modifier.padding(16.dp)) {
                    InfoRow("数据安全", "所有音频仅在本机处理,不上传任何服务器")
                    HorizontalDivider(color = Color(0xFFEEEEEE), modifier = Modifier.padding(vertical = 10.dp))
                    InfoRow("修音引擎", "pYIN 音高检测 + TD-PSOLA 变调合成")
                    HorizontalDivider(color = Color(0xFFEEEEEE), modifier = Modifier.padding(vertical = 10.dp))
                    InfoRow("降噪引擎", "轻量谱减 + DeepFilterNet3 神经网络双档")
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(Modifier.padding(12.dp)) {
                    OutlinedButton(
                        onClick = {
                            val crashDir = java.io.File(ctx.filesDir, "crash")
                            val latest = crashDir.listFiles()?.maxByOrNull { it.name }
                            if (latest == null) {
                                Toast.makeText(ctx, "没有崩溃记录", Toast.LENGTH_SHORT).show()
                            } else {
                                exportCrash.launch("spinrec_crash.txt")
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text("导出崩溃日志", color = Color(0xFF555555), fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching { ctx.cacheDir.listFiles()?.forEach { it.delete() } }
                            Toast.makeText(ctx, "缓存已清空", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text("清空处理缓存", color = PddRed, fontWeight = FontWeight.Bold) }
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "SpinRec · made by zlhz",
                fontSize = 11.sp, color = Color.Gray, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun InfoRow(title: String, desc: String) {
    Row(Modifier.padding(vertical = 4.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(76.dp))
        Text(desc, fontSize = 12.sp, color = Color.Gray)
    }
}
