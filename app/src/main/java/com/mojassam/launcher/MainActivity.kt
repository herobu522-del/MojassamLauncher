package com.mojassam.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.chrono.HijrahDate
import java.time.format.DateTimeFormatter
import java.util.*
import kotlin.math.*

enum class IconTheme(val label: String) {
    DEFAULT("افتراضي"),
    GLASS("زجاج"),
    GOLD("ذهبي"),
    NEON("نيون")
}

enum class WallpaperMode(val label: String) {
    MAP("خريطة 3D"),
    DESERT("صحراء"),
    SUNSET("غروب"),
    AURORA("شفق"),
    LIGHT("فاتح")
}

enum class WidgetTab(val label: String) {
    YOUTUBE("يوتيوب"),
    BLUETOOTH("بلوتوث"),
    MAPS("خرائط")
}

enum class ThemeMode(val label: String) {
    AUTO("تلقائي"),
    DAY("نهار"),
    NIGHT("ليل")
}

data class InstalledApp(
    val label: String,
    val packageName: String
)

data class RouteStep(
    val instruction: String,
    val distanceMeters: Double,
    val location: LatLng,
    val streetName: String
)

data class RouteInfo(
    val distanceText: String,
    val durationText: String,
    val geoJson: String,
    val target: LatLng,
    val targetName: String,
    val steps: List<RouteStep>
)

data class SearchPlace(
    val name: String,
    val subtitle: String,
    val latLng: LatLng
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)

        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    CarLauncherScreen()
                }
            }
        }
    }
}

@Composable
fun CarLauncherScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("mojassam_prefs", Context.MODE_PRIVATE) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val nowPlaying by MediaNotificationListener.nowPlaying.collectAsState()

    // Text-to-Speech (Arabic Voice Guidance)
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        var instance: TextToSpeech? = null
        instance = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = instance?.setLanguage(Locale("ar"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
        instance
    }
    DisposableEffect(Unit) {
        onDispose {
            try {
                tts.stop()
                tts.shutdown()
            } catch (_: Exception) {
            }
        }
    }

    fun speakArabic(text: String) {
        if (ttsReady && text.isNotBlank()) {
            try {
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mojassam_nav")
            } catch (_: Exception) {
            }
        }
    }

    // Settings State
    var themeMode by remember {
        mutableStateOf(
            runCatching { ThemeMode.valueOf(prefs.getString("theme_mode", "AUTO") ?: "AUTO") }
                .getOrDefault(ThemeMode.AUTO)
        )
    }
    var iconTheme by remember {
        mutableStateOf(
            runCatching { IconTheme.valueOf(prefs.getString("icon_theme", "DEFAULT") ?: "DEFAULT") }
                .getOrDefault(IconTheme.DEFAULT)
        )
    }
    var wallpaperMode by remember {
        mutableStateOf(
            runCatching { WallpaperMode.valueOf(prefs.getString("wallpaper_mode", "MAP") ?: "MAP") }
                .getOrDefault(WallpaperMode.MAP)
        )
    }

    // Saved Home & Work Locations
    var homeLatLng by remember {
        mutableStateOf(
            if (prefs.contains("home_lat")) {
                LatLng(prefs.getFloat("home_lat", 0f).toDouble(), prefs.getFloat("home_lng", 0f).toDouble())
            } else null
        )
    }
    var workLatLng by remember {
        mutableStateOf(
            if (prefs.contains("work_lat")) {
                LatLng(prefs.getFloat("work_lat", 0f).toDouble(), prefs.getFloat("work_lng", 0f).toDouble())
            } else null
        )
    }

    // Recent Apps History
    var recentPackages by remember {
        mutableStateOf(
            prefs.getString("recent_pkgs", "")
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?: emptyList()
        )
    }

    fun recordRecentApp(pkg: String) {
        if (pkg.isBlank()) return
        val updated = (listOf(pkg) + recentPackages.filter { it != pkg }).take(12)
        recentPackages = updated
        prefs.edit().putString("recent_pkgs", updated.joinToString(",")).apply()
    }

    var followCar by remember { mutableStateOf(true) }
    var is3DView by remember { mutableStateOf(true) }
    var activeTab by remember { mutableStateOf(WidgetTab.YOUTUBE) }

    var currentLocation by remember { mutableStateOf(LatLng(30.0444, 31.2357)) }
    var currentBearing by remember { mutableFloatStateOf(0f) }
    var speedKmh by remember { mutableIntStateOf(0) }
    var hasGpsFix by remember { mutableStateOf(false) }

    var selectedPin by remember { mutableStateOf<LatLng?>(null) }
    var selectedPinName by remember { mutableStateOf("نقطة محددة") }
    var activeRoute by remember { mutableStateOf<RouteInfo?>(null) }
    var currentStepIndex by remember { mutableIntStateOf(0) }
    var lastSpokenKey by remember { mutableStateOf("") }
    var lastRerouteMs by remember { mutableLongStateOf(0L) }
    var routeLoading by remember { mutableStateOf(false) }

    var showSettings by remember { mutableStateOf(false) }
    var showAppsDrawer by remember { mutableStateOf(false) }
    var showRecentDialog by remember { mutableStateOf(false) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var isPlayingMock by remember { mutableStateOf(false) }

    val maxVol = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var currentVolume by remember {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol)
    }

    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var currentClock by remember { mutableStateOf(getTimeText()) }
    var gregDate by remember { mutableStateOf(getGregorianDate()) }
    val hijriDate = remember { getHijriDate() }
    var autoIsNight by remember { mutableStateOf(computeIsNight(currentLocation.latitude, currentLocation.longitude)) }

    LaunchedEffect(Unit) {
        while (true) {
            currentClock = getTimeText()
            gregDate = getGregorianDate()
            autoIsNight = computeIsNight(currentLocation.latitude, currentLocation.longitude)
            delay(15_000)
        }
    }

    val isNight = when (themeMode) {
        ThemeMode.AUTO -> autoIsNight
        ThemeMode.DAY -> false
        ThemeMode.NIGHT -> true
    }

    fun persist() {
        prefs.edit()
            .putString("theme_mode", themeMode.name)
            .putString("icon_theme", iconTheme.name)
            .putString("wallpaper_mode", wallpaperMode.name)
            .apply()
    }

    fun saveHome(loc: LatLng) {
        homeLatLng = loc
        prefs.edit()
            .putFloat("home_lat", loc.latitude.toFloat())
            .putFloat("home_lng", loc.longitude.toFloat())
            .apply()
        Toast.makeText(context, "تم حفظ موقع البيت", Toast.LENGTH_SHORT).show()
    }

    fun saveWork(loc: LatLng) {
        workLatLng = loc
        prefs.edit()
            .putFloat("work_lat", loc.latitude.toFloat())
            .putFloat("work_lng", loc.longitude.toFloat())
            .apply()
        Toast.makeText(context, "تم حفظ موقع العمل", Toast.LENGTH_SHORT).show()
    }

    fun startNavigationTo(dest: LatLng, label: String, isReroute: Boolean = false) {
        routeLoading = true
        scope.launch {
            val result = fetchOsrmRoute(currentLocation, dest, label)
            routeLoading = false
            if (result != null) {
                activeRoute = result
                currentStepIndex = 0
                lastSpokenKey = ""
                selectedPin = null
                followCar = true
                if (isReroute) {
                    speakArabic("تم إعادة حساب المسار")
                } else {
                    val first = result.steps.firstOrNull()?.instruction ?: "ابدأ التحرك"
                    speakArabic("بدأ التوجيه. $first")
                }
            } else if (!isReroute) {
                Toast.makeText(context, "تأكد من الإنترنت لحساب المسار", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Location Permission
    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasLocationPermission = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }

    LaunchedEffect(Unit) {
        if (!hasLocationPermission) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    // Live GPS Listener + Turn-by-Turn Advancement + Auto-Reroute
    DisposableEffect(hasLocationPermission) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                hasGpsFix = true
                val newLatLng = LatLng(loc.latitude, loc.longitude)
                currentLocation = newLatLng
                if (loc.hasBearing() && loc.speed > 1.0f) {
                    currentBearing = loc.bearing
                }
                speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).roundToInt() else 0

                if (followCar) {
                    mapRef?.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(newLatLng)
                                .zoom(if (is3DView) 16.8 else 15.2)
                                .tilt(if (is3DView) 58.0 else 0.0)
                                .bearing(if (is3DView) currentBearing.toDouble() else 0.0)
                                .build()
                        ),
                        650
                    )
                }

                // Turn-by-turn guidance update
                val route = activeRoute
                if (route != null && route.steps.isNotEmpty()) {
                    val step = route.steps.getOrNull(currentStepIndex)
                    if (step != null) {
                        val distToStep = haversineMeters(newLatLng, step.location)
                        if (distToStep < 32 && currentStepIndex < route.steps.lastIndex) {
                            currentStepIndex++
                        } else if (distToStep < 150 && lastSpokenKey != "near_$currentStepIndex") {
                            lastSpokenKey = "near_$currentStepIndex"
                            speakArabic("بعد ${distToStep.roundToInt()} متر، ${step.instruction}")
                        } else if (distToStep < 45 && currentStepIndex == route.steps.lastIndex) {
                            speakArabic("وصلت إلى وجهتك")
                            activeRoute = null
                        } else {
                            // Auto-reroute if significantly off-path (> 450 m from current step target & moving)
                            val nowMs = System.currentTimeMillis()
                            if (distToStep > step.distanceMeters + 160 && nowMs - lastRerouteMs > 20_000L && loc.speed > 2.5f) {
                                lastRerouteMs = nowMs
                                startNavigationTo(route.target, route.targetName, isReroute = true)
                            }
                        }
                    }
                }
            }
        }

        if (hasLocationPermission) {
            try {
                @SuppressLint("MissingPermission")
                fun register() {
                    if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, listener)
                    }
                    if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                        locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 10f, listener)
                    }
                }
                register()
            } catch (_: Exception) {
            }
        }

        onDispose {
            try {
                locationManager.removeUpdates(listener)
            } catch (_: Exception) {
            }
        }
    }

    val panelBg = if (isNight) Color(0xCC0F172A) else Color(0xDCF8FAFC)
    val panelText = if (isNight) Color(0xFFF8FAFC) else Color(0xFF0F172A)
    val subCardBg = if (isNight) Color(0xB31E293B) else Color(0xDDE2E8F0)
    val subtleBorder = if (isNight) Color(0x4094A3B8) else Color(0xFFFFFFFF)

    Box(modifier = Modifier.fillMaxSize()) {
        if (wallpaperMode == WallpaperMode.MAP) {
            Real3DMapView(
                isNight = isNight,
                is3DView = is3DView,
                carLocation = currentLocation,
                carBearing = currentBearing,
                selectedPin = selectedPin,
                activeRouteGeoJson = activeRoute?.geoJson,
                onMapReady = { map -> mapRef = map },
                onMapTap = { latLng ->
                    selectedPin = latLng
                    selectedPinName = "نقطة مختارة"
                    followCar = false
                }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(wallpaperBrush(wallpaperMode))
            )
        }

        // TOP START (Right in RTL): Clock, Date, Hijri, Camera & Theme pills
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 18.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val isDarkBg = isNight || wallpaperMode == WallpaperMode.DESERT || wallpaperMode == WallpaperMode.SUNSET || wallpaperMode == WallpaperMode.AURORA
            Text(
                text = currentClock,
                fontSize = 44.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (isDarkBg) Color.White else Color(0xFF0F172A)
            )
            Text(
                text = gregDate + if (hijriDate.isNotEmpty()) "  •  $hijriDate" else "",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isDarkBg) Color(0xFFE2E8F0) else Color(0xFF334155)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = panelBg,
                    modifier = Modifier
                        .border(1.dp, subtleBorder, RoundedCornerShape(50))
                        .clickable {
                            is3DView = !is3DView
                            followCar = true
                            mapRef?.animateCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    CameraPosition.Builder()
                                        .target(currentLocation)
                                        .zoom(if (is3DView) 16.8 else 15.0)
                                        .tilt(if (is3DView) 58.0 else 0.0)
                                        .bearing(if (is3DView) currentBearing.toDouble() else 0.0)
                                        .build()
                                )
                            )
                        }
                ) {
                    Text(
                        text = if (is3DView) "من ورا 3D" else "من فوق",
                        color = panelText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = panelBg,
                    modifier = Modifier
                        .border(1.dp, subtleBorder, RoundedCornerShape(50))
                        .clickable {
                            themeMode = when (themeMode) {
                                ThemeMode.AUTO -> ThemeMode.NIGHT
                                ThemeMode.NIGHT -> ThemeMode.DAY
                                ThemeMode.DAY -> ThemeMode.AUTO
                            }
                            persist()
                        }
                ) {
                    Text(
                        text = when (themeMode) {
                            ThemeMode.AUTO -> "تلقائي"
                            ThemeMode.DAY -> "نهار"
                            ThemeMode.NIGHT -> "ليل"
                        },
                        color = panelText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // TOP END (Left in RTL): Turn-by-Turn Navigation Banner + Search + Tabbed Widget Card
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 16.dp, top = 12.dp)
                .width(275.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Turn-by-Turn Banner
            val currentStep = activeRoute?.steps?.getOrNull(currentStepIndex)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF1D4ED8),
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (activeRoute != null) Icons.Default.Navigation else Icons.Default.Search,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Column(
                            modifier = Modifier.clickable {
                                if (activeRoute == null && selectedPin == null) showSearchDialog = true
                            }
                        ) {
                            Text(
                                text = when {
                                    currentStep != null -> currentStep.instruction
                                    selectedPin != null -> if (routeLoading) "جاري حساب المسار..." else selectedPinName
                                    else -> "ابحث عن مكان..."
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    activeRoute != null -> "${activeRoute!!.distanceText} • ${activeRoute!!.durationText}"
                                    selectedPin != null -> "اضغط «روح له» لبدء التوجيه الصوتي"
                                    hasGpsFix -> "اضغط هنا للبحث بالاسم"
                                    else -> "انتظار إشارة GPS"
                                },
                                color = Color(0xFFDBEAFE),
                                fontSize = 10.sp,
                                maxLines = 1
                            )
                        }
                    }

                    if (activeRoute != null) {
                        TextButton(
                            onClick = { activeRoute = null },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("إلغاء", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    } else if (selectedPin != null) {
                        Button(
                            onClick = {
                                val dest = selectedPin ?: return@Button
                                startNavigationTo(dest, selectedPinName)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1D4ED8)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                            enabled = !routeLoading
                        ) {
                            Text("روح له", fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                        }
                    } else {
                        IconButton(
                            onClick = { showSearchDialog = true },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "بحث", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Tabbed Media / Bluetooth / Maps Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = panelBg,
                shadowElevation = 8.dp,
                modifier = Modifier.border(1.dp, subtleBorder, RoundedCornerShape(18.dp))
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(subCardBg, RoundedCornerShape(12.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        WidgetTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (selected) Color(0xFF2563EB) else Color.Transparent)
                                    .clickable { activeTab = tab }
                                    .padding(vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tab.label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else panelText.copy(alpha = 0.78f)
                                )
                            }
                        }
                    }

                    when (activeTab) {
                        WidgetTab.YOUTUBE -> {
                            val hasNotifAccess = remember(showSettings) {
                                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(74.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Brush.linearGradient(listOf(Color(0xFFDC2626), Color(0xFF9F1239))))
                                    .clickable {
                                        val yt = context.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                                            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                                        recordRecentApp("com.google.android.youtube")
                                        safeLaunch(context, yt)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                ) {
                                    Text(
                                        text = if (nowPlaying.isActive) nowPlaying.title else "اضغط لفتح يوتيوب",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (nowPlaying.isActive) nowPlaying.artist.ifBlank { "جاري التشغيل" }
                                        else if (!hasNotifAccess) "فعّل قراءة اسم الأغنية من الإعدادات"
                                        else "جاهز لعرض ما يعمل الآن",
                                        color = Color.White.copy(alpha = 0.88f),
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { sendMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.Default.SkipPrevious, contentDescription = "السابق", tint = panelText)
                                }
                                FilledIconButton(
                                    onClick = {
                                        isPlayingMock = !isPlayingMock
                                        sendMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                                    },
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF2563EB)),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isPlayingMock) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "تشغيل أو إيقاف",
                                        tint = Color.White
                                    )
                                }
                                IconButton(
                                    onClick = { sendMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_NEXT) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(Icons.Default.SkipNext, contentDescription = "التالي", tint = panelText)
                                }
                            }
                        }

                        WidgetTab.BLUETOOTH -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(subCardBg, RoundedCornerShape(12.dp))
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .background(Color(0xFF2563EB), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("صوت البلوتوث والوسائط", color = panelText, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                    Text("تحكم فوري في الصوت", color = panelText.copy(alpha = 0.7f), fontSize = 10.sp)
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.VolumeUp, contentDescription = null, tint = panelText, modifier = Modifier.size(18.dp))
                                Slider(
                                    value = currentVolume,
                                    onValueChange = { v ->
                                        currentVolume = v
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (v * maxVol).roundToInt(), 0)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${(currentVolume * 100).roundToInt()}%",
                                    color = panelText,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = { safeLaunch(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                                    modifier = Modifier.weight(1f).height(32.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Text("إعدادات BT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Button(
                                    onClick = { safeLaunch(context, Intent(Intent.ACTION_DIAL)) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                                    modifier = Modifier.weight(1f).height(32.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Text("مكالمة", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        WidgetTab.MAPS -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                // Home & Work 1-tap Shortcuts
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            val h = homeLatLng
                                            if (h != null) startNavigationTo(h, "البيت")
                                            else saveHome(selectedPin ?: currentLocation)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D9488)),
                                        modifier = Modifier.weight(1f).height(34.dp),
                                        contentPadding = PaddingValues(horizontal = 4.dp)
                                    ) {
                                        Text(if (homeLatLng != null) "البيت" else "حفظ البيت", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Button(
                                        onClick = {
                                            val w = workLatLng
                                            if (w != null) startNavigationTo(w, "العمل")
                                            else saveWork(selectedPin ?: currentLocation)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                                        modifier = Modifier.weight(1f).height(34.dp),
                                        contentPadding = PaddingValues(horizontal = 4.dp)
                                    ) {
                                        Text(if (workLatLng != null) "العمل" else "حفظ العمل", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Button(
                                    onClick = { showSearchDialog = true },
                                    modifier = Modifier.fillMaxWidth().height(34.dp)
                                ) {
                                    Text("بحث عن شارع أو محل", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                if (activeRoute != null || selectedPin != null) {
                                    OutlinedButton(
                                        onClick = {
                                            activeRoute = null
                                            selectedPin = null
                                        },
                                        modifier = Modifier.fillMaxWidth().height(32.dp),
                                        contentPadding = PaddingValues(0.dp)
                                    ) {
                                        Text("مسح الدبوس والمسار", color = panelText, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // SPEEDOMETER (Bottom Start / Right)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = panelBg,
            shadowElevation = 8.dp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 18.dp, bottom = 92.dp)
                .border(1.dp, subtleBorder, RoundedCornerShape(20.dp))
                .clickable {
                    followCar = true
                    mapRef?.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(currentLocation)
                                .zoom(if (is3DView) 16.8 else 15.2)
                                .tilt(if (is3DView) 58.0 else 0.0)
                                .bearing(if (is3DView) currentBearing.toDouble() else 0.0)
                                .build()
                        )
                    )
                }
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = speedKmh.toString(),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = panelText
                )
                Text(
                    text = "كم/س",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = panelText.copy(alpha = 0.7f)
                )
            }
        }

        // RECENTER BUTTON (Bottom End / Left)
        if (wallpaperMode == WallpaperMode.MAP) {
            FloatingActionButton(
                onClick = {
                    followCar = true
                    mapRef?.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(currentLocation)
                                .zoom(if (is3DView) 16.8 else 15.2)
                                .tilt(if (is3DView) 58.0 else 0.0)
                                .bearing(if (is3DView) currentBearing.toDouble() else 0.0)
                                .build()
                        )
                    )
                },
                containerColor = panelBg,
                contentColor = Color(0xFF2563EB),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 92.dp)
                    .size(46.dp)
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = "موقعي")
            }
        }

        // BOTTOM DOCK BAR
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = panelBg,
                shadowElevation = 12.dp,
                modifier = Modifier.border(1.dp, subtleBorder, RoundedCornerShape(22.dp))
            ) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DockButton("خرائط", Icons.Default.Map, Color(0xFF0D9488), iconTheme, panelText) {
                        wallpaperMode = WallpaperMode.MAP
                        activeTab = WidgetTab.MAPS
                        persist()
                    }
                    DockButton("الهاتف", Icons.Default.Call, Color(0xFF16A34A), iconTheme, panelText) {
                        safeLaunch(context, Intent(Intent.ACTION_DIAL))
                    }
                    DockButton("التطبيقات", Icons.Default.Apps, Color(0xFF7C3AED), iconTheme, panelText) {
                        showAppsDrawer = true
                    }
                    DockButton("المفتوحة", Icons.Default.History, Color(0xFF64748B), iconTheme, panelText) {
                        showRecentDialog = true
                    }
                    DockButton("الإعدادات", Icons.Default.Settings, Color(0xFF475569), iconTheme, panelText) {
                        showSettings = true
                    }
                    DockButton("بلوتوث", Icons.Default.Bluetooth, Color(0xFF2563EB), iconTheme, panelText) {
                        activeTab = WidgetTab.BLUETOOTH
                    }
                    DockButton("الموسيقى", Icons.Default.MusicNote, Color(0xFFEC4899), iconTheme, panelText) {
                        safeLaunch(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC))
                    }
                    DockButton("يوتيوب", Icons.Default.PlayCircleFilled, Color(0xFFEF4444), iconTheme, panelText) {
                        activeTab = WidgetTab.YOUTUBE
                    }
                }
            }
        }

        if (showSearchDialog) {
            PlaceSearchDialog(
                nearLocation = currentLocation,
                onDismiss = { showSearchDialog = false },
                onSelectPlace = { place ->
                    showSearchDialog = false
                    wallpaperMode = WallpaperMode.MAP
                    selectedPin = place.latLng
                    selectedPinName = place.name
                    followCar = false
                    mapRef?.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(place.latLng)
                                .zoom(16.0)
                                .tilt(if (is3DView) 50.0 else 0.0)
                                .build()
                        )
                    )
                }
            )
        }

        if (showSettings) {
            SettingsDialog(
                context = context,
                themeMode = themeMode,
                wallpaperMode = wallpaperMode,
                iconTheme = iconTheme,
                onDismiss = { showSettings = false },
                onThemeModeChange = { themeMode = it; persist() },
                onWallpaperChange = { wallpaperMode = it; persist() },
                onIconThemeChange = { iconTheme = it; persist() },
                onSaveHomeHere = { saveHome(selectedPin ?: currentLocation) },
                onSaveWorkHere = { saveWork(selectedPin ?: currentLocation) }
            )
        }

        if (showAppsDrawer) {
            AppsDrawerDialog(
                context = context,
                onLaunchApp = { pkg -> recordRecentApp(pkg) },
                onDismiss = { showAppsDrawer = false }
            )
        }

        if (showRecentDialog) {
            RecentAppsDialog(
                context = context,
                recentPackages = recentPackages,
                onLaunchApp = { pkg -> recordRecentApp(pkg) },
                onClear = {
                    recentPackages = emptyList()
                    prefs.edit().remove("recent_pkgs").apply()
                },
                onDismiss = { showRecentDialog = false }
            )
        }
    }
}

@Composable
fun Real3DMapView(
    isNight: Boolean,
    is3DView: Boolean,
    carLocation: LatLng,
    carBearing: Float,
    selectedPin: LatLng?,
    activeRouteGeoJson: String?,
    onMapReady: (MapLibreMap) -> Unit,
    onMapTap: (LatLng) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember { MapView(context) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }

    val styleUrl = if (isNight) {
        "https://tiles.openfreemap.org/styles/dark"
    } else {
        "https://tiles.openfreemap.org/styles/liberty"
    }

    val carArrowBmp = remember { createCarArrowBitmap() }
    val redPinBmp = remember { createRedPinBitmap() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(styleUrl, mapRef) {
        val map = mapRef ?: return@LaunchedEffect
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            add3DBuildingsLayer(style, isNight)
            setupDynamicLayers(style, carArrowBmp, redPinBmp, carLocation, carBearing, selectedPin, activeRouteGeoJson)
            loadedStyle = style
        }
    }

    LaunchedEffect(carLocation, carBearing, loadedStyle) {
        val style = loadedStyle ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>("mojassam-car-source")?.setGeoJson(pointGeoJson(carLocation))
        style.getLayerAs<SymbolLayer>("mojassam-car-layer")?.setProperties(iconRotate(carBearing))
    }

    LaunchedEffect(selectedPin, loadedStyle) {
        val style = loadedStyle ?: return@LaunchedEffect
        val pinJson = if (selectedPin != null) pointGeoJson(selectedPin) else emptyFeatureCollection()
        style.getSourceAs<GeoJsonSource>("mojassam-pin-source")?.setGeoJson(pinJson)
    }

    LaunchedEffect(activeRouteGeoJson, loadedStyle) {
        val style = loadedStyle ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>("mojassam-route-source")
            ?.setGeoJson(activeRouteGeoJson ?: emptyFeatureCollection())
    }

    AndroidView(
        factory = {
            mapView.apply {
                getMapAsync { map ->
                    mapRef = map
                    onMapReady(map)
                    map.uiSettings.isCompassEnabled = false
                    map.cameraPosition = CameraPosition.Builder()
                        .target(carLocation)
                        .zoom(16.8)
                        .tilt(if (is3DView) 58.0 else 0.0)
                        .build()

                    map.addOnMapClickListener { latLng ->
                        onMapTap(latLng)
                        true
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

private fun setupDynamicLayers(
    style: Style,
    carArrowBmp: Bitmap,
    redPinBmp: Bitmap,
    carLocation: LatLng,
    carBearing: Float,
    selectedPin: LatLng?,
    activeRouteGeoJson: String?
) {
    style.addSource(GeoJsonSource("mojassam-route-source", activeRouteGeoJson ?: emptyFeatureCollection()))
    style.addLayer(
        LineLayer("mojassam-route-line", "mojassam-route-source").apply {
            setProperties(
                lineColor(AndroidColor.parseColor("#2563EB")),
                lineWidth(9f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        }
    )

    style.addImage("mojassam-red-pin", redPinBmp)
    val pinJson = if (selectedPin != null) pointGeoJson(selectedPin) else emptyFeatureCollection()
    style.addSource(GeoJsonSource("mojassam-pin-source", pinJson))
    style.addLayer(
        SymbolLayer("mojassam-pin-layer", "mojassam-pin-source").apply {
            setProperties(
                iconImage("mojassam-red-pin"),
                iconAllowOverlap(true),
                iconIgnorePlacement(true),
                iconAnchor(Property.ICON_ANCHOR_BOTTOM)
            )
        }
    )

    style.addImage("mojassam-car-arrow", carArrowBmp)
    style.addSource(GeoJsonSource("mojassam-car-source", pointGeoJson(carLocation)))
    style.addLayer(
        SymbolLayer("mojassam-car-layer", "mojassam-car-source").apply {
            setProperties(
                iconImage("mojassam-car-arrow"),
                iconAllowOverlap(true),
                iconIgnorePlacement(true),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                iconRotate(carBearing),
                iconSize(1.0f)
            )
        }
    )
}

private fun add3DBuildingsLayer(style: Style, isNight: Boolean) {
    if (style.getSource("openfreemap_3d") == null) {
        style.addSource(VectorSource("openfreemap_3d", "https://tiles.openfreemap.org/planet"))
    }
    if (style.getLayer("mojassam-3d-buildings") != null) return

    val layer = FillExtrusionLayer("mojassam-3d-buildings", "openfreemap_3d").apply {
        sourceLayer = "building"
        minZoom = 14.5f
        setProperties(
            fillExtrusionColor(if (isNight) AndroidColor.parseColor("#1E3A8A") else AndroidColor.parseColor("#D6E4F0")),
            fillExtrusionHeight(get("render_height")),
            fillExtrusionBase(get("render_min_height")),
            fillExtrusionOpacity(0.88f)
        )
    }
    style.addLayer(layer)
}

private fun createCarArrowBitmap(): Bitmap {
    val size = 128
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = size / 2f
    val cy = size / 2f

    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(65, 37, 99, 235)
        style = Paint.Style.FILL
    }
    canvas.drawCircle(cx, cy, 52f, glowPaint)

    val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.FILL
    }
    val outerPath = Path().apply {
        moveTo(cx, cy - 42f)
        lineTo(cx + 32f, cy + 32f)
        lineTo(cx, cy + 16f)
        lineTo(cx - 32f, cy + 32f)
        close()
    }
    canvas.drawPath(outerPath, whitePaint)

    val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#1D4ED8")
        style = Paint.Style.FILL
    }
    val rightPath = Path().apply {
        moveTo(cx, cy - 34f)
        lineTo(cx + 24f, cy + 24f)
        lineTo(cx, cy + 10f)
        close()
    }
    canvas.drawPath(rightPath, rightPaint)

    val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#3B82F6")
        style = Paint.Style.FILL
    }
    val leftPath = Path().apply {
        moveTo(cx, cy - 34f)
        lineTo(cx - 24f, cy + 24f)
        lineTo(cx, cy + 10f)
        close()
    }
    canvas.drawPath(leftPath, leftPaint)

    return bmp
}

private fun createRedPinBitmap(): Bitmap {
    val w = 72
    val h = 92
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = w / 2f

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.FILL
    }
    val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#EF4444")
        style = Paint.Style.FILL
    }

    val pinPath = Path().apply {
        moveTo(cx, h - 4f)
        cubicTo(cx - 28f, 52f, cx - 28f, 10f, cx, 10f)
        cubicTo(cx + 28f, 10f, cx + 28f, 52f, cx, h - 4f)
        close()
    }
    canvas.drawPath(pinPath, borderPaint)

    val innerPinPath = Path().apply {
        moveTo(cx, h - 10f)
        cubicTo(cx - 22f, 50f, cx - 22f, 16f, cx, 16f)
        cubicTo(cx + 22f, 16f, cx + 22f, 50f, cx, h - 10f)
        close()
    }
    canvas.drawPath(innerPinPath, pinPaint)
    canvas.drawCircle(cx, 36f, 9f, borderPaint)
    return bmp
}

private fun pointGeoJson(latLng: LatLng): String =
    """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[${latLng.longitude},${latLng.latitude}]}}]}"""

private fun emptyFeatureCollection(): String =
    """{"type":"FeatureCollection","features":[]}"""

private fun sendMediaKey(audioManager: AudioManager, keyCode: Int) {
    try {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    } catch (_: Exception) {
    }
}

@Composable
fun DockButton(
    label: String,
    icon: ImageVector,
    accent: Color,
    theme: IconTheme,
    textColor: Color,
    onClick: () -> Unit
) {
    val bgModifier = when (theme) {
        IconTheme.DEFAULT -> Modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .background(accent, RoundedCornerShape(14.dp))
        IconTheme.GLASS -> Modifier
            .background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
        IconTheme.GOLD -> Modifier
            .background(
                Brush.linearGradient(listOf(Color(0xFFFDE68A), Color(0xFFD97706), Color(0xFF78350F))),
                RoundedCornerShape(14.dp)
            )
            .border(1.dp, Color(0xFFFEF3C7), RoundedCornerShape(14.dp))
        IconTheme.NEON -> Modifier
            .background(Color(0xFF0F172A), RoundedCornerShape(14.dp))
            .border(2.dp, accent, RoundedCornerShape(14.dp))
    }

    val tint = when (theme) {
        IconTheme.DEFAULT -> Color.White
        IconTheme.GLASS -> accent
        IconTheme.GOLD -> Color(0xFF1C1917)
        IconTheme.NEON -> accent
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .then(bgModifier),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.height(3.dp))
        Text(text = label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = textColor)
    }
}

@Composable
fun PlaceSearchDialog(
    nearLocation: LatLng,
    onDismiss: () -> Unit,
    onSelectPlace: (SearchPlace) -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchPlace>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF0F172A),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .border(1.dp, Color(0x3394A3B8), RoundedCornerShape(24.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("بحث عن مكان أو شارع", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("اكتب اسم شارع أو محل...", fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (query.isBlank()) return@Button
                            loading = true
                            scope.launch {
                                results = searchPhotonPlaces(query, nearLocation)
                                loading = false
                            }
                        },
                        enabled = !loading
                    ) {
                        Text(if (loading) "..." else "بحث")
                    }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(results) { place ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectPlace(place) }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(place.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                if (place.subtitle.isNotBlank()) {
                                    Text(place.subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(
    context: Context,
    themeMode: ThemeMode,
    wallpaperMode: WallpaperMode,
    iconTheme: IconTheme,
    onDismiss: () -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onWallpaperChange: (WallpaperMode) -> Unit,
    onIconThemeChange: (IconTheme) -> Unit,
    onSaveHomeHere: () -> Unit,
    onSaveWorkHere: () -> Unit
) {
    val hasNotifAccess = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF0F172A),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color(0x3394A3B8), RoundedCornerShape(24.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إعدادات لانشراتي مجسّم", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                    }
                }

                Text("الوضع النهاري / الليلي", color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { m ->
                        FilterChip(
                            selected = themeMode == m,
                            onClick = { onThemeModeChange(m) },
                            label = { Text(m.label, fontSize = 12.sp) }
                        )
                    }
                }

                Text("الخلفية", color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    WallpaperMode.entries.forEach { mode ->
                        FilterChip(
                            selected = wallpaperMode == mode,
                            onClick = { onWallpaperChange(mode) },
                            label = { Text(mode.label, fontSize = 12.sp) }
                        )
                    }
                }

                Text("شكل الأيقونات", color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconTheme.entries.forEach { t ->
                        FilterChip(
                            selected = iconTheme == t,
                            onClick = { onIconThemeChange(t) },
                            label = { Text(t.label, fontSize = 12.sp) }
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onSaveHomeHere, modifier = Modifier.weight(1f)) {
                        Text("حفظ البيت هنا", fontSize = 11.sp)
                    }
                    Button(onClick = onSaveWorkHere, modifier = Modifier.weight(1f)) {
                        Text("حفظ العمل هنا", fontSize = 11.sp)
                    }
                }

                OutlinedButton(
                    onClick = {
                        safeLaunch(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (hasNotifAccess) "قراءة اسم الأغنية مفعّلة" else "تفعيل قراءة اسم الأغنية (YouTube/Music)",
                        color = if (hasNotifAccess) Color(0xFF34D399) else Color.White,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
fun AppsDrawerDialog(
    context: Context,
    onLaunchApp: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val apps = remember {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .sortedBy { it.label }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF0F172A),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كل التطبيقات (${apps.size})", color = Color.White, fontWeight = FontWeight.ExtraBold)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 110.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(apps) { app ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier.clickable {
                                val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
                                if (launch != null) {
                                    onLaunchApp(app.packageName)
                                    safeLaunch(context, launch)
                                }
                                onDismiss()
                            }
                        ) {
                            Text(
                                text = app.label,
                                color = Color.White,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecentAppsDialog(
    context: Context,
    recentPackages: List<String>,
    onLaunchApp: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val pm = context.packageManager
    val apps = remember(recentPackages) {
        recentPackages.mapNotNull { pkg ->
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                InstalledApp(pm.getApplicationLabel(info).toString(), pkg)
            } catch (_: Exception) {
                null
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF0F172A),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("التطبيقات المفتوحة (${apps.size})", color = Color.White, fontWeight = FontWeight.ExtraBold)
                    Row {
                        if (apps.isNotEmpty()) {
                            TextButton(onClick = onClear) {
                                Text("مسح", color = Color(0xFFF87171))
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق", tint = Color.White)
                        }
                    }
                }
                if (apps.isEmpty()) {
                    Text(
                        text = "افتح أي تطبيق من قائمة التطبيقات وسيظهر هنا للتبديل السريع.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 115.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(apps) { app ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFF1E293B),
                                modifier = Modifier.clickable {
                                    val launch = pm.getLaunchIntentForPackage(app.packageName)
                                    if (launch != null) {
                                        onLaunchApp(app.packageName)
                                        safeLaunch(context, launch)
                                    }
                                    onDismiss()
                                }
                            ) {
                                Text(
                                    text = app.label,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun wallpaperBrush(mode: WallpaperMode): Brush = when (mode) {
    WallpaperMode.DESERT -> Brush.verticalGradient(listOf(Color(0xFF1E293B), Color(0xFFB45309), Color(0xFF29180C)))
    WallpaperMode.SUNSET -> Brush.verticalGradient(listOf(Color(0xFF312E81), Color(0xFFBE123C), Color(0xFFEA580C), Color(0xFF0C1F38)))
    WallpaperMode.AURORA -> Brush.verticalGradient(listOf(Color(0xFF020617), Color(0xFF065F46), Color(0xFF022C22)))
    WallpaperMode.LIGHT -> Brush.linearGradient(listOf(Color(0xFFF8FAFC), Color(0xFFE2E8F0)))
    WallpaperMode.MAP -> Brush.verticalGradient(listOf(Color(0xFFE2E8F0), Color(0xFFCBD5E1)))
}

private fun safeLaunch(context: Context, intent: Intent) {
    try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "التطبيق غير متاح على الشاشة", Toast.LENGTH_SHORT).show()
    }
}

private fun getTimeText(): String = SimpleDateFormat("hh:mm a", Locale("ar")).format(Date())

private fun getGregorianDate(): String = SimpleDateFormat("EEEE d MMMM", Locale("ar")).format(Date())

private fun getHijriDate(): String {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        try {
            val hijri = HijrahDate.now()
            val fmt = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale("ar"))
            fmt.format(hijri) + " هـ"
        } catch (_: Exception) {
            ""
        }
    } else {
        ""
    }
}

private fun computeIsNight(lat: Double, lng: Double): Boolean {
    val cal = Calendar.getInstance()
    val hour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
    // Approximate solar sunrise/sunset using day of year & latitude
    val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
    val decl = Math.toRadians(23.45 * sin(Math.toRadians(360.0 / 365.0 * (dayOfYear - 81))))
    val latRad = Math.toRadians(lat.coerceIn(-60.0, 60.0))
    val cosH = (-tan(latRad) * tan(decl)).coerceIn(-0.99, 0.99)
    val halfDayHours = Math.toDegrees(acos(cosH)) / 15.0
    val tzHours = cal.timeZone.getOffset(cal.timeInMillis) / 3600000.0
    val solarNoon = 12.0 + tzHours - (lng / 15.0)
    val sunrise = solarNoon - halfDayHours
    val sunset = solarNoon + halfDayHours
    return hour < sunrise || hour >= sunset
}

private fun haversineMeters(a: LatLng, b: LatLng): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(b.latitude - a.latitude)
    val dLng = Math.toRadians(b.longitude - a.longitude)
    val sin1 = sin(dLat / 2.0)
    val sin2 = sin(dLng / 2.0)
    val c = 2.0 * asin(sqrt(sin1 * sin1 + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin2 * sin2))
    return r * c
}

private fun translateManeuver(type: String, modifier: String, street: String): String {
    val base = when (type) {
        "depart" -> "ابدأ التحرك"
        "arrive" -> "وصلت إلى وجهتك"
        "roundabout", "rotary" -> "ادخل الدوار واخرج"
        "uturn" -> "ارجع يو تيرن"
        else -> when (modifier) {
            "right" -> "انعطف يميناً"
            "sharp right" -> "انعطف يميناً حاداً"
            "slight right" -> "انحرف قليلاً لليمين"
            "left" -> "انعطف يساراً"
            "sharp left" -> "انعطف يساراً حاداً"
            "slight left" -> "انحرف قليلاً لليسار"
            "uturn" -> "ارجع يو تيرن"
            else -> "استمر للأمام"
        }
    }
    return if (street.isNotBlank() && type != "arrive") "$base على $street" else base
}

private suspend fun fetchOsrmRoute(start: LatLng, end: LatLng, targetName: String): RouteInfo? = withContext(Dispatchers.IO) {
    try {
        val urlStr = "https://router.project-osrm.org/route/v1/driving/" +
            "${start.longitude},${start.latitude};${end.longitude},${end.latitude}" +
            "?overview=full&geometries=geojson&steps=true"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 9000
            readTimeout = 9000
        }
        if (conn.responseCode != 200) return@withContext null
        val body = conn.inputStream.bufferedReader().readText()
        val json = JSONObject(body)
        val routes = json.getJSONArray("routes")
        if (routes.length() == 0) return@withContext null
        val first = routes.getJSONObject(0)
        val distMeters = first.getDouble("distance")
        val durSeconds = first.getDouble("duration")
        val geometry = first.getJSONObject("geometry")

        val stepsList = mutableListOf<RouteStep>()
        val legs = first.optJSONArray("legs")
        if (legs != null && legs.length() > 0) {
            val stepsArr = legs.getJSONObject(0).optJSONArray("steps")
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.getJSONObject(i)
                    val maneuver = s.getJSONObject("maneuver")
                    val locArr = maneuver.getJSONArray("location")
                    val type = maneuver.optString("type", "")
                    val modifier = maneuver.optString("modifier", "")
                    val street = s.optString("name", "")
                    val stepDist = s.optDouble("distance", 0.0)
                    stepsList.add(
                        RouteStep(
                            instruction = translateManeuver(type, modifier, street),
                            distanceMeters = stepDist,
                            location = LatLng(locArr.getDouble(1), locArr.getDouble(0)),
                            streetName = street
                        )
                    )
                }
            }
        }

        val distText = if (distMeters >= 1000) {
            String.format(Locale.US, "%.1f كم", distMeters / 1000.0)
        } else {
            "${distMeters.roundToInt()} م"
        }
        val mins = (durSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val durText = "$mins دقيقة"

        val featureCollection = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":$geometry}]}"""
        RouteInfo(distText, durText, featureCollection, end, targetName, stepsList)
    } catch (_: Exception) {
        null
    }
}

private suspend fun searchPhotonPlaces(query: String, near: LatLng): List<SearchPlace> = withContext(Dispatchers.IO) {
    try {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val urlStr = "https://photon.komoot.io/api/?q=$encoded&lat=${near.latitude}&lon=${near.longitude}&limit=6"
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
        }
        if (conn.responseCode != 200) return@withContext emptyList()
        val body = conn.inputStream.bufferedReader().readText()
        val features = JSONObject(body).optJSONArray("features") ?: return@withContext emptyList()
        val out = mutableListOf<SearchPlace>()
        for (i in 0 until features.length()) {
            val f = features.getJSONObject(i)
            val props = f.getJSONObject("properties")
            val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
            val name = props.optString("name", props.optString("street", "مكان"))
            val city = props.optString("city", props.optString("state", ""))
            val country = props.optString("country", "")
            val subtitle = listOf(city, country).filter { it.isNotBlank() }.joinToString(" • ")
            out.add(SearchPlace(name, subtitle, LatLng(coords.getDouble(1), coords.getDouble(0))))
        }
        out
    } catch (_: Exception) {
        emptyList()
    }
}
