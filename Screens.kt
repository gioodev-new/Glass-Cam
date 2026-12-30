package com.glasscam.gioo

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.hardware.*
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

private data class Item(val uri: Uri, val video: Boolean, val date: Long, val ms: Long)

private fun media(c: Context): List<Item> {
    val list = mutableListOf<Item>()
    c.contentResolver.query(MediaStore.Files.getContentUri("external"),
        arrayOf("_id", "media_type", "date_added", "duration"), "media_type IN (1,3)", null, "date_added DESC")?.use {
        while (it.moveToNext()) {
            val video = it.getInt(1) == 3
            val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            list.add(Item(ContentUris.withAppendedId(base, it.getLong(0)), video, it.getLong(2) * 1000, it.getLong(3)))
        }
    }
    return list
}

@Composable
private fun Header(title: String, dark: Boolean, back: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        val fg = if (dark) Color.White else Color.Black
        Box(Modifier.size(44.dp).clip(CircleShape).background(Color(0x33888888)).clickable(onClick = back), Alignment.Center) {
            Canvas(Modifier.size(16.dp)) {
                drawLine(fg, Offset(size.width * .65f, 0f), Offset(size.width * .2f, size.height / 2), 5f)
                drawLine(fg, Offset(size.width * .2f, size.height / 2), Offset(size.width * .65f, size.height), 5f)
            }
        }
        Text(title, color = fg, fontSize = 26.sp, modifier = Modifier.padding(start = 16.dp))
    }

@Composable
fun Library(back: () -> Unit) {
    val c = LocalContext.current
    var group by remember { mutableStateOf("Semua") }
    val items by produceState(emptyList<Item>()) { value = withContext(Dispatchers.IO) { media(c) } }
    Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding()) {
        Column {
            Header("Pustaka", false, back)
            val format = SimpleDateFormat(if (group == "Tahun") "yyyy" else "MMMM yyyy", Locale("id"))
            val sections = if (group == "Semua") mapOf("" to items) else items.groupBy { format.format(Date(it.date)) }
            LazyVerticalGrid(GridCells.Fixed(if (group == "Tahun") 7 else if (group == "Bulan") 4 else 5),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 90.dp)) {
                sections.forEach { (title, list) ->
                    if (title.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text(title, color = Color.Black, fontSize = 20.sp, modifier = Modifier.padding(12.dp)) }
                    items(list) { m ->
                        val thumb by produceState<ImageBitmap?>(null, m.uri) {
                            value = withContext(Dispatchers.IO) { runCatching { c.contentResolver.loadThumbnail(m.uri, Size(200, 200), null).asImageBitmap() }.getOrNull() }
                        }
                        Box(Modifier.aspectRatio(1f).background(Color.LightGray).clickable {
                            runCatching { c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(m.uri, if (m.video) "video/*" else "image/*").addFlags(1)) }
                        }) {
                            thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            if (m.video) Text("%d:%02d".format(m.ms / 60000, m.ms / 1000 % 60), color = Color.White, fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.BottomEnd).background(Color(0x66000000)).padding(3.dp))
                        }
                    }
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(CircleShape).background(Color(0xE6ECECF0)).padding(4.dp)) {
            listOf("Tahun", "Bulan", "Semua").forEach {
                val bg by animateColorAsState(if (group == it) Color.White else Color.Transparent, label = "g")
                Text(it, color = Color.Black, modifier = Modifier.clip(CircleShape).background(bg).clickable { group = it }.padding(22.dp, 12.dp))
            }
        }
    }
}

class Setting(val name: String, val value: String, val on: Boolean?, val click: () -> Unit)

@Composable
fun Settings(groups: List<Pair<String, List<Setting>>>, back: () -> Unit) {
    val c = LocalContext.current
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Header("Pengaturan", true, back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            groups.forEach { (title, rows) ->
                Text(title, color = Color.Gray, modifier = Modifier.padding(12.dp, 16.dp, 12.dp, 6.dp))
                Column(Modifier.clip(RoundedCornerShape(26.dp)).background(Color(0xFF1C1C1E))) {
                    rows.forEach { s ->
                        Row(Modifier.fillMaxWidth().clickable(onClick = s.click).padding(18.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(s.name, color = Color.White, modifier = Modifier.weight(1f))
                            Text(s.value, color = Color.Gray)
                            s.on?.let { on ->
                                val x by animateDpAsState(if (on) 22.dp else 2.dp, label = "x")
                                val bg by animateColorAsState(if (on) Color(0xFF34C759) else Color(0xFF39393D), label = "t")
                                Box(Modifier.size(52.dp, 30.dp).clip(CircleShape).background(bg)) {
                                    Box(Modifier.offset(x, 2.dp).size(28.dp, 26.dp).clip(CircleShape).background(Color.White))
                                }
                            }
                        }
                    }
                }
            }
            val ids = remember {
                val m = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                runCatching { m.cameraIdList.joinToString("\n") { "ID $it, fisik: " + m.getCameraCharacteristics(it).physicalCameraIds.joinToString().ifEmpty { "-" } } }.getOrDefault("Tidak terbaca")
            }
            Text("Camera ID", color = Color.Gray, modifier = Modifier.padding(12.dp, 16.dp, 12.dp, 6.dp))
            Text(ids, color = Color.White, modifier = Modifier.padding(horizontal = 18.dp))
        }
    }
}

@Composable
fun Level() {
    val c = LocalContext.current
    var angle by remember { mutableStateOf(0f) }
    DisposableEffect(Unit) {
        val sm = c.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { angle = Math.toDegrees(kotlin.math.atan2(e.values[0], e.values[1]).toDouble()).toFloat() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sm.unregisterListener(listener) }
    }
    Canvas(Modifier.fillMaxSize()) {
        val color = if (kotlin.math.abs(angle) < 1.5f) Color.Yellow else Color.White
        rotate(angle) { drawLine(color, Offset(center.x - 120f, center.y), Offset(center.x + 120f, center.y), 4f) }
    }
}
