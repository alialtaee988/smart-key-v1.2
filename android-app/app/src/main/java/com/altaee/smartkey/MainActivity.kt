package com.altaee.smartkey

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF181C24)
private val CardHi = Color(0xFF222834)
private val Ink = Color(0xFFF2F3F5)
private val Mute = Color(0xFF8A93A3)
private val Red = Color(0xFFE63946)
private val Green = Color(0xFF2ECC71)
private val Amber = Color(0xFFF4A62A)
private val Blue = Color(0xFF3D8BFD)

class MainActivity : ComponentActivity() {

    private lateinit var ble: BleManager
    private var permsOk by mutableStateOf(false)

    private fun neededPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPerms(): Boolean = neededPerms().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun askPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) neededPerms() + Manifest.permission.POST_NOTIFICATIONS
        else neededPerms()

    private fun startKeyService() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, SmartKeyService::class.java))
        } catch (_: Exception) {
            ble.start()
        }
    }

    private fun batteryOk(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun askBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ble = BleHolder.get(this)
        permsOk = hasPerms()

        setContent {
            val launcher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                permsOk = hasPerms()
                if (permsOk) startKeyService()
            }
            LaunchedEffect(Unit) {
                if (!permsOk) launcher.launch(askPerms())
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Card, primary = Red)) {
                    Surface(Modifier.fillMaxSize(), color = Bg) {
                        if (!permsOk) {
                            PermissionScreen { launcher.launch(askPerms()) }
                        } else {
                            val ui by ble.ui.collectAsState()
                            HomeScreen(
                                ui = ui,
                                onSend = { ble.send(it) },
                                onSendArg = { c, a -> ble.send(c, a) },
                                onEnableBt = {
                                    try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Exception) {}
                                },
                                batteryOk = batteryOk(),
                                onBattery = { askBattery() }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasPerms()) { permsOk = true; startKeyService() }
    }
}

@Composable
fun PermissionScreen(onAsk: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("🔑", fontSize = 64.sp)
        Spacer(Modifier.height(16.dp))
        Text("سمارت كي", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(
            "التطبيق يحتاج إذن البلوتوث حتى يتصل بعقل السيارة.",
            color = Mute, fontSize = 16.sp, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAsk, colors = ButtonDefaults.buttonColors(containerColor = Red)) {
            Text("السماح بالبلوتوث", fontSize = 17.sp)
        }
    }
}

@Composable
fun HomeScreen(ui: UiState, onSend: (Int) -> Boolean, onSendArg: (Int, Int) -> Boolean, onEnableBt: () -> Unit, batteryOk: Boolean, onBattery: () -> Unit) {
    val view = LocalView.current
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(2800); toast = null } }

    val st = ui.status
    val connected = ui.conn == Conn.CONNECTED

    fun fire(cmd: Int) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (!onSend(cmd)) toast = "ماكو اتصال بالسيارة"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ----- العنوان + حالة الاتصال -----
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("سمارت كي", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("التحكم بالسيارة", color = Mute, fontSize = 14.sp)
            }
            ConnChip(ui.conn)
        }

        Spacer(Modifier.height(18.dp))

        if (ui.conn == Conn.BT_OFF) {
            InfoCard("البلوتوث مطفي", "شغّل البلوتوث حتى يتصل التطبيق بالسيارة.", "تشغيل البلوتوث", onEnableBt)
        } else if (ui.conn == Conn.PAIRING) {
            InfoCard("ربط لأول مرة", "دخّل رمز الربط (6 أرقام) اللي بكود العقل بالنافذة اللي طلعت.", null, null)
        }

        // ----- بطاقة الحالة -----
        StatusCard(st, connected)

        Spacer(Modifier.height(24.dp))

        // ----- زر التشغيل -----
        val engineOn = st != null && st.state != 0
        HoldButton(
            enabled = connected,
            label = if (engineOn) "إطفاء" else "تشغيل",
            sub = "اضغط مطوّل",
            color = if (engineOn) Red else Green
        ) {
            if (st != null && st.state == 0 && st.authorized) {
                toast = "السيارة مفتوحة: شغّلها من زر Start بالداخل، أو اقفلها أول للتشغيل عن بعد"
            } else fire(BleManager.CMD_START)
        }

        Spacer(Modifier.height(22.dp))

        // ----- فتح / قفل -----
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BigButton("🔓", "فتح", Green, connected, Modifier.weight(1f)) { fire(BleManager.CMD_UNLOCK) }
            BigButton("🔒", "قفل", Red, connected, Modifier.weight(1f)) { fire(BleManager.CMD_LOCK) }
        }

        Spacer(Modifier.height(16.dp))

        // ----- التليفون كمفتاح -----
        ProximityCard(st, connected, batteryOk, onBattery,
            onToggle = { on -> fire(if (on) BleManager.CMD_AUTO_ON else BleManager.CMD_AUTO_OFF) },
            onCalib = { fire(BleManager.CMD_CALIB); toast = "انحفظت مسافة الفتح 👍" },
            onCalibFar = { fire(BleManager.CMD_CALIB_FAR); toast = "انحفظت مسافة القفل 👍" },
            onSet = { c, a -> if (!onSendArg(c, a)) toast = "ماكو اتصال بالسيارة" })

        Spacer(Modifier.height(12.dp))
        Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            toast?.let {
                Text(
                    it, color = Ink, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(CardHi)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
fun ConnChip(c: Conn) {
    val (txt, col) = when (c) {
        Conn.CONNECTED -> "متصل" to Green
        Conn.CONNECTING -> "يتصل…" to Amber
        Conn.PAIRING -> "بانتظار الربط" to Amber
        Conn.SCANNING -> "يدوّر على السيارة" to Mute
        Conn.BT_OFF -> "البلوتوث مطفي" to Red
    }
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Card).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(col))
        Spacer(Modifier.width(7.dp))
        Text(txt, color = Ink, fontSize = 13.sp)
    }
}

@Composable
fun InfoCard(title: String, body: String, action: String?, onAction: (() -> Unit)?) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF2A2112)).padding(16.dp)
    ) {
        Text(title, color = Amber, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(body, color = Ink, fontSize = 14.sp)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(10.dp))
            Button(onClick = onAction, colors = ButtonDefaults.buttonColors(containerColor = Amber)) {
                Text(action, color = Color.Black)
            }
        }
    }
}

@Composable
fun StatusCard(st: CarStatus?, connected: Boolean) {
    val locked = st?.doorsLocked ?: true
    val engine = st?.engine ?: false
    val accent by animateColorAsState(
        targetValue = when {
            st == null || !connected -> Mute
            engine -> Green
            locked -> Red
            else -> Blue
        }, label = "accent"
    )
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Card)
            .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(24.dp)).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CarDrawing(accent, engine && connected)
        Spacer(Modifier.height(10.dp))
        val headline = when {
            st == null || !connected -> "بانتظار السيارة"
            engine -> "المحرك شغّال"
            st?.state == 3 -> "يسلّف…"
            locked -> "مقفولة"
            else -> "مفتوحة"
        }
        Text(headline, color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("الأبواب", if (st == null) "—" else if (locked) "مقفولة 🔒" else "مفتوحة 🔓", Modifier.weight(1f))
            Pill("الوضع", stateName(st?.state), Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("التشغيل من الداخل", if (st == null) "—" else if (st.authorized) "مسموح ✅" else "ممنوع ⛔", Modifier.weight(1f))
            Pill("البريك", if (st == null) "—" else if (st.brake) "مدعوس" else "مرفوع", Modifier.weight(1f))
        }
    }
}

fun stateName(s: Int?): String = when (s) {
    0 -> "مطفية"
    1 -> "ACC"
    2 -> "ON"
    3 -> "سلف"
    else -> "—"
}

@Composable
fun Pill(label: String, value: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(CardHi).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(label, color = Mute, fontSize = 12.sp)
        Text(value, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun CarDrawing(accent: Color, glow: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(110.dp)) {
        val w = size.width
        val h = size.height
        val cw = w * 0.72f
        val left = (w - cw) / 2f
        val bodyTop = h * 0.42f
        val bodyH = h * 0.32f
        // الهيكل
        drawRoundRect(accent.copy(alpha = 0.22f), Offset(left, bodyTop), Size(cw, bodyH),
            androidx.compose.ui.geometry.CornerRadius(26f, 26f))
        // السقف
        drawRoundRect(accent.copy(alpha = 0.35f), Offset(left + cw * 0.2f, h * 0.14f), Size(cw * 0.55f, h * 0.32f),
            androidx.compose.ui.geometry.CornerRadius(30f, 30f))
        // الجامات
        drawRoundRect(Color(0xFF0E1116), Offset(left + cw * 0.25f, h * 0.2f), Size(cw * 0.2f, h * 0.2f),
            androidx.compose.ui.geometry.CornerRadius(10f, 10f))
        drawRoundRect(Color(0xFF0E1116), Offset(left + cw * 0.5f, h * 0.2f), Size(cw * 0.2f, h * 0.2f),
            androidx.compose.ui.geometry.CornerRadius(10f, 10f))
        // التايرات
        val r = h * 0.13f
        drawCircle(Color(0xFF05070A), r, Offset(left + cw * 0.22f, bodyTop + bodyH))
        drawCircle(Color(0xFF05070A), r, Offset(left + cw * 0.78f, bodyTop + bodyH))
        drawCircle(accent, r * 0.45f, Offset(left + cw * 0.22f, bodyTop + bodyH))
        drawCircle(accent, r * 0.45f, Offset(left + cw * 0.78f, bodyTop + bodyH))
        // الضوء الأمامي
        drawCircle(if (glow) Amber else accent.copy(alpha = 0.6f), h * 0.05f, Offset(left + cw * 0.06f, bodyTop + bodyH * 0.35f))
    }
}

@Composable
fun BigButton(icon: String, label: String, color: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(84.dp),
        shape = RoundedCornerShape(22.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color.copy(alpha = 0.16f),
            contentColor = Ink,
            disabledContainerColor = Card,
            disabledContentColor = Mute
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (enabled) color.copy(alpha = 0.6f) else Card)
    ) {
        Text(icon, fontSize = 24.sp)
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

/** زر دائري: لازم تبقى ضاغط ثانية كاملة حتى يرسل الأمر */
@Composable
fun HoldButton(enabled: Boolean, label: String, sub: String, color: Color, onFire: () -> Unit) {
    var pressing by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val fireNow by rememberUpdatedState(onFire)

    LaunchedEffect(pressing) {
        if (pressing && enabled) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(1000, easing = LinearEasing))
            fireNow()
        } else {
            progress.animateTo(0f, tween(180))
        }
    }

    val ring = if (enabled) color else Mute
    Box(
        Modifier.size(170.dp)
            .pointerInput(enabled) {
                detectTapGestures(onPress = {
                    pressing = true
                    tryAwaitRelease()
                    pressing = false
                })
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 12.dp.toPx()
            drawCircle(CardHi, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
            drawArc(
                ring, startAngle = -90f, sweepAngle = 360f * progress.value, useCenter = false,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        Column(
            Modifier.size(128.dp).clip(CircleShape).background(ring.copy(alpha = if (pressing) 0.35f else 0.18f)),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("⏻", color = Ink, fontSize = 30.sp)
            Text(label, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = Mute, fontSize = 12.sp)
        }
    }
}

/** تقدير تقريبي للمسافة من قوة الإشارة (يختلف حسب التليفون ومكان العقل) */
fun approxMeters(rssi: Int): String {
    val m = Math.pow(10.0, (-59.0 - rssi) / 22.0)
    return if (m < 1) "≈ ${(m * 100).toInt()} سم" else "≈ ${"%.1f".format(m)} م"
}

@Composable
fun DistSlider(
    title: String, rssi: Int?, color: Color, enabled: Boolean, onDone: (Int) -> Unit
) {
    // السحب لليسار = أبعد (إشارة أضعف)
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(rssi) { drag = null }
    val cur = drag ?: (-(rssi ?: -60)).toFloat()
    val r = -cur.toInt()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text("${approxMeters(r)}  ($r)", color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    Slider(
        value = cur, onValueChange = { drag = it },
        onValueChangeFinished = { onDone(-cur.toInt()) },
        valueRange = 38f..95f, enabled = enabled,
        colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color)
    )
}

@Composable
fun ProximityCard(
    st: CarStatus?, connected: Boolean, batteryOk: Boolean, onBattery: () -> Unit,
    onToggle: (Boolean) -> Unit, onCalib: () -> Unit, onCalibFar: () -> Unit,
    onSet: (Int, Int) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("التليفون كمفتاح", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("يفتح لمن تقرّب، ويقفل لمن تبتعد", color = Mute, fontSize = 13.sp)
            }
            Switch(
                checked = st?.auto ?: false,
                onCheckedChange = { onToggle(it) },
                enabled = connected,
                colors = SwitchDefaults.colors(checkedTrackColor = Green)
            )
        }
        Spacer(Modifier.height(14.dp))

        val rssi = st?.rssi
        val near = st?.nearRssi
        val far = st?.farRssi
        // شريط قوة الإشارة: -100 ضعيف ... -40 قوي
        val frac = if (rssi == null) 0f else ((rssi + 100) / 60f).coerceIn(0f, 1f)
        val isNear = rssi != null && near != null && rssi >= near
        val isFar = rssi != null && far != null && rssi <= far
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("الإشارة", color = Mute, fontSize = 13.sp, modifier = Modifier.width(64.dp))
            Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(CardHi)) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().clip(RoundedCornerShape(5.dp))
                    .background(if (isNear) Green else if (isFar) Red else Blue))
            }
            Spacer(Modifier.width(10.dp))
            Text(if (rssi == null) "—" else "${approxMeters(rssi)}", color = Ink, fontSize = 14.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                rssi == null -> "مو متصل"
                isNear -> "أنت بمسافة الفتح ✅"
                isFar -> "أنت بمسافة القفل 🔒"
                else -> "بين الفتح والقفل"
            },
            color = Mute, fontSize = 13.sp
        )

        Spacer(Modifier.height(16.dp))
        DistSlider("🔓 مسافة الفتح", near, Green, connected) { v -> onSet(BleManager.CMD_SET_NEAR, v) }
        DistSlider("🔒 مسافة القفل", far, Red, connected) { v -> onSet(BleManager.CMD_SET_FAR, v) }

        // ثواني الانتظار قبل القفل
        var wDrag by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(st?.lockWait) { wDrag = null }
        val w = wDrag ?: (st?.lockWait ?: 5).toFloat()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏱ ينتظر قبل القفل", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("${w.toInt()} ثانية", color = Amber, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = w, onValueChange = { wDrag = it },
            onValueChangeFinished = { onSet(BleManager.CMD_SET_WAIT, w.toInt()) },
            valueRange = 2f..60f, enabled = connected,
            colors = SliderDefaults.colors(thumbColor = Amber, activeTrackColor = Amber)
        )
        Text(
            "اسحب لليسار حتى تصير المسافة أبعد. الأمتار تقريبية، ولازم مسافة القفل تكون أبعد من مسافة الفتح.",
            color = Mute, fontSize = 12.sp
        )

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onCalib, enabled = connected && rssi != null,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)
            ) { Text("📏 مكاني = فتح", color = Ink, fontSize = 13.sp) }
            OutlinedButton(
                onClick = onCalibFar, enabled = connected && rssi != null,
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)
            ) { Text("📏 مكاني = قفل", color = Ink, fontSize = 13.sp) }
        }
        Text(
            "أدق طريقة: وگف بالمكان اللي تريدها تنفتح منه واضغط \"مكاني = فتح\"، وبعدين ابتعد للمكان اللي تريدها تنقفل منه واضغط \"مكاني = قفل\".",
            color = Mute, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
        )
        if (!batteryOk) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onBattery, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Amber), shape = RoundedCornerShape(14.dp)
            ) {
                Text("🔋  خلّي التطبيق يشتغل بالخلفية بدون توقف", color = Color.Black)
            }
        }
    }
}
