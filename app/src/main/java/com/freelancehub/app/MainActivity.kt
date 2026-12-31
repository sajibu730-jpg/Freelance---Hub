@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.freelancehub.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.cancel

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freelancehub.app.data.*
import com.freelancehub.app.auth.AuthService
import com.freelancehub.app.update.PlayUpdateManager
import com.freelancehub.app.network.SecureApiClient
import com.freelancehub.app.calling.InAppCallActivity
import com.freelancehub.app.security.TokenStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
class MainActivity:ComponentActivity(){
    private lateinit var playUpdateManager: PlayUpdateManager
    private lateinit var activityAuthService: com.freelancehub.app.auth.AuthService
    @Volatile private var startupReady = false
    override fun onCreate(b:Bundle?){
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !startupReady }
        super.onCreate(b)
        activityAuthService = com.freelancehub.app.auth.AuthService(this)
        playUpdateManager = PlayUpdateManager(this)
        setContent {
            FreelanceHubApp(AppRepository(this)) { startupReady = true }
        }
    }
    override fun onResume(){
        super.onResume()
        if (::activityAuthService.isInitialized) activityAuthService.recordCurrentPlatformActivity("app_open")
        if (::playUpdateManager.isInitialized) playUpdateManager.resumeIfInterrupted()
    }
    override fun onStart(){
        super.onStart()
        if (::playUpdateManager.isInitialized) playUpdateManager.checkForUpdate()
    }
}
@Composable fun FreelanceHubApp(repo:AppRepository, onStartupReady:()->Unit){
    val context = androidx.compose.ui.platform.LocalContext.current
    val auth = remember { com.freelancehub.app.auth.AuthService(context) }
    val remoteConfigService = remember {
        RemoteConfigService(context.applicationContext, RuntimeBackendConfig.current())
    }
    var remoteAppConfig by remember { mutableStateOf(RemoteAppConfig.EMPTY) }
    LaunchedEffect(Unit) {
        remoteConfigService.load { result ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                remoteAppConfig = result.getOrDefault(remoteConfigService.cached())
            }
        }
    }
    var loggedIn by remember{mutableStateOf(false)}
    var sessionChecking by remember{mutableStateOf(true)}
    val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(loggedIn) {
        if (loggedIn) {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            com.freelancehub.app.notifications.PushTokenRegistrar.refresh(context.applicationContext)
        }
    }
    var startupMinimumElapsed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(2000L)
        startupMinimumElapsed = true
    }
    // Release the launch splash after two seconds; restore any saved session in the background.
    LaunchedEffect(startupMinimumElapsed) {
        if (startupMinimumElapsed) onStartupReady()
    }
    LaunchedEffect(Unit) {
        auth.restoreSession { result ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                result.onSuccess { session ->
                    repo.initializeAccountRole(session.role)
                    repo.cacheAuthenticatedProfile(session.name, session.email, session.role)
                    loggedIn = true
                }.onFailure {
                    loggedIn = false
                }
                sessionChecking = false
            }
        }
    }
    if (!startupMinimumElapsed) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color(0xFF071B2E)),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_launcher),
                contentDescription = "Freelance Hub",
                modifier = Modifier.size(40.dp)
            )
        }
    } else if (remoteAppConfig.boolean("app.maintenance.enabled", false)) {
        MaintenanceScreen(
            message = remoteAppConfig.string(
                "app.maintenance.message",
                "Freelance Hub is temporarily under maintenance. Please try again soon."
            )
        )
    } else if (!loggedIn) {
        LoginScreen(authConfigured=auth.isConfigured(), authService=auth, onSignupComplete={ session ->
            val old=repo.profile()
            repo.initializeAccountRole(session.role)
            repo.saveProfile(old.copy(email=session.email,name=session.name,role=session.role))
            repo.cacheAuthenticatedProfile(session.name, session.email, session.role)
            loggedIn=true
        }){email,name,password,role,isSignup,setError->
            auth.authenticate(isSignup,name,email,password,role){result->
                android.os.Handler(android.os.Looper.getMainLooper()).post{
                    result.onSuccess { session ->
                        val old=repo.profile(); repo.initializeAccountRole(session.role)
                        repo.saveProfile(old.copy(email=session.email,name=session.name,role=session.role))
                        repo.cacheAuthenticatedProfile(session.name, session.email, session.role); loggedIn=true
                    }.onFailure { setError(it.message ?: "Authentication failed.") }
                }
            }
        }
    } else MainShell(repo, auth){
        auth.logout { android.os.Handler(android.os.Looper.getMainLooper()).post {
            repo.clearSession()
            loggedIn=false
        } }
    }
}

@Composable
private fun MaintenanceScreen(message: String) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = androidx.compose.ui.graphics.Color(0xFF071B2E)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
        ) {
            Text(
                text = "Freelance Hub",
                color = androidx.compose.ui.graphics.Color.White,
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "We’ll be back soon",
                color = androidx.compose.ui.graphics.Color(0xFF8CCBFF),
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = message,
                color = androidx.compose.ui.graphics.Color.White,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    authConfigured: Boolean,
    authService: AuthService,
    onSignupComplete: (com.freelancehub.app.auth.AuthSession) -> Unit,
    onLogin: (
        String,
        String,
        String,
        UserRole,
        Boolean,
        (String) -> Unit
    ) -> Unit
) {
    var signup by remember { mutableStateOf(false) }
    var signupStep by remember { mutableIntStateOf(7) }
    var mobile by remember { mutableStateOf("") }
    var mobileCountryCode by remember { mutableStateOf("+971") }
    var mobileCountryName by remember { mutableStateOf("United Arab Emirates") }
    var emailDuplicate by remember { mutableStateOf<Boolean?>(null) }
    var emailCheckError by remember { mutableStateOf("") }
    var mobileDuplicate by remember { mutableStateOf<Boolean?>(null) }
    var mobileCheckError by remember { mutableStateOf("") }
    var showSignupCountryPicker by remember { mutableStateOf(false) }
    var signupCountrySearch by remember { mutableStateOf("") }
    var emailOtp by remember { mutableStateOf("") }
    var mobileOtp by remember { mutableStateOf("") }
    var signupSmsOtpEnabled by remember { mutableStateOf(false) }
    var signupWhatsAppOtpEnabled by remember { mutableStateOf(false) }
    var signupOtpSettingsLoaded by remember { mutableStateOf(false) }
    var mobileOtpChannel by remember { mutableStateOf("sms") }
    var signupMobileVerified by remember { mutableStateOf(false) }
    var country by remember { mutableStateOf("") }
    var gender by remember { mutableStateOf("") }
    var birthday by remember { mutableStateOf("") }
    var birthdayDayChoice by remember { mutableIntStateOf(0) }
    var birthdayMonthChoice by remember { mutableIntStateOf(0) }
    var birthdayYearChoice by remember { mutableIntStateOf(0) }
    var showProfileCountryPicker by remember { mutableStateOf(false) }
    var profilePhotoBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var coverPhotoBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var agreedToGuidelines by remember { mutableStateOf(false) }
    var showGenderPicker by remember { mutableStateOf(false) }
    var showBirthdayPicker by remember { mutableStateOf(false) }
    var signupSession by remember { mutableStateOf<com.freelancehub.app.auth.AuthSession?>(null) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var confirmPass by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(UserRole.FREELANCER) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
var openingSignup by remember { mutableStateOf(false) }
var passwordVisible by remember { mutableStateOf(false) }
var rememberMe by remember { mutableStateOf(true) }
var resetBusy by remember { mutableStateOf(false) }
var resetMessage by remember { mutableStateOf("") }
var showRecoveryOptions by remember { mutableStateOf(false) }
var showEmailRecovery by remember { mutableStateOf(false) }
var showMobileRecoveryInfo by remember { mutableStateOf(false) }
var recoveryEmail by remember { mutableStateOf("") }
val screenContext = LocalContext.current
val profilePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    profilePhotoBitmap = uri?.let { selected -> runCatching { screenContext.contentResolver.openInputStream(selected)?.use { BitmapFactory.decodeStream(it) } }.getOrNull() }
}
val coverPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
    coverPhotoBitmap = uri?.let { selected -> runCatching { screenContext.contentResolver.openInputStream(selected)?.use { BitmapFactory.decodeStream(it) } }.getOrNull() }
}
val resetAuthService = remember(screenContext) { AuthService(screenContext) }
val scope = rememberCoroutineScope()

fun loadSignupOtpSettings() {
    // Mobile verification is intentionally disabled until the paid launch phase.
    signupSmsOtpEnabled = false
    signupWhatsAppOtpEnabled = false
    signupOtpSettingsLoaded = true
    signupMobileVerified = false
    busy = false
    signupStep = 4
}

val loginScrollState = rememberScrollState()

LaunchedEffect(signup) {
    loginScrollState.scrollTo(0)
}

LaunchedEffect(signup, signupStep, email) {
    if (!signup || signupStep != 0 || !Validation.email(email)) {
        if (!signup || signupStep == 0) {
            emailDuplicate = null
            emailCheckError = ""
        }
        return@LaunchedEffect
    }
    emailDuplicate = null
    emailCheckError = ""
    val checkedEmail = email.trim().lowercase()
    delay(600)
    authService.checkSignupIdentifier("email", checkedEmail) { result ->
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (signup && signupStep == 0 && email.trim().equals(checkedEmail, ignoreCase = true)) {
                result.onSuccess {
                    emailDuplicate = it
                    emailCheckError = ""
                }.onFailure {
                    emailDuplicate = null
                    emailCheckError = it.message ?: "Unable to check this email address. Please try again later."
                }
            }
        }
    }
}
LaunchedEffect(signup, signupStep, mobile, mobileCountryCode) {
    val target = mobileCountryCode + mobile
    if (signup && signupStep == 4 &&
        target.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
        mobileDuplicate = null
        mobileCheckError = ""
        delay(600)
        authService.checkSignupIdentifier("phone", target) { result ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (mobileCountryCode + mobile == target) {
                    result.onSuccess { mobileDuplicate = it }
                        .onFailure { mobileCheckError = it.message ?: "Unable to verify this mobile number. Please try again later." }
                }
            }
        }
    }
}

    val clipboardManager = LocalClipboardManager.current

    
val navy = androidx.compose.ui.graphics.Color(0xFF142B52)
val blue = androidx.compose.ui.graphics.Color(0xFF4169E1)
val light = androidx.compose.ui.graphics.Color(0xFFF0F5FF)
val dark = androidx.compose.ui.graphics.Color(0xFF26364D)
val white = androidx.compose.ui.graphics.Color.White

val lavender = androidx.compose.ui.graphics.Color(0xFFF0EEFF)
val teal = androidx.compose.ui.graphics.Color(0xFF14A89A)
val paleBlue = androidx.compose.ui.graphics.Color(0xFFE5EEFF)

    val imeHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
        WindowInsets.ime.getBottom(this).toDp()
    }
    // Use the measured IME inset itself as the source of truth. The previous
    // visibility flag + capped lift left most of the login panel behind the keyboard.
    val keyboardOpen = imeHeight > 0.dp
    val targetPanelLift = if (!signup && keyboardOpen) {
        (imeHeight - 20.dp).coerceAtLeast(0.dp)
    } else 0.dp
    val panelLift by androidx.compose.animation.core.animateDpAsState(
        targetValue = targetPanelLift,
        label = "login-panel-keyboard-lift"
    )

    val valid = authConfigured && if (!signup) {
        Validation.email(email) && Validation.password(pass)
    } else when (signupStep) {
        7 -> true
        5 -> Validation.text(name, 2, 80) && country.isNotBlank()
        0 -> Validation.email(email) && Validation.password(pass) && pass == confirmPass
        1 -> emailOtp.length == 8
        4 -> (mobileCountryCode + mobile).matches(Regex("""^\+[1-9][0-9]{7,14}$""")) && gender.isNotBlank() && runCatching { java.time.LocalDate.parse(birthday.trim()) }.isSuccess
        6 -> agreedToGuidelines
        else -> true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    colors = listOf(
                        androidx.compose.ui.graphics.Color(0xFFF5F9FF),
                        androidx.compose.ui.graphics.Color(0xFFFFFFFF),
                        androidx.compose.ui.graphics.Color(0xFFDCEBFF)
                    )
                )
            )
            .drawBehind {
                val waveOne = androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, size.height * 0.78f)
                    cubicTo(size.width * 0.22f, size.height * 0.70f, size.width * 0.48f, size.height * 0.88f, size.width, size.height * 0.75f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                val waveTwo = androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, size.height * 0.88f)
                    cubicTo(size.width * 0.28f, size.height * 0.78f, size.width * 0.62f, size.height * 0.98f, size.width, size.height * 0.86f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(waveOne, androidx.compose.ui.graphics.Color(0xFFEDF6FF))
                drawPath(waveTwo, androidx.compose.ui.graphics.Color(0xFFB9D9FF).copy(alpha = 0.88f))
            }
            // Keep the completed login layout unchanged. On signup, resize the available
            // form area for the IME so the scrollable fields and Next button stay reachable.
            .then(if (signup) Modifier.imePadding() else Modifier)
            .padding(
    horizontal = 0.dp,
    vertical = 0.dp
),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        // Keep the login header anchored to the top; keyboard visibility must not
        // recenter the whole screen and shift the header artwork.
        verticalArrangement = Arrangement.Top
    ) {
        Spacer(Modifier.height(8.dp))

        
        // FREELANCE HUB AUTH HEADER — matched to supplied reference
Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = androidx.compose.foundation.shape.RoundedCornerShape(
        bottomStart = 42.dp, bottomEnd = 42.dp
    ),
    color = androidx.compose.ui.graphics.Color(0xFF061B49),
    shadowElevation = 8.dp
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (!signup) 258.dp else 0.dp)
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    colors = listOf(
                        androidx.compose.ui.graphics.Color(0xFF03163F),
                        androidx.compose.ui.graphics.Color(0xFF05285F),
                        androidx.compose.ui.graphics.Color(0xFF063D85),
                        androidx.compose.ui.graphics.Color(0xFF064B9B)
                    )
                )
            )
            .drawBehind {
                // Dotted Earth globe on the upper-right, matching the supplied reference.
                // Keep the sphere behind the existing title and header artwork.
                val oceanDot = androidx.compose.ui.graphics.Color(0xFF42BFFF)
                val landDot = androidx.compose.ui.graphics.Color(0xFF69D4FF)
                val centerX = size.width - 70.dp.toPx()
                val centerY = 106.dp.toPx()
                val radius = 112.dp.toPx()
                val step = 4.4.dp.toPx()
                // Soft, rounded land silhouettes formed from the same dotted grid.
                val landRegions = listOf(
                    floatArrayOf(-0.48f, -0.22f, 0.22f, 0.24f), // North America
                    floatArrayOf(-0.18f, -0.55f, 0.12f, 0.13f), // Greenland
                    floatArrayOf(-0.24f, 0.34f, 0.105f, 0.30f), // South America
                    floatArrayOf(0.16f, -0.16f, 0.13f, 0.12f), // Europe
                    floatArrayOf(0.43f, -0.20f, 0.30f, 0.22f), // Asia
                    floatArrayOf(0.25f, 0.20f, 0.16f, 0.27f), // Africa
                    floatArrayOf(0.58f, 0.53f, 0.13f, 0.10f)  // Australia
                )
                for (row in -25..25) {
                    val normalizedY = row / 25f
                    val y = normalizedY * radius
                    val rowWidth = kotlin.math.sqrt((1f - normalizedY * normalizedY).coerceAtLeast(0f)) * radius
                    val count = (rowWidth / step).toInt()
                    for (column in -count..count) {
                        val x = column * step
                        val normalizedX = x / radius
                        val depthSquared = 1f - normalizedX * normalizedX - normalizedY * normalizedY
                        if (depthSquared >= 0f) {
                            val frontFactor = kotlin.math.sqrt(depthSquared)
                            val isLand = landRegions.any { region ->
                                val dx = (normalizedX - region[0]) / region[2]
                                val dy = (normalizedY - region[1]) / region[3]
                                dx * dx + dy * dy <= 1f
                            }
                            val edgeFade = (frontFactor * 0.78f + 0.12f).coerceAtMost(0.82f)
                            drawCircle(
                                color = (if (isLand) landDot else oceanDot).copy(
                                    alpha = if (isLand) edgeFade else edgeFade * 0.62f
                                ),
                                radius = (if (isLand) 0.92f else 0.68f).dp.toPx() +
                                    frontFactor * 0.34f.dp.toPx(),
                                center = androidx.compose.ui.geometry.Offset(centerX + x, centerY + y)
                            )
                        }
                    }
                }
                // Three layered blue curves form the lower edge of the header.
                val deepSweep = androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, size.height * 0.60f)
                    cubicTo(size.width * 0.24f, size.height * 0.91f, size.width * 0.63f, size.height * 0.66f, size.width, size.height * 0.76f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                val blueSweep = androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, size.height * 0.70f)
                    cubicTo(size.width * 0.26f, size.height * 0.98f, size.width * 0.66f, size.height * 0.75f, size.width, size.height * 0.84f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                val lightSweep = androidx.compose.ui.graphics.Path().apply {
                    moveTo(0f, size.height * 0.78f)
                    cubicTo(size.width * 0.30f, size.height * 1.00f, size.width * 0.68f, size.height * 0.84f, size.width, size.height * 0.91f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(deepSweep, androidx.compose.ui.graphics.Color(0xFF061F55).copy(alpha = 0.78f))
                drawPath(blueSweep, androidx.compose.ui.graphics.Color(0xFF0875D8).copy(alpha = 0.88f))
                drawPath(lightSweep, androidx.compose.ui.graphics.Color(0xFF168CEB).copy(alpha = 0.72f))
            }
            .padding(start = 20.dp, end = 20.dp, top = if (!signup) 34.dp else 18.dp, bottom = if (!signup) 52.dp else 24.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_launcher),
                        contentDescription = "Freelance Hub F logo",
                        modifier = Modifier.size(width = 76.dp, height = 76.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Text(
                                text = androidx.compose.ui.text.buildAnnotatedString {
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            color = androidx.compose.ui.graphics.Color.White
                                        )
                                    )
                                    append("Freelance ")
                                    pop()
                                    pushStyle(
                                        androidx.compose.ui.text.SpanStyle(
                                            color = androidx.compose.ui.graphics.Color(0xFF83E9FF)
                                        )
                                    )
                                    append("Hub")
                                    pop()
                                },
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                            )
                            Spacer(Modifier.width(10.dp))
                            GlobalGlobeMark(
                                modifier = Modifier.size(30.dp),
                                color = androidx.compose.ui.graphics.Color(0xFF8DDBFF)
                            )
                        }
                        Text(
                            "Your work. Your world. Your future.",
                            style = MaterialTheme.typography.bodySmall,
                            color = androidx.compose.ui.graphics.Color(0xFFDCEBFF)
                        )
                    }
                }
            }
            if (!signup) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    modifier = Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(30.dp),
                    color = androidx.compose.ui.graphics.Color(0xFF1455A5),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, androidx.compose.ui.graphics.Color(0xFF428DEB)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        GlobalGlobeMark(
                            modifier = Modifier.size(18.dp),
                            color = androidx.compose.ui.graphics.Color(0xFFBCEBFF)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "GLOBAL FREELANCE MARKETPLACE",
                            style = MaterialTheme.typography.labelMedium,
                            color = androidx.compose.ui.graphics.Color.White
                        )
                    }
                }
            }
        }
    }
}

        // The login card stays anchored in front of the page background.
        // Only the form content INSIDE the card scrolls when the keyboard opens.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
        ) {
        Spacer(Modifier.height(if (signup) 12.dp else 0.dp))


        // LOGIN OR SEPARATE SIGNUP PAGE
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                // Keep the medium login panel at a fixed height and position;
                // only its contents scroll, while the page background stays still.
                .then(if (!signup) Modifier.requiredHeight(500.dp) else Modifier.weight(1f))
                // Lift the whole fixed login panel while the IME is visible, then
                // animate it back to its anchored position when the keyboard closes.
                .offset(y = -panelLift)
                .padding(horizontal = 20.dp)
                .padding(top = if (signup) 10.dp else 0.dp, bottom = 12.dp),
            // Signup keeps the same content and spacing but removes the surrounding panel.
            shape = androidx.compose.foundation.shape.RoundedCornerShape(if (signup) 0.dp else 24.dp),
            color = if (signup) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color(0xFFFCFDFF),
            border = androidx.compose.foundation.BorderStroke(
                1.dp, if (signup) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color(0xFFD7E8FC)
            ),
            shadowElevation = if (signup) 0.dp else 10.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (signup || keyboardOpen) Modifier.verticalScroll(loginScrollState) else Modifier)
                    .padding(horizontal = if (signup) 18.dp else 16.dp, vertical = if (signup) 12.dp else 9.dp)
            ) {
                if (signup) {
                    TextButton(
                        onClick = {
                            authService.discardPendingSignupSession()
                            signup = false
                            signupStep = 0
                            name = ""
                            email = ""
                            pass = ""
                            confirmPass = ""
                            mobile = ""
                            mobileCountryCode = "+971"
                            mobileCountryName = "United Arab Emirates"
                            emailOtp = ""
                            mobileOtp = ""
                            country = ""
                            gender = ""
                            birthday = ""
                            signupSession = null
                            role = UserRole.FREELANCER
                            error = ""
                            busy = false
                        }
                    ) {
                        Text("← Back to Sign In", color = blue)
                    }

                    Spacer(Modifier.height(4.dp))

                    if (signupStep == 7) {
                        Text("CREATE ACCOUNT", color = androidx.compose.ui.graphics.Color(0xFF1768C9), style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = 1.4.sp)
                        Spacer(Modifier.height(3.dp))
                    }
                    Text(
                        text = when (signupStep) {
                            7 -> "Choose Account Type"
                            5 -> "Your Details"
                            0 -> "Account Details"
                            1 -> "Verify Your Email"
                            4 -> "Personal Details"
                            6 -> "Profile Photos"
                            else -> "Personal Information"
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        color = navy,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                    )
                    Text("Step ${when (signupStep) { 7 -> 1; 5 -> 2; 0 -> 3; 1 -> 4; 4 -> 5; else -> 6 }} of 6", color = androidx.compose.ui.graphics.Color(0xFF1768C9), style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)

                    Spacer(Modifier.height(6.dp))

                    Text(
                        text = when (signupStep) {
                            7 -> "Choose how you want to use Freelance Hub."
                            5 -> "Start with your full name and country."
                            0 -> "Add your email and create a secure password."
                            1 -> "Enter the 8-digit code sent to your email address."
                            4 -> "Add your mobile number and personal details."
                            6 -> "Add your profile and cover photos."
                            else -> "Continue creating your Freelance Hub account."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = dark
                    )

                    Spacer(Modifier.height(18.dp))

                    val activeSignupStage = when (signupStep) {
                        7 -> 0
                        5 -> 1
                        0 -> 2
                        1 -> 3
                        4 -> 4
                        else -> 5
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        listOf("Type", "Your Details", "Account", "Email OTP", "Personal", "Photos").forEachIndexed { index, label ->
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                            ) {
                                Surface(
                                    shape = androidx.compose.foundation.shape.CircleShape,
                                    color = if (index <= activeSignupStage) androidx.compose.ui.graphics.Color(0xFF0868E8) else androidx.compose.ui.graphics.Color(0xFFF2F6FC),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, if (index <= activeSignupStage) androidx.compose.ui.graphics.Color(0xFF0868E8) else androidx.compose.ui.graphics.Color(0xFF9BAFC9)),
                                    modifier = Modifier.size(25.dp)
                                ) {
                                    Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                        Text("${index + 1}", color = if (index <= activeSignupStage) white else navy, style = MaterialTheme.typography.labelSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(label, color = if (index == activeSignupStage) navy else androidx.compose.ui.graphics.Color(0xFF71839D), style = MaterialTheme.typography.labelSmall, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 11.sp, fontSize = 9.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(18.dp))


                    if (signup && signupStep == 7) {
                        listOf(
                            Triple(UserRole.FREELANCER, "Freelancer", "I want to offer my services and find freelance work."),
                            Triple(UserRole.CLIENT, "Client", "I want to hire freelancers and manage projects.")
                        ).forEach { (accountRole, title, description) ->
                            val selected = role == accountRole
                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable { role = accountRole },
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                                color = if (selected) androidx.compose.ui.graphics.Color(0xFFEAF3FF) else white,
                                border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp, if (selected) androidx.compose.ui.graphics.Color(0xFF1768C9) else androidx.compose.ui.graphics.Color(0xFFD5E4F5))
                            ) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = if (selected) androidx.compose.ui.graphics.Color(0xFFD5E8FF) else androidx.compose.ui.graphics.Color(0xFFF0F5FC), modifier = Modifier.size(48.dp)) {
                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Icon(if (accountRole == UserRole.FREELANCER) Icons.Filled.Person else Icons.Filled.Business, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF1768C9), modifier = Modifier.size(26.dp))
                                        }
                                    }
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(title, color = navy, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                        Spacer(Modifier.height(3.dp))
                                        Text(description, color = dark, style = MaterialTheme.typography.bodySmall)
                                    }
                                    RadioButton(selected = selected, onClick = { role = accountRole })
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    if (!signup || signupStep == 5) OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        enabled = !signup || signupStep == 5,
                        label = { Text("Full Name *") },
                        placeholder = { Text("Enter your name") },
                        leadingIcon = {
                            Icon(Icons.Filled.Person, contentDescription = null)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF4B91E8),
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFFD5E4F5),
                        focusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        focusedLabelColor = androidx.compose.ui.graphics.Color(0xFF1768C9),
                        cursorColor = androidx.compose.ui.graphics.Color(0xFF1768C9)
                    )
                )
                    if (signup && signupStep == 5 && name.isNotBlank() && !Validation.text(name, 2, 80)) {
                        Text("Full name must be at least 2 characters long.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    Spacer(Modifier.height(14.dp))

                } else {
                    Text(
                        text = "Welcome Back",
                        style = MaterialTheme.typography.headlineSmall,
                        color = navy
                    )

                    Spacer(Modifier.height(6.dp))

                    Text(
                        text = "Sign in to continue your journey.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = dark
                    )

                    Spacer(Modifier.height(8.dp))
                }

                if (!authConfigured) {
                    Text(
                        text = "Authentication is unavailable because the production backend is not configured.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )

                    Spacer(Modifier.height(12.dp))
                }

                if (!signup || signupStep == 0) {
                // EMAIL FIELD
                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        emailDuplicate = null
                        emailCheckError = ""
                    },
                    enabled = !signup || signupStep == 0,
                    label = { Text(if (signup) "Email Address" else "Email address") },
                    leadingIcon = {
                        Icon(Icons.Filled.Email, contentDescription = null)
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF4B91E8),
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFFD5E4F5),
                        focusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        focusedLabelColor = androidx.compose.ui.graphics.Color(0xFF1768C9),
                        cursorColor = androidx.compose.ui.graphics.Color(0xFF1768C9)
                    )
                )
                if (signup && signupStep == 0 && email.isNotBlank() && !Validation.email(email)) {
                    Text("Please enter a valid email address.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (signup && signupStep == 0 && emailDuplicate == true) {
                    Text("This email address is already in use. Please use a different email address to create a new account.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                } else if (signup && signupStep == 0 && emailCheckError.isNotBlank()) {
                    Text(emailCheckError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                Spacer(Modifier.height(14.dp))

                // PASSWORD FIELD — EYE AND COPY PRESERVED
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    enabled = !signup || signupStep == 0,
                    label = { Text("Password") },
                    leadingIcon = {
                        Icon(Icons.Filled.Lock, contentDescription = null)
                    },
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        Row(
                            verticalAlignment =
                                androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    passwordVisible = !passwordVisible
                                }
                            ) {
                                Icon(
                                    imageVector = if (passwordVisible) {
                                        Icons.Filled.Visibility
                                    } else {
                                        Icons.Filled.VisibilityOff
                                    },
                                    contentDescription = if (passwordVisible) {
                                        "Hide password"
                                    } else {
                                        "Show password"
                                    },
                                    tint = blue
                                )
                            }

                            TextButton(
                                enabled = pass.isNotEmpty(),
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(pass))
                                }
                            ) {
                                Text("Copy")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF4B91E8),
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFFD5E4F5),
                        focusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        focusedLabelColor = androidx.compose.ui.graphics.Color(0xFF1768C9),
                        cursorColor = androidx.compose.ui.graphics.Color(0xFF1768C9)
                    )
                )

                if (signup && signupStep == 0 && pass.isNotBlank() && !Validation.password(pass)) {
                    Text("Password must be at least 8 characters long and include at least 1 English letter and 1 number.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (signup && signupStep == 0) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirmPass,
                        onValueChange = { confirmPass = it },
                        enabled = true,
                        label = { Text("Confirm Password") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF4B91E8),
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFFD5E4F5),
                        focusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF7FAFF),
                        focusedLabelColor = androidx.compose.ui.graphics.Color(0xFF1768C9),
                        cursorColor = androidx.compose.ui.graphics.Color(0xFF1768C9)
                    )
                )
                    if (confirmPass.isNotBlank() && pass != confirmPass) {
                        Text("The passwords do not match.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }

                }
                if (signup && signupStep == 5) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { signupCountrySearch = ""; showProfileCountryPicker = true }, modifier = Modifier.fillMaxWidth().height(50.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(Icons.Filled.Public, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF1768C9)); Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) { Text("Country *", color = navy, style = MaterialTheme.typography.labelSmall); Text(if (country.isBlank()) "Select your country" else country, color = if (country.isBlank()) androidx.compose.ui.graphics.Color(0xFF71839D) else navy, style = MaterialTheme.typography.bodyMedium) }; Icon(Icons.Filled.ArrowDropDown, contentDescription = "Show all countries")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (showProfileCountryPicker) {
                    val profileCountries = CountryCallingCodes.all.filter {
                        it.first.contains(signupCountrySearch, ignoreCase = true) ||
                            it.second.contains(signupCountrySearch.trim())
                    }
                    AlertDialog(
                        onDismissRequest = { showProfileCountryPicker = false; signupCountrySearch = "" },
                        title = { Text("Choose your country") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = signupCountrySearch,
                                    onValueChange = { signupCountrySearch = it },
                                    label = { Text("Search country") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                                    items(profileCountries) { item ->
                                        TextButton(
                                            onClick = {
                                                country = item.first
                                                showProfileCountryPicker = false
                                                signupCountrySearch = ""
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) { Text(item.first, modifier = Modifier.fillMaxWidth()) }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showProfileCountryPicker = false; signupCountrySearch = "" }) { Text("Close") }
                        }
                    )
                }

                if (signup && signupStep == 4) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { signupCountrySearch = ""; showSignupCountryPicker = true },
                            modifier = Modifier.weight(1.15f).height(56.dp),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Country code", style = MaterialTheme.typography.labelSmall, color = navy)
                                    Text(mobileCountryCode, style = MaterialTheme.typography.titleMedium, color = blue, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                }
                                Icon(Icons.Filled.Search, contentDescription = "Search country")
                            }
                        }
                        OutlinedTextField(
                            value = mobile,
                            onValueChange = {
                                mobile = it.filter(Char::isDigit).take(14)
                                mobileDuplicate = null
                                mobileCheckError = ""
                            },
                            label = { Text("Mobile Number *") },
                            placeholder = { Text("Enter mobile number") },
                            singleLine = true,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone
                            ),
                            modifier = Modifier.weight(1.35f),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                        )
                    }
                    if (mobile.isNotBlank() &&
                        !(mobileCountryCode + mobile).matches(Regex("""^\+[1-9][0-9]{7,14}$"""))) {
                        Text("Enter a valid mobile number for the selected country.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (signupStep == 4 && mobileDuplicate == true) {
                        Text("This mobile number is already in use. Please use a different number to create a new account.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    } else if (signupStep == 4 && mobileCheckError.isNotBlank()) {
                        Text(mobileCheckError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (showSignupCountryPicker) {
                    val filteredSignupCountries = CountryCallingCodes.all.filter {
                        it.first.contains(signupCountrySearch, ignoreCase = true) ||
                            it.second.contains(signupCountrySearch.trim())
                    }
                    AlertDialog(
                        onDismissRequest = { showSignupCountryPicker = false; signupCountrySearch = "" },
                        title = { Text("Choose country code") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = signupCountrySearch,
                                    onValueChange = { signupCountrySearch = it },
                                    label = { Text("Search country or code") },
                                    placeholder = { Text("United Arab Emirates or +971") },
                                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                                    items(filteredSignupCountries) { item ->
                                        TextButton(
                                            onClick = {
                                                mobileCountryName = item.first
                                                mobileCountryCode = item.second
                                                mobileDuplicate = null
                                                mobileCheckError = ""
                                                showSignupCountryPicker = false
                                                signupCountrySearch = ""
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(item.first)
                                                Text(item.second, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                if (filteredSignupCountries.isEmpty()) Text("No matching country found.")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showSignupCountryPicker = false; signupCountrySearch = "" }) {
                                Text("Close")
                            }
                        }
                    )
                }
                if (signup && signupStep == 0) {
                    TextButton(
                        enabled = !busy && email.contains("@"),
                        onClick = {
                            busy = true
                            error = ""
                            authService.resendSignupEmailOtp(email) { result ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    busy = false
                                    result.onSuccess {
                                        signupStep = 1
                                        error = "A new verification code has been requested. Check your inbox and spam folder."
                                    }.onFailure { error = it.message ?: "Could not resend email code." }
                                }
                            }
                        },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                    ) { Text("Already started signup? Resend Code") }
                }
                if (signup && signupStep == 1) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(value = emailOtp, onValueChange = { emailOtp = it.filter(Char::isDigit).take(8) },
                        label = { Text("8-digit email verification code") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            error = ""
                            authService.resendSignupEmailOtp(email) { result ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    busy = false
                                    result.onSuccess { error = "A new verification code has been requested. Check your inbox and spam folder." }
                                        .onFailure { error = it.message ?: "Could not resend email code." }
                                }
                            }
                        },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                    ) { Text("Resend Code") }
                }
                if (signup && signupStep == 2 && !signupOtpSettingsLoaded) {
                    TextButton(
                        enabled = !busy,
                        onClick = { loadSignupOtpSettings() },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                    ) { Text("Retry verification settings") }
                }
                if (signup && signupStep == 2 && signupOtpSettingsLoaded &&
                    signupSmsOtpEnabled && signupWhatsAppOtpEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Text("Choose where to receive your verification code.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.weight(1f).clickable { mobileOtpChannel = "whatsapp" },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = mobileOtpChannel == "whatsapp",
                                onClick = { mobileOtpChannel = "whatsapp" }
                            )
                            Text("WhatsApp")
                        }
                        Row(
                            modifier = Modifier.weight(1f).clickable { mobileOtpChannel = "sms" },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = mobileOtpChannel == "sms",
                                onClick = { mobileOtpChannel = "sms" }
                            )
                            Text("SMS")
                        }
                    }
                }
                if (signup && signupStep == 3) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = mobileOtp,
                        onValueChange = { mobileOtp = it.filter(Char::isDigit).take(8) },
                        label = { Text(if (mobileOtpChannel == "whatsapp") "8-digit WhatsApp verification code" else "8-digit SMS verification code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        enabled = !busy && mobileDuplicate == false && mobileCheckError.isBlank(),
                        onClick = {
                            busy = true
                            error = ""
                            authService.sendSignupMobileOtp(mobileCountryCode + mobile, mobileOtpChannel) { result ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    busy = false
                                    result.onSuccess {
                                        error = if (mobileOtpChannel == "whatsapp") {
                                            "A new WhatsApp verification code has been requested."
                                        } else {
                                            "A new SMS verification code has been requested."
                                        }
                                    }.onFailure { error = it.message ?: "Could not resend verification code." }
                                }
                            }
                        },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                    ) { Text(if (mobileOtpChannel == "whatsapp") "Resend WhatsApp Code" else "Resend SMS Code") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            signupStep = 2
                            mobileOtp = ""
                            error = ""
                        },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.End)
                    ) { Text("Change mobile number") }
                }
                if (signup && signupStep == 4) {
                    Spacer(Modifier.height(12.dp))
                    if (!signupMobileVerified) {
                        Text(
                            "Mobile verification is currently turned off. Your number will be saved as unverified.",
                            color = MaterialTheme.colorScheme.secondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedButton(
                        onClick = { showGenderPicker = true },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(Icons.Filled.Person, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF1768C9))
                            Spacer(Modifier.width(12.dp))
                            Text(if (gender.isBlank()) "Gender" else gender, modifier = Modifier.weight(1f), color = navy)
                            Icon(Icons.Filled.ArrowDropDown, contentDescription = "Show gender options")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val currentYear = java.time.LocalDate.now().year
                    val selectedYear = birthdayYearChoice
                    val selectedMonth = birthdayMonthChoice
                    val selectedDay = birthdayDayChoice
                    var showDayMenu by remember { mutableStateOf(false) }
                    var showMonthMenu by remember { mutableStateOf(false) }
                    var showYearMenu by remember { mutableStateOf(false) }
                    val maxBirthdayDay = if (selectedYear > 0 && selectedMonth in 1..12) {
                        java.time.YearMonth.of(selectedYear, selectedMonth).lengthOfMonth()
                    } else 31
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { showDayMenu = true }, modifier = Modifier.fillMaxWidth().height(50.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(if (selectedDay == 0) "তারিখ" else selectedDay.toString(), color = navy)
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose day")
                            }
                            DropdownMenu(expanded = showDayMenu, onDismissRequest = { showDayMenu = false }) {
                                (1..maxBirthdayDay).forEach { day ->
                                    DropdownMenuItem(text = { Text(day.toString()) }, onClick = {
                                        birthdayDayChoice = day
                                        birthday = if (selectedYear > 0 && selectedMonth in 1..12) java.time.LocalDate.of(selectedYear, selectedMonth, minOf(day, java.time.YearMonth.of(selectedYear, selectedMonth).lengthOfMonth())).toString() else ""
                                        showDayMenu = false
                                    })
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick = { showMonthMenu = true }, modifier = Modifier.fillMaxWidth().height(50.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(if (selectedMonth == 0) "মাস" else selectedMonth.toString(), color = navy)
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose month")
                            }
                            DropdownMenu(expanded = showMonthMenu, onDismissRequest = { showMonthMenu = false }) {
                                (1..12).forEach { month ->
                                    DropdownMenuItem(text = { Text(month.toString()) }, onClick = {
                                        birthdayMonthChoice = month
                                        birthday = if (selectedYear > 0 && selectedDay > 0) runCatching { java.time.LocalDate.of(selectedYear, month, minOf(selectedDay, java.time.YearMonth.of(selectedYear, month).lengthOfMonth())).toString() }.getOrDefault("") else ""
                                        showMonthMenu = false
                                    })
                                }
                            }
                        }
                        Box(Modifier.weight(1.25f)) {
                            OutlinedButton(onClick = { showYearMenu = true }, modifier = Modifier.fillMaxWidth().height(50.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(if (selectedYear == 0) "সাল" else selectedYear.toString(), color = navy)
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose year")
                            }
                            DropdownMenu(expanded = showYearMenu, onDismissRequest = { showYearMenu = false }) {
                                (currentYear downTo 1900).forEach { year ->
                                    DropdownMenuItem(text = { Text(year.toString()) }, onClick = {
                                        birthdayYearChoice = year
                                        birthday = if (selectedMonth in 1..12 && selectedDay > 0) runCatching { java.time.LocalDate.of(year, selectedMonth, minOf(selectedDay, java.time.YearMonth.of(year, selectedMonth).lengthOfMonth())).toString() }.getOrDefault("") else ""
                                        showYearMenu = false
                                    })
                                }
                            }
                        }
                    }

                    if (showProfileCountryPicker) {
                        val profileCountries = CountryCallingCodes.all.filter {
                            it.first.contains(signupCountrySearch, ignoreCase = true) ||
                                it.second.contains(signupCountrySearch.trim())
                        }
                        AlertDialog(
                            onDismissRequest = { showProfileCountryPicker = false; signupCountrySearch = "" },
                            title = { Text("Choose your country") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = signupCountrySearch,
                                        onValueChange = { signupCountrySearch = it },
                                        label = { Text("Search country") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                                        items(profileCountries) { item ->
                                            TextButton(
                                                onClick = {
                                                    country = item.first
                                                    showProfileCountryPicker = false
                                                    signupCountrySearch = ""
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text(item.first, modifier = Modifier.fillMaxWidth()) }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showProfileCountryPicker = false }) { Text("Close") }
                            }
                        )
                    }
                    if (showGenderPicker) {
                        AlertDialog(
                            onDismissRequest = { showGenderPicker = false },
                            title = { Text("Choose gender") },
                            text = {
                                Column {
                                    listOf("Male", "Female", "Other", "Prefer not to say").forEach { option ->
                                        TextButton(
                                            onClick = { gender = option; showGenderPicker = false },
                                            modifier = Modifier.fillMaxWidth()
                                        ) { Text(option, modifier = Modifier.fillMaxWidth()) }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showGenderPicker = false }) { Text("Close") }
                            }
                        )
                    }

                }

                if (signup && signupStep == 6) {
                    Spacer(Modifier.height(12.dp))
                    Text("Profile Photo", color = navy, style = MaterialTheme.typography.labelLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { profilePhotoPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth().height(58.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(Icons.Filled.CameraAlt, contentDescription = "Select profile photo", tint = androidx.compose.ui.graphics.Color(0xFF1768C9), modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(if (profilePhotoBitmap == null) "Choose Profile Photo" else "Change Profile Photo")
                        }
                    }
                    profilePhotoBitmap?.let { selected ->
                        androidx.compose.foundation.Image(bitmap = selected.asImageBitmap(), contentDescription = "Selected profile photo", modifier = Modifier.size(92.dp).clip(androidx.compose.foundation.shape.CircleShape))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Cover Photo", color = navy, style = MaterialTheme.typography.labelLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { coverPhotoPicker.launch("image/*") }, modifier = Modifier.fillMaxWidth().height(58.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(Icons.Filled.CameraAlt, contentDescription = "Select cover photo", tint = androidx.compose.ui.graphics.Color(0xFF1768C9), modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(if (coverPhotoBitmap == null) "Choose Cover Photo" else "Change Cover Photo")
                        }
                    }
                    coverPhotoBitmap?.let { selected ->
                        androidx.compose.foundation.Image(bitmap = selected.asImageBitmap(), contentDescription = "Selected cover photo", modifier = Modifier.fillMaxWidth().height(110.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Rules & Guidelines", color = navy, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Text("Use real account details. Do not scam, harass others, copy work without permission, or share misleading content. Treat every member respectfully and follow platform rules.", color = dark, style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = agreedToGuidelines, onCheckedChange = { agreedToGuidelines = it })
                        Text("I agree to the Rules & Guidelines", color = navy, style = MaterialTheme.typography.bodySmall)
                    }
                }

                Spacer(Modifier.height(6.dp))

                if (!signup) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            modifier = Modifier.weight(1f).clickable { rememberMe = !rememberMe }
                        ) {
                            Checkbox(
                                checked = rememberMe,
                                onCheckedChange = { rememberMe = it },
                                modifier = Modifier.size(34.dp),
                                colors = CheckboxDefaults.colors(
                                    checkedColor = androidx.compose.ui.graphics.Color(0xFF0868E8)
                                )
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Remember me", style = MaterialTheme.typography.labelMedium, color = navy)
                        }
                        TextButton(
                            enabled = !resetBusy,
                            onClick = {
                                error = ""
                                resetMessage = ""
                                screenContext.startActivity(
                                    Intent(screenContext, ForgotPasswordActivity::class.java)
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                        ) {
                            Text("Forgot password?", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                if (showRecoveryOptions) {
                    AlertDialog(
                        onDismissRequest = { showRecoveryOptions = false },
                        title = { Text("Recover your account") },
                        text = {
                            Text("Choose the contact method linked to your Freelance Hub account.")
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showRecoveryOptions = false
                                    showEmailRecovery = true
                                }
                            ) { Text("Email") }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    showRecoveryOptions = false
                                    showMobileRecoveryInfo = true
                                }
                            ) { Text("Mobile number") }
                        }
                    )
                }

                if (showEmailRecovery) {
                    AlertDialog(
                        onDismissRequest = { if (!resetBusy) showEmailRecovery = false },
                        title = { Text("Reset using email") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Enter the email address registered to your account. We will send a secure recovery link.")
                                OutlinedTextField(
                                    value = recoveryEmail,
                                    onValueChange = { recoveryEmail = it },
                                    label = { Text("Account email") },
                                    singleLine = true,
                                    enabled = !resetBusy,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !resetBusy,
                                onClick = {
                                    resetBusy = true
                                    error = ""
                                    resetMessage = ""
                                    resetAuthService.requestPasswordReset(recoveryEmail) { result ->
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            resetBusy = false
                                            showEmailRecovery = false
                                            result.onSuccess {
                                                resetMessage = "If an account exists for this email, a recovery message has been requested. Check your inbox and spam folder."
                                            }.onFailure { failure ->
                                                error = failure.message ?: "Could not request password recovery. Please try again."
                                            }
                                        }
                                    }
                                }
                            ) {
                                if (resetBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text("Send recovery email")
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !resetBusy,
                                onClick = { showEmailRecovery = false }
                            ) { Text("Cancel") }
                        }
                    )
                }

                if (showMobileRecoveryInfo) {
                    AlertDialog(
                        onDismissRequest = { showMobileRecoveryInfo = false },
                        title = { Text("Mobile recovery is not configured") },
                        text = {
                            Text(
                                "This Supabase project has Phone Authentication disabled and no SMS provider configured. Real mobile OTP delivery cannot work yet. Supabase also requires an SMS provider to enable hosted phone OTP, even when using test numbers. To keep the project free, use Email recovery for now; we will not pretend that a test code was sent to your phone."
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showMobileRecoveryInfo = false
                                    recoveryEmail = email
                                    showEmailRecovery = true
                                }
                            ) { Text("Use email instead") }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { showMobileRecoveryInfo = false }
                            ) { Text("Close") }
                        }
                    )
                }

                if (resetMessage.isNotBlank()) {
                    Text(
                        text = resetMessage,
                        color = teal,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(8.dp))

                if (error.isNotBlank()) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )

                    Spacer(Modifier.height(10.dp))
                }

                // PRIMARY ACTION
                Button(
                    onClick = {
                        if (valid && !busy) {
                            if (signup && signupStep == 7) { signupStep = 5; error = "" }
                            else if (signup && signupStep == 5) { signupStep = 0; error = "" }
                            else if (signup && signupStep == 4) { signupStep = 6; error = "" }
                            else {
                            busy = true
                            error = ""
                            if (!signup) {
                                onLogin(email.trim(), name.trim(), pass, role, false) { message ->
                                    busy = false
                                    error = message
                                }
                            } else {
                                val main = android.os.Handler(android.os.Looper.getMainLooper())
                                when (signupStep) {
                                    0 -> authService.createSignupAccount(name, email, pass, role) { result ->
                                        main.post {
                                            busy = false
                                            result.onSuccess { outcome ->
                                                if (outcome.startsWith("VERIFIED:")) {
                                                    signupSession = authService.pendingSignupSessionSnapshot()
                                                    loadSignupOtpSettings()
                                                } else {
                                                    signupStep = 1
                                                }
                                            }.onFailure {
                                                    val message = it.message ?: "Could not create account."
                                                    error = if (message.contains("EMAIL_DELIVERY_FAILED", true) || message.contains("535", true) || message.contains("username and password not accepted", true)) {
                                                        "Unable to send the email: Gmail rejected the Supabase SMTP login credentials. OTP delivery will not work until the SMTP settings are corrected."
                                                    } else if (message.contains("already registered", true) ||
                                                        message.contains("already exists", true) ||
                                                        message.contains("email_exists", true)) {
                                                        "Signup may already have been started with this email address. If you did not receive the code, use the Resend Code option below."
                                                    } else message
                                                }
                                        }
                                    }
                                    1 -> authService.verifySignupEmail(email, emailOtp) { result ->
                                        main.post {
                                            busy = false
                                            result.onSuccess { session ->
                                                signupSession = session
                                                loadSignupOtpSettings()
                                            }.onFailure { error = it.message ?: "Email verification failed." }
                                        }
                                    }
                                    2 -> {
                                        if (!signupOtpSettingsLoaded ||
                                            (!signupSmsOtpEnabled && !signupWhatsAppOtpEnabled)) {
                                            busy = false
                                            error = "Mobile verification settings are not ready. Please retry."
                                        } else {
                                            authService.sendSignupMobileOtp(mobileCountryCode + mobile, mobileOtpChannel) { result ->
                                                main.post {
                                                    busy = false
                                                    result.onSuccess { signupStep = 3 }
                                                        .onFailure { error = it.message ?: "Could not send verification code." }
                                                }
                                            }
                                        }
                                    }
                                    3 -> authService.verifySignupMobileOtp(mobileCountryCode + mobile, mobileOtp, mobileOtpChannel) { result ->
                                        main.post {
                                            busy = false
                                            result.onSuccess {
                                                signupMobileVerified = true
                                                signupStep = 4
                                            }.onFailure { error = it.message ?: "Mobile verification failed." }
                                        }
                                    }
                                    4 -> {
                                        busy = false
                                        signupStep = 6
                                    }
                                    6 -> authService.saveSignupProfile(name, mobileCountryCode + mobile, country, gender, birthday) { result ->
                                        main.post {
                                            busy = false
                                            result.onSuccess {
                                                val session = signupSession
                                                if (session != null) onSignupComplete(session)
                                                else error = "Profile saved, but the login session is missing. Please sign in."
                                            }.onFailure { error = it.message ?: "Could not save profile." }
                                        }
                                    }
                                }
                            }
                            }
                        }
                    },
                    enabled = valid && !busy && (!signup || when (signupStep) {
                        7 -> true
                        5 -> Validation.text(name, 2, 80) && country.isNotBlank()
                        0 -> emailDuplicate == false && emailCheckError.isBlank() && Validation.email(email) && Validation.password(pass) && pass == confirmPass
                        1 -> emailOtp.length == 8
                        2 -> signupOtpSettingsLoaded &&
                            (signupSmsOtpEnabled || signupWhatsAppOtpEnabled) &&
                            mobileCountryCode.isNotBlank() && mobile.isNotBlank() &&
                            mobileDuplicate == false && mobileCheckError.isBlank()
                        3 -> mobileOtp.length == 8
                        4 -> (mobileCountryCode + mobile).matches(Regex("""^\+[1-9][0-9]{7,14}$""")) && mobileDuplicate == false && mobileCheckError.isBlank() && gender.isNotBlank() &&
                            runCatching { java.time.LocalDate.parse(birthday.trim()) }.isSuccess
                        6 -> agreedToGuidelines
                        else -> false
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFF0868E8),
                        disabledContainerColor = androidx.compose.ui.graphics.Color(0xFF9BBCE8)
                    )
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = white,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (!signup) "Sign In" else when (signupStep) {
                                    7, 5, 0, 4 -> "Next"
                                    1 -> "Verify Email"
                                    2 -> "Send Verification Code"
                                    3 -> "Verify Mobile"
                                    else -> "Complete Sign Up"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                if (!signup) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        HorizontalDivider(Modifier.weight(1f), color = androidx.compose.ui.graphics.Color(0xFFE0E9F5))
                        Text("  OR  ", color = androidx.compose.ui.graphics.Color(0xFF7587A2), style = MaterialTheme.typography.labelSmall)
                        HorizontalDivider(Modifier.weight(1f), color = androidx.compose.ui.graphics.Color(0xFFE0E9F5))
                    }
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !openingSignup) {
                            openingSignup = true
                            scope.launch {
                                delay(350)
                                signup = true
                                signupStep = 7
                                emailOtp = ""
                                mobileOtp = ""
                                mobile = ""
                                mobileCountryCode = "+971"
                                mobileCountryName = "United Arab Emirates"
                                country = ""
                                gender = ""
                                birthday = ""
                                signupSession = null
                                error = ""
                                busy = false
                                openingSignup = false
                            }
                        },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                        color = androidx.compose.ui.graphics.Color(0xFFEAF3FF),
                        border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFFD7E8FC))
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                color = androidx.compose.ui.graphics.Color(0xFFD4E8FF),
                                modifier = Modifier.size(42.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            ) {
                                Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    Icon(Icons.Filled.Person, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF1768C9))
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Create a new account", color = androidx.compose.ui.graphics.Color(0xFF1455A5), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                Text("Join our global community", color = androidx.compose.ui.graphics.Color(0xFF637B9B), style = MaterialTheme.typography.bodySmall)
                            }
                            if (openingSignup) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Filled.ArrowForward, contentDescription = "Create account", tint = androidx.compose.ui.graphics.Color(0xFF1768C9))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text("Already have an account?", color = dark, style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            enabled = !openingSignup,
                            onClick = {
                                authService.discardPendingSignupSession()
                                signup = false
                                signupStep = 0
                                name = ""
                                email = ""
                                pass = ""
                                confirmPass = ""
                                mobile = ""
                                mobileCountryCode = "+971"
                                mobileCountryName = "United Arab Emirates"
                                emailOtp = ""
                                mobileOtp = ""
                                country = ""
                                gender = ""
                                birthday = ""
                                signupSession = null
                                role = UserRole.FREELANCER
                                error = ""
                                busy = false
                            }
                        ) { Text("Sign in", color = androidx.compose.ui.graphics.Color(0xFF0868E8)) }
                    }
                }

                HorizontalDivider(
                    color = androidx.compose.ui.graphics.Color(0xFFE4EAF3)
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment =
                        androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = blue,
                        modifier = Modifier.size(15.dp)
                    )

                    Spacer(Modifier.width(6.dp))

                    Text(
                        text = if (signup) "Your information is safe and secure." else "Your account is authenticated through configured production backend.",
                        style = MaterialTheme.typography.bodySmall,
                        color = dark
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = if (signup) "Your information is safe and secure." else "PROFESSIONAL OPPORTUNITIES. A GLOBAL COMMUNITY.",
            style = MaterialTheme.typography.labelSmall,
            color = androidx.compose.ui.graphics.Color(0xFF6D7D94)
        )

        Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun MainShell(repo:AppRepository, auth: com.freelancehub.app.auth.AuthService, logout:()->Unit){
    val context = LocalContext.current
    val connectivityManager = remember {
        context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    var hasValidatedInternet by remember {
        mutableStateOf(
            connectivityManager.activeNetwork?.let { network ->
                connectivityManager.getNetworkCapabilities(network)?.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED
                ) == true
            } ?: false
        )
    }
    DisposableEffect(connectivityManager) {
        fun updateConnectionState() {
            val network = connectivityManager.activeNetwork
            val capabilities = network?.let { connectivityManager.getNetworkCapabilities(it) }
            hasValidatedInternet = capabilities?.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET
            ) == true && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateConnectionState()
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                updateConnectionState()
            }
            override fun onLost(network: Network) {
                updateConnectionState()
            }
        }
        connectivityManager.registerDefaultNetworkCallback(callback)
        updateConnectionState()
        onDispose {
            connectivityManager.unregisterNetworkCallback(callback)
        }
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val keyboardVisible = WindowInsets.isImeVisible || WindowInsets.ime.getBottom(density) > 0
    val backend = remember { RuntimeBackendConfig.current() }

    val remoteMarketplace = remember {
        RemoteMarketplaceRepository(
            SecureApiClient(backend),
            auth::accessTokenForApiBlocking
        )
    }

    val remoteAccount = remember {
        RemoteAccountRepository(
            SecureApiClient(backend),
            auth::accessTokenForApiBlocking
        )
    }
    var tab by remember{mutableStateOf(0)}
    var notificationRefreshKey by remember { mutableIntStateOf(0) }
    var editing by remember{mutableStateOf(false)}
    var showSettings by remember{mutableStateOf(false)}
    var role by remember{mutableStateOf(repo.profile().role)}
    var showPostJob by remember{mutableStateOf(false)}
    var showWorkChecker by remember{mutableStateOf(false)}
    var showProjectAnalysis by remember{mutableStateOf(false)}
    var showMatching by remember{mutableStateOf(false)}
    var showFreelancerAnalysis by remember{mutableStateOf(false)}
    var activityVersion by remember{mutableStateOf(0)}
    var showExitDialog by remember { mutableStateOf(false) }
    var conversationOpen by remember { mutableStateOf(false) }
    var publicProfileTarget by remember { mutableStateOf<Triple<String, UserRole, String>?>(null) }
    var profileConversationId by remember { mutableStateOf<String?>(null) }
    var profileReturnConversationId by remember { mutableStateOf<String?>(null) }
    var initialConversationId by remember { mutableStateOf<String?>(null) }

    // Seed the profile screen from private local cache before any network work.
    remember(repo) {
        repo.cachedRemoteProfile()?.let { cached ->
            RemoteProfileScreenCache.value = RemoteProfileScreenSnapshot(
                cached, emptyList(), null, null, null
            )
        }
    }

    // Warm the current account in the background. Publish basic profile data first;
    // reviews, statistics and media must never block the profile's first paint.
    LaunchedEffect(remoteAccount, remoteMarketplace, role) {
        withContext(Dispatchers.IO) {
            val loaded = runCatching { remoteAccount.currentUser() }.getOrNull()
                ?: return@withContext
            withContext(Dispatchers.Main) {
                // The authenticated Supabase account metadata is authoritative for the
                // workspace. Do not let a stale local role mix client/freelancer screens.
                role = loaded.role
                repo.initializeAccountRole(loaded.role)
                repo.cacheRemoteProfile(loaded)
            }

            val cachedPhotoBytes = repo.cachedProfileImage("profile")
            val cachedCoverBytes = repo.cachedProfileImage("cover")
            val cachedPhoto = cachedPhotoBytes?.let { bytes ->
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            }
            val cachedCover = cachedCoverBytes?.let { bytes ->
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            }
            RemoteProfileScreenCache.value = RemoteProfileScreenSnapshot(
                loaded, emptyList(), null, cachedPhoto, cachedCover
            )

            coroutineScope {
                val reviewsTask = async {
                    if (role == UserRole.FREELANCER) runCatching {
                        remoteMarketplace.listFreelancerReviews(loaded.id, 20)
                    }.getOrDefault(emptyList()) else emptyList()
                }
                val statsTask = async {
                    if (role == UserRole.FREELANCER) runCatching {
                        remoteAccount.getPublicFreelancerProfile(loaded.id)
                    }.getOrNull() else null
                }
                val photoTask = async {
                    if (cachedPhoto != null) cachedPhoto else loaded.photoPath?.takeIf { it.isNotBlank() }?.let { path ->
                        runCatching {
                            remoteAccount.downloadProfilePhoto(path).also { bytes ->
                                repo.cacheProfileImage("profile", bytes)
                            }.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                        }.getOrNull()
                    }
                }
                val coverTask = async {
                    if (cachedCover != null) cachedCover else loaded.coverPhotoUrl?.let { url ->
                        runCatching {
                            java.net.URL(url).openConnection().apply {
                                connectTimeout = 5000
                                readTimeout = 5000
                            }.getInputStream().use { it.readBytes() }.also { bytes ->
                                repo.cacheProfileImage("cover", bytes)
                            }.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                        }.getOrNull()
                    }
                }
                RemoteProfileScreenCache.value = RemoteProfileScreenSnapshot(
                    loaded, reviewsTask.await(), statsTask.await(), photoTask.await(), coverTask.await()
                )
            }
        }
    }

BackHandler {
    when {
        publicProfileTarget != null -> {
            publicProfileTarget = null
            initialConversationId = profileReturnConversationId
            profileReturnConversationId = null
        }
        showExitDialog -> showExitDialog = false
        showPostJob -> showPostJob = false
        showWorkChecker -> showWorkChecker = false
        showProjectAnalysis -> showProjectAnalysis = false
        showMatching -> showMatching = false
        showFreelancerAnalysis -> showFreelancerAnalysis = false
        showSettings -> showSettings = false
        editing -> editing = false
        tab != 0 -> tab = 0
        else -> showExitDialog = true
    }
}

if (showExitDialog) {
    AlertDialog(
        onDismissRequest = { showExitDialog = false },
        title = { Text("Exit Freelance Hub?") },
        text = {
            Text("Do you want to exit the app?")
        },
        confirmButton = {
            TextButton(
                onClick = {
                    showExitDialog = false
                    (context as? android.app.Activity)?.finish()
                }
            ) {
                Text("Exit")
            }
        },
        dismissButton = {
            TextButton(
                onClick = { showExitDialog = false }
            ) {
                Text("Stay")
            }
        }
    )
}

Scaffold(bottomBar={
    if (!keyboardVisible && publicProfileTarget == null && !(tab == 3 && conversationOpen)) NavigationBar(
    containerColor = androidx.compose.ui.graphics.Color.White,
    contentColor = androidx.compose.ui.graphics.Color(0xFF243B64),
    tonalElevation = 8.dp
) {
    listOf(
        "Home",
        "Jobs",
        "Notifications",
        "Messages",
        "Profile"
    ).forEachIndexed { i, n ->
        NavigationBarItem(
            selected = tab == i,
            onClick = { tab = i; if (i == 2) notificationRefreshKey++ },
            icon = {
                Icon(
                    imageVector = listOf(
                        Icons.Filled.Home,
                        Icons.Filled.Work,
                        Icons.Filled.Notifications,
                        Icons.Filled.Mail,
                        Icons.Filled.Person
                    )[i],
                    contentDescription = n,
                    modifier = Modifier.size(26.dp)
                )
            },
            label = { Text(n) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor =
                    androidx.compose.ui.graphics.Color(0xFF3157D5),
                selectedTextColor =
                    androidx.compose.ui.graphics.Color(0xFF243B64),
                indicatorColor =
                    androidx.compose.ui.graphics.Color(0xFFE8EDFF),
                unselectedIconColor =
                    androidx.compose.ui.graphics.Color(0xFF738096),
                unselectedTextColor =
                    androidx.compose.ui.graphics.Color(0xFF738096)
            )
        )
    }
}

}) { p ->
        
        val pageBackground = when {
            publicProfileTarget != null -> androidx.compose.ui.graphics.Color(0xFFF3F6FC)
            showPostJob -> androidx.compose.ui.graphics.Color(0xFFF0F6FF)
            showWorkChecker -> androidx.compose.ui.graphics.Color(0xFFEAF8F2)
            showProjectAnalysis -> androidx.compose.ui.graphics.Color(0xFFF2EEFF)
            showMatching -> androidx.compose.ui.graphics.Color(0xFFEAF3FF)
            showFreelancerAnalysis -> androidx.compose.ui.graphics.Color(0xFFEAF8F5)
            editing -> androidx.compose.ui.graphics.Color.White
            tab == 0 -> androidx.compose.ui.graphics.Color(0xFFF0F5FF)
            tab == 1 -> androidx.compose.ui.graphics.Color(0xFFECF8F2)
            tab == 2 -> androidx.compose.ui.graphics.Color(0xFFE7F0FF)
            tab == 3 -> androidx.compose.ui.graphics.Color(0xFFFFF5EC)
            else -> androidx.compose.ui.graphics.Color.White
        }
        Box(
            Modifier
                .fillMaxSize()
                .padding(p)
                .background(pageBackground)
        ) { when {

            publicProfileTarget != null -> {
                val target = publicProfileTarget!!
                if (target.second == UserRole.CLIENT) {
                    RemotePublicClientProfileScreen(
                        clientId = target.first,
                        account = remoteAccount,
                        marketplace = remoteMarketplace,
                        conversationId = profileConversationId,
                        back = {
                            publicProfileTarget = null
                            initialConversationId = profileReturnConversationId
                            profileReturnConversationId = null
                        },
                        openMessages = { conversationId ->
                            publicProfileTarget = null
                            initialConversationId = conversationId
                            profileReturnConversationId = null
                            tab = 3
                        }
                    )
                } else {
                    RemotePublicFreelancerProfileScreen(
                        freelancerId = target.first,
                        account = remoteAccount,
                        back = {
                            publicProfileTarget = null
                            initialConversationId = profileReturnConversationId
                            profileReturnConversationId = null
                        }
                    )
                }
            }
            showPostJob->RemotePostJobScreen(role,remoteMarketplace,{showPostJob=false}){activityVersion++;showPostJob=false}
            showWorkChecker->WorkCheckerScreen({showWorkChecker=false})
            showProjectAnalysis->ProjectAnalysisScreen({showProjectAnalysis=false})
            showMatching->RemoteJobMatchingScreen(remoteMarketplace,remoteAccount,{showMatching=false})
            showFreelancerAnalysis->RemoteFreelancerAnalysisScreen(remoteAccount,role,{showFreelancerAnalysis=false},{showFreelancerAnalysis=false;editing=true})
            showSettings->RemoteSettingsScreen(remoteAccount,auth,{showSettings=false})
            editing->RemoteProfileScreen(remoteMarketplace,remoteAccount,role,auth,{editing=false},{logout()},cacheRepo=repo)
            tab==0->RemoteHomeScreen(remoteMarketplace,remoteAccount,role,{showWorkChecker=true},{showProjectAnalysis=true},{showMatching=true},{showFreelancerAnalysis=true},{showSettings=true},{logout()}){if(role==UserRole.CLIENT)showPostJob=true}
            tab==1->RemoteJobsScreen(remoteMarketplace,remoteAccount,role,{if(role==UserRole.CLIENT)showPostJob=true})
            tab==2->RemoteNotificationsScreen(refreshKey = notificationRefreshKey)
            tab==3->RemoteCommunicationScreen(
                role = role,
                initialConversationId = initialConversationId,
                onConversationOpenChange = {
                    conversationOpen = it
                    if (it) initialConversationId = null
                },
                onOpenParticipantProfile = { participantId, participantRole, participantName, _, conversationId, returnConversationId ->
                    publicProfileTarget = Triple(participantId, participantRole, participantName)
                    profileConversationId = conversationId
                    profileReturnConversationId = returnConversationId
                }
            )
            else->RemoteProfileScreen(remoteMarketplace,remoteAccount,role,auth,{showSettings=true},{logout()},cacheRepo=repo)
        }
        if (!hasValidatedInternet) {
            Surface(
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.TopCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                color = androidx.compose.ui.graphics.Color(0xFF102A56),
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Text("📡❌", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "No Internet Connection",
                        color = androidx.compose.ui.graphics.Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
}


@Composable
fun RemoteHomeScreen(
    marketplace: RemoteMarketplaceRepository, account: RemoteAccountRepository, role: UserRole,
    onWorkCheck: () -> Unit, onProjectAnalysis: () -> Unit, onMatching: () -> Unit,
    onFreelancerAnalysis: () -> Unit, onOpenSettings: () -> Unit, onLogout: () -> Unit, onPostJob: () -> Unit
) {
    var me by remember { mutableStateOf<RemoteAccount?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var jobs by remember { mutableStateOf<List<RemoteJob>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    fun reload() {
        loading = true; error = ""
        scope.launch(Dispatchers.IO) {
            val accountResult = runCatching { account.currentUser() }
            val jobsResult = runCatching { marketplace.listJobs(50) }
            withContext(Dispatchers.Main) {
                accountResult.onSuccess { me = it }.onFailure { error = it.message ?: "Unable to load account." }
                jobsResult.onSuccess { jobs = it }.onFailure { error = it.message ?: "Unable to load jobs." }
                loading = false
            }
        }
    }
    LaunchedEffect(Unit) { reload() }
    val myJobs = me?.let { u -> jobs.count { it.ownerId == u.id } } ?: 0
    val openJobs = jobs.count { it.status.equals(JobStatus.OPEN, true) }
    val navy = androidx.compose.ui.graphics.Color(0xFF091D3B)
    val blue = androidx.compose.ui.graphics.Color(0xFF2868F5)
    val ink = androidx.compose.ui.graphics.Color(0xFF17263E)
    val muted = androidx.compose.ui.graphics.Color(0xFF718096)
    val border = androidx.compose.ui.graphics.Color(0xFFE4EAF3)
    val white = androidx.compose.ui.graphics.Color.White
    LazyColumn(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF4F7FB)),
        contentPadding = PaddingValues(start=16.dp,end=16.dp,top=10.dp,bottom=28.dp),
        verticalArrangement = Arrangement.spacedBy(17.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(13.dp),color=navy) {
                    Box(Modifier.size(44.dp),contentAlignment=androidx.compose.ui.Alignment.Center) {
                        Text("F",color=androidx.compose.ui.graphics.Color(0xFF77DFFF),
                            style=MaterialTheme.typography.headlineMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.Black)
                    }
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(1.dp)) {
                    Text("Freelance Hub",color=navy,style=MaterialTheme.typography.titleLarge,
                        fontWeight=androidx.compose.ui.text.font.FontWeight.ExtraBold)
                    Text("YOUR WORK. YOUR WORLD. YOUR FUTURE.",color=muted,
                        style=MaterialTheme.typography.labelSmall,letterSpacing=.3.sp)
                }
                Box {
                    IconButton(onClick={menuExpanded=true}) { Icon(Icons.Filled.MoreVert,contentDescription="Main menu",tint=navy) }
                    DropdownMenu(expanded=menuExpanded,onDismissRequest={menuExpanded=false}) {
                        DropdownMenuItem(text={Text("Account settings")},leadingIcon={Icon(Icons.Filled.Settings,contentDescription=null)},
                            onClick={menuExpanded=false;onOpenSettings()})
                        DropdownMenuItem(text={Text("Refresh home")},leadingIcon={Icon(Icons.Filled.Refresh,contentDescription=null)},
                            onClick={menuExpanded=false;reload()})
                    }
                }
            }
        }
        item {
            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(if(me?.displayName.isNullOrBlank()) "Welcome back" else "Welcome back, " + me!!.displayName,
                    color=ink,style=MaterialTheme.typography.titleLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(if(role==UserRole.CLIENT) "Your next great hire starts here." else "Your next opportunity is within reach.",
                    color=muted,style=MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                color=navy,shadowElevation=8.dp) {
                Box {
                    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(230.dp)) {
                        val c=androidx.compose.ui.geometry.Offset(size.width*.88f,size.height*.4f)
                        for(i in 1..5) drawCircle(androidx.compose.ui.graphics.Color(0xFF6DBBFF).copy(alpha=.10f),
                            size.height*(.12f+i*.10f),c,style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                        drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(listOf(
                            androidx.compose.ui.graphics.Color(0xFF368BFF).copy(alpha=.38f),
                            androidx.compose.ui.graphics.Color.Transparent),c,size.height*.48f),size.height*.48f,c)
                        listOf(.72f to .22f,.92f to .18f,.83f to .58f,.98f to .7f).forEach {
                            drawCircle(androidx.compose.ui.graphics.Color(0xFF85E9FF),3.dp.toPx(),
                                androidx.compose.ui.geometry.Offset(size.width*it.first,size.height*it.second))
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(22.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                        Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(30.dp),color=androidx.compose.ui.graphics.Color(0xFF20477D)) {
                            Row(Modifier.padding(horizontal=11.dp,vertical=7.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                Icon(Icons.Filled.Public,contentDescription=null,tint=androidx.compose.ui.graphics.Color(0xFF85E9FF),modifier=Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("A WORLD OF POSSIBILITIES",color=androidx.compose.ui.graphics.Color(0xFFD7E9FF),
                                    style=MaterialTheme.typography.labelSmall,letterSpacing=.6.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                        }
                        Text(if(role==UserRole.CLIENT) "Find the talent.\nBuild what’s next." else "Your skills.\nA global stage.",
                            color=white,style=MaterialTheme.typography.headlineLarge,
                            fontWeight=androidx.compose.ui.text.font.FontWeight.ExtraBold,lineHeight=37.sp)
                        Text(if(role==UserRole.CLIENT) "Connect with skilled professionals and move your projects forward."
                            else "Discover meaningful projects and work with clients around the world.",
                            color=androidx.compose.ui.graphics.Color(0xFFCAD9EF),style=MaterialTheme.typography.bodyMedium,lineHeight=21.sp)
                        Button(onClick=onMatching,shape=androidx.compose.foundation.shape.RoundedCornerShape(13.dp),
                            colors=ButtonDefaults.buttonColors(containerColor=androidx.compose.ui.graphics.Color(0xFF77DFFF))) {
                            Text(if(role==UserRole.CLIENT) "Explore Talent" else "Explore Jobs",color=navy,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                            Spacer(Modifier.width(7.dp));Icon(Icons.Filled.ArrowForward,contentDescription=null,tint=navy)
                        }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Your overview",color=ink,style=MaterialTheme.typography.titleLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                    Text("A quick look at your marketplace",color=muted,style=MaterialTheme.typography.bodySmall)
                }
                Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(30.dp),color=androidx.compose.ui.graphics.Color(0xFFE7EFFF)) {
                    Text("LIVE",Modifier.padding(horizontal=10.dp,vertical=5.dp),color=blue,style=MaterialTheme.typography.labelSmall,
                        fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Surface(Modifier.weight(1f),shape=androidx.compose.foundation.shape.RoundedCornerShape(19.dp),color=white,
                    border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
                    Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                        Icon(Icons.Filled.WorkOutline,contentDescription=null,tint=blue,modifier=Modifier.size(23.dp))
                        Text(if(role==UserRole.CLIENT) myJobs.toString() else openJobs.toString(),color=navy,
                            style=MaterialTheme.typography.headlineMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.ExtraBold)
                        Text(if(role==UserRole.CLIENT) "Your posted jobs" else "Open opportunities",color=muted,style=MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(Modifier.weight(1f),shape=androidx.compose.foundation.shape.RoundedCornerShape(19.dp),color=white,
                    border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
                    Column(Modifier.padding(15.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                        Icon(Icons.Filled.AccountCircle,contentDescription=null,tint=androidx.compose.ui.graphics.Color(0xFF16865B),modifier=Modifier.size(23.dp))
                        Text(me?.displayName?.ifBlank{"Account"} ?: if(loading) "…" else "Account",color=navy,
                            style=MaterialTheme.typography.titleMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,
                            maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text("Your profile",color=muted,style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if(error.isNotBlank()) item { Text(error,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium) }
        item {
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("Get things done",color=ink,style=MaterialTheme.typography.titleLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                val shape=androidx.compose.foundation.shape.RoundedCornerShape(15.dp)
                if(role==UserRole.CLIENT) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        Button(onClick=onPostJob,modifier=Modifier.weight(1f).height(52.dp),shape=shape,
                            colors=ButtonDefaults.buttonColors(containerColor=blue)) { Icon(Icons.Filled.Add,contentDescription=null);Spacer(Modifier.width(4.dp));Text("Post a Job") }
                        OutlinedButton(onClick=onProjectAnalysis,modifier=Modifier.weight(1f).height(52.dp),shape=shape) { Text("Analyze Project") }
                    }
                    OutlinedButton(onClick=onFreelancerAnalysis,modifier=Modifier.fillMaxWidth().height(48.dp),shape=shape) {
                        Text("Analyze My Profile")
                    }
                } else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        Button(onClick=onWorkCheck,modifier=Modifier.weight(1f).height(52.dp),shape=shape,
                            colors=ButtonDefaults.buttonColors(containerColor=blue)) { Icon(Icons.Filled.FactCheck,contentDescription=null);Spacer(Modifier.width(4.dp));Text("Check My Work") }
                        OutlinedButton(onClick=onFreelancerAnalysis,modifier=Modifier.weight(1f).height(52.dp),shape=shape) { Text("Profile Analysis") }
                    }
                }
                OutlinedButton(onClick=onMatching,modifier=Modifier.fillMaxWidth().height(50.dp),shape=shape,
                    border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
                    Icon(Icons.Filled.Explore,contentDescription=null,tint=blue);Spacer(Modifier.width(8.dp))
                    Text(if(role==UserRole.CLIENT) "Explore Marketplace" else "Find Jobs For Me",color=navy)
                    Spacer(Modifier.weight(1f));Icon(Icons.Filled.ArrowForward,contentDescription=null,tint=muted)
                }
            }
        }
        item {
            Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text("Latest opportunities",color=ink,style=MaterialTheme.typography.titleLarge,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                Text("Fresh projects from the marketplace",color=muted,style=MaterialTheme.typography.bodySmall)
            }
        }
        if(!loading && jobs.isEmpty() && error.isBlank()) item {
            Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(19.dp),color=white,
                border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
                Column(Modifier.padding(22.dp),horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Public,contentDescription=null,tint=blue,modifier=Modifier.size(32.dp))
                    Spacer(Modifier.height(8.dp));Text("No jobs available yet",color=ink,style=MaterialTheme.typography.titleMedium)
                    Text("New opportunities will appear here.",color=muted,style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
        items(jobs.take(5)) { job ->
            Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(18.dp),color=white,
                border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment=androidx.compose.ui.Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(job.title,color=navy,style=MaterialTheme.typography.titleMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("Budget: " + (job.budgetMinor / 100.0) + " " + job.currency,color=muted,style=MaterialTheme.typography.bodySmall)
                        }
                        Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(30.dp),color=androidx.compose.ui.graphics.Color(0xFFEAF1FF)) {
                            Text(job.status,Modifier.padding(horizontal=9.dp,vertical=5.dp),color=blue,style=MaterialTheme.typography.labelSmall)
                        }
                    }
                    Divider(color=border)
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Icon(Icons.Filled.Public,contentDescription=null,tint=muted,modifier=Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp));Text("Global marketplace",color=muted,style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}


@Composable fun HomeScreen(repo:AppRepository,role:UserRole,onWorkCheck:()->Unit,onProjectAnalysis:()->Unit,onMatching:()->Unit,onFreelancerAnalysis:()->Unit,onPostJob:()->Unit){
    val me=repo.profile(); val allJobs=(DemoJobs.all+repo.savedJobs()).distinctBy{it.id}; val myJobs=allJobs.count{it.ownerEmail.equals(me.email,true)}; val myProposals=repo.proposals().count{it.freelancerEmail.equals(me.email,true)}; val saved=repo.favoriteJobIds().size
    LazyColumn(Modifier.fillMaxSize().padding(20.dp)){
        item{Text("Welcome to Freelance Hub",style=MaterialTheme.typography.headlineMedium);Text("Work globally. Learn skills. Build your career.");Spacer(Modifier.height(16.dp));Text("Dashboard",style=MaterialTheme.typography.titleLarge);Spacer(Modifier.height(8.dp))
            if(role==UserRole.CLIENT){Text("My jobs: $myJobs");}else{Text("My proposals: $myProposals");Text("Saved jobs: $saved")}
            Text("Quick actions",style=MaterialTheme.typography.titleLarge);
            if(role==UserRole.CLIENT){Spacer(Modifier.height(10.dp));Button(onClick=onPostJob,modifier=Modifier.fillMaxWidth()){Text("Post a job")};Spacer(Modifier.height(8.dp));OutlinedButton(onClick=onProjectAnalysis,modifier=Modifier.fillMaxWidth()){Text("Analyze My Project")};Spacer(Modifier.height(8.dp));OutlinedButton(onClick=onMatching,modifier=Modifier.fillMaxWidth()){Text("Find My Job Matches") }} else {Spacer(Modifier.height(10.dp));Button(onClick=onWorkCheck,modifier=Modifier.fillMaxWidth()){Text("Check My Work")};Spacer(Modifier.height(8.dp));OutlinedButton(onClick=onMatching,modifier=Modifier.fillMaxWidth()){Text("Find Jobs For Me")};Spacer(Modifier.height(8.dp));OutlinedButton(onClick=onFreelancerAnalysis,modifier=Modifier.fillMaxWidth()){Text("Analyze My Freelancer Profile")}}
        }
        items(listOf("Find freelance jobs","Learn practical skills","Build your portfolio","Explore Premium")){ElevatedCard(Modifier.fillMaxWidth().padding(vertical=5.dp)){Text(it,Modifier.padding(18.dp))}}
    }
}
@Composable fun RemoteJobsScreen(
    marketplace:RemoteMarketplaceRepository,
    account:RemoteAccountRepository,
    role:UserRole,
    post:()->Unit
){
    var jobs by remember{mutableStateOf<List<RemoteJob>>(emptyList())}
    var selected by remember{mutableStateOf<RemoteJob?>(null)}
    var loading by remember{mutableStateOf(true)}
    var error by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    fun reload(){
        loading=true; error=""
        scope.launch(Dispatchers.IO){
            runCatching{marketplace.listJobs(50)}.onSuccess{result->withContext(Dispatchers.Main){jobs=result;loading=false}}.onFailure{e->withContext(Dispatchers.Main){error=e.message?:"Unable to load jobs.";loading=false}}
        }
    }
    LaunchedEffect(Unit){reload()}
    if(selected!=null){
        RemoteJobDetailsScreen(selected!!,account,marketplace,role,{selected=null})
        return
    }
    var query by remember{mutableStateOf("")}
    Column(Modifier.fillMaxSize().padding(16.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Text("Jobs",style=MaterialTheme.typography.headlineSmall)
            if(role==UserRole.CLIENT)Button(onClick=post){Text("Post job")}
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(query,{query=it},label={Text("Search jobs or skills")},modifier=Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        if(loading)CircularProgressIndicator()
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        val filtered=jobs.filter{it.title.contains(query,true)||it.description.contains(query,true)}
        LazyColumn{items(filtered){j->
            ElevatedCard(onClick={selected=j},modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Column(Modifier.padding(16.dp)){
                    Text(j.title,style=MaterialTheme.typography.titleMedium)
                    Text("Budget: ${j.budgetMinor/100.0} ${j.currency}")
                    Text("Status: ${j.status}")
                    if(j.description.isNotBlank())Text(j.description,maxLines=3)
                }
            }
        }}
    }
}

@Composable fun RemotePostJobScreen(role:UserRole,marketplace:RemoteMarketplaceRepository,back:()->Unit,onPublished:()->Unit){
    var step by remember{mutableIntStateOf(1)}
    var title by remember{mutableStateOf("")};var budget by remember{mutableStateOf("")};var skills by remember{mutableStateOf("")};var desc by remember{mutableStateOf("")}
    var category by remember{mutableStateOf("")};var experience by remember{mutableStateOf("Beginner")};var durationDays by remember{mutableStateOf("7")};var freelancersNeeded by remember{mutableStateOf("1")}
    var categoryExpanded by remember{mutableStateOf(false)};var experienceExpanded by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")};var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val categories=listOf("Design & Creative","Programming & Tech","Writing & Translation","Digital Marketing","Data Entry","Video & Animation","Business","Customer Support","AI Services","Other")
    val experiences=listOf("Beginner","Intermediate","Expert")
    if(role!=UserRole.CLIENT){
        Column(Modifier.fillMaxSize().padding(20.dp)){
            Text("Only client accounts can post jobs.",color=MaterialTheme.colorScheme.error)
            TextButton(onClick=back){Text("Back")}
        }
        return
    }
    val budgetMinor=budget.trim().toBigDecimalOrNull()?.movePointRight(2)?.longValueExactOrNull()
    val duration=durationDays.trim().toIntOrNull()
    val freelancersCount=freelancersNeeded.toIntOrNull()
    val headValid=Validation.text(title,3,160)&&Validation.text(desc,20,10000)&&budgetMinor!=null&&budgetMinor>=0&&Validation.text(skills,1,1000)
    val requirementsValid=category.isNotBlank()&&experience in experiences&&duration!=null&&duration in 1..3650&&freelancersCount!=null&&freelancersCount in 1..100
    val fieldShape=MaterialTheme.shapes.large
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha=0.42f))
            .verticalScroll(rememberScrollState())
            .padding(horizontal=16.dp,vertical=18.dp)
    ){
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            IconButton(onClick=back){
                Icon(Icons.Default.ArrowBack,contentDescription="Back",tint=MaterialTheme.colorScheme.onSurface)
            }
            Column(Modifier.weight(1f)){
                Text("Create a job",style=MaterialTheme.typography.headlineSmall,color=MaterialTheme.colorScheme.onSurface)
                Text("Find the right people for your project",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(50),color=MaterialTheme.colorScheme.primaryContainer){
                Text("STEP $step / 3",modifier=Modifier.padding(horizontal=11.dp,vertical=7.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        Spacer(Modifier.height(16.dp))
        Card(
            modifier=Modifier.fillMaxWidth(),
            shape=MaterialTheme.shapes.extraLarge,
            colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),
            elevation=CardDefaults.cardElevation(defaultElevation=2.dp)
        ){
            Column(Modifier.fillMaxWidth().padding(16.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    listOf("Basic Info","Requirements","Review").forEachIndexed{index,label->
                        Column(Modifier.weight(1f)){
                            Box(
                                Modifier.fillMaxWidth().height(6.dp)
                                    .background(
                                        if(index<step)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        androidx.compose.foundation.shape.RoundedCornerShape(50)
                                    )
                            )
                            Spacer(Modifier.height(7.dp))
                            Text(
                                label,
                                style=MaterialTheme.typography.labelSmall,
                                color=if(index==step-1)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines=1
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Card(
            modifier=Modifier.fillMaxWidth(),
            shape=MaterialTheme.shapes.extraLarge,
            colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface),
            elevation=CardDefaults.cardElevation(defaultElevation=1.dp)
        ){
            Column(Modifier.fillMaxWidth().padding(18.dp)){
                when(step){
                    1->{
                        Text("Basic Information",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        Text("Start with a clear brief so freelancers know what you need.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(18.dp))
                        OutlinedTextField(
                            value=title,onValueChange={title=it;error=""},
                            label={Text("Job Title")},
                            singleLine=true,shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(13.dp))
                        OutlinedTextField(
                            value=budget,onValueChange={budget=it;error=""},
                            label={Text("Budget (USD)")},
                            leadingIcon={Text("$",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)},
                            singleLine=true,shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(13.dp))
                        OutlinedTextField(
                            value=skills,onValueChange={skills=it;error=""},
                            label={Text("Required Skills")},
                            shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(13.dp))
                        OutlinedTextField(
                            value=desc,onValueChange={desc=it;error=""},
                            label={Text("Project Description")},
                            minLines=5,maxLines=9,shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                    }
                    2->{
                        Text("Job Requirements",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        Text("Set expectations to help the right freelancers find your job.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(18.dp))
                        Text("Project Category",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(7.dp))
                        Box(Modifier.fillMaxWidth()){
                            OutlinedTextField(
                                value=category,onValueChange={},readOnly=true,
                                trailingIcon={Icon(Icons.Filled.ArrowDropDown,contentDescription="Choose category")},
                                shape=fieldShape,modifier=Modifier.fillMaxWidth()
                            )
                            Box(Modifier.matchParentSize().clickable{categoryExpanded=true})
                            DropdownMenu(expanded=categoryExpanded,onDismissRequest={categoryExpanded=false},modifier=Modifier.fillMaxWidth(0.88f)){
                                categories.forEach{item->DropdownMenuItem(text={Text(item)},onClick={category=item;categoryExpanded=false;error=""})}
                            }
                        }
                        Spacer(Modifier.height(15.dp))
                        Text("Experience Level",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(7.dp))
                        Box(Modifier.fillMaxWidth()){
                            OutlinedTextField(
                                value=experience,onValueChange={},readOnly=true,singleLine=true,
                                trailingIcon={Icon(Icons.Filled.ArrowDropDown,contentDescription="Choose experience level")},
                                shape=fieldShape,modifier=Modifier.fillMaxWidth()
                            )
                            Box(Modifier.matchParentSize().clickable{experienceExpanded=true})
                            DropdownMenu(expanded=experienceExpanded,onDismissRequest={experienceExpanded=false},modifier=Modifier.fillMaxWidth(0.88f)){
                                experiences.forEach{item->DropdownMenuItem(text={Text(item)},onClick={experience=item;experienceExpanded=false})}
                            }
                        }
                        Spacer(Modifier.height(15.dp))
                        OutlinedTextField(
                            value=durationDays,onValueChange={durationDays=it.filter(Char::isDigit);error=""},
                            label={Text("Project Duration / Deadline (days)")},
                            singleLine=true,shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(15.dp))
                        OutlinedTextField(
                            value=freelancersNeeded,onValueChange={freelancersNeeded=it.filter(Char::isDigit);error=""},
                            label={Text("Number of Freelancers Needed")},
                            singleLine=true,shape=fieldShape,modifier=Modifier.fillMaxWidth()
                        )
                    }
                    else->{
                        Text("Review Your Job",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        Text("Everything looks good? Review your details before publishing.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        Surface(
                            modifier=Modifier.fillMaxWidth(),
                            shape=MaterialTheme.shapes.large,
                            color=MaterialTheme.colorScheme.primaryContainer.copy(alpha=0.55f)
                        ){
                            Column(Modifier.padding(16.dp)){
                                Text("YOUR JOB",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(6.dp))
                                Text(title,style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurface)
                                Spacer(Modifier.height(8.dp))
                                Text("\$"+budget.trim()+" USD",style=MaterialTheme.typography.headlineSmall,color=MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("Project Overview",style=MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text("Required Skills",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(skills,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(12.dp))
                        Text("Description",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(desc,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(14.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(12.dp))
                        Text("Job Requirements",style=MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(9.dp))
                        listOf(
                            "Category" to category,
                            "Experience Level" to experience,
                            "Project Duration" to "$durationDays days",
                            "Freelancers Needed" to freelancersNeeded
                        ).forEach{(label,value)->
                            Row(Modifier.fillMaxWidth().padding(vertical=5.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                                Text(label,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                                Text(value,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurface)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick={step=1;error=""},modifier=Modifier.fillMaxWidth(),shape=fieldShape){
                            Text("Edit Basic Information")
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick={step=2;error=""},modifier=Modifier.fillMaxWidth(),shape=fieldShape){
                            Text("Edit Job Requirements")
                        }
                    }
                }
                if(error.isNotBlank()){
                    Spacer(Modifier.height(12.dp))
                    Surface(color=MaterialTheme.colorScheme.errorContainer,shape=MaterialTheme.shapes.medium){
                        Text(error,modifier=Modifier.fillMaxWidth().padding(12.dp),color=MaterialTheme.colorScheme.onErrorContainer,style=MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    if(step==1){
                        OutlinedButton(onClick=back,modifier=Modifier.weight(1f).height(52.dp),shape=fieldShape){Text("Cancel")}
                        Button(enabled=headValid,onClick={step=2;error=""},modifier=Modifier.weight(1f).height(52.dp),shape=fieldShape){Text("Continue")}
                    }else{
                        OutlinedButton(
                            onClick={step=if(step==2)1 else 2;error=""},
                            enabled=!busy,modifier=Modifier.weight(1f).height(52.dp),shape=fieldShape
                        ){Text("Back")}
                        if(step==2){
                            Button(enabled=requirementsValid,onClick={step=3;error=""},modifier=Modifier.weight(1f).height(52.dp),shape=fieldShape){
                                Text("Review Job")
                            }
                        }else{
                            Button(
                                enabled=!busy,
                                onClick={
                                    busy=true;error=""
                                    scope.launch(Dispatchers.IO){
                                        runCatching{
                                            marketplace.createJob(
                                                RemoteJobCreate(
                                                    title=title.trim(),description=desc.trim(),budgetMinor=budgetMinor!!,
                                                    currency="USD",skills=skills.split(',').map{it.trim()}.filter{it.isNotBlank()},
                                                    category=category,experienceLevel=experience,durationDays=duration!!,
                                                    freelancersNeeded=freelancersCount!!
                                                )
                                            )
                                        }.onSuccess{withContext(Dispatchers.Main){onPublished()}}
                                         .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Job publication failed."}}
                                    }
                                },
                                modifier=Modifier.weight(1f).height(52.dp),shape=fieldShape
                            ){Text(if(busy)"Publishing…" else "Confirm & Publish")}
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("Your job details can be reviewed and edited before publishing.",modifier=Modifier.fillMaxWidth(),textAlign=androidx.compose.ui.text.style.TextAlign.Center,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
private fun java.math.BigDecimal.longValueExactOrNull():Long?=runCatching{longValueExact()}.getOrNull()

@Composable fun RemoteJobDetailsScreen(j:RemoteJob,account:RemoteAccountRepository,marketplace:RemoteMarketplaceRepository,role:UserRole,back:()->Unit){
    var current by remember(j.id){mutableStateOf(j)}
    var proposalOpen by remember{mutableStateOf(false)}
    var workOpen by remember{mutableStateOf(false)}
    var reviewOpen by remember{mutableStateOf(false)}
    var proposalsOpen by remember{mutableStateOf(false)}
    var assignedContract by remember{mutableStateOf<RemoteContract?>(null)}
    var alreadySubmitted by remember{mutableStateOf(false)}
    var proposalCheckLoaded by remember{mutableStateOf(false)}
    if(proposalOpen && role == UserRole.FREELANCER){RemoteProposalScreen(current,marketplace,back={proposalOpen=false}){proposalOpen=false};return}
    if(proposalsOpen && role == UserRole.CLIENT){RemoteClientProposalsScreen(current,marketplace,account,back={proposalsOpen=false});return}
    if(workOpen && role == UserRole.FREELANCER){RemoteWorkDeliveryScreen(current,marketplace,{workOpen=false});return}
    if(reviewOpen && role == UserRole.CLIENT){RemoteWorkReviewScreen(current,marketplace,account,{reviewOpen=false});return}
    var me by remember{mutableStateOf<RemoteAccount?>(null)}
    var error by remember{mutableStateOf("")}
    LaunchedEffect(current.id,role){
        withContext(Dispatchers.IO){
            runCatching{account.currentUser()}.onSuccess{user->
                me=user
                if(role==UserRole.FREELANCER){
                    runCatching{marketplace.hasSubmittedProposal(current.id,user.id)}
                        .onSuccess{alreadySubmitted=it;proposalCheckLoaded=true}
                        .onFailure{error=it.message?:"Unable to check your proposal status.";proposalCheckLoaded=true}
                    runCatching{marketplace.getContractForJob(current.id)}
                        .onSuccess{assignedContract=it}
                        .onFailure{assignedContract=null}
                }
            }.onFailure{error=it.message?:"Unable to load account."}
        }
    }
    Column(Modifier.fillMaxSize().padding(20.dp)){
        Text(current.title,style=MaterialTheme.typography.headlineSmall)
        Text("Budget: ${current.budgetMinor/100.0} ${current.currency}")
        Text("Status: ${current.status}")
        Spacer(Modifier.height(10.dp));Text(current.description)
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(20.dp))
        if(role==UserRole.FREELANCER&&current.status.trim().equals(JobStatus.OPEN,ignoreCase=true)){
            when {
                !proposalCheckLoaded -> CircularProgressIndicator(modifier=Modifier.size(22.dp))
                alreadySubmitted -> Text("You have already submitted a proposal for this job.",color=MaterialTheme.colorScheme.secondary,style=MaterialTheme.typography.bodyMedium)
                else -> Button(onClick={proposalOpen=true},modifier=Modifier.fillMaxWidth()){Text("Submit proposal")}
            }
        }
        if(role==UserRole.FREELANCER&&assignedContract?.freelancerId==me?.id&&assignedContract?.status.equals("active",ignoreCase=true)){
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick={workOpen=true},modifier=Modifier.fillMaxWidth()){Text("Submit work & analyze delivery")}
        }
        if(role==UserRole.CLIENT){
            Spacer(Modifier.height(8.dp))
            Button(onClick={proposalsOpen=true},modifier=Modifier.fillMaxWidth()){Text("View proposals")}
            if(current.status!=JobStatus.CLOSED){
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick={reviewOpen=true},modifier=Modifier.fillMaxWidth()){Text("Review submitted work")}
            }
        }
        TextButton(onClick=back){Text("Back")}
    }
}

@Composable fun RemoteClientProposalsScreen(j:RemoteJob,marketplace:RemoteMarketplaceRepository,account:RemoteAccountRepository,back:()->Unit){
    var proposals by remember(j.id){mutableStateOf<List<RemoteClientProposal>>(emptyList())}
    var freelancerProfiles by remember(j.id){mutableStateOf<Map<String,RemotePublicFreelancerProfile>>(emptyMap())}
    var freelancerPhotos by remember(j.id){mutableStateOf<Map<String,android.graphics.Bitmap>>(emptyMap())}
    var loading by remember(j.id){mutableStateOf(true)}
    var error by remember{mutableStateOf("")}
    var selectedProposal by remember{mutableStateOf<RemoteClientProposal?>(null)}
    var selectedFreelancerProfile by remember{mutableStateOf<RemotePublicFreelancerProfile?>(null)}
    var accepting by remember{mutableStateOf(false)}
    var success by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()

    suspend fun refreshProposals(){
        val loaded = withContext(Dispatchers.IO){ marketplace.listProposalsForJob(j.id) }
        proposals=loaded
        val profiles = withContext(Dispatchers.IO) {
            coroutineScope {
                loaded.map { proposal ->
                    async(Dispatchers.IO) {
                        proposal.freelancerId to runCatching {
                            account.getPublicFreelancerProfile(proposal.freelancerId)
                        }.getOrNull()
                    }
                }.map { it.await() }.mapNotNull { (id, profile) -> profile?.let { id to it } }.toMap()
            }
        }
        freelancerProfiles=profiles
        val photos = withContext(Dispatchers.IO) {
            coroutineScope {
                profiles.mapNotNull { (id, profile) ->
                    profile.photoPath?.takeIf { it.isNotBlank() }?.let { path ->
                        async(Dispatchers.IO) {
                            id to runCatching {
                                val bytes=account.downloadProfilePhoto(path)
                                BitmapFactory.decodeByteArray(bytes,0,bytes.size)
                            }.getOrNull()
                        }
                    }
                }.map { it.await() }.mapNotNull { (id, bitmap) -> bitmap?.let { id to it } }.toMap()
            }
        }
        freelancerPhotos=photos
    }

    LaunchedEffect(j.id){
        runCatching{refreshProposals()}
            .onFailure{e->error=e.message?:"Unable to load proposals."}
        loading=false
    }

    if(selectedFreelancerProfile!=null){
        val profile=selectedFreelancerProfile!!
        AlertDialog(
            onDismissRequest={selectedFreelancerProfile=null},
            title={Text(profile.displayName.ifBlank { "Freelancer Profile" })},
            text={
                Column(
                    modifier=Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(10.dp),
                    horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally
                ){
                    freelancerPhotos[profile.id]?.let { photo ->
                        androidx.compose.foundation.Image(
                            bitmap=photo.asImageBitmap(),
                            contentDescription="Freelancer profile photo",
                            modifier=Modifier.size(104.dp).clip(androidx.compose.foundation.shape.CircleShape)
                        )
                    }
                    if(profile.country.isNotBlank()) Text(profile.country,style=MaterialTheme.typography.bodyMedium)
                    if(profile.bio.isNotBlank()) {
                        Text("About",style=MaterialTheme.typography.titleSmall)
                        Text(profile.bio)
                    }
                    if(profile.capabilities.isNotBlank()) {
                        Text("Services",style=MaterialTheme.typography.titleSmall)
                        Text(profile.capabilities)
                    }
                    if(profile.skills.isNotBlank()) {
                        Text("Skills",style=MaterialTheme.typography.titleSmall)
                        Text(profile.skills)
                    }
                    Text("Completed jobs: ${profile.completedJobs}")
                    Text("Active jobs: ${profile.activeJobs}")
                    Text("Rating: ${String.format(java.util.Locale.US,"%.2f",profile.averageRating)} / 5 (${profile.reviewCount} reviews)")
                    if(profile.reviews.isNotEmpty()){
                        Text("Recent Reviews",style=MaterialTheme.typography.titleSmall)
                        profile.reviews.take(5).forEach { review ->
                            Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
                                Text("${review.rating}/5",style=MaterialTheme.typography.labelMedium)
                                if(review.reviewText.isNotBlank()) Text(review.reviewText,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton={TextButton(onClick={selectedFreelancerProfile=null}){Text("Close")}}
        )
    }

    if(selectedProposal!=null){
        AlertDialog(
            onDismissRequest={if(!accepting) selectedProposal=null},
            title={Text("Accept this proposal?")},
            text={Text("Accepting this proposal will assign this Freelancer to the job, create an active contract, close the job, and reject the other pending proposals. This action cannot be undone.")},
            confirmButton={
                Button(
                    enabled=!accepting,
                    onClick={
                        val proposal=selectedProposal ?: return@Button
                        accepting=true
                        error=""
                        scope.launch{
                            val result=withContext(Dispatchers.IO){
                                runCatching{marketplace.acceptProposal(proposal.id)}
                            }
                            result.onSuccess{contract->
                                success="Proposal accepted. Freelancer assigned successfully."
                                selectedProposal=null
                                runCatching{refreshProposals()}
                                    .onFailure{error="Accepted, but proposal list could not refresh: ${it.message}"}
                            }.onFailure{error=it.message?:"Unable to accept this proposal."}
                            accepting=false
                        }
                    }
                ){if(accepting) CircularProgressIndicator(Modifier.size(18.dp)) else Text("Confirm & Accept")}
            },
            dismissButton={
                TextButton(enabled=!accepting,onClick={selectedProposal=null}){Text("Cancel")}
            }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Proposals",style=MaterialTheme.typography.headlineSmall)
        Text(j.title,style=MaterialTheme.typography.titleMedium)
        if(success.isNotBlank()) Text(success,color=MaterialTheme.colorScheme.primary)
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        when {
            loading -> CircularProgressIndicator()
            proposals.isEmpty() -> Text("No proposals have been submitted for this job yet.")
            else -> {
                Text("${proposals.size} proposal(s) received",style=MaterialTheme.typography.titleSmall)
                proposals.forEachIndexed{index,p->
                    Card(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.large){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text("Proposal ${index+1}",style=MaterialTheme.typography.titleMedium)
                            val publicProfile=freelancerProfiles[p.freelancerId]
                            Row(
                                modifier=Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                    .clickable { selectedFreelancerProfile=publicProfile },
                                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(12.dp)
                            ){
                                val avatar=freelancerPhotos[p.freelancerId]
                                if(avatar!=null){
                                    androidx.compose.foundation.Image(
                                        bitmap=avatar.asImageBitmap(),
                                        contentDescription="Freelancer profile photo",
                                        modifier=Modifier.size(54.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                    )
                                }else{
                                    Surface(
                                        modifier=Modifier.size(54.dp),
                                        shape=androidx.compose.foundation.shape.CircleShape,
                                        color=MaterialTheme.colorScheme.secondaryContainer
                                    ){
                                        Box(contentAlignment=androidx.compose.ui.Alignment.Center){
                                            Text(publicProfile?.displayName?.firstOrNull()?.uppercase() ?: "F",style=MaterialTheme.typography.titleLarge)
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                    Text(publicProfile?.displayName?.ifBlank { "Freelancer" } ?: "Freelancer profile unavailable",style=MaterialTheme.typography.titleMedium)
                                    if(publicProfile?.country?.isNotBlank()==true) Text(publicProfile.country,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(if(publicProfile!=null) "View Freelancer Profile" else "Profile details unavailable",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                                }
                                Icon(Icons.Filled.ChevronRight,contentDescription="Open freelancer profile")
                            }
                            Text("Status: ${p.status}")
                            Text("Experience: ${p.experienceLevel}")
                            Text("Bid: ${p.proposedBudgetMinor/100.0} ${p.currency}")
                            Text("Delivery: ${p.deliveryDays} days")
                            Text("Cover Letter",style=MaterialTheme.typography.titleSmall)
                            Text(p.coverLetter)
                            if(p.englishCoverLetter.isNotBlank()&&p.englishCoverLetter!=p.coverLetter){
                                Text("English Translation",style=MaterialTheme.typography.titleSmall)
                                Text(p.englishCoverLetter)
                            }
                            if(p.status in listOf("pending","submitted","shortlisted") && j.status.equals("open",ignoreCase=true)){
                                Button(
                                    onClick={selectedProposal=p},
                                    enabled=!accepting,
                                    modifier=Modifier.fillMaxWidth()
                                ){Text("Accept Proposal")}
                            } else if(p.status.equals("accepted",ignoreCase=true)){
                                Text("This proposal has been accepted.",color=MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
        TextButton(onClick=back){Text("Back")}
    }
}

@Composable fun RemoteWorkDeliveryScreen(j:RemoteJob,marketplace:RemoteMarketplaceRepository,back:()->Unit){
    var summary by remember{mutableStateOf("")}
    var links by remember{mutableStateOf("")}
    var completed by remember{mutableStateOf("")}
    var issues by remember{mutableStateOf("")}
    var solutions by remember{mutableStateOf("")}
    var results by remember{mutableStateOf("")}
    var improvements by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var success by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal=20.dp, vertical=18.dp)
    ){
        Text("Work Submission & Analysis",style=MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(j.title,style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text(
            "Submit your finished work, delivery links, and the client requirements you completed. The client can review your submission after it is sent.",
            style=MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(16.dp))
        ElevatedCard(modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Before you submit",style=MaterialTheme.typography.titleMedium)
                Text("• Explain what you completed.")
                Text("• Add working file or delivery links.")
                Text("• List the requirements you fulfilled.")
            }
        }
        Spacer(Modifier.height(16.dp))
        ElevatedCard(modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("Work delivery",style=MaterialTheme.typography.titleLarge)
                Text("Completed work / deliverables",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value=summary,onValueChange={summary=it},
                    placeholder={Text("Describe the work you finished…")},
                    supportingText={Text("At least 10 characters")},
                    minLines=4,modifier=Modifier.fillMaxWidth()
                )
                Text("Delivery link(s)",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value=links,onValueChange={links=it},
                    placeholder={Text("Paste file, folder, or delivery URL(s). Separate multiple links with commas.")},
                    minLines=2,modifier=Modifier.fillMaxWidth()
                )
                Text("Client requirements completed",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value=completed,onValueChange={completed=it},
                    placeholder={Text("List the requirements you completed…")},
                    supportingText={Text("Required")},
                    minLines=3,modifier=Modifier.fillMaxWidth()
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        ElevatedCard(modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("Work analysis",style=MaterialTheme.typography.titleLarge)
                Text("Issues encountered (optional)",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(issues,{issues=it},placeholder={Text("Describe any issues…")},minLines=2,modifier=Modifier.fillMaxWidth())
                Text("Solutions / decisions (optional)",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(solutions,{solutions=it},placeholder={Text("Explain how you handled them…")},minLines=2,modifier=Modifier.fillMaxWidth())
                Text("Results / outcome (optional)",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(results,{results=it},placeholder={Text("What was the result?")},minLines=2,modifier=Modifier.fillMaxWidth())
                Text("Future improvements (optional)",style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(improvements,{improvements=it},placeholder={Text("What could be improved later?")},minLines=2,modifier=Modifier.fillMaxWidth())
            }
        }
        if(error.isNotBlank()){
            Spacer(Modifier.height(10.dp))
            Text(error,color=MaterialTheme.colorScheme.error)
        }
        if(success.isNotBlank()){
            Spacer(Modifier.height(10.dp))
            Text(success,color=MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            enabled=!busy&&summary.trim().length>=10&&completed.isNotBlank(),
            onClick={
                busy=true;error="";success=""
                scope.launch(Dispatchers.IO){
                    runCatching{
                        val submission=marketplace.createWorkSubmission(j.id,RemoteWorkSubmissionCreate(summary.trim(),links.split(',').map{it.trim()}.filter{it.isNotBlank()},0))
                        marketplace.analyzeWorkSubmission(submission.id,RemoteWorkAnalysisCreate(completed.trim(),issues.trim(),solutions.trim(),results.trim(),improvements.trim()))
                    }.onSuccess{withContext(Dispatchers.Main){busy=false;success="Work submitted and freelancer analysis recorded. Waiting for client review."}}
                     .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Work submission failed."}}
                }
            },
            modifier=Modifier.fillMaxWidth()
        ){Text(if(busy)"Submitting…" else "Submit work + analysis")}
        TextButton(onClick=back,modifier=Modifier.fillMaxWidth()){Text("Back")}
        Spacer(Modifier.height(20.dp))
    }
}

@Composable fun RemoteWorkReviewScreen(j:RemoteJob,marketplace:RemoteMarketplaceRepository,account:RemoteAccountRepository,back:()->Unit){
    var submissions by remember{mutableStateOf<List<RemoteWorkSubmission>>(emptyList())}
    var selected by remember{mutableStateOf<RemoteWorkSubmission?>(null)}
    var contract by remember{mutableStateOf<RemoteContract?>(null)}
    var existingReview by remember{mutableStateOf<RemoteFreelancerReview?>(null)}
    var showFreelancerProfile by remember{mutableStateOf(false)}
    var comment by remember{mutableStateOf("")}
    var rating by remember{mutableIntStateOf(5)}
    var reviewText by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var notice by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()

    fun reload() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val loadedSubmissions = marketplace.listWorkSubmissions(j.id)
                    val loadedContract = marketplace.getContractForJob(j.id)
                    val loadedReview = if (loadedContract?.status.equals("completed", true)) {
                        loadedContract?.let { runCatching { marketplace.getFreelancerReviewForContract(it.id) }.getOrNull() }
                    } else null
                    Triple(loadedSubmissions, loadedContract, loadedReview)
                }
            }
            result.onSuccess { data ->
                submissions = data.first
                selected = selected?.let { previous -> data.first.firstOrNull { it.id == previous.id } }
                contract = data.second
                existingReview = data.third
                error = ""
            }.onFailure { e ->
                error = e.message ?: "Unable to load work submissions."
            }
        }
    }

    LaunchedEffect(Unit){reload()}
    if (showFreelancerProfile && contract != null) {
        RemotePublicFreelancerProfileScreen(contract!!.freelancerId, account) {
            showFreelancerProfile = false
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)){
        Text("Client Work Review",style=MaterialTheme.typography.headlineSmall)
        Text(j.title,style=MaterialTheme.typography.titleMedium)
        ElevatedCard(modifier=Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("Client review tasks",style=MaterialTheme.typography.titleMedium)
                Text("• Read the freelancer's work summary.")
                Text("• Open and check the submitted delivery files or links.")
                Text("• Request changes if the delivery needs correction.")
                Text("• Approve the delivery when it meets your requirements.")
                Text("• Confirm contract completion separately. This review does not transfer payment.")
            }
        }
        Spacer(Modifier.height(10.dp))
        if (contract != null) {
            OutlinedButton(
                onClick = { showFreelancerProfile = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("View freelancer public profile") }
        }
        Spacer(Modifier.height(10.dp))
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        if(notice.isNotBlank())Text(notice,color=MaterialTheme.colorScheme.primary)
        if(submissions.isEmpty())Text("No authorized work submissions are available yet.")
        submissions.forEach{s->
            ElevatedCard(onClick={selected=s},modifier=Modifier.fillMaxWidth().padding(vertical=4.dp)){
                Column(Modifier.padding(12.dp)){
                    Text("Status: " + when {
                        s.status.equals(WorkSubmissionStatus.APPROVED, true) -> "Approved"
                        s.status.equals(WorkSubmissionStatus.CHANGES_REQUESTED, true) -> "Changes requested"
                        else -> "Waiting for client review"
                    },style=MaterialTheme.typography.labelLarge)
                    Text(s.summary.take(180))
                }
            }
        }
        selected?.let{s->
            Spacer(Modifier.height(10.dp))
            Text("Selected submission",style=MaterialTheme.typography.titleMedium)
            Text(s.summary)
            if(s.fileLinks.isNotEmpty())Text("Delivery files / links: ${s.fileLinks.joinToString()}")
            if(s.status.equals(WorkSubmissionStatus.CHANGES_REQUESTED,true)) {
                Text("The client requested changes. Review the feedback, update your work, and submit the revised delivery.")
            }
            if(!s.status.equals(WorkSubmissionStatus.APPROVED,true)){
                OutlinedTextField(comment,{comment=it},label={Text("Review / revision feedback")},minLines=3,modifier=Modifier.fillMaxWidth())
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(enabled=!busy,onClick={
                        busy=true
                        scope.launch(Dispatchers.IO){
                            runCatching{marketplace.reviewWorkSubmission(s.id,RemoteWorkReviewCreate(WorkSubmissionStatus.APPROVED,comment.trim()))}
                                .onSuccess{withContext(Dispatchers.Main){busy=false;comment="";notice="Work approved. You can now complete the contract.";reload()}}
                                .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Approval failed."}}
                        }
                    }){Text("Approve")}
                    OutlinedButton(enabled=!busy,onClick={
                        busy=true
                        scope.launch(Dispatchers.IO){
                            runCatching{marketplace.reviewWorkSubmission(s.id,RemoteWorkReviewCreate(WorkSubmissionStatus.CHANGES_REQUESTED,comment.trim()))}
                                .onSuccess{withContext(Dispatchers.Main){busy=false;comment="";reload()}}
                                .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Revision request failed."}}
                        }
                    }){Text("Request changes")}
                }
            } else {
                val currentContract = contract
                if(currentContract == null){
                    Text("Contract details are not available yet.",color=MaterialTheme.colorScheme.error)
                } else if(!currentContract.status.equals("completed",true)){
                    Text("The approved delivery is ready. Confirm completion to record this job in the freelancer's work history.")
                    Button(enabled=!busy,onClick={
                        busy=true;error="";notice=""
                        scope.launch(Dispatchers.IO){
                            runCatching{marketplace.completeContract(currentContract.id)}
                                .onSuccess{withContext(Dispatchers.Main){busy=false;contract=currentContract.copy(status="completed");notice="Contract completed. Please rate the freelancer.";reload()}}
                                .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Contract completion failed."}}
                        }
                    },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Completing…" else "Complete contract")}
                } else if(existingReview != null){
                    Text("Your review has been submitted.",style=MaterialTheme.typography.titleMedium)
                    Text("${"★".repeat(existingReview!!.rating.coerceIn(0,5))}  ${existingReview!!.rating}/5")
                    if(existingReview!!.reviewText.isNotBlank())Text(existingReview!!.reviewText)
                } else {
                    Text("Rate the freelancer's work quality",style=MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        (1..5).forEach{star->
                            TextButton(onClick={rating=star},enabled=!busy){
                                Text(if(star<=rating)"★" else "☆",color=androidx.compose.ui.graphics.Color(0xFFFFB300),style=MaterialTheme.typography.titleLarge)
                            }
                        }
                        Text("$rating / 5")
                    }
                    OutlinedTextField(reviewText,{reviewText=it.take(2000)},label={Text("Write a review (optional)")},minLines=3,modifier=Modifier.fillMaxWidth())
                    Button(enabled=!busy,onClick={
                        busy=true;error="";notice=""
                        scope.launch(Dispatchers.IO){
                            runCatching{marketplace.createFreelancerReview(currentContract.id,currentContract.freelancerId,rating,reviewText.trim())}
                                .onSuccess{saved->withContext(Dispatchers.Main){busy=false;existingReview=saved;notice="Thank you. Your freelancer review has been published."}}
                                .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Review submission failed."}}
                        }
                    },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Submitting…" else "Submit freelancer review")}
                }
            }
        }
        TextButton(onClick=back){Text("Back")}
    }
}

@Composable fun RemoteProposalScreen(j:RemoteJob,marketplace:RemoteMarketplaceRepository,back:()->Unit,onSubmitted:()->Unit){
    var letter by remember{mutableStateOf("")}
    var languageCode by remember{mutableStateOf("auto")}
    var languageExpanded by remember{mutableStateOf(false)}
    var englishLetter by remember{mutableStateOf("")}
    var originalLetter by remember{mutableStateOf("")}
    var translating by remember{mutableStateOf(false)}
    var experienceLevel by remember{mutableStateOf("Beginner")}
    var experienceExpanded by remember{mutableStateOf(false)}
    var bid by remember{mutableStateOf("")}
    var days by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val languages=remember {
        (listOf(java.util.Locale("auto")) + java.util.Locale.getAvailableLocales()
            .filter { it.language.isNotBlank() }
            .distinctBy { it.language }
            .sortedBy { it.getDisplayLanguage(java.util.Locale.ENGLISH).lowercase() })
            .distinctBy { it.language }
    }
    val languageLabel=if(languageCode=="auto") "Auto-detect" else
        java.util.Locale(languageCode).getDisplayLanguage(java.util.Locale.ENGLISH) +
            " (" + java.util.Locale(languageCode).getDisplayLanguage(java.util.Locale(languageCode)) + ")"
    val bidMinor=bid.trim().toBigDecimalOrNull()?.movePointRight(2)?.longValueExactOrNull()
    val daysValue=days.trim().toIntOrNull()
    val valid=letter.isNotBlank()&&experienceLevel in listOf("Beginner","Intermediate","Expert")&&bidMinor!=null&&bidMinor>0&&daysValue!=null&&daysValue in 1..3650
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("Submit proposal",style=MaterialTheme.typography.headlineSmall,color=MaterialTheme.colorScheme.onSurface)
        Card(modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.large,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                Text("JOB",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(j.title,style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurface)
                Text("One proposal per freelancer for this job.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.large,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("Cover Letter",style=MaterialTheme.typography.titleMedium)
                Box {
                    OutlinedButton(onClick={languageExpanded=true},modifier=Modifier.fillMaxWidth()) {
                        Text("Writing language: $languageLabel")
                    }
                    DropdownMenu(expanded=languageExpanded,onDismissRequest={languageExpanded=false}) {
                        languages.forEach { locale ->
                            DropdownMenuItem(
                                text={Text(if(locale.language=="auto") "Auto-detect" else
                                    locale.getDisplayLanguage(java.util.Locale.ENGLISH) + " (" +
                                    locale.getDisplayLanguage(locale) + ")")},
                                onClick={languageCode=locale.language.ifBlank{"auto"};languageExpanded=false}
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value=letter,
                    onValueChange={letter=it;englishLetter="";originalLetter=""},
                    label={Text("Write in your language")},
                    minLines=6,
                    modifier=Modifier.fillMaxWidth(),
                    shape=MaterialTheme.shapes.medium
                )
                OutlinedButton(
                    enabled=letter.isNotBlank()&&!translating,
                    onClick={
                        translating=true
                        error=""
                        val sourceText=letter
                        scope.launch(Dispatchers.IO){
                            runCatching{marketplace.translateCoverLetter(sourceText,languageCode)}
                                .onSuccess{translated->withContext(Dispatchers.Main){
                                    originalLetter=sourceText
                                    letter=translated
                                    englishLetter=translated
                                    translating=false
                                }}
                                .onFailure{e->withContext(Dispatchers.Main){
                                    translating=false
                                    error=e.message?:"Translation failed."
                                }}
                        }
                    },
                    modifier=Modifier.fillMaxWidth()
                ){Text(if(translating) "Translating…" else "Translate to English")}
                Text("The translation will replace the text above. No second box is needed.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.large,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("Proposal Details",style=MaterialTheme.typography.titleMedium)
                Text("Experience Level",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurface)
                Box(Modifier.fillMaxWidth()){
                    OutlinedTextField(
                        value=experienceLevel,onValueChange={},readOnly=true,singleLine=true,
                        trailingIcon={Icon(Icons.Filled.ArrowDropDown,contentDescription="Choose experience level")},
                        modifier=Modifier.fillMaxWidth(),
                        shape=MaterialTheme.shapes.medium
                    )
                    Box(Modifier.matchParentSize().clickable{experienceExpanded=true})
                    DropdownMenu(expanded=experienceExpanded,onDismissRequest={experienceExpanded=false},modifier=Modifier.fillMaxWidth(0.88f)){
                        listOf("Beginner","Intermediate","Expert").forEach{item->
                            DropdownMenuItem(text={Text(item)},onClick={experienceLevel=item;experienceExpanded=false})
                        }
                    }
                }
                OutlinedTextField(
                    value=bid,onValueChange={bid=it},
                    label={Text("Your bid (USD)")},
                    singleLine=true,
                    modifier=Modifier.fillMaxWidth(),
                    shape=MaterialTheme.shapes.medium
                )
                OutlinedTextField(
                    value=days,onValueChange={days=it},
                    label={Text("Delivery time (days)")},
                    singleLine=true,
                    modifier=Modifier.fillMaxWidth(),
                    shape=MaterialTheme.shapes.medium
                )
            }
        }
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Button(enabled=valid&&!busy,onClick={
            busy=true
            error=""
            scope.launch(Dispatchers.IO){
                runCatching{
                    marketplace.createProposal(
                        j.id,
                        RemoteProposalCreate(originalLetter.ifBlank{letter}.trim(),bidMinor!!,"USD",daysValue!!,languageCode,englishLetter,experienceLevel)
                    )
                }.onSuccess{withContext(Dispatchers.Main){onSubmitted()}}
                 .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Proposal submission failed."}}
            }
        },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Submitting…" else "Send proposal")}
        TextButton(onClick=back,modifier=Modifier.fillMaxWidth()){Text("Cancel")}
    }
}

@Composable fun JobsScreen(repo:AppRepository,role:UserRole,refreshKey:Int,open:(Job)->Unit,post:()->Unit){
    var query by remember{mutableStateOf("")}
    var favoritesOnly by remember{mutableStateOf(false)}
    var statusFilter by remember{mutableStateOf("All")}
    var favoriteVersion by remember{mutableStateOf(0)}
    val all=(DemoJobs.all+repo.savedJobs()).distinctBy{it.id}
    val favoriteIds=repo.favoriteJobIds()
    val filtered=all.filter{j->
        val matchesQuery=j.title.contains(query,true)||j.skills.contains(query,true)||j.client.contains(query,true)||j.description.contains(query,true)
        matchesQuery && (!favoritesOnly || favoriteIds.contains(j.id)) && (statusFilter=="All" || j.status==statusFilter)
    }
    Column(Modifier.fillMaxSize().padding(16.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Jobs",style=MaterialTheme.typography.headlineSmall)
            if(role==UserRole.CLIENT)Button(onClick=post){Text("Post job")}
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(query,{query=it},label={Text("Search jobs, skills or clients")},modifier=Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Checkbox(checked=favoritesOnly,onCheckedChange={favoritesOnly=it})
            Text("Favorites only")
            Spacer(Modifier.weight(1f))
            Text("${favoriteIds.size} saved",style=MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            listOf("All","Open","Paused","Closed","Completed").forEach{status->
                FilterChip(selected=statusFilter==status,onClick={statusFilter=status},label={Text(status)})
            }
        }
        Spacer(Modifier.height(4.dp))
        if(filtered.isEmpty()){
            Text(if(favoritesOnly)"No favorite jobs yet." else "No jobs match your search.",style=MaterialTheme.typography.bodyMedium)
        }
        LazyColumn{items(filtered){j->
            val favorite=repo.isFavoriteJob(j.id)
            ElevatedCard(onClick={open(j)},modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Column(Modifier.padding(16.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Text(j.title,style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                        IconButton(onClick={repo.toggleFavoriteJob(j.id); favoriteVersion++}){
                            Text(if(favorite) "★" else "☆")
                        }
                    }
                    Text(j.client);Text("Budget: ${j.budget}");Text(j.skills);Text(if(j.remote)"Remote • Global" else "On-site");Text("Status: ${j.status}")
                }
            }
        }}
    }
}

@Composable fun PostJobScreen(ownerEmail:String,back:()->Unit,onSave:(Job)->Unit){
    var title by remember{mutableStateOf("")};var client by remember{mutableStateOf("")};var budget by remember{mutableStateOf("")};var skills by remember{mutableStateOf("")};var desc by remember{mutableStateOf("")};var deliverables by remember{mutableStateOf("")};var revisions by remember{mutableStateOf("")};var formats by remember{mutableStateOf("")};var reference by remember{mutableStateOf("")};var error by remember{mutableStateOf("")}
    val valid=Validation.text(title,3,120)&&Validation.text(client,2,120)&&Validation.text(budget,1,120)&&Validation.text(skills,2,500)&&Validation.text(desc,20,5000)&&Validation.text(deliverables,2,2000)&&Validation.text(revisions,2,500)&&Validation.text(formats,2,1000)&&reference.length<=2000&&ownerEmail.isNotBlank()
    Column(Modifier.fillMaxSize().padding(20.dp)){Text("Post a job",style=MaterialTheme.typography.headlineSmall);Spacer(Modifier.height(12.dp));
    OutlinedTextField(title,{title=it},label={Text("Job title (3–120 chars)")},modifier=Modifier.fillMaxWidth());OutlinedTextField(client,{client=it},label={Text("Client / company")},modifier=Modifier.fillMaxWidth());OutlinedTextField(budget,{budget=it},label={Text("Budget (USD)")},modifier=Modifier.fillMaxWidth());OutlinedTextField(skills,{skills=it},label={Text("Skills")},modifier=Modifier.fillMaxWidth());
        OutlinedTextField(desc,{desc=it},label={Text("Description (min 20 chars)")},minLines=4,modifier=Modifier.fillMaxWidth());OutlinedTextField(deliverables,{deliverables=it},label={Text("Deliverables (required)")},minLines=2,modifier=Modifier.fillMaxWidth());OutlinedTextField(revisions,{revisions=it},label={Text("Revisions included (required)")},modifier=Modifier.fillMaxWidth());OutlinedTextField(formats,{formats=it},label={Text("File formats / delivery method (required)")},modifier=Modifier.fillMaxWidth());OutlinedTextField(reference,{reference=it},label={Text("Reference / example (optional)")},modifier=Modifier.fillMaxWidth());if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error);Spacer(Modifier.height(12.dp));Button(onClick={if(valid){onSave(Job(id=(System.currentTimeMillis()%1000000).toInt(),title=title.trim(),client=client.trim(),budget=budget.trim(),skills=skills.trim(),description=desc.trim(),deliverables=deliverables.trim(),revisions=revisions.trim(),fileFormats=formats.trim(),reference=reference.trim(),ownerEmail=ownerEmail.trim()))}else error="Please complete the required fields and keep the text within the shown limits."},modifier=Modifier.fillMaxWidth()){Text("Publish job")};TextButton(onClick=back){Text("Cancel")}}
}

@Composable fun JobDetails(j:Job,role:UserRole,canManage:Boolean,canApply:Boolean,back:()->Unit,onStatusChange:(Job,String)->Unit,apply:()->Unit){
    Column(Modifier.fillMaxSize().padding(20.dp)){
        Text(j.title,style=MaterialTheme.typography.headlineSmall);Text("Client: ${j.client}");Text("Budget: ${j.budget}");Text("Skills: ${j.skills}");Text(j.description);if(j.deliverables.isNotBlank())Text("Deliverables: ${j.deliverables}");if(j.revisions.isNotBlank())Text("Revisions: ${j.revisions}");if(j.fileFormats.isNotBlank())Text("Files / delivery: ${j.fileFormats}");if(j.reference.isNotBlank())Text("Reference: ${j.reference}");Text(if(j.remote)"Remote • Global" else "On-site");Text("Status: ${j.status}")
        Spacer(Modifier.height(20.dp))
        if(role==UserRole.CLIENT && canManage){
            Text("Job controls",style=MaterialTheme.typography.titleMedium);Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                if(j.status==JobStatus.OPEN)OutlinedButton(onClick={onStatusChange(j,JobStatus.PAUSED)}){Text("Pause") }
                if(j.status==JobStatus.PAUSED)Button(onClick={onStatusChange(j,JobStatus.OPEN)}){Text("Reopen") }
                if(j.status!=JobStatus.CLOSED)TextButton(onClick={onStatusChange(j,JobStatus.CLOSED)}){Text("Close job") }
            }
        } else if(j.status==JobStatus.OPEN && role==UserRole.FREELANCER && canApply){
            Button(onClick=apply,modifier=Modifier.fillMaxWidth()){Text("Submit proposal")}
        } else if(j.status==JobStatus.OPEN && role==UserRole.FREELANCER){
            Text(if(j.ownerEmail.isBlank()) "This is a sample job. Live proposals will be enabled after backend connection." else "You already submitted a proposal for this job.")
        } else {
            Text(when {
                role==UserRole.CLIENT && !canManage -> "Only the Client who posted this job can manage it."
                j.status==JobStatus.PAUSED -> "This job is paused. New proposals are temporarily unavailable."
                j.status==JobStatus.COMPLETED -> "This job has been completed."
                else -> "This job is closed. New proposals are unavailable."
            })
        }
        TextButton(onClick=back){Text("Back")}
    }
}

@Composable fun ProposalScreen(j:Job,profile:UserProfile,back:()->Unit,onSubmit:(Proposal)->Unit){var letter by remember{mutableStateOf("")};var bid by remember{mutableStateOf("")};var delivery by remember{mutableStateOf("")};var error by remember{mutableStateOf("")};val profileReady=profile.role==UserRole.FREELANCER&&profile.name.trim().length>=2&&profile.email.isNotBlank()&&profile.capabilities.isNotBlank()&&profile.skills.isNotBlank()&&profile.skillLevels.isNotBlank();val bidValue=bid.trim().toDoubleOrNull();val valid=profileReady&&letter.trim().length in 20..2000&&bidValue!=null&&bidValue>0&&bidValue<=100000000&&delivery.trim().length in 2..120;Column(Modifier.fillMaxSize().padding(20.dp)){Text("Proposal",style=MaterialTheme.typography.headlineSmall);Text(j.title);Text("Applying as: ${profile.name.ifBlank{profile.email}}",style=MaterialTheme.typography.bodySmall);if(!profileReady)Text("Complete your freelancer profile before submitting a proposal.",color=MaterialTheme.colorScheme.error);Spacer(Modifier.height(12.dp));OutlinedTextField(letter,{letter=it},label={Text("Cover letter (20–2000 chars)")},minLines=5,modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(8.dp));OutlinedTextField(bid,{bid=it},label={Text("Your bid (USD)")},modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(8.dp));OutlinedTextField(delivery,{delivery=it},label={Text("Delivery time (2–120 chars)")},modifier=Modifier.fillMaxWidth());if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error);Spacer(Modifier.height(12.dp));Button(onClick={if(valid)onSubmit(Proposal(j.id,letter.trim(),bid.trim(),delivery.trim(),freelancerEmail=profile.email.trim(),freelancerName=profile.name.trim()))else error="Please check your profile, cover letter, bid amount and delivery time."},enabled=profileReady,modifier=Modifier.fillMaxWidth()){Text("Send proposal")};TextButton(onClick=back){Text("Cancel")}}}
@Composable fun WorkSubmissionScreen(repo:AppRepository,j:Job,back:()->Unit,onSubmit:(WorkSubmission)->Unit){
    val p=repo.profile(); var summary by remember{mutableStateOf("")};var links by remember{mutableStateOf("")};var result by remember{mutableStateOf<WorkCheckResult?>(null)};var error by remember{mutableStateOf(false)}
    Column(Modifier.fillMaxSize().padding(20.dp)){
        Text("Submit Work",style=MaterialTheme.typography.headlineSmall);Text(j.title);Text("Use the client's requirements below to check your work before submission.");Spacer(Modifier.height(10.dp))
        Text("Requirements",style=MaterialTheme.typography.titleMedium);Text(listOf(j.description,j.deliverables,j.revisions,j.fileFormats,j.reference).filter{it.isNotBlank()}.joinToString("\n"));Spacer(Modifier.height(10.dp))
        OutlinedTextField(summary,{summary=it},label={Text("Work summary / completed deliverables")},minLines=5,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(links,{links=it},label={Text("File links / delivery location (optional)")},minLines=2,modifier=Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp));Button(onClick={if(summary.isNotBlank()) result=analyzeWork(j.description+" "+j.deliverables+" "+j.fileFormats+" "+j.reference,summary) else error=true},enabled=summary.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Run work check") }
        result?.let{r->Spacer(Modifier.height(8.dp));Text("Work-check score: ${r.score}%");Text(if(r.passed)"✓ Ready to submit" else "⚠ Review missing items before submitting");if(r.missing.isNotEmpty())r.missing.take(4).forEach{Text("• $it")}}
        if(error)Text("Add a work summary before submitting.",color=MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(10.dp));Button(onClick={if(summary.isNotBlank() && result!=null)onSubmit(WorkSubmission(j.id,p.email,p.name,summary,links,result!!.score)) else error=true},enabled=summary.isNotBlank()&&result!=null,modifier=Modifier.fillMaxWidth()){Text("Submit for client review")};TextButton(onClick=back){Text("Cancel")};Text("AI work checking is guidance; final approval remains with the client.")
    }
}
@Composable
fun CoursesScreen(){
    val context=LocalContext.current
    val config=remember{RuntimeBackendConfig.current()}
    val tokenStore=remember{TokenStore(context.applicationContext)}
    val repo=remember(config){if(config.isConfigured()) RemoteCourseRepository(SecureApiClient(config)){tokenStore.readAccessToken()} else null}
    var courses by remember{mutableStateOf<List<RemoteCourse>>(emptyList())}
    var enrollments by remember{mutableStateOf<List<RemoteEnrollment>>(emptyList())}
    var selected by remember{mutableStateOf<RemoteCourse?>(null)}
    var loading by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    fun reload(){
        val remote=repo ?: return
        loading=true; error=""
        scope.launch{runCatching{withContext(Dispatchers.IO){remote.listCourses() to remote.myCourses()}}
            .onSuccess{(items,enrolled)->courses=items;enrollments=enrolled}
            .onFailure{error=it.message?:"Unable to load courses."}
            .also{loading=false}}
    }
    LaunchedEffect(repo){reload()}
    if(selected!=null){
        CourseDetailsScreen(selected!!,enrollments.any{it.courseId==selected!!.id},repo,{selected=null}){enrollment->enrollments=enrollments+enrollment;selected=null}
        return
    }
    Column(Modifier.fillMaxSize().padding(16.dp)){
        Text("Courses",style=MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        if(repo==null){Text("Production learning backend is not configured yet. Courses remain disabled until the real backend is supplied.",color=MaterialTheme.colorScheme.error);return@Column}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        if(loading)CircularProgressIndicator()
        if(courses.isEmpty()&&!loading)Text("No published courses are available yet.")
        LazyColumn(Modifier.weight(1f)){items(courses){course->
            ElevatedCard(onClick={selected=course},modifier=Modifier.fillMaxWidth().padding(vertical=6.dp)){
                Column(Modifier.padding(16.dp)){
                    Text(course.title,style=MaterialTheme.typography.titleMedium)
                    if(course.description.isNotBlank())Text(course.description,maxLines=3)
                    Text(if(course.priceMinor==0L)"Free" else "${course.priceMinor/100.0} ${course.currency}")
                    Text("${course.lessonCount} lessons${if(course.instructorName.isNotBlank())" • ${course.instructorName}" else ""}")
                    if(enrollments.any{it.courseId==course.id})Text("Enrolled",style=MaterialTheme.typography.labelLarge)
                }
            }
        }}
        TextButton(onClick={reload() },enabled=!loading){Text("Refresh courses")}
    }
}

@Composable
private fun CourseDetailsScreen(course:RemoteCourse,enrolled:Boolean,repo:RemoteCourseRepository?,back:()->Unit,onEnrolled:(RemoteEnrollment)->Unit){
    val context=LocalContext.current
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var checkout by remember{mutableStateOf<RemoteCheckoutSession?>(null)}
    var paymentStatus by remember{mutableStateOf<RemoteCheckoutStatus?>(null)}
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(20.dp)){
        Text(course.title,style=MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        if(course.description.isNotBlank())Text(course.description)
        Spacer(Modifier.height(8.dp))
        Text("Access: ${course.access}")
        Text("Price: ${if(course.priceMinor==0L)"Free" else "${course.priceMinor/100.0} ${course.currency}"}")
        Text("Lessons: ${course.lessonCount}")
        if(course.instructorName.isNotBlank())Text("Instructor: ${course.instructorName}")
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
        if(enrolled) Text("You are enrolled in this course.") else Button(enabled=!busy&&repo!=null,onClick={
            busy=true;error=""
            scope.launch{
                if(course.priceMinor==0L){
                    runCatching{withContext(Dispatchers.IO){repo!!.enroll(course.id)}}
                        .onSuccess{onEnrolled(it)}.onFailure{error=it.message?:"Enrollment failed."}
                }else{
                    runCatching{withContext(Dispatchers.IO){repo!!.startCourseCheckout(course.id)}}
                        .onSuccess{session->
                            runCatching{if (!com.freelancehub.app.security.CheckoutSecurityRules.isSafeExternalCheckoutUrl(session.checkoutUrl)) {
                                error="Secure checkout returned an unsafe URL."
                            } else {
                                checkout=session
                                paymentStatus=null
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.checkoutUrl)))
                            }}
                                .onFailure{error="Secure checkout could not be opened."}
                        }.onFailure{error=it.message?:"Unable to start secure checkout."}
                }
                busy=false
            }
        },modifier=Modifier.fillMaxWidth()){Text(if(busy)"Please wait…" else if(course.priceMinor==0L)"Enroll free" else "Continue to secure checkout")}
        checkout?.let { session ->
            Spacer(Modifier.height(10.dp))
            Text("Checkout session: ${session.checkoutId}",style=MaterialTheme.typography.bodySmall)
            
Button(
    enabled = !busy,
    onClick = {
        busy = true
        error = ""
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    repo!!.checkoutStatus(session.checkoutId)
                }
            }.onSuccess { status ->
                paymentStatus = status
                if (status.paid) {
                    error = "Payment verified. Refreshing your enrollment…"
                    runCatching {
                        withContext(Dispatchers.IO) {
                            repo!!.myCourses()
                        }
                    }.onSuccess { list ->
                        list.firstOrNull { it.courseId == course.id }
                            ?.let { onEnrolled(it) }
                    }.onFailure {
                        error = it.message ?: "Unable to refresh enrollment."
                    }
                } else {
                    error = "Payment status: ${status.status}. Access is granted only after backend verification."
                }
            }.onFailure {
                error = it.message ?: "Unable to verify payment status."
            }.also {
                busy = false
            }
        }
    },
    modifier = Modifier.fillMaxWidth()
) {
    Text(if (busy) "Checking payment…" else "Refresh payment status")
}

            paymentStatus?.let{Text("Payment status: ${it.status}",style=MaterialTheme.typography.bodySmall)}
        }
        Text("Paid-course access is granted only by the production backend after verified payment; the APK never unlocks paid content locally.",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick=back){Text("Back")}
    }
}

@Composable
fun RemoteCommunicationScreen(
    role: UserRole,
    initialConversationId: String? = null,
    onBack: (() -> Unit)? = null,
    onConversationOpenChange: ((Boolean) -> Unit)? = null,
    onOpenParticipantProfile: ((String, UserRole, String, android.graphics.Bitmap?, String, String?) -> Unit)? = null
){
    val context = LocalContext.current
    val composerFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val config = remember { RuntimeBackendConfig.current() }
    val tokenStore = remember { TokenStore(context.applicationContext) }
    val repo = remember(config) {
        if (config.isConfigured()) RemoteCommunicationRepository(
            SecureApiClient(config)
        ) { tokenStore.readAccessToken() } else null
    }
    val accountRepo = remember(config) {
        if (config.isConfigured()) RemoteAccountRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    val presenceRepo = remember(config) {
        if (config.isConfigured()) RemotePresenceRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    val marketplaceRepo = remember(config) {
        if (config.isConfigured()) RemoteMarketplaceRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    val callRepo = remember(config) {
        if (config.isConfigured()) InAppCallRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    var participantPresence by remember { mutableStateOf<RemoteUserPresence?>(null) }
    var presenceClock by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            presenceClock = android.os.SystemClock.elapsedRealtime()
        }
    }
    var myUserId by remember {
        mutableStateOf(runCatching {
            val payload = tokenStore.readAccessToken()?.split(".")?.getOrNull(1)
            val decoded = android.util.Base64.decode(
                payload,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
            )
            org.json.JSONObject(String(decoded, Charsets.UTF_8)).optString("sub")
        }.getOrDefault(""))
    }
    var participantProfile by remember { mutableStateOf<RemotePublicProfile?>(null) }
    val inboxPhotoCache = remember(myUserId) {
        context.getSharedPreferences("freelance_hub_inbox_photos_$myUserId", android.content.Context.MODE_PRIVATE)
    }
    fun decodeCachedInboxPhoto(key: String): android.graphics.Bitmap? = runCatching {
        val encoded = inboxPhotoCache.getString(key, null) ?: return@runCatching null
        val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
    fun cacheInboxPhoto(key: String, bitmap: android.graphics.Bitmap) {
        runCatching {
            val output = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, output)
            inboxPhotoCache.edit().putString(key, android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)).apply()
        }
    }
    var participantPhoto by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var conversationPhotos by remember { mutableStateOf<Map<String, android.graphics.Bitmap>>(emptyMap()) }
    var resolvedParticipantNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val inboxConversationCache = remember(myUserId) {
        context.getSharedPreferences(
            "freelance_hub_inbox_conversations_$myUserId",
            android.content.Context.MODE_PRIVATE
        )
    }
    fun readInboxConversationCache(): List<RemoteConversation> = runCatching {
        val raw = inboxConversationCache.getString("items", null) ?: return@runCatching emptyList()
        val array = org.json.JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                add(RemoteConversation(
                    id = id,
                    jobId = item.optString("jobId"),
                    participantId = item.optString("participantId"),
                    participantName = item.optString("participantName"),
                    lastMessage = item.optString("lastMessage"),
                    lastMessageAt = item.optString("lastMessageAt"),
                    unreadCount = item.optInt("unreadCount"),
                    messageCount = item.optInt("messageCount"),
                    participantPhotoPath = item.optString("participantPhotoPath")
                        .takeIf { it.isNotBlank() && it != "null" }
                ))
            }
        }
    }.getOrDefault(emptyList())
    fun cacheInboxConversations(items: List<RemoteConversation>) {
        runCatching {
            val array = org.json.JSONArray()
            items.forEach { item ->
                array.put(org.json.JSONObject().apply {
                    put("id", item.id)
                    put("jobId", item.jobId)
                    put("participantId", item.participantId)
                    put("participantName", item.participantName)
                    put("lastMessage", item.lastMessage)
                    put("lastMessageAt", item.lastMessageAt)
                    put("unreadCount", item.unreadCount)
                    put("messageCount", item.messageCount)
                    put("participantPhotoPath", item.participantPhotoPath ?: "")
                })
            }
            inboxConversationCache.edit().putString("items", array.toString()).apply()
        }
    }
    var conversations by remember(myUserId) {
        mutableStateOf(readInboxConversationCache())
    }
    LaunchedEffect(conversations, myUserId) {
        val cachedPhotos = withContext(Dispatchers.IO) {
            conversations.mapNotNull { item ->
                decodeCachedInboxPhoto("inbox_${item.id}")?.let { item.id to it }
            }.toMap()
        }
        if (cachedPhotos.isNotEmpty()) conversationPhotos = conversationPhotos + cachedPhotos
    }
    var inboxSearchQuery by remember { mutableStateOf("") }
    var inboxMessageSearchResults by remember { mutableStateOf<List<RemoteCommunicationRepository.InboxMessageSearchResult>>(emptyList()) }
    var inboxMessageSearchBusy by remember { mutableStateOf(false) }
    var inboxPreferences by remember { mutableStateOf<Map<String, Pair<Boolean, Boolean>>>(emptyMap()) }
    var archivedConversationIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showArchivedConversations by remember { mutableStateOf(false) }
    var inboxPreferenceBusy by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selected by remember { mutableStateOf<RemoteConversation?>(null) }
    var selectedContract by remember { mutableStateOf<RemoteContract?>(null) }
    val chatContractCache = remember(myUserId) {
        context.getSharedPreferences("freelance_hub_chat_contracts_$myUserId", android.content.Context.MODE_PRIVATE)
    }
    var cachedSelectedContractId by remember(selected?.jobId, myUserId) {
        mutableStateOf(selected?.jobId?.let { chatContractCache.getString(it, null) })
    }
    val timelineContractId = selectedContract?.id ?: cachedSelectedContractId
    data class ChatTimelineEntry(
        val sortTime: Long,
        val message: RemoteMessage? = null,
        val call: InAppCallRepository.CallSession? = null
    )
    fun timelineTimestamp(value: String): Long = runCatching {
        java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli()
    }.getOrElse {
        runCatching { java.time.Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
    }
    val callHistoryCache = remember(myUserId) {
        context.getSharedPreferences("freelance_hub_call_history_$myUserId", android.content.Context.MODE_PRIVATE)
    }
    fun readCachedCallHistory(): List<InAppCallRepository.CallSession> = runCatching {
        val raw = callHistoryCache.getString("items", null) ?: return@runCatching emptyList()
        val array = org.json.JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isNotBlank()) add(InAppCallRepository.CallSession(
                    id = id,
                    contractId = item.optString("contractId"),
                    callerId = item.optString("callerId"),
                    recipientId = item.optString("recipientId"),
                    mediaType = item.optString("mediaType"),
                    status = item.optString("status"),
                    expiresAt = item.optString("expiresAt"),
                    createdAt = item.optString("createdAt"),
                    acceptedAt = item.optString("acceptedAt").takeIf { it.isNotBlank() },
                    endedAt = item.optString("endedAt").takeIf { it.isNotBlank() }
                ))
            }
        }
    }.getOrDefault(emptyList())
    fun cacheCallHistory(items: List<InAppCallRepository.CallSession>) {
        runCatching {
            val array = org.json.JSONArray()
            items.take(50).forEach { call ->
                array.put(org.json.JSONObject().apply {
                    put("id", call.id); put("contractId", call.contractId)
                    put("callerId", call.callerId); put("recipientId", call.recipientId)
                    put("mediaType", call.mediaType); put("status", call.status)
                    put("expiresAt", call.expiresAt); put("createdAt", call.createdAt)
                    put("acceptedAt", call.acceptedAt ?: ""); put("endedAt", call.endedAt ?: "")
                })
            }
            callHistoryCache.edit().putString("items", array.toString()).apply()
        }
    }
    var callSessions by remember(myUserId) {
        mutableStateOf(readCachedCallHistory())
    }
    val chatMessageCache = remember(myUserId) {
        context.getSharedPreferences("freelance_hub_chat_messages_$myUserId", android.content.Context.MODE_PRIVATE)
    }
    fun readCachedChatMessages(conversationId: String): List<RemoteMessage> = runCatching {
        val raw = chatMessageCache.getString(conversationId, null) ?: return@runCatching emptyList()
        val array = org.json.JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val reactionJson = item.optJSONObject("reactions") ?: org.json.JSONObject()
                val reactions = buildMap {
                    val keys = reactionJson.keys()
                    while (keys.hasNext()) { val key = keys.next(); put(key, reactionJson.optInt(key)) }
                }
                val attachmentJson = item.optJSONArray("attachments") ?: org.json.JSONArray()
                val attachments = (0 until attachmentJson.length()).mapNotNull { attachmentIndex ->
                    val attachment = attachmentJson.optJSONObject(attachmentIndex) ?: return@mapNotNull null
                    RemoteMessageAttachment(
                        attachment.optString("id"), attachment.optString("fileName"),
                        attachment.optString("mimeType"), attachment.optLong("sizeBytes"),
                        attachment.optString("storagePath"), attachment.optString("createdAt")
                    )
                }
                val id = item.optString("id")
                if (id.isNotBlank()) add(RemoteMessage(
                    id = id, conversationId = item.optString("conversationId"),
                    senderId = item.optString("senderId"), senderName = item.optString("senderName"),
                    body = item.optString("body"), createdAt = item.optString("createdAt"),
                    read = item.optBoolean("read"), deleted = item.optBoolean("deleted"),
                    replyToMessageId = item.optString("replyToMessageId").takeIf { it.isNotBlank() },
                    reactions = reactions, editedAt = item.optString("editedAt").takeIf { it.isNotBlank() },
                    attachments = attachments
                ))
            }
        }
    }.getOrDefault(emptyList())
    fun cacheChatMessages(conversationId: String, items: List<RemoteMessage>) {
        runCatching {
            val array = org.json.JSONArray()
            items.takeLast(200).forEach { message ->
                val reactions = org.json.JSONObject()
                message.reactions.forEach { (emoji, count) -> reactions.put(emoji, count) }
                val attachments = org.json.JSONArray()
                message.attachments.forEach { attachment ->
                    attachments.put(org.json.JSONObject().apply {
                        put("id", attachment.id); put("fileName", attachment.fileName)
                        put("mimeType", attachment.mimeType); put("sizeBytes", attachment.sizeBytes)
                        put("storagePath", attachment.storagePath); put("createdAt", attachment.createdAt)
                    })
                }
                array.put(org.json.JSONObject().apply {
                    put("id", message.id); put("conversationId", message.conversationId)
                    put("senderId", message.senderId); put("senderName", message.senderName)
                    put("body", message.body); put("createdAt", message.createdAt)
                    put("read", message.read); put("deleted", message.deleted)
                    put("replyToMessageId", message.replyToMessageId ?: "")
                    put("reactions", reactions); put("editedAt", message.editedAt ?: "")
                    put("attachments", attachments)
                })
            }
            chatMessageCache.edit().putString(conversationId, array.toString()).apply()
        }
    }
    var messages by remember(selected?.id, myUserId) {
        mutableStateOf(selected?.let { readCachedChatMessages(it.id) } ?: emptyList())
    }
    val messageLanguagePreferences = remember {
        context.getSharedPreferences("freelance_hub_preferences", android.content.Context.MODE_PRIVATE)
    }
    var readLanguageCode by remember {
        val savedCode = messageLanguagePreferences.getString("message_read_language", null)
        mutableStateOf(
            savedCode?.takeIf { it in MessageTranslator.supportedLanguageCodes && it != "en" }
                ?: java.util.Locale.getDefault().language
                    .takeIf { it in MessageTranslator.supportedLanguageCodes && it != "en" }
                ?: "bn"
        )
    }
    var translatedMessages by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var translatingMessageIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var clientFirstMessageSent by remember { mutableStateOf(false) }
    var clientFirstMessageCheckComplete by remember { mutableStateOf(role != UserRole.FREELANCER) }
    var scrollToLatestRequested by remember { mutableStateOf(false) }
    var body by remember { mutableStateOf("") }
    var messageActionTarget by remember { mutableStateOf<RemoteMessage?>(null) }
    var showMessageLanguageDialog by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<RemoteMessage?>(null) }
    var editBody by remember { mutableStateOf("") }
    var pendingAttachmentBytes by remember { mutableStateOf<ByteArray?>(null) }
    var showFilesLinks by remember { mutableStateOf(false) }
    var conversationFiles by remember { mutableStateOf<List<RemoteMessageAttachment>>(emptyList()) }
    var filesLinksLoading by remember { mutableStateOf(false) }
    var filesLinksQuery by remember { mutableStateOf("") }
    var filesLinksType by remember { mutableStateOf("All") }
    var attachmentConversationId by remember { mutableStateOf<String?>(null) }
    var replyTarget by remember { mutableStateOf<RemoteMessage?>(null) }
    var messageActionBusy by remember { mutableStateOf(false) }
    var showAllReactionEmojis by remember(messageActionTarget?.id) { mutableStateOf(false) }
    var reactionEmojiCategory by remember(messageActionTarget?.id) { mutableStateOf("All") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reportTarget by remember { mutableStateOf<RemoteConversation?>(null) }
    var reportCategory by remember { mutableStateOf("other") }
    var reportCategoryExpanded by remember { mutableStateOf(false) }
    var reportDescription by remember { mutableStateOf("") }
    var reporting by remember { mutableStateOf(false) }
    val protectionRepo = remember(config) {
        if (config.isConfigured()) RemoteProtectionRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    // Use a stable cancellable scope instead of rememberCoroutineScope: a late Activity-result callback
    // may retain this screen's callback after composition disposal. Launching into this cancelled scope
    // is harmless and cannot throw the Compose "coroutine scope left the composition" exception.
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    DisposableEffect(scope) {
        onDispose { scope.cancel() }
    }
    // Activity-result callbacks can arrive after this screen has left composition.
    // Never launch work through a disposed rememberCoroutineScope.
    val screenActive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) {
        screenActive.set(true)
        onDispose { screenActive.set(false) }
    }
    val saveAttachmentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val bytes = pendingAttachmentBytes
        if (screenActive.get() && uri != null && bytes != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ?: throw IllegalStateException("Unable to save the downloaded file.")
                    }
                }.onFailure { error = it.message ?: "Unable to save attachment." }
                pendingAttachmentBytes = null
            }
        } else {
            pendingAttachmentBytes = null
        }
    }
    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val conversationId = attachmentConversationId
        if (screenActive.get() && uri != null && conversationId != null && !sending) {
            sending = true
            error = ""
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri)
                            ?: throw IllegalArgumentException("The selected file type could not be identified.")
                        val name = context.contentResolver.query(
                            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null, null, null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        } ?: "attachment"
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("Unable to read the selected file.")
                        val output = java.io.ByteArrayOutputStream()
                        input.use { stream ->
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 20 * 1024 * 1024) { "Files must be 20 MB or smaller." }
                                output.write(buffer, 0, count)
                            }
                        }
                        Triple(name, mime, output.toByteArray())
                    }
                    val sent = withContext(Dispatchers.IO) {
                        requireNotNull(repo).sendFileMessage(conversationId, file.first, file.second, file.third)
                    }
                    val mergedSentMessages = LinkedHashMap<String, RemoteMessage>()
                    messages.forEach { mergedSentMessages[it.id] = it }
                    mergedSentMessages[sent.id] = sent
                    messages = mergedSentMessages.values.sortedBy { timelineTimestamp(it.createdAt) }
                    scrollToLatestRequested = true
                    runCatching {
                        withContext(Dispatchers.IO) { requireNotNull(repo).listMessages(conversationId) }
                    }.onSuccess { messages = it }
                    runCatching {
                        withContext(Dispatchers.IO) { requireNotNull(repo).listConversations() }
                    }.onSuccess { conversations = it; cacheInboxConversations(it) }
                } catch (failure: Throwable) {
                    error = failure.message ?: "Unable to send attachment."
                } finally {
                    sending = false
                }
            }

        }
    }

    LaunchedEffect(accountRepo) {
        val account = accountRepo ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { account.currentUser() } }
            .onSuccess { myUserId = it.id }
    }

    // Only show call actions for the other participant on an active contract.
    LaunchedEffect(selected?.id, selected?.jobId, selected?.participantId, myUserId, marketplaceRepo) {
        selectedContract = null
        val conversation = selected ?: return@LaunchedEffect
        if (conversation.jobId.isBlank() || myUserId.isBlank()) return@LaunchedEffect
        val marketplace = marketplaceRepo ?: return@LaunchedEffect
        runCatching {
            withContext(Dispatchers.IO) { marketplace.getContractForJob(conversation.jobId) }
        }.onSuccess { contract ->
            val validContract = contract?.takeIf {
                (it.clientId == myUserId || it.freelancerId == myUserId) &&
                    (it.clientId == conversation.participantId || it.freelancerId == conversation.participantId)
            }
            selectedContract = validContract
            if (validContract != null) {
                cachedSelectedContractId = validContract.id
                chatContractCache.edit().putString(conversation.jobId, validContract.id).apply()
            }
        }.onFailure { selectedContract = null }
    }

    // Render call sessions as timeline events for both participants.
    LaunchedEffect(selected?.id, myUserId, callRepo) {
        if (selected == null) return@LaunchedEffect
        val userId = myUserId.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val calls = callRepo ?: return@LaunchedEffect
        // Keep the locally cached call timeline visible immediately; refresh it silently.
        while (true) {
            runCatching { withContext(Dispatchers.IO) { calls.listCallHistory(userId, 50) } }
                .onSuccess { history ->
                    val refreshed = history.sortedBy { it.createdAt }
                    callSessions = refreshed
                    cacheCallHistory(refreshed)
                }
            delay(5_000L)
        }
    }

    // Load conversations first so the inbox opens without waiting for profile images.
    // Photos are fetched quietly in the background; no photo-loading indicator is shown.
    LaunchedEffect(repo, initialConversationId) {
        if (repo == null) return@LaunchedEffect
        MessageTranslator.prepareForBengali()
        error = ""
        runCatching { withContext(Dispatchers.IO) { repo.listConversations() } }
            .onSuccess { loadedConversations ->
                conversations = loadedConversations
                cacheInboxConversations(loadedConversations)
                runCatching { withContext(Dispatchers.IO) { repo.listConversationPreferences() } }
                    .onSuccess { inboxPreferences = it }
                runCatching { withContext(Dispatchers.IO) { repo.listArchivedConversationIds() } }
                    .onSuccess { archivedConversationIds = it }
                if (!initialConversationId.isNullOrBlank()) {
                    selected = loadedConversations.firstOrNull { it.id == initialConversationId }
                    if (selected == null) error = "That conversation is not available for this account."
                }
            }
            .onFailure {
                if (it !is kotlinx.coroutines.CancellationException) error = it.message ?: "Unable to load communication data."
            }
    }

    // Keep the inbox list current while it is visible; never refresh it over an open chat.
    LaunchedEffect(selected?.id, repo) {
        if (selected != null) return@LaunchedEffect
        val remote = repo ?: return@LaunchedEffect
        while (true) {
            delay(5_000L)
            runCatching { withContext(Dispatchers.IO) { remote.listConversations() } }
                .onSuccess { conversations = it; cacheInboxConversations(it) }
                .onFailure {
                    if (it !is kotlinx.coroutines.CancellationException && conversations.isEmpty()) {
                        error = it.message ?: "Unable to refresh conversations."
                    }
                }
        }
    }

    // Resolve missing/UUID participant labels through the existing public-profile RPC.
    // Only fetch rows whose RPC label is unusable; do not expose account IDs in the UI.
    LaunchedEffect(conversations, accountRepo) {
        val account = accountRepo ?: return@LaunchedEffect
        val unresolved = conversations.filter { conversation ->
            val label = conversation.participantName.trim()
            label.isBlank() || label.matches(Regex("(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))
        }
        if (unresolved.isEmpty()) return@LaunchedEffect
        val resolved = withContext(Dispatchers.IO) {
            coroutineScope {
                unresolved.map { conversation ->
                    async {
                        runCatching { account.getPublicProfile(conversation.participantId) }
                            .getOrNull()?.displayName?.trim()?.takeIf { it.isNotBlank() }
                            ?.let { conversation.participantId to it }
                    }
                }.mapNotNull { it.await() }.toMap()
            }
        }
        if (resolved.isNotEmpty()) resolvedParticipantNames = resolvedParticipantNames + resolved
    }

    // Fetch inbox photos separately after the conversation rows are already visible.
    LaunchedEffect(conversations, accountRepo) {
        val account = accountRepo ?: return@LaunchedEffect
        val pending = conversations.filter {
            !it.participantPhotoPath.isNullOrBlank() && !conversationPhotos.containsKey(it.id)
        }
        if (pending.isEmpty()) return@LaunchedEffect
        val photos = withContext(Dispatchers.IO) {
            coroutineScope {
                pending.map { conversation ->
                    async {
                        val path = conversation.participantPhotoPath ?: return@async null
                        val bitmap = runCatching {
                            val bytes = account.downloadProfilePhoto(path)
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                        bitmap?.let {
                    cacheInboxPhoto("inbox_${conversation.id}", it)
                    conversation.id to it
                }
                    }
                }.mapNotNull { it.await() }.toMap()
            }
        }
        if (photos.isNotEmpty()) conversationPhotos = conversationPhotos + photos
    }

    LaunchedEffect(selected?.id, messages, myUserId) {
        val conversationId = selected?.id ?: return@LaunchedEffect
        if (messages.isNotEmpty()) cacheChatMessages(conversationId, messages)
    }

    LaunchedEffect(selected?.id) {
        translatedMessages = emptyMap()
        translatingMessageIds = emptySet()
    }

    var timeVisibleForMessageId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selected?.id, accountRepo) {
        participantProfile = null
        participantPhoto = selected?.let { decodeCachedInboxPhoto("chat_${it.id}") }
        timeVisibleForMessageId = null
        val conversation = selected ?: return@LaunchedEffect
        val path = conversation.participantPhotoPath?.takeIf { it.isNotBlank() }
            ?: return@LaunchedEffect
        val account = accountRepo ?: return@LaunchedEffect
        val refreshedPhoto = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = account.downloadProfilePhoto(path)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
        if (refreshedPhoto != null && selected?.id == conversation.id) {
            participantPhoto = refreshedPhoto
            cacheInboxPhoto("chat_${conversation.id}", refreshedPhoto)
            conversationPhotos = conversationPhotos + (conversation.id to refreshedPhoto)
        }
    }

    LaunchedEffect(selected?.id) { onConversationOpenChange?.invoke(selected != null) }

    LaunchedEffect(selected?.id, presenceRepo) {
        val conversation = selected
        val remotePresence = presenceRepo
        participantPresence = null
        if (conversation == null || remotePresence == null) return@LaunchedEffect
        while (true) {
            runCatching {
                withContext(Dispatchers.IO) {
                    remotePresence.getConversationPresence(conversation.id)
                }
            }.onSuccess {
                participantPresence = it
            }.onFailure {
                participantPresence = RemoteUserPresence(isOnline = false, lastSeenAt = null, serverNowAt = null, receivedElapsedRealtimeMs = android.os.SystemClock.elapsedRealtime())
            }
            delay(5_000L)
        }
    }

    // Keep the open conversation live without requiring the user to leave and re-enter.
    // Poll the latest server state every 2.5 seconds; this also refreshes edits and deletions.
    LaunchedEffect(selected?.id, repo) {
        val conversation = selected ?: return@LaunchedEffect
        val remote = repo ?: return@LaunchedEffect
        var firstLoad = true
        while (true) {
            runCatching {
                withContext(Dispatchers.IO) {
                    // Render the newest page first so the first chat frame is already at
                    // the latest message. Older history is fetched in the background below.
                    remote.listRecentMessages(conversation.id)
                }
            }.onSuccess { loaded ->
                // Merge server refreshes with messages already accepted from the send response.
                // This prevents a slower/stale polling response from erasing a just-sent message.
                val mergedById = LinkedHashMap<String, RemoteMessage>()
                messages.forEach { mergedById[it.id] = it }
                loaded.forEach { incoming ->
                    val previous = mergedById[incoming.id]
                    mergedById[incoming.id] = if (previous == null) incoming else incoming.copy(
                        reactions = (previous.reactions.keys + incoming.reactions.keys).associateWith { emoji ->
                            maxOf(previous.reactions[emoji] ?: 0, incoming.reactions[emoji] ?: 0)
                        }
                    )
                }
                val refreshedTimeline = mergedById.values.sortedBy { timelineTimestamp(it.createdAt) }
                val latestChanged = refreshedTimeline.lastOrNull()?.id != messages.lastOrNull()?.id
                // reverseLayout with the newest entry at index 0 must open at the latest message.
                // Request the initial position after the first server response is rendered.
                // Cached messages already start at the newest item in reverseLayout.
                // Only reposition when a genuinely newer message arrives; the initial
                // refresh must not cause the visible list to jump after opening chat.
                if (latestChanged) scrollToLatestRequested = true
                messages = refreshedTimeline
                if (firstLoad) {
                    firstLoad = false
                    // Keep the latest page visible immediately, then expand history quietly.
                    launch {
                        val fullHistory = runCatching {
                            withContext(Dispatchers.IO) { remote.listMessages(conversation.id) }
                        }.getOrNull()
                        if (fullHistory != null && selected?.id == conversation.id) {
                            val expandedById = LinkedHashMap<String, RemoteMessage>()
                            messages.forEach { expandedById[it.id] = it }
                            fullHistory.forEach { incoming ->
                                val previous = expandedById[incoming.id]
                                expandedById[incoming.id] = if (previous == null) incoming else incoming.copy(
                                    reactions = (previous.reactions.keys + incoming.reactions.keys).associateWith { emoji ->
                                        maxOf(previous.reactions[emoji] ?: 0, incoming.reactions[emoji] ?: 0)
                                    }
                                )
                            }
                            messages = expandedById.values.sortedBy { timelineTimestamp(it.createdAt) }
                        }
                    }
                }

                // Newly received messages are marked read while the conversation stays open.
                if (loaded.any { it.senderId != myUserId && !it.read }) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            remote.markConversationMessagesRead(conversation.id)
                            remote.listRecentMessages(conversation.id)
                        }
                    }.onSuccess { refreshed ->
                        val mergedAfterRead = LinkedHashMap<String, RemoteMessage>()
                        messages.forEach { mergedAfterRead[it.id] = it }
                        refreshed.forEach { incoming ->
                            val previous = mergedAfterRead[incoming.id]
                            mergedAfterRead[incoming.id] = if (previous == null) incoming else incoming.copy(
                                reactions = (previous.reactions.keys + incoming.reactions.keys).associateWith { emoji ->
                                    maxOf(previous.reactions[emoji] ?: 0, incoming.reactions[emoji] ?: 0)
                                }
                            )
                        }
                        messages = mergedAfterRead.values.sortedBy { timelineTimestamp(it.createdAt) }
                        runCatching { withContext(Dispatchers.IO) { remote.listConversations() } }
                            .onSuccess { conversations = it; cacheInboxConversations(it) }
                    }.onFailure {
                        // Leaving this LaunchedEffect when Chat closes cancels its work.
                        // Do not turn that normal composition cancellation into the red Inbox error banner.
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        error = it.message ?: "Unable to update message read status."
                    }
                }
            }.onFailure {
                if (firstLoad && it !is kotlinx.coroutines.CancellationException) error = it.message ?: "Unable to load messages."
            }
            delay(2_500L)
        }
    }

    // Check the actual oldest server message; the visible latest-50 page may not include it.
    LaunchedEffect(selected?.id, role, repo) {
        val conversation = selected
        val remote = repo
        clientFirstMessageSent = false
        clientFirstMessageCheckComplete = role != UserRole.FREELANCER
        if (conversation != null && remote != null && role == UserRole.FREELANCER) {
            runCatching {
                withContext(Dispatchers.IO) {
                    remote.hasClientSentFirstMessage(conversation.id, conversation.participantId)
                }
            }.onSuccess {
                clientFirstMessageSent = it
                clientFirstMessageCheckComplete = true
            }.onFailure {
                if (it !is kotlinx.coroutines.CancellationException) error = it.message ?: "Unable to verify the client's first message."
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (selected == null) {
            Spacer(Modifier.height(4.dp))
        } else {
            val conversationHeader = selected!!
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                TextButton(onClick = {
                    if (onBack != null) onBack() else {
                        selected = null
                        messages = emptyList()
                        body = ""
                        replyTarget = null
                    }
                }) { Text("‹", color = androidx.compose.ui.graphics.Color(0xFF246BFD), fontSize = 34.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
                Spacer(Modifier.width(6.dp))
                if (participantPhoto != null) {
                    androidx.compose.foundation.Image(
                        bitmap = participantPhoto!!.asImageBitmap(),
                        contentDescription = "Profile photo",
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(42.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable { onOpenParticipantProfile?.invoke(conversationHeader.participantId, if (role == UserRole.CLIENT) UserRole.FREELANCER else UserRole.CLIENT, conversationHeader.participantName, participantPhoto, conversationHeader.id, conversationHeader.id) }
                    )
                } else {
                    Surface(
                        shape = androidx.compose.foundation.shape.CircleShape,
                        color = androidx.compose.ui.graphics.Color(0xFFE3EAF5),
                        modifier = Modifier.size(42.dp).clickable {
                            onOpenParticipantProfile?.invoke(
                                conversationHeader.participantId,
                                if (role == UserRole.CLIENT) UserRole.FREELANCER else UserRole.CLIENT,
                                conversationHeader.participantName,
                                participantPhoto,
                                conversationHeader.id,
                                conversationHeader.id
                            )
                        }
                    ) {
                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                            Text(conversationHeader.participantName.firstOrNull()?.uppercase() ?: "U")
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f).clickable {
                    onOpenParticipantProfile?.invoke(
                        conversationHeader.participantId,
                        if (role == UserRole.CLIENT) UserRole.FREELANCER else UserRole.CLIENT,
                        conversationHeader.participantName,
                        participantPhoto,
                        conversationHeader.id,
                        conversationHeader.id
                    )
                }) {
                    Text(
                        participantProfile?.displayName?.ifBlank { "Freelance Hub member" }
                            ?: resolvedParticipantNames[conversationHeader.participantId]
                            ?: conversationHeader.participantName.takeUnless { it.matches(Regex("(?i)^[0-9a-f-]{36}$")) }?.ifBlank { "Freelance Hub member" }
                            ?: "Freelance Hub member",
                        color = androidx.compose.ui.graphics.Color(0xFF102A56),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    )
                    if (participantPresence != null) {
                        Text(
                            formatPresenceStatus(participantPresence, presenceClock),
                            color = if (participantPresence?.isOnline == true)
                                androidx.compose.ui.graphics.Color(0xFF16834A)
                            else androidx.compose.ui.graphics.Color(0xFF718096),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                IconButton(onClick = { filesLinksQuery = ""; filesLinksType = "All"; showFilesLinks = true }) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Files and links", tint = androidx.compose.ui.graphics.Color(0xFF246BFD))
                }
                if (selectedContract?.status == "active") {
                    IconButton(onClick = {
                        context.startActivity(
                            InAppCallActivity.outgoingIntent(
                                context, selectedContract!!.id, conversationHeader.participantName,
                                "audio", conversationHeader.id
                            )
                        )
                    }) {
                        Icon(Icons.Filled.Call, contentDescription = "Start audio call",
                            tint = androidx.compose.ui.graphics.Color(0xFF246BFD))
                    }
                    IconButton(onClick = {
                        context.startActivity(
                            InAppCallActivity.outgoingIntent(
                                context, selectedContract!!.id, conversationHeader.participantName,
                                "video", conversationHeader.id
                            )
                        )
                    }) {
                        Icon(Icons.Filled.Videocam, contentDescription = "Start video call",
                            tint = androidx.compose.ui.graphics.Color(0xFF246BFD))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (repo == null) {
            Text("Production backend is not configured. Remote communication is disabled.", color = MaterialTheme.colorScheme.error)
            return@Column
        }
        if (error.isNotBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = androidx.compose.ui.graphics.Color(0xFFFFF1F0),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
            ) {
                Text(error, modifier = Modifier.padding(12.dp), color = androidx.compose.ui.graphics.Color(0xFFB42318),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (selected == null) {
            val navy = androidx.compose.ui.graphics.Color(0xFF102A56)
            val blue = androidx.compose.ui.graphics.Color(0xFF246BFD)
            val muted = androidx.compose.ui.graphics.Color(0xFF718096)
            val pageTint = androidx.compose.ui.graphics.Color(0xFFF5F8FE)
            Column(
                modifier = Modifier.fillMaxSize()
                    .background(pageTint, androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .padding(horizontal = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("INBOX", color = blue, style = MaterialTheme.typography.labelSmall,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = 1.8.sp)
                        Text("Messages", color = navy, style = MaterialTheme.typography.headlineMedium,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        Text("Your conversations, all in one place", color = muted,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = androidx.compose.ui.graphics.Color(0xFFE8F0FF)) {
                        Icon(Icons.Filled.Forum, contentDescription = "Inbox", tint = blue,
                            modifier = Modifier.padding(13.dp).size(26.dp))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = androidx.compose.ui.graphics.Color.White,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        shadowElevation = 1.dp
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text("CONVERSATIONS", color = muted, style = MaterialTheme.typography.labelSmall,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("${conversations.count { it.id !in archivedConversationIds }}",
                                color = navy, style = MaterialTheme.typography.titleLarge,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = androidx.compose.ui.graphics.Color.White,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        shadowElevation = 1.dp
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text("UNREAD", color = muted, style = MaterialTheme.typography.labelSmall,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("${conversations.filter { it.id !in archivedConversationIds }.sumOf { it.unreadCount }}",
                                color = blue, style = MaterialTheme.typography.titleLarge,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        }
                    }
                }
                androidx.compose.material3.OutlinedTextField(
                    value = inboxSearchQuery,
                    onValueChange = {
                        inboxSearchQuery = it
                        inboxMessageSearchResults = emptyList()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = muted) },
                    label = { Text("Search messages") },
                    placeholder = { Text("Find a person or a message") },
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = blue, unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFFD9E2F0),
                        focusedContainerColor = androidx.compose.ui.graphics.Color.White,
                        unfocusedContainerColor = androidx.compose.ui.graphics.Color.White
                    )
                )
                val normalizedSearch = inboxSearchQuery.trim()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !showArchivedConversations,
                        onClick = { showArchivedConversations = false },
                        label = { Text("Inbox") },
                        leadingIcon = if (!showArchivedConversations) ({ Icon(Icons.Filled.Inbox, null, modifier = Modifier.size(16.dp)) }) else null
                    )
                    FilterChip(
                        selected = showArchivedConversations,
                        onClick = { showArchivedConversations = true },
                        label = { Text("Archived") },
                        leadingIcon = if (showArchivedConversations) ({ Icon(Icons.Filled.Archive, null, modifier = Modifier.size(16.dp)) }) else null
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        enabled = normalizedSearch.length >= 2 && !inboxMessageSearchBusy,
                        onClick = {
                            inboxMessageSearchBusy = true
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { repo.searchInboxMessages(normalizedSearch) } }
                                    .onSuccess { inboxMessageSearchResults = it }
                                    .onFailure { error = it.message ?: "Unable to search message history." }
                                inboxMessageSearchBusy = false
                            }
                        }
                    ) {
                        Icon(Icons.Filled.ManageSearch, contentDescription = "Search all messages", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("All messages")
                    }
                }
                if (inboxMessageSearchResults.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        color = androidx.compose.ui.graphics.Color(0xFFEAF1FF),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text("SEARCH RESULTS", color = blue, style = MaterialTheme.typography.labelSmall,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            inboxMessageSearchResults.forEach { result ->
                                val matchConversation = conversations.firstOrNull { it.id == result.conversationId } ?: result.conversation
                                TextButton(
                                    onClick = { selected = matchConversation; error = "" },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(matchConversation.participantName.ifBlank { "Open conversation" }, color = navy,
                                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                                        Text(result.body, color = muted, maxLines = 2)
                                    }
                                }
                            }
                        }
                    }
                }
                val inboxOrArchived = conversations.filter { (it.id in archivedConversationIds) == showArchivedConversations }
                val visibleConversations = (if (normalizedSearch.isBlank()) inboxOrArchived else
                    inboxOrArchived.filter { conversation ->
                        conversation.participantName.contains(normalizedSearch, ignoreCase = true) ||
                            conversation.lastMessage.contains(normalizedSearch, ignoreCase = true)
                    }).sortedWith(compareByDescending<RemoteConversation> { inboxPreferences[it.id]?.first == true }
                        .thenByDescending { timelineTimestamp(it.lastMessageAt) }
                        .thenByDescending { it.unreadCount })
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(if (showArchivedConversations) "ARCHIVED CHATS" else "RECENT CHATS",
                        color = muted, style = MaterialTheme.typography.labelSmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = 1.2.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${visibleConversations.size} shown", color = muted, style = MaterialTheme.typography.labelSmall)
                }
                if (visibleConversations.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        color = androidx.compose.ui.graphics.Color.White,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                            Icon(Icons.Filled.MarkChatUnread, contentDescription = null, tint = blue, modifier = Modifier.size(38.dp))
                            Spacer(Modifier.height(10.dp))
                            Text(if (showArchivedConversations) "No archived conversations" else if (conversations.isEmpty()) "Your inbox is ready" else "No matching conversations",
                                color = navy, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            Text(if (conversations.isEmpty()) "When someone messages you, the conversation will appear here." else "Try another search or switch inbox filters.",
                                color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        contentPadding = PaddingValues(bottom = 14.dp)
                    ) {
                        items(visibleConversations, key = { it.id }) { conversation ->
                            val inboxPhoto = conversationPhotos[conversation.id]
                            val inboxPreference = inboxPreferences[conversation.id]
                            val isFavorite = inboxPreference?.first == true
                            val isManuallyUnread = inboxPreference?.second == true
                            var actionsExpanded by remember(conversation.id) { mutableStateOf(false) }
                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable { selected = conversation; error = "" },
                                color = if (conversation.unreadCount > 0 || isManuallyUnread) androidx.compose.ui.graphics.Color(0xFFF0F5FF)
                                    else androidx.compose.ui.graphics.Color.White,
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    if (conversation.unreadCount > 0 || isManuallyUnread) androidx.compose.ui.graphics.Color(0xFFD5E3FF)
                                    else androidx.compose.ui.graphics.Color(0xFFE8EDF5)
                                ),
                                shadowElevation = 1.dp
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                ) {
                                    Box {
                                        if (inboxPhoto != null) {
                                            androidx.compose.foundation.Image(
                                                bitmap = inboxPhoto.asImageBitmap(), contentDescription = "Profile photo",
                                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                                modifier = Modifier.size(54.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                                    .clickable { selected = conversation; error = "" }
                                            )
                                        } else {
                                            Surface(shape = androidx.compose.foundation.shape.CircleShape,
                                                color = androidx.compose.ui.graphics.Color(0xFFE7EEFA),
                                                modifier = Modifier.size(54.dp).clickable { selected = conversation; error = "" }) {
                                                Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                                    Text((resolvedParticipantNames[conversation.participantId] ?: conversation.participantName.takeUnless { it.matches(Regex("(?i)^[0-9a-f-]{36}$")) }).orEmpty().firstOrNull()?.uppercase() ?: "M",
                                                        color = navy, style = MaterialTheme.typography.titleLarge,
                                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                                }
                                            }
                                        }
                                        if (conversation.unreadCount > 0 || isManuallyUnread) {
                                            Surface(shape = androidx.compose.foundation.shape.CircleShape, color = blue,
                                                modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).size(12.dp),
                                                border = androidx.compose.foundation.BorderStroke(2.dp, androidx.compose.ui.graphics.Color.White)) {}
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Text(resolvedParticipantNames[conversation.participantId] ?: conversation.participantName.takeUnless { it.matches(Regex("(?i)^[0-9a-f-]{36}$")) }?.ifBlank { "Freelance Hub member" } ?: "Freelance Hub member",
                                                modifier = Modifier.weight(1f), maxLines = 1,
                                                color = navy, style = MaterialTheme.typography.titleMedium,
                                                fontWeight = if (conversation.unreadCount > 0 || isManuallyUnread)
                                                    androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.SemiBold)
                                            if (isFavorite) Icon(Icons.Filled.Star, contentDescription = "Favorite",
                                                tint = androidx.compose.ui.graphics.Color(0xFFF2B544), modifier = Modifier.size(17.dp))
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(conversation.lastMessage.ifBlank { "Start a conversation" },
                                            color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                        Row(Modifier.padding(top = 7.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            if (conversation.unreadCount > 0) {
                                                Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), color = blue) {
                                                    Text("${conversation.unreadCount} new",
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                                        color = androidx.compose.ui.graphics.Color.White,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                                }
                                            } else if (isManuallyUnread) {
                                                Text("Unread", color = blue, style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                            } else {
                                                Text("Tap to open", color = muted, style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                    Box {
                                        IconButton(onClick = { actionsExpanded = true }) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = "Conversation actions", tint = muted)
                                        }
                                        DropdownMenu(expanded = actionsExpanded, onDismissRequest = { actionsExpanded = false }) {
                                            DropdownMenuItem(
                                                text = { Text(if (isFavorite) "Remove favorite" else "Add to favorites") },
                                                leadingIcon = { Icon(if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder, null) },
                                                onClick = {
                                                    actionsExpanded = false
                                                    error = ""
                                                    inboxPreferenceBusy = inboxPreferenceBusy + conversation.id
                                                    scope.launch {
                                                        runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                repo.setConversationPreference(conversation.id, isFavorite = !isFavorite)
                                                                repo.listConversationPreferences()
                                                            }
                                                        }.onSuccess { inboxPreferences = it }
                                                            .onFailure { error = it.message ?: "Unable to update favorite." }
                                                        inboxPreferenceBusy = inboxPreferenceBusy - conversation.id
                                                    }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (isManuallyUnread) "Mark as read" else "Mark as unread") },
                                                leadingIcon = { Icon(Icons.Filled.MarkChatUnread, null) },
                                                onClick = {
                                                    actionsExpanded = false
                                                    inboxPreferenceBusy = inboxPreferenceBusy + conversation.id
                                                    scope.launch {
                                                        runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                repo.setConversationPreference(conversation.id, manuallyUnread = !isManuallyUnread)
                                                                repo.listConversationPreferences()
                                                            }
                                                        }.onSuccess { inboxPreferences = it }
                                                            .onFailure { error = it.message ?: "Unable to update unread status." }
                                                        inboxPreferenceBusy = inboxPreferenceBusy - conversation.id
                                                    }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (showArchivedConversations) "Move to inbox" else "Archive conversation") },
                                                leadingIcon = { Icon(Icons.Filled.Archive, null) },
                                                onClick = {
                                                    actionsExpanded = false
                                                    inboxPreferenceBusy = inboxPreferenceBusy + conversation.id
                                                    scope.launch {
                                                        runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                repo.setConversationArchived(conversation.id, !showArchivedConversations)
                                                                repo.listArchivedConversationIds()
                                                            }
                                                        }.onSuccess { archivedConversationIds = it }
                                                            .onFailure { error = "Archive is temporarily unavailable because the server-side archive function is not installed yet. Your messages are safe; please use Inbox for now." }
                                                        inboxPreferenceBusy = inboxPreferenceBusy - conversation.id
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val conversation = selected!!
            val messageListState = remember(conversation.id) { androidx.compose.foundation.lazy.LazyListState(0, 0) }
            LaunchedEffect(messages.size, callSessions.size, timelineContractId, scrollToLatestRequested) {
                val timelineSize = messages.size + callSessions.count { it.contractId == timelineContractId }
                if (scrollToLatestRequested && timelineSize > 0) {
                    messageListState.scrollToItem(0)
                    scrollToLatestRequested = false
                }
            }
            val latestOutgoingMessageId = messages.lastOrNull { it.senderId == myUserId }?.id
            val timelineEntries = remember(messages, callSessions, timelineContractId) {
                (messages.map { message ->
                    ChatTimelineEntry(timelineTimestamp(message.createdAt), message = message)
                } + callSessions.filter { it.contractId == timelineContractId }.map { call ->
                    ChatTimelineEntry(timelineTimestamp(call.createdAt), call = call)
                }).sortedWith(compareBy<ChatTimelineEntry> { it.sortTime }.thenBy {
                    it.message?.id ?: it.call?.id.orEmpty()
                })
            }
            LazyColumn(
                state = messageListState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                reverseLayout = true,
                contentPadding = PaddingValues(vertical = 12.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(timelineEntries.asReversed(), key = { entry -> entry.message?.id ?: "call-" + entry.call!!.id }) { entry ->
                    if (entry.message != null) {
                    val message = entry.message
                    val messageIndex = messages.indexOfFirst { it.id == message.id }
                    val showTime = messageIndex == 0 || (
                        messageIndex > 0 && runCatching {
                            val current = java.time.Instant.parse(message.createdAt)
                            val previous = java.time.Instant.parse(messages[messageIndex - 1].createdAt)
                            java.time.Duration.between(previous, current).toMinutes() >= 30
                        }.getOrElse {
                            runCatching {
                                val current = java.time.OffsetDateTime.parse(message.createdAt).toInstant()
                                val previous = java.time.OffsetDateTime.parse(messages[messageIndex - 1].createdAt).toInstant()
                                java.time.Duration.between(previous, current).toMinutes() >= 30
                            }.getOrDefault(false)
                        }
                    )
                    val mine = message.senderId == myUserId
                    Column(Modifier.fillMaxWidth()) {
                    if (showTime || timeVisibleForMessageId == message.id) {
                        Text(
                            formatMessageTimeLabel(message.createdAt),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            color = androidx.compose.ui.graphics.Color(0xFF718096),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
                        verticalAlignment = androidx.compose.ui.Alignment.Bottom
                    ) {
                        if (!mine) {
                            Spacer(Modifier.width(6.dp))
                        }
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(
                                topStart = 18.dp, topEnd = 18.dp,
                                bottomEnd = if (mine) 4.dp else 18.dp,
                                bottomStart = if (mine) 18.dp else 4.dp
                            ),
                            color = if (mine) androidx.compose.ui.graphics.Color(0xFF246BFD) else androidx.compose.ui.graphics.Color(0xFFEAF0F8),
                            modifier = Modifier.widthIn(max = 280.dp).wrapContentWidth().combinedClickable(
                                onClick = {
                                    // A normal tap opens this message's actions, including its emoji reactions.
                                    // Keep timestamp visibility available through the message time label.
                                    messageActionTarget = message
                                },
                                onLongClick = { if (!message.deleted) messageActionTarget = message }
                            )
                        ) {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                if (message.deleted) {
                                    Text("This message was deleted", color = if (mine) androidx.compose.ui.graphics.Color.White.copy(alpha = .75f) else androidx.compose.ui.graphics.Color(0xFF66758A), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                                } else {
                                    message.replyToMessageId?.let { replyId ->
                                        messages.firstOrNull { it.id == replyId }?.let { original ->
                                            Text(
                                                "Replying to: " + if (original.deleted) "Deleted message" else original.body.take(100),
                                                color = if (mine) androidx.compose.ui.graphics.Color.White.copy(alpha = .75f) else androidx.compose.ui.graphics.Color(0xFF52647D),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    }
                                    Text(message.body, color = if (mine) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color(0xFF172B49), fontSize = 18.sp)
                                    if (!mine) {
                                        translatedMessages[message.id]?.let {
                                            Text(
                                                it,
                                                color = androidx.compose.ui.graphics.Color(0xFF172B49),
                                                fontSize = 17.sp
                                            )
                                        }
                                    }
                                    if (message.editedAt != null) {
                                        Text("Edited", color = if (mine) androidx.compose.ui.graphics.Color.White.copy(alpha = .72f) else androidx.compose.ui.graphics.Color(0xFF718096), style = MaterialTheme.typography.labelSmall)
                                    }
                                    message.attachments.forEach { attachment ->
                                        TextButton(
                                            enabled = !messageActionBusy,
                                            onClick = {
                                                messageActionBusy = true
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            requireNotNull(repo).downloadMessageAttachment(attachment.storagePath)
                                                        }
                                                    }.onSuccess { bytes ->
                                                        pendingAttachmentBytes = bytes
                                                        saveAttachmentLauncher.launch(attachment.fileName)
                                                    }.onFailure { error = it.message ?: "Unable to download attachment." }
                                                    messageActionBusy = false
                                                }
                                            }
                                        ) {
                                            Text("📎 ${attachment.fileName}  •  Download", color = if (mine) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color(0xFF246BFD))
                                        }
                                    }
                                }
                            }
                        }
                        if (mine) Spacer(Modifier.width(2.dp))
                    }
                    if (mine && message.id == latestOutgoingMessageId && !message.deleted) {
                        Text(
                            if (message.read) "Seen" else "Not seen",
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, end = 6.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            color = androidx.compose.ui.graphics.Color(0xFF718096),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (message.reactions.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().offset(y = (-7).dp),
                            horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), color = androidx.compose.ui.graphics.Color.White, shadowElevation = 1.dp) {
                                Text(
                                    message.reactions.entries.joinToString("   ") { "${it.key} ${it.value}" },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 18.sp),
                                    color = androidx.compose.ui.graphics.Color(0xFF172B49)
                                )
                            }
                        }
                    }
                    }
                    } else {
                        val call = entry.call!!

                    val outgoing = call.callerId == myUserId
                    val mediaLabel = if (call.mediaType == "video") "Video call" else "Audio call"
                    val statusLabel = when (call.status.lowercase()) {
                        "rejected" -> "Declined"
                        "missed", "expired" -> "Missed"
                        "ended", "completed" -> "Ended"
                        "accepted", "active" -> "Connected"
                        else -> "Call started"
                    }
                    val directionLabel = if (outgoing) "Outgoing" else "Incoming"
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (outgoing) androidx.compose.ui.Alignment.End else androidx.compose.ui.Alignment.Start
                    ) {
                        Text(
                            formatMessageTimeLabel(call.createdAt),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            color = androidx.compose.ui.graphics.Color(0xFF718096),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start
                        ) {
                        Surface(
                            color = if (outgoing) androidx.compose.ui.graphics.Color(0xFFEAF1FF)
                                else androidx.compose.ui.graphics.Color(0xFFF0F4FA),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp, androidx.compose.ui.graphics.Color(0xFFD5E1F4)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                Icon(
                                    if (call.mediaType == "video") Icons.Filled.Videocam else Icons.Filled.Call,
                                    contentDescription = null,
                                    tint = androidx.compose.ui.graphics.Color(0xFF246BFD),
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text("$directionLabel $mediaLabel",
                                        color = androidx.compose.ui.graphics.Color(0xFF172B49),
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text(statusLabel,
                                        color = androidx.compose.ui.graphics.Color(0xFF61738D),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        }
                    }
                    }
                }
            }
            val canReply = role != UserRole.FREELANCER ||
                (clientFirstMessageCheckComplete && clientFirstMessageSent)
            if (clientFirstMessageCheckComplete && role == UserRole.FREELANCER && !clientFirstMessageSent) {
                Text(
                    "The client must send the first message. You can reply after the client messages you.",
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            replyTarget?.let { target ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Replying to: " + target.body.take(70), style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { replyTarget = null }) { Text("Cancel") }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    color = androidx.compose.ui.graphics.Color(0xFFF0F4FA),
                    border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFFD5DFED))
                ) {
                    Row(Modifier.fillMaxWidth().height(60.dp).padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        TextButton(
                            enabled = canReply && !sending,
                            onClick = {
                                attachmentConversationId = conversation.id
                                filePickerLauncher.launch(arrayOf("*/*"))
                            }
                        ) { Text("📎") }
                        TextButton(
                            enabled = canReply,
                            onClick = {
                                composerFocusRequester.requestFocus()
                                keyboardController?.show()
                            }
                        ) { Text("😊") }
                        OutlinedTextField(
                            value = body, onValueChange = { if (canReply) body = it },
                            enabled = canReply,
                            placeholder = { Text("Message") },
                            minLines = 1, maxLines = 2,
                            modifier = Modifier.weight(1f).height(48.dp)
                                .focusRequester(composerFocusRequester),
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                                focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                                focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent
                            )
                        )
                        TextButton(onClick = {
                            val text = body.trim()
                            if (text.isNotBlank() && !sending) {
                                sending = true
                                error = ""
                                val replyId = replyTarget?.id
                                scope.launch {
                                    runCatching {
                                        val englishText = withContext(Dispatchers.Default) {
                                            if (text.none { it.isLetter() }) text else MessageTranslator.translateToEnglish(text)
                                        }
                                        withContext(Dispatchers.IO) { repo.sendMessage(conversation.id, englishText, replyId) }
                                    }.onSuccess { sent ->
                                        // Clear only the exact text/reply that was sent. If the user edited
                                        // the composer while the request was running, preserve that newer draft.
                                        if (body.trim() == text && replyTarget?.id == replyId) {
                                            body = ""
                                            replyTarget = null
                                        }
                                        // The POST response already contains the persisted server row.
                                        // Update the UI immediately; history is reloaded when the chat is reopened.
                                        val mergedSentMessages = LinkedHashMap<String, RemoteMessage>()
                                        messages.forEach { mergedSentMessages[it.id] = it }
                                        mergedSentMessages[sent.id] = sent
                                        messages = mergedSentMessages.values.sortedBy { it.createdAt }
                                        conversations = conversations.map { item ->
                                            if (item.id == conversation.id) item.copy(
                                                lastMessage = sent.body,
                                                lastMessageAt = sent.createdAt
                                            ) else item
                                        }
                                        scrollToLatestRequested = true
                                    }.onFailure {
                                        error = it.message ?: "Unable to send message."
                                    }
                                    sending = false
                                }
                            }
                        }, enabled = canReply && body.trim().isNotBlank() && !sending) {
                            Text("Send", color = androidx.compose.ui.graphics.Color(0xFF246BFD), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        }
                    }
                }
        }
    }

    LaunchedEffect(showFilesLinks, selected?.id, repo) {
        if (showFilesLinks) {
            val conversationId = selected?.id ?: return@LaunchedEffect
            filesLinksLoading = true
            runCatching { withContext(Dispatchers.IO) { requireNotNull(repo).listConversationAttachments(conversationId) } }
                .onSuccess { conversationFiles = it }
                .onFailure { error = it.message ?: "Unable to load shared files." }
            filesLinksLoading = false
        }
    }

    if (showFilesLinks) {
        val sharedFiles = conversationFiles.filter { attachment ->
                val matchesQuery = filesLinksQuery.isBlank() || attachment.fileName.contains(filesLinksQuery, ignoreCase = true)
                val category = when { attachment.mimeType.startsWith("image/") -> "Images"; attachment.mimeType == "application/pdf" -> "PDF"; else -> "Documents" }
                matchesQuery && (filesLinksType == "All" || filesLinksType == category)
            }.sortedByDescending { it.createdAt }
        AlertDialog(onDismissRequest = { if (!messageActionBusy) showFilesLinks = false }, title = { Text("Files & Links") },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = filesLinksQuery, onValueChange = { filesLinksQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search files") })
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("All", "Images", "PDF", "Documents").forEach { type -> FilterChip(selected = filesLinksType == type, onClick = { filesLinksType = type }, label = { Text(type) }) }
                    }
                    Text("${sharedFiles.size} file(s) shared in this conversation", style = MaterialTheme.typography.labelSmall)
                    if (sharedFiles.isEmpty() && !filesLinksLoading) Text(if (conversationFiles.isNotEmpty()) "No files match this filter." else "No shared files in this conversation yet.")
                    else LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(sharedFiles, key = { it.id }) { attachment ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(attachment.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                    Text("${attachment.mimeType} • ${"%.1f".format(attachment.sizeBytes / 1024.0)} KB", style = MaterialTheme.typography.labelSmall, color = androidx.compose.ui.graphics.Color(0xFF718096))
                                }
                                TextButton(enabled = !messageActionBusy, onClick = {
                                    messageActionBusy = true
                                    scope.launch {
                                        runCatching { withContext(Dispatchers.IO) { requireNotNull(repo).downloadMessageAttachment(attachment.storagePath) } }
                                            .onSuccess { bytes -> pendingAttachmentBytes = bytes; saveAttachmentLauncher.launch(attachment.fileName) }
                                            .onFailure { error = it.message ?: "Unable to download attachment." }
                                        messageActionBusy = false
                                    }
                                }) { Text("Download") }
                            }
                            Text("Shared ${formatMessageTimeLabel(attachment.createdAt)}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { showFilesLinks = false }) { Text("Close") } })
    }
    messageActionTarget?.let { target ->
        val activeConversation = selected
        AlertDialog(
            onDismissRequest = { if (!messageActionBusy) messageActionTarget = null },
            title = { Text("Message options") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (!target.deleted) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy,
                            onClick = { showMessageLanguageDialog = true }
                        ) { Text("View message language", modifier = Modifier.fillMaxWidth()) }
                    }
                    Text(
                        "React to this message",
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp),
                        style = MaterialTheme.typography.labelMedium
                    )
                    val reactionEmojis = listOf("👍", "❤️", "😂", "😮", "😢", "🙏", "🔥", "🎉", "👏", "🥰", "💯", "🤔")
                    val allReactionEmojis = listOf(
                        "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "🥲", "😊", "😇", "🙂", "🙃", "😉", "😌", "😍", "🥰",
                        "😘", "😗", "😙", "😚", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🫢", "🫣", "🤫", "🤔",
                        "🫡", "🤐", "🤨", "😐", "😑", "😶", "🫥", "😏", "😒", "🙄", "😬", "😮‍💨", "🤥", "😔", "😪", "🤤",
                        "😴", "😷", "🤒", "🤕", "🤢", "🤮", "🤧", "🥵", "🥶", "🥴", "😵", "🤯", "🤠", "🥳", "🥸", "😎",
                        "🤓", "🧐", "😕", "🫤", "😟", "🙁", "☹️", "😮", "😯", "😲", "😳", "🥺", "🥹", "😦", "😧", "😨",
                        "😰", "😥", "😢", "😭", "😱", "😖", "😣", "😞", "😓", "😩", "😫", "🥱", "😤", "😡", "😠", "🤬",
                        "😈", "👿", "💀", "☠️", "💩", "🤡", "👹", "👺", "👻", "👽", "👾", "🤖", "🎃", "😺", "😸", "😹",
                        "😻", "😼", "😽", "🙀", "😿", "😾", "🙈", "🙉", "🙊", "💋", "💌", "💘", "💝", "💖", "💗", "💓",
                        "💞", "💕", "💟", "❣️", "💔", "❤️‍🔥", "❤️‍🩹", "🩷", "🧡", "💛", "💚", "💙", "🩵", "💜", "🤎", "🖤",
                        "🩶", "🤍", "💯", "💢", "💥", "💫", "💦", "💨", "🕳️", "💬", "👋", "🤚", "🖐️", "✋", "🖖", "👌",
                        "🤌", "🤏", "✌️", "🤞", "🫰", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👍", "👎", "✊",
                        "👊", "🤛", "🤜", "👏", "🙌", "🫶", "👐", "🤲", "🤝", "🙏", "✍️", "💅", "🤳", "💪", "🦾", "🦿",
                        "🦵", "🦶", "👂", "🦻", "👃", "🧠", "🫀", "🫁", "🦷", "🦴", "👀", "👁️", "👅", "👄", "🫦", "👶",
                        "🧒", "👦", "👧", "🧑", "👨", "👩", "🧔", "👴", "👵", "🙍", "🙎", "🙅", "🙆", "💁", "🙋", "🧏",
                        "🙇", "🤦", "🤷", "👮", "🕵️", "💂", "🥷", "👷", "🤴", "👸", "👳", "👲", "🧕", "🤵", "👰", "🤰",
                        "🫃", "🫄", "🤱", "👼", "🎅", "🤶", "🧑‍🎄", "🦸", "🦹", "🧙", "🧚", "🧛", "🧜", "🧝", "🧞", "🧟",
                        "💆", "💇", "🚶", "🧍", "🧎", "🏃", "💃", "🕺", "🕴️", "👯", "🧖", "🧗", "🤺", "🏇", "⛷️", "🏂",
                        "🏌️", "🏄", "🚣", "🏊", "⛹️", "🏋️", "🚴", "🚵", "🤸", "🤼", "🤽", "🤾", "🤹", "🧘", "🛀", "🛌",
                        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐻‍❄️", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵",
                        "🙊", "🐔", "🐧", "🐦", "🐤", "🦆", "🦅", "🦉", "🦇", "🐺", "🐗", "🐴", "🦄", "🐝", "🪱", "🐛",
                        "🦋", "🐌", "🐞", "🐜", "🪰", "🪲", "🦟", "🦗", "🕷️", "🦂", "🐢", "🐍", "🦎", "🦖", "🦕", "🐙",
                        "🦑", "🦐", "🦞", "🦀", "🐡", "🐠", "🐟", "🐬", "🐳", "🐋", "🦈", "🐊", "🐅", "🐆", "🦓", "🦍",
                        "🦧", "🐘", "🦛", "🦏", "🐪", "🐫", "🦒", "🦘", "🦬", "🐃", "🐂", "🐄", "🐎", "🐖", "🐏", "🐑",
                        "🦙", "🐐", "🦌", "🐕", "🐩", "🦮", "🐈", "🐓", "🦃", "🦚", "🦜", "🦢", "🦩", "🕊️", "🐇", "🦝",
                        "🦨", "🦡", "🦦", "🦥", "🐁", "🐀", "🐿️", "🦔", "🌵", "🎄", "🌲", "🌳", "🌴", "🌱", "🌿", "☘️",
                        "🍀", "🎍", "🪴", "🎋", "🍃", "🍂", "🍁", "🍄", "🐚", "🌾", "💐", "🌷", "🌹", "🥀", "🌺", "🌸",
                        "🌼", "🌻", "🌞", "🌝", "🌛", "🌜", "🌚", "🌕", "🌖", "🌗", "🌘", "🌑", "🌒", "🌓", "🌔", "🌙",
                        "🌎", "🌍", "🌏", "🪐", "💫", "⭐", "🌟", "✨", "⚡", "☄️", "💥", "🔥", "🌪️", "🌈", "☀️", "🌤️",
                        "⛅", "🌥️", "☁️", "🌦️", "🌧️", "⛈️", "🌩️", "🌨️", "❄️", "☃️", "⛄", "🌬️", "💨", "💧", "💦", "☔",
                        "🍏", "🍎", "🍐", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🫐", "🍈", "🍒", "🍑", "🥭", "🍍", "🥥",
                        "🥝", "🍅", "🍆", "🥑", "🥦", "🥬", "🥒", "🌶️", "🫑", "🌽", "🥕", "🫒", "🧄", "🧅", "🥔", "🍠",
                        "🥐", "🥯", "🍞", "🥖", "🥨", "🧀", "🥚", "🍳", "🧈", "🥞", "🧇", "🥓", "🥩", "🍗", "🍖", "🦴",
                        "🌭", "🍔", "🍟", "🍕", "🫓", "🥪", "🥙", "🧆", "🌮", "🌯", "🫔", "🥗", "🥘", "🫕", "🍝", "🍜",
                        "🍲", "🍛", "🍣", "🍱", "🥟", "🦪", "🍤", "🍙", "🍚", "🍘", "🍥", "🥠", "🥮", "🍢", "🍡", "🍧",
                        "🍨", "🍦", "🥧", "🧁", "🍰", "🎂", "🍮", "🍭", "🍬", "🍫", "🍿", "🍩", "🍪", "🌰", "🥜", "🍯",
                        "🍼", "🥛", "☕", "🫖", "🍵", "🧃", "🥤", "🧋", "🍶", "🍺", "🍻", "🥂", "🍷", "🥃", "🍸", "🍹",
                        "🧉", "🍾", "🧊", "🥄", "🍴", "🍽️", "🥣", "🥡", "🥢", "🧂", "⚽", "🏀", "🏈", "⚾", "🥎", "🎾",
                        "🏐", "🏉", "🥏", "🎱", "🪀", "🏓", "🏸", "🏒", "🏑", "🥍", "🏏", "🪃", "🥅", "⛳", "🪁", "🏹",
                        "🎣", "🤿", "🥊", "🥋", "🎽", "🛹", "🛼", "🛷", "⛸️", "🥌", "🎿", "⛷️", "🏂", "🎯", "🪄", "🎮",
                        "🕹️", "🎲", "♟️", "🧩", "🧸", "🪅", "🪩", "🎭", "🎨", "🧵", "🪡", "🧶", "🪢", "🎼", "🎤", "🎧",
                        "🎷", "🪗", "🎸", "🎹", "🎺", "🎻", "🪕", "🥁", "🪘", "📱", "💻", "⌨️", "🖥️", "🖨️", "🖱️", "🕹️",
                        "💡", "🔦", "🕯️", "🪔", "📷", "📸", "📹", "🎥", "📺", "📻", "⏰", "⌚", "📅", "📌", "📎", "✂️",
                        "🖊️", "✏️", "📝", "📚", "📖", "🔒", "🔑", "🔨", "🛠️", "⚙️", "🧰", "🧲", "💊", "🩹", "🩺", "🚗",
                        "🚕", "🚙", "🚌", "🚎", "🏎️", "🚓", "🚑", "🚒", "🚚", "🚛", "🚜", "🛵", "🏍️", "🚲", "🛴", "🚂",
                        "🚆", "🚇", "✈️", "🛫", "🛬", "🚀", "🛸", "🚁", "⛵", "🚤", "🛳️", "⚓", "🏝️", "🏖️", "🏕️", "🏠",
                        "🏡", "🏢", "🏬", "🏥", "🏦", "🏫", "🏰", "🗼", "🗽", "⛪", "🕌", "🛕", "⛩️", "🌁", "🌃", "🌆",
                        "🌇", "🌉", "🎠", "🎡", "🎢", "🎪", "🎟️", "🎫", "🏆", "🥇", "🥈", "🥉", "🏅", "🎖️", "🏵️", "🎗️",
                        "🎁", "🎈", "🎉", "🎊", "🎀", "🎐", "🪄", "🪅", "🧧", "🎆", "🎇", "🧨", "✨", "🎃", "🎄", "🎋",
                        "🎍", "🎎", "🎏", "🎐", "🎑", "🧨", "🎀", "🎁", "🎗️", "🎟️", "🎫", "🎖️", "🏆", "🥇", "🥈", "🥉",
                        "⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏉", "🎱", "🏓", "🏸", "🥊", "🥋", "🎯", "🎮", "🎲", "♟️",
                        "❤️", "🩷", "🧡", "💛", "💚", "💙", "🩵", "💜", "🤎", "🖤", "🩶", "🤍", "💔", "❣️", "💕", "💞",
                        "💓", "💗", "💖", "💘", "💝", "💟", "☮️", "✝️", "☪️", "🕉️", "☸️", "✡️", "🔯", "🕎", "☯️", "☦️",
                        "🛐", "⛎", "♈", "♉", "♊", "♋", "♌", "♍", "♎", "♏", "♐", "♑", "♒", "♓", "🆔", "⚛️", "🉑",
                        "☢️", "☣️", "📴", "📳", "🈶", "🈚", "🈸", "🈺", "🈷️", "✴️", "🆚", "💮", "🉐", "㊙️", "㊗️", "🈴",
                        "🈵", "🈹", "🈲", "🅰️", "🅱️", "🆎", "🅾️", "🆑", "🆒", "🆓", "ℹ️", "🆕", "🆖", "🆗", "🆙", "🆘",
                        "🆛", "🆜", "🆝", "🆞", "🆟", "🆠", "🆡", "🆢", "🆣", "🆤", "🆥", "🆦", "🆧", "🆨", "🆩", "🆪",
                        "🆫", "🆬", "🆭", "🆮", "🆯", "🆰", "🆱", "🆲", "🆳", "🆴", "🆵", "🆶", "🆷", "🆸", "🆹", "🆺",
                        "🆻", "🆼", "🆽", "🆾", "🆿", "🆀", "🆁", "🆂", "🆃", "🆄", "🆅", "🆆", "🆇", "🆈", "🆉", "🔴",
                        "🟠", "🟡", "🟢", "🔵", "🟣", "🟤", "⚫", "⚪", "🟥", "🟧", "🟨", "🟩", "🟦", "🟪", "🟫", "⬛",
                        "⬜", "◼️", "◻️", "🔶", "🔷", "🔸", "🔹", "🔺", "🔻", "💠", "🔘", "🔳", "🔲", "🏁", "🚩", "🎌",
                        "🏴", "🏳️", "🏳️‍🌈", "🏳️‍⚧️", "🇦🇪", "🇧🇩", "🇺🇸", "🇬🇧", "🇨🇦", "🇦🇺", "🇮🇳", "🇵🇰", "🇸🇦"
                    ) + run {
                        val countryCodes = ("AC AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ " +
                            "CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY " +
                            "HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ " +
                            "NA NC NE NF NG NI NL NO NP NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW EU UN XK").split(" ")
                        val flags = countryCodes.map { code ->
                            buildString {
                                code.forEach { letter -> appendCodePoint(0x1F1E6 + (letter - 'A')) }
                            }
                        }
                        val toneBases = listOf(
                            "👋", "🤚", "🖐️", "✋", "🖖", "👌", "🤌", "🤏", "✌️", "🤞",
                            "🫰", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👍",
                            "👎", "✊", "👊", "🤛", "🤜", "👏", "🙌", "🫶", "👐", "🤲",
                            "🙏", "💪", "🦵", "🦶", "🫱", "🫲", "🫳", "🫴", "🫷", "🫸"
                        )
                        val skinTones = toneBases.flatMap { base ->
                            (0x1F3FB..0x1F3FF).map { tone ->
                                base + String(Character.toChars(tone))
                            }
                        }
                        flags + skinTones + listOf(
                            "🧑‍🦰", "🧑‍🦱", "🧑‍🦳", "🧑‍🦲", "👨‍🦰", "👨‍🦱", "👨‍🦳", "👨‍🦲",
                            "👩‍🦰", "👩‍🦱", "👩‍🦳", "👩‍🦲", "👨‍⚕️", "👩‍⚕️", "🧑‍⚕️",
                            "👨‍🎓", "👩‍🎓", "🧑‍🎓", "👨‍🏫", "👩‍🏫", "🧑‍🏫", "👨‍⚖️", "👩‍⚖️",
                            "🧑‍⚖️", "👨‍🌾", "👩‍🌾", "🧑‍🌾", "👨‍🍳", "👩‍🍳", "🧑‍🍳",
                            "👨‍🔧", "👩‍🔧", "🧑‍🔧", "👨‍🏭", "👩‍🏭", "🧑‍🏭", "👨‍💼", "👩‍💼",
                            "🧑‍💼", "👨‍🔬", "👩‍🔬", "🧑‍🔬", "👨‍💻", "👩‍💻", "🧑‍💻",
                            "👨‍🎤", "👩‍🎤", "🧑‍🎤", "👨‍🎨", "👩‍🎨", "🧑‍🎨", "👨‍✈️", "👩‍✈️",
                            "🧑‍✈️", "👨‍🚀", "👩‍🚀", "🧑‍🚀", "👨‍🚒", "👩‍🚒", "🧑‍🚒",
                            "🧑‍🍼", "👨‍🍼", "👩‍🍼", "🫨", "🫩", "🫪", "🫯", "🪿", "🫎",
                            "🫏", "🪼", "🪸", "🪻", "🫚", "🫛", "🫜", "🪇", "🪈", "🪉",
                            "🪏", "🪾", "🪭", "🪮", "🪯", "🫟", "🪬", "🪧", "🪪", "🪫",
                            "🫗", "🫙", "🛜", "🪩"
                        )
                    }.distinct()
                    fun applyReaction(emoji: String) {
                        messageActionBusy = true
                        messageActionTarget = null
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    requireNotNull(repo).setMessageReaction(target.id, emoji)
                                }
                            }.onSuccess {
                                activeConversation?.let { conversation ->
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            requireNotNull(repo).listMessages(conversation.id)
                                        }
                                    }.onSuccess { refreshed ->
                                        // Use the server's exact reaction rows. Merging old and new
                                        // emoji counts kept a user's previous reaction visible after replacement.
                                        val refreshedById = refreshed.associateBy { it.id }
                                        messages = messages.map { current ->
                                            refreshedById[current.id] ?: current
                                        }
                                    }.onFailure {
                                        error = it.message ?: "Reaction saved, but the message could not be refreshed."
                                    }
                                }
                            }.onFailure {
                                error = it.message ?: "Unable to add reaction."
                            }
                            messageActionBusy = false
                        }
                    }
                    androidx.compose.foundation.lazy.LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(reactionEmojis) { emoji ->
                            TextButton(
                                enabled = !messageActionBusy && !target.deleted,
                                onClick = { applyReaction(emoji) }
                            ) { Text(emoji, fontSize = 24.sp) }
                        }
                        item {
                            TextButton(
                                enabled = !messageActionBusy && !target.deleted,
                                onClick = { showAllReactionEmojis = !showAllReactionEmojis }
                            ) { Text(if (showAllReactionEmojis) "See less" else "See more...") }
                        }
                    }
                    if (showAllReactionEmojis) {
                        val emojiCategories = listOf(
                            "All", "Smileys", "People", "Animals", "Food", "Travel",
                            "Activities", "Objects", "Symbols", "Flags"
                        )
                        fun belongsToEmojiCategory(emoji: String, category: String): Boolean {
                            if (category == "All") return true
                            val codePoint = emoji.codePointAt(0)
                            return when (category) {
                                "Smileys" -> codePoint in 0x1F600..0x1F64F ||
                                    codePoint in 0x1F910..0x1F92F || codePoint in 0x1F970..0x1F97F
                                "People" -> codePoint in 0x1F440..0x1F4FF ||
                                    codePoint in 0x1F9B0..0x1F9BF || codePoint in 0x1F9D1..0x1F9DD
                                "Animals" -> codePoint in 0x1F400..0x1F43F ||
                                    codePoint in 0x1F980..0x1F9AE
                                "Food" -> codePoint in 0x1F330..0x1F37F ||
                                    codePoint in 0x1F950..0x1F96F || codePoint in 0x1F9C0..0x1F9CB
                                "Travel" -> codePoint in 0x1F300..0x1F320 ||
                                    codePoint in 0x1F680..0x1F6FF || codePoint in 0x1F3D0..0x1F3F0
                                "Activities" -> codePoint in 0x1F3A0..0x1F3CF ||
                                    codePoint in 0x1F93C..0x1F945 || codePoint in 0x1F947..0x1F94F
                                "Objects" -> codePoint in 0x1F4A0..0x1F5FF ||
                                    codePoint in 0x1F9E0..0x1F9FF
                                "Symbols" -> codePoint in 0x2300..0x23FF ||
                                    codePoint in 0x2600..0x27BF || codePoint in 0x2B00..0x2BFF
                                "Flags" -> codePoint in 0x1F1E6..0x1F1FF || codePoint == 0x1F3F4
                                else -> true
                            }
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .background(androidx.compose.ui.graphics.Color(0xFFF5F8FE),
                                    androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Emoji reactions", style = MaterialTheme.typography.titleSmall,
                                        color = androidx.compose.ui.graphics.Color(0xFF102A56),
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                    Text("Choose one reaction for this message",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = androidx.compose.ui.graphics.Color(0xFF718096))
                                }
                                Text("${allReactionEmojis.size} emojis",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = androidx.compose.ui.graphics.Color(0xFF246BFD))
                            }
                            androidx.compose.foundation.lazy.LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(emojiCategories) { category ->
                                    FilterChip(
                                        selected = reactionEmojiCategory == category,
                                        onClick = { reactionEmojiCategory = category },
                                        label = { Text(category, style = MaterialTheme.typography.labelSmall) }
                                    )
                                }
                            }
                            val visibleEmojis = allReactionEmojis.filter {
                                belongsToEmojiCategory(it, reactionEmojiCategory)
                            }
                            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                                columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(minSize = 40.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(max = 248.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(visibleEmojis) { emoji ->
                                    Surface(
                                        modifier = Modifier.size(40.dp).clickable(
                                            enabled = !messageActionBusy && !target.deleted
                                        ) { applyReaction(emoji) },
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                                        color = androidx.compose.ui.graphics.Color.White,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp, androidx.compose.ui.graphics.Color(0xFFE1E9F5)
                                        )
                                    ) {
                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Text(emoji, fontSize = 23.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!target.deleted) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy,
                            onClick = {
                                replyTarget = target
                                messageActionTarget = null
                            }
                        ) { Text("Reply to this message", modifier = Modifier.fillMaxWidth()) }
                    }
                    if (activeConversation != null && target.senderId != activeConversation.participantId && !target.deleted) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy,
                            onClick = {
                                editBody = target.body
                                editTarget = target
                                messageActionTarget = null
                            }
                        ) { Text("Edit", modifier = Modifier.fillMaxWidth()) }
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy,
                            onClick = {
                                messageActionBusy = true
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { requireNotNull(repo).deleteMessage(target.id) } }
                                        .onSuccess {
                                            messages = messages.map { item -> if (item.id == target.id) item.copy(deleted = true) else item }
                                            messageActionTarget = null
                                        }
                                        .onFailure { error = it.message ?: "Unable to delete message." }
                                    messageActionBusy = false
                                }
                            }
                        ) { Text("Delete", modifier = Modifier.fillMaxWidth()) }
                    }
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !messageActionBusy,
                        onClick = { messageActionTarget = null }
                    ) { Text("Close", modifier = Modifier.fillMaxWidth()) }
                }
            },
            confirmButton = {},
            dismissButton = {}
        )
        if (showMessageLanguageDialog) {
            AlertDialog(
                onDismissRequest = { showMessageLanguageDialog = false },
                title = { Text("View message language") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy,
                            onClick = {
                                translatedMessages = translatedMessages - target.id
                                showMessageLanguageDialog = false
                                messageActionTarget = null
                            }
                        ) { Text("English", modifier = Modifier.fillMaxWidth()) }
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !messageActionBusy && target.id !in translatingMessageIds,
                            onClick = {
                                showMessageLanguageDialog = false
                                messageActionTarget = null
                                if (!translatedMessages.containsKey(target.id)) {
                                    translatingMessageIds = translatingMessageIds + target.id
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                MessageTranslator.translateFromEnglish(target.body, readLanguageCode)
                                            }
                                        }.onSuccess { result ->
                                            translatedMessages = translatedMessages + (target.id to result)
                                        }.onFailure { failure ->
                                            error = failure.message ?: "Unable to translate this message."
                                        }
                                        translatingMessageIds = translatingMessageIds - target.id
                                    }
                                }
                            }
                        ) {
                            Text(
                                java.util.Locale.forLanguageTag(readLanguageCode)
                                    .getDisplayLanguage(java.util.Locale.getDefault())
                                    .ifBlank { "My language" },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showMessageLanguageDialog = false }) { Text("Close") }
                }
            )
        }
    }

    editTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!messageActionBusy) editTarget = null },
            title = { Text("Edit message") },
            text = {
                OutlinedTextField(
                    value = editBody,
                    onValueChange = { editBody = it },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !messageActionBusy && editBody.trim().isNotBlank() && editBody != target.body,
                    onClick = {
                        messageActionBusy = true
                        scope.launch {
                            runCatching {
                                val revisedText = editBody.trim()
                                val englishText = withContext(Dispatchers.Default) {
                                    if (revisedText.none { it.isLetter() }) revisedText
                                    else MessageTranslator.translateToEnglish(revisedText)
                                }
                                withContext(Dispatchers.IO) {
                                    requireNotNull(repo).editMessage(target.id, englishText)
                                }
                            }.onSuccess { updated ->
                                if (updated) {
                                    selected?.let { conversation ->
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                requireNotNull(repo).listMessages(conversation.id)
                                            }
                                        }.onSuccess { messages = it }
                                    }
                                    editTarget = null
                                } else {
                                    error = "The message could not be updated. Please refresh and try again."
                                }
                            }.onFailure { error = it.message ?: "Unable to edit message." }
                            messageActionBusy = false
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(
                    enabled = !messageActionBusy,
                    onClick = { editTarget = null }
                ) { Text("Cancel") }
            }
        )
    }

    reportTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!reporting) reportTarget = null },
            title = { Text("Report user") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Your report is private. The other user will receive a neutral notice that a concern is under review; your identity and report details will not be shared.")
                    Box {
                        OutlinedButton(onClick = { reportCategoryExpanded = true }) {
                            Text("Category: " + reportCategory.replace('_', ' '))
                        }
                        DropdownMenu(
                            expanded = reportCategoryExpanded,
                            onDismissRequest = { reportCategoryExpanded = false }
                        ) {
                            listOf(
                                "fraud", "harassment", "spam", "non_delivery",
                                "misrepresentation", "policy_violation", "other"
                            ).forEach { category ->
                                DropdownMenuItem(
                                    text = { Text(category.replace('_', ' ')) },
                                    onClick = {
                                        reportCategory = category
                                        reportCategoryExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = reportDescription,
                        onValueChange = { reportDescription = it.take(5000) },
                        label = { Text("Describe what happened") },
                        minLines = 4,
                        supportingText = { Text("${reportDescription.length}/5000 (minimum 20)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (target.jobId.isBlank() && reportCategory in setOf("fraud", "non_delivery")) {
                        Text("This category requires a related job. This conversation has no linked job.", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !reporting && reportDescription.trim().length in 20..5000,
                    onClick = {
                        val protection = protectionRepo
                        if (protection == null) {
                            error = "Protection service is not configured."
                            return@TextButton
                        }
                        reporting = true
                        error = ""
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    protection.submitReport(
                                        reportedUserId = target.participantId,
                                        category = reportCategory,
                                        description = reportDescription,
                                        jobId = target.jobId.takeIf { it.isNotBlank() }
                                    )
                                }
                            }.onSuccess {
                                reportTarget = null
                                reportDescription = ""
                                error = "Complaint submitted. The other user received a neutral review notice."
                            }.onFailure {
                                error = it.message ?: "Unable to submit complaint."
                            }
                            reporting = false
                        }
                    }
                ) { Text(if (reporting) "Submitting…" else "Submit report") }
            },
            dismissButton = {
                TextButton(enabled = !reporting, onClick = { reportTarget = null }) { Text("Cancel") }
            }
        )
    }
}


@Composable
fun RemoteNotificationsScreen(refreshKey: Int = 0) {
    val context = LocalContext.current
    val config = remember { RuntimeBackendConfig.current() }
    val tokenStore = remember { TokenStore(context.applicationContext) }
    val repo = remember(config) {
        if (config.isConfigured()) RemoteCommunicationRepository(SecureApiClient(config)) {
            tokenStore.readAccessToken()
        } else null
    }
    var notifications by remember { mutableStateOf<List<RemoteNotification>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var busyNotificationId by remember { mutableStateOf<String?>(null) }
    var menuNotificationId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteNotification by remember { mutableStateOf<RemoteNotification?>(null) }
    var selectedNotification by remember { mutableStateOf<RemoteNotification?>(null) }
    val scope = rememberCoroutineScope()

    fun loadNotifications() {
        if (repo == null) {
            loading = false
            error = "Backend is not configured."
            return
        }
        loading = true
        error = ""
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { repo.listNotifications() } }
                .onSuccess { notifications = it }
                .onFailure { error = it.message ?: "Unable to load notifications." }
            loading = false
        }
    }

    LaunchedEffect(repo, refreshKey) {
        loadNotifications()
        while (true) {
            delay(30_000L)
            loadNotifications()
        }
    }

    val pageBackground = androidx.compose.ui.graphics.Color(0xFFE7F0FF)
    // Unread notification cards stay clearly blue; opening one changes it to white.
    val unreadBackground = androidx.compose.ui.graphics.Color(0xFF2F80ED)
    val readBackground = androidx.compose.ui.graphics.Color.White
    val ink = androidx.compose.ui.graphics.Color(0xFF172B4D)
    val muted = androidx.compose.ui.graphics.Color(0xFF68778D)

    Surface(modifier = Modifier.fillMaxSize(), color = pageBackground) {
        Column(
            Modifier.fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(
                            androidx.compose.ui.graphics.Color(0xFFDCEAFF),
                            androidx.compose.ui.graphics.Color(0xFFEAF3FF)
                        )
                    )
                )
                .padding(16.dp)
        ) {
            if (selectedNotification != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    TextButton(onClick = { selectedNotification = null }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                        Spacer(Modifier.width(6.dp))
                        Text("Back")
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Notification details", style = MaterialTheme.typography.titleLarge, color = ink)
                }
                Spacer(Modifier.height(16.dp))
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
                ) {
                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            androidx.compose.foundation.Image(
                                painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_launcher),
                                contentDescription = "Freelance Hub logo",
                                modifier = Modifier.size(42.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                selectedNotification!!.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = ink
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(selectedNotification!!.message, color = ink, style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            formatNotificationTime(selectedNotification!!.createdAt),
                            style = MaterialTheme.typography.labelMedium,
                            color = muted
                        )
                    }
                }
            } else {
                Text("Notifications", style = MaterialTheme.typography.headlineSmall, color = ink)
                Spacer(Modifier.height(12.dp))
                if (loading && notifications.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (!loading && error.isBlank() && notifications.isEmpty()) {
                        Text("No notifications yet.", color = ink)
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(notifications, key = { it.id }) { notification ->
                            CompositionLocalProvider(
                                LocalViewConfiguration provides object : ViewConfiguration by LocalViewConfiguration.current {
                                    override val longPressTimeoutMillis: Long = 1000L
                                }
                            ) {
                                ElevatedCard(
                                    modifier = Modifier.fillMaxWidth().combinedClickable(
                                        onClick = {
                                            selectedNotification = notification
                                            if (!notification.read) {
                                                busyNotificationId = notification.id
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            repo?.markNotificationRead(notification.id)
                                                                ?: error("Backend is not configured.")
                                                            repo.listNotifications()
                                                        }
                                                    }.onSuccess { updated ->
                                                        notifications = updated
                                                        selectedNotification = updated.firstOrNull { it.id == notification.id }
                                                            ?: notification.copy(read = true)
                                                    }.onFailure {
                                                        error = it.message ?: "Unable to update notification."
                                                    }
                                                    busyNotificationId = null
                                                }
                                            }
                                        },
                                        onLongClick = { menuNotificationId = notification.id }
                                    ),
                                    colors = CardDefaults.elevatedCardColors(
                                        containerColor = if (notification.read) readBackground else unreadBackground,
                                        contentColor = if (notification.read) ink else androidx.compose.ui.graphics.Color.White
                                    ),
                                    elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        androidx.compose.foundation.Image(
                                            painter = androidx.compose.ui.res.painterResource(id = R.drawable.ic_launcher),
                                            contentDescription = "Freelance Hub logo",
                                            modifier = Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                        )
                                        Column(Modifier.weight(1f)) {
                                            Text(notification.title, style = MaterialTheme.typography.titleMedium, color = if (notification.read) ink else androidx.compose.ui.graphics.Color.White)
                                            Spacer(Modifier.height(3.dp))
                                            Text(notification.message, color = if (notification.read) ink else androidx.compose.ui.graphics.Color.White)
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                formatNotificationTime(notification.createdAt),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (notification.read) muted else androidx.compose.ui.graphics.Color(0xFFEAF2FF)
                                            )
                                        }
                                        Box {
                                            DropdownMenu(
                                                expanded = menuNotificationId == notification.id,
                                                onDismissRequest = { menuNotificationId = null }
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("Delete notification") },
                                                    leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
                                                    onClick = {
                                                        menuNotificationId = null
                                                        confirmDeleteNotification = notification
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDeleteNotification?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteNotification = null },
            title = { Text("Delete notification?") },
            text = { Text("Are you sure you want to permanently delete this notification?") },
            confirmButton = {
                TextButton(
                    enabled = busyNotificationId != target.id,
                    onClick = {
                        busyNotificationId = target.id
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    repo?.deleteNotification(target.id)
                                        ?: error("Backend is not configured.")
                                    repo.listNotifications()
                                }
                            }.onSuccess { notifications = it }
                                .onFailure { error = it.message ?: "Unable to delete notification." }
                            busyNotificationId = null
                            confirmDeleteNotification = null
                        }
                    }
                ) { Text("Delete", color = androidx.compose.ui.graphics.Color(0xFFB3261E)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteNotification = null }) { Text("Cancel") }
            }
        )
    }
}

private fun formatNotificationTime(createdAt: String): String {
    return runCatching {
        val instant = runCatching { java.time.Instant.parse(createdAt) }
            .getOrElse { java.time.OffsetDateTime.parse(createdAt).toInstant() }
        val now = java.time.Instant.now()
        val seconds = java.time.Duration.between(instant, now).seconds.coerceAtLeast(0)
        when {
            seconds < 60 -> "এইমাত্র"
            seconds < 3600 -> "${seconds / 60} minutes"
            seconds < 86400 -> "${seconds / 3600} hours"
            else -> instant.atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("dd - MM - yyyy", java.util.Locale.getDefault()))
        }
    }.getOrElse {
        createdAt.takeIf { it.isNotBlank() } ?: "সময় পাওয়া যায়নি"
    }
}

@Composable fun ReviewScreen(repo:AppRepository,j:Job,back:()->Unit,onSubmit:(Review)->Unit){
    val p=repo.profile();val accepted=repo.proposals().firstOrNull{it.jobId==j.id && it.status==com.freelancehub.app.data.ProposalStatus.ACCEPTED};
    val reviewee=if(p.email.equals(j.ownerEmail,true)) accepted?.freelancerEmail.orEmpty() else j.ownerEmail
    val revieweeName=if(p.email.equals(j.ownerEmail,true)) accepted?.freelancerName.orEmpty() else j.client
    var rating by remember{mutableStateOf(5)};var comment by remember{mutableStateOf("")};
    Column(Modifier.fillMaxSize().padding(20.dp)){Text("Review completed work",style=MaterialTheme.typography.headlineSmall);Text(j.title);Text("Reviewing: ${revieweeName.ifBlank{reviewee}}",style=MaterialTheme.typography.titleMedium);Spacer(Modifier.height(12.dp));
        Text("Rating: $rating / 5",style=MaterialTheme.typography.titleMedium);Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){(1..5).forEach{n->Button(onClick={rating=n},enabled=rating!=n){Text(n.toString())}}};Spacer(Modifier.height(10.dp));
        OutlinedTextField(comment,{comment=it},label={Text("Comment (optional)")},minLines=4,modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(12.dp));
        Button(onClick={if(reviewee.isNotBlank())onSubmit(Review(j.id,p.email,p.name,reviewee,revieweeName,rating,comment))},enabled=reviewee.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Submit review")};Text("Reviews can be submitted once per participant per completed job.");TextButton(onClick=back){Text("Cancel")}}
}

private data class RemoteProfileScreenSnapshot(
    val profile: RemoteAccount,
    val reviews: List<RemoteFreelancerReview>,
    val publicProfile: RemotePublicFreelancerProfile?,
    val profileBitmap: android.graphics.Bitmap?,
    val coverBitmap: android.graphics.Bitmap?
)

private object RemoteProfileScreenCache {
    @Volatile var value: RemoteProfileScreenSnapshot? = null
}

@Composable
fun RemoteProfileScreen(
    marketplace: RemoteMarketplaceRepository,
    account: RemoteAccountRepository,
    role: UserRole,
    auth: com.freelancehub.app.auth.AuthService,
    edit: () -> Unit,
    logout: () -> Unit,
    cacheRepo: AppRepository? = null
) {
    val context = LocalContext.current
    val cached = RemoteProfileScreenCache.value
    var profile by remember { mutableStateOf<RemoteAccount?>(cached?.profile) }
    var freelancerReviews by remember { mutableStateOf(cached?.reviews ?: emptyList()) }
    var freelancerPublicProfile by remember { mutableStateOf<RemotePublicFreelancerProfile?>(cached?.publicProfile) }
    var activityError by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(cached?.profile == null) }
    var savingPhoto by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var profileBitmap by remember { mutableStateOf(cached?.profileBitmap) }
    var coverBitmap by remember { mutableStateOf(cached?.coverBitmap) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (profile == null) loading = true
        activityError = ""
        scope.launch(Dispatchers.IO) {
            val result = runCatching { account.currentUser() }
            val loadedProfile = result.getOrNull()
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    profile = it
                    cacheRepo?.cacheRemoteProfile(it)
                    loading = false
                    RemoteProfileScreenCache.value = RemoteProfileScreenSnapshot(
                        it, freelancerReviews, freelancerPublicProfile, profileBitmap, coverBitmap
                    )
                }.onFailure {
                    error = it.message ?: "Unable to load profile."
                    loading = false
                }
            }
            if (loadedProfile != null && role == UserRole.FREELANCER) {
                coroutineScope {
                    val reviewsTask = async(Dispatchers.IO) {
                        runCatching { marketplace.listFreelancerReviews(loadedProfile.id, 20) }
                    }
                    val statsTask = async(Dispatchers.IO) {
                        runCatching { account.getPublicFreelancerProfile(loadedProfile.id) }
                    }
                    val reviewsResult = reviewsTask.await()
                    val statsResult = statsTask.await()
                    withContext(Dispatchers.Main) {
                        reviewsResult.onSuccess { freelancerReviews = it }
                            .onFailure { activityError = it.message ?: "Unable to load freelancer reviews." }
                        statsResult.onSuccess { freelancerPublicProfile = it }
                            .onFailure { activityError = it.message ?: "Unable to load lifetime rating summary." }
                        RemoteProfileScreenCache.value = RemoteProfileScreenSnapshot(
                            loadedProfile, freelancerReviews, freelancerPublicProfile, profileBitmap, coverBitmap
                        )
                    }
                }
            }
        }
    }

    fun uploadSelected(uri: Uri, isCover: Boolean) {
        if (savingPhoto) return
        savingPhoto = true
        error = ""
        notice = ""
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val resolver = context.contentResolver
                val type = resolver.getType(uri)?.lowercase()
                    ?: throw IllegalArgumentException("Unable to identify this image type.")
                val contentType = when (type) {
                    "image/jpeg", "image/jpg" -> "image/jpeg"
                    "image/png" -> "image/png"
                    "image/webp" -> "image/webp"
                    else -> throw IllegalArgumentException("Choose a JPEG, PNG, or WebP image.")
                }
                val bytes = resolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 5 * 1024 * 1024) { "Image must be 5 MB or smaller." }
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                } ?: throw IllegalStateException("Unable to read the selected image.")
                require(bytes.isNotEmpty()) { "The selected image is empty." }
                if (isCover) account.updateCoverPhoto(bytes, contentType)
                else account.updateProfilePhoto(bytes, contentType)
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    profile = it
                    cacheRepo?.cacheRemoteProfile(it)
                    if (isCover) coverBitmap = null else profileBitmap = null
                    RemoteProfileScreenCache.value = RemoteProfileScreenCache.value?.copy(profile = it)
                    notice = if (isCover) "Cover photo saved successfully." else "Profile photo saved successfully."
                }.onFailure { e -> error = e.message ?: "The photo could not be saved." }
                savingPhoto = false
            }
        }
    }

    val profilePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadSelected(uri, false)
    }
    val coverPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadSelected(uri, true)
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(profile?.photoPath, profile?.coverPhotoUrl) {
        val current = profile
        if (current != null && (profileBitmap == null || coverBitmap == null)) {
            withContext(Dispatchers.IO) {
                val cachedPhoto = if (profileBitmap == null) cacheRepo?.cachedProfileImage("profile")?.let { bytes ->
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                } else profileBitmap
                val cachedCover = if (coverBitmap == null) cacheRepo?.cachedProfileImage("cover")?.let { bytes ->
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                } else coverBitmap
                withContext(Dispatchers.Main) {
                    if (cachedPhoto != null) profileBitmap = cachedPhoto
                    if (cachedCover != null) coverBitmap = cachedCover
                }
                val photo = if (cachedPhoto == null) current.photoPath?.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching {
                        account.downloadProfilePhoto(path).also { bytes -> cacheRepo?.cacheProfileImage("profile", bytes) }
                            .let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    }.getOrNull()
                } else cachedPhoto
                val cover = if (cachedCover == null) current.coverPhotoUrl?.let { url ->
                    runCatching {
                        java.net.URL(url).openConnection().apply {
                            connectTimeout = 5000
                            readTimeout = 5000
                        }.getInputStream().use { it.readBytes() }.also { bytes ->
                            cacheRepo?.cacheProfileImage("cover", bytes)
                        }.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    }.getOrNull()
                } else cachedCover
                withContext(Dispatchers.Main) {
                    if (photo != null) profileBitmap = photo
                    if (cover != null) coverBitmap = cover
                    RemoteProfileScreenCache.value = RemoteProfileScreenCache.value?.copy(
                        profileBitmap = profileBitmap, coverBitmap = coverBitmap
                    )
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF3F6FC))
            .verticalScroll(rememberScrollState())
    ) {
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
        if (notice.isNotBlank()) Text(notice, color = androidx.compose.ui.graphics.Color(0xFF168675), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (savingPhoto) Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("Uploading and saving photo securely…")
        }

        profile?.let { p ->
            Box(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.fillMaxWidth().height(190.dp)
                        .background(androidx.compose.ui.graphics.Color(0xFF3157D5))
                ) {
                    if (coverBitmap != null) {
                        androidx.compose.foundation.Image(
                            bitmap = coverBitmap!!.asImageBitmap(),
                            contentDescription = "Cover photo",
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            Icon(Icons.Filled.Image, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f), modifier = Modifier.size(44.dp))
                            if (p.coverPhotoUrl.isNullOrBlank()) Text("Add a cover photo", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 18.dp))
                        }
                    }
                    IconButton(
                        onClick = { coverPhotoPicker.launch("image/*") },
                        enabled = !savingPhoto,
                        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(10.dp).size(40.dp)
                            .background(androidx.compose.ui.graphics.Color(0xCC102A56), androidx.compose.foundation.shape.CircleShape)
                    ) {
                        Icon(Icons.Filled.CameraAlt, contentDescription = "Change cover photo", tint = androidx.compose.ui.graphics.Color.White)
                    }
                }
                Column(Modifier.fillMaxWidth().padding(top = 142.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box {
                            Surface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                color = androidx.compose.ui.graphics.Color.White,
                                modifier = Modifier.size(104.dp),
                                shadowElevation = 5.dp
                            ) {
                                Box(
                                    Modifier.padding(4.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(androidx.compose.ui.graphics.Color(0xFFE7EDFA)),
                                    contentAlignment = androidx.compose.ui.Alignment.Center
                                ) {
                                    if (profileBitmap != null) {
                                        androidx.compose.foundation.Image(
                                            bitmap = profileBitmap!!.asImageBitmap(),
                                            contentDescription = "Profile photo",
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.Filled.Person, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF3157D5), modifier = Modifier.size(48.dp))
                                    }
                                }
                            }
                            IconButton(
                                onClick = { profilePhotoPicker.launch("image/*") },
                                enabled = !savingPhoto,
                                modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd)
                                    .size(34.dp).background(androidx.compose.ui.graphics.Color(0xFF3157D5), androidx.compose.foundation.shape.CircleShape)
                            ) {
                                Icon(Icons.Filled.CameraAlt, contentDescription = "Change profile photo", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                        Column(Modifier.weight(1f).padding(top = 52.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(p.displayName.ifBlank { "Your profile" }, style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                            Text(role.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                            Text("Member Since · ${formatMemberSince(p.createdAt)}", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                        }
                    }
                }
            }

ElevatedCard(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("About", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                    if (p.bio.isNotBlank()) Text(p.bio)
                    else Text("Add a short introduction to your professional profile.", color = androidx.compose.ui.graphics.Color(0xFF65748B))
                    if (p.capabilities.isNotBlank()) Text("Services: ${p.capabilities}")
                    if (p.skills.isNotBlank()) Text("Skills: ${p.skills}")
                }
            }

            if (role == UserRole.FREELANCER) {
            ElevatedCard(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
            ) {
                val completedJobs = freelancerPublicProfile?.completedJobs ?: 0
                val activeJobs = freelancerPublicProfile?.activeJobs ?: 0
                val completedUsd = String.format(
                    java.util.Locale.US,
                    "$%.2f",
                    (freelancerPublicProfile?.completedUsdMinor ?: 0L) / 100.0
                )
                val lifetimeReviewCount = freelancerPublicProfile?.reviewCount
                val lifetimeAverageRating = freelancerPublicProfile?.averageRating
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Work Statistics", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(activeJobs.toString(), style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color(0xFF3157D5), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("Active jobs", style = MaterialTheme.typography.bodySmall)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(completedJobs.toString(), style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color(0xFF102A56), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("Completed jobs", style = MaterialTheme.typography.bodySmall)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(completedUsd, style = MaterialTheme.typography.titleMedium, color = androidx.compose.ui.graphics.Color(0xFF176B49), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            Text("Completed value (USD)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(
                        "Total jobs: ${activeJobs + completedJobs}",
                        style = MaterialTheme.typography.bodySmall,
                        color = androidx.compose.ui.graphics.Color(0xFF65748B)
                    )
                    Text(
                        when {
                            lifetimeReviewCount == null || lifetimeAverageRating == null -> "Lifetime rating summary unavailable"
                            lifetimeReviewCount == 0 -> "No client reviews yet"
                            else -> String.format(java.util.Locale.US, "★ %.1f average · %d total client reviews", lifetimeAverageRating, lifetimeReviewCount)
                        },
                        color = androidx.compose.ui.graphics.Color(0xFF9A6900),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (activityError.isNotBlank()) Text(activityError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            ElevatedCard(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Client Reviews", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                    if (freelancerReviews.isEmpty()) {
                        Text("Completed client reviews will appear here.", color = androidx.compose.ui.graphics.Color(0xFF65748B))
                    } else {
                        freelancerReviews.forEachIndexed { index, review ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${"★".repeat(review.rating.coerceIn(0, 5))}  ${review.rating}/5", color = androidx.compose.ui.graphics.Color(0xFFFFB300), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                if (review.reviewText.isNotBlank()) Text(review.reviewText)
                                Text("Verified completed contract", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                            }
                            if (index < freelancerReviews.lastIndex) Divider(color = androidx.compose.ui.graphics.Color(0xFFE7ECF5))
                        }
                    }
                }
            }
            }
        }
    }
}


private fun loadRemoteCoverBitmap(rawUrl: String): android.graphics.Bitmap? {
    val parsed = runCatching { java.net.URL(rawUrl) }.getOrNull() ?: return null
    if (!parsed.protocol.equals("https", ignoreCase = true)) return null

    val connection = runCatching {
        parsed.openConnection().apply {
            connectTimeout = 10000
            readTimeout = 10000
            useCaches = false
        }
    }.getOrNull() ?: return null

    return try {
        val length = connection.getHeaderFieldLong("Content-Length", -1L)
        if (length > 5L * 1024 * 1024) return null
        val bytes = connection.getInputStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > 5 * 1024 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    } finally {
        (connection as? java.net.HttpURLConnection)?.disconnect()
    }
}

@Composable
fun RemotePublicClientProfileScreen(
    clientId: String,
    account: RemoteAccountRepository,
    marketplace: RemoteMarketplaceRepository,
    conversationId: String?,
    back: () -> Unit,
    openMessages: (String) -> Unit
) {
    var profile by remember(clientId) { mutableStateOf<RemotePublicProfile?>(null) }
    var workHistory by remember(clientId) { mutableStateOf<List<RemoteClientWorkHistoryItem>>(emptyList()) }
    var loadingProfile by remember(clientId) { mutableStateOf(true) }
    var historyLoading by remember(clientId) { mutableStateOf(true) }
    var profileError by remember(clientId) { mutableStateOf("") }
    var historyError by remember(clientId) { mutableStateOf("") }
    var profilePhotoBitmap by remember(clientId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var coverPhotoBitmap by remember(clientId) { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(clientId) {
        val loadedProfile = withContext(Dispatchers.IO) {
            runCatching { account.getPublicProfile(clientId) }
        }
        loadedProfile.onSuccess { profile = it }
            .onFailure { profileError = it.message ?: "Unable to load client profile." }
        loadingProfile = false

        val loadedHistory = withContext(Dispatchers.IO) {
            runCatching { marketplace.getPublicClientWorkHistory(clientId) }
        }
        loadedHistory.onSuccess { workHistory = it }
            .onFailure { historyError = it.message ?: "Client work history is temporarily unavailable." }
        historyLoading = false
    }

    LaunchedEffect(profile?.photoPath, profile?.coverPhotoUrl) {
        val current = profile ?: return@LaunchedEffect
        profilePhotoBitmap = null
        coverPhotoBitmap = null
        withContext(Dispatchers.IO) {
            val photo = current.photoPath?.takeIf { it.isNotBlank() }?.let { path ->
                runCatching {
                    account.downloadProfilePhoto(path).let { bytes ->
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }.getOrNull()
            }
            val cover = current.coverPhotoUrl?.let(::loadRemoteCoverBitmap)
            withContext(Dispatchers.Main) {
                profilePhotoBitmap = photo
                coverPhotoBitmap = cover
            }
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0xFFF3F6FC))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = back) {
            Icon(Icons.Filled.ArrowBack, contentDescription = "Back to messages")
            Spacer(Modifier.width(6.dp))
            Text("Back to messages")
        }

        if (loadingProfile && profile == null) {
            Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        if (profileError.isNotBlank()) {
            Text(profileError, color = MaterialTheme.colorScheme.error)
        }

        profile?.let { client ->
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column {
                    Box(
                        Modifier.fillMaxWidth().height(170.dp)
                            .background(androidx.compose.ui.graphics.Color(0xFF3157D5))
                    ) {
                        if (coverPhotoBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = coverPhotoBitmap!!.asImageBitmap(),
                                contentDescription = "Client cover photo",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Icon(
                                    Icons.Filled.Image,
                                    contentDescription = "Cover photo",
                                    tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f),
                                    modifier = Modifier.size(42.dp)
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            Modifier.size(84.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(androidx.compose.ui.graphics.Color(0xFFE5EBF7)),
                            contentAlignment = androidx.compose.ui.Alignment.Center
                        ) {
                            if (profilePhotoBitmap != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = profilePhotoBitmap!!.asImageBitmap(),
                                    contentDescription = "Client profile photo",
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                )
                            } else {
                                Icon(
                                    Icons.Filled.AccountCircle,
                                    contentDescription = "Client profile photo",
                                    tint = androidx.compose.ui.graphics.Color(0xFF65748B),
                                    modifier = Modifier.size(70.dp)
                                )
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                client.displayName.ifBlank { "Freelance Hub client" },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                color = androidx.compose.ui.graphics.Color(0xFF102A56)
                            )
                            if (client.country.isNotBlank()) {
                                Text(client.country, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                            }
                        }
                    }
                }
            }

            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    OutlinedButton(
                        onClick = { conversationId?.let(openMessages) },
                        enabled = conversationId != null,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Mail, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Messages")
                    }
                }
            }

            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Client Work History",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = androidx.compose.ui.graphics.Color(0xFF102A56)
                    )
                    when {
                        historyLoading -> Text("Loading work history…", color = androidx.compose.ui.graphics.Color(0xFF65748B))
                        historyError.isNotBlank() -> Text(historyError, color = MaterialTheme.colorScheme.error)
                        workHistory.isEmpty() -> Text("No public work history yet.", color = androidx.compose.ui.graphics.Color(0xFF65748B))
                        else -> workHistory.forEachIndexed { index, item ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                    color = androidx.compose.ui.graphics.Color(0xFF102A56)
                                )
                                Text(
                                    item.status.replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.status == "completed")
                                        androidx.compose.ui.graphics.Color(0xFF16834A)
                                    else androidx.compose.ui.graphics.Color(0xFF3157D5)
                                )
                            }
                            if (index < workHistory.lastIndex) {
                                Divider(color = androidx.compose.ui.graphics.Color(0xFFE7ECF5))
                            }
                        }
                    }
                }
            }

            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "About",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = androidx.compose.ui.graphics.Color(0xFF102A56)
                    )
                    Text(client.bio.ifBlank { "No introduction has been added yet." })
                    if (client.capabilities.isNotBlank()) Text("Services: ${client.capabilities}")
                    if (client.skills.isNotBlank()) Text("Skills: ${client.skills}")
                }
            }
        }
    }
}

@Composable
fun RemotePublicFreelancerProfileScreen(
    freelancerId: String,
    account: RemoteAccountRepository,
    back: () -> Unit
) {
    var profile by remember(freelancerId) { mutableStateOf<RemotePublicFreelancerProfile?>(null) }
    var loading by remember(freelancerId) { mutableStateOf(true) }
    var error by remember(freelancerId) { mutableStateOf("") }
    var profilePhotoBitmap by remember(freelancerId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var coverPhotoBitmap by remember(freelancerId) { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(freelancerId) {
        withContext(Dispatchers.IO) {
            runCatching { account.getPublicFreelancerProfile(freelancerId) }
                .onSuccess { loaded -> withContext(Dispatchers.Main) { profile = loaded; loading = false } }
                .onFailure { failure -> withContext(Dispatchers.Main) { error = failure.message ?: "Unable to load freelancer profile."; loading = false } }
        }
    }

    LaunchedEffect(profile?.photoPath, profile?.coverPhotoUrl) {
        val current = profile
        profilePhotoBitmap = null
        coverPhotoBitmap = null
        if (current != null) {
            withContext(Dispatchers.IO) {
                val photo = current.photoPath?.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching {
                        account.downloadProfilePhoto(path).let { bytes ->
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    }.getOrNull()
                }
                val cover = current.coverPhotoUrl?.let(::loadRemoteCoverBitmap)
                withContext(Dispatchers.Main) {
                    profilePhotoBitmap = photo
                    coverPhotoBitmap = cover
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF3F6FC))
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = back) { Text("Back to work review") }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        profile?.let { p ->
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column {
                    Box(
                        Modifier.fillMaxWidth().height(170.dp)
                            .background(androidx.compose.ui.graphics.Color(0xFF3157D5))
                    ) {
                        if (coverPhotoBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = coverPhotoBitmap!!.asImageBitmap(),
                                contentDescription = "Freelancer cover photo",
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Icon(
                                    Icons.Filled.Image,
                                    contentDescription = "Cover photo unavailable",
                                    tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.75f),
                                    modifier = Modifier.size(42.dp)
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            Modifier.size(82.dp)
                                .background(androidx.compose.ui.graphics.Color(0xFFE5EBF7), androidx.compose.foundation.shape.CircleShape),
                            contentAlignment = androidx.compose.ui.Alignment.Center
                        ) {
                            if (profilePhotoBitmap != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = profilePhotoBitmap!!.asImageBitmap(),
                                    contentDescription = "Freelancer profile photo",
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                        .clip(androidx.compose.foundation.shape.CircleShape)
                                )
                            } else {
                                Icon(
                                    Icons.Filled.AccountCircle,
                                    contentDescription = "Profile photo unavailable",
                                    tint = androidx.compose.ui.graphics.Color(0xFF65748B),
                                    modifier = Modifier.size(68.dp)
                                )
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(p.displayName, style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            if (p.country.isNotBlank()) Text(p.country, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                            Text(
                                if (p.reviewCount == 0) "No client ratings yet"
                                else String.format(java.util.Locale.US, "★ %.1f · %d client reviews", p.averageRating, p.reviewCount),
                                color = androidx.compose.ui.graphics.Color(0xFF9A6900),
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Work Statistics", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(p.activeJobs.toString(), style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color(0xFF3157D5))
                            Text("Active Jobs", style = MaterialTheme.typography.bodySmall)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(p.completedJobs.toString(), style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color(0xFF176B49))
                            Text("Completed Jobs", style = MaterialTheme.typography.bodySmall)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(String.format(java.util.Locale.US, "$%.2f", p.completedUsdMinor / 100.0), style = MaterialTheme.typography.titleMedium, color = androidx.compose.ui.graphics.Color(0xFF176B49))
                            Text("Completed Value (USD)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("About", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Text(p.bio.ifBlank { "No introduction has been added yet." })
                    if (p.capabilities.isNotBlank()) Text("Services: ${p.capabilities}")
                    if (p.skills.isNotBlank()) Text("Skills: ${p.skills}")
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Client Reviews", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    if (p.reviews.isEmpty()) {
                        Text("Verified client reviews will appear here.", color = androidx.compose.ui.graphics.Color(0xFF65748B))
                    } else {
                        p.reviews.forEachIndexed { index, review ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${"★".repeat(review.rating.coerceIn(0, 5))}  ${review.rating}/5", color = androidx.compose.ui.graphics.Color(0xFFFFB300), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                if (review.reviewText.isNotBlank()) Text(review.reviewText)
                                Text("Verified completed contract", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                            }
                            if (index < p.reviews.lastIndex) Divider(color = androidx.compose.ui.graphics.Color(0xFFE7ECF5))
                        }
                    }
                }
            }
        }
    }
}

private fun formatMemberSince(createdAt: String): String {
    if (createdAt.isBlank()) return "Date unavailable"
    return runCatching {
        java.time.Instant.parse(createdAt)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.getDefault()))
    }.getOrDefault("Date unavailable")
}

@Composable
fun RemoteSettingsScreen(account: RemoteAccountRepository, auth: com.freelancehub.app.auth.AuthService, back: () -> Unit) {
    var profile by remember { mutableStateOf<RemoteAccount?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var security by remember { mutableStateOf(false) }
    var editProfessional by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun reloadProfile() {
        loading = true
        error = ""
        scope.launch(Dispatchers.IO) {
            val result = runCatching { account.currentUser() }
            withContext(Dispatchers.Main) {
                result.onSuccess { profile = it }
                    .onFailure { error = it.message ?: "Unable to load account settings." }
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { reloadProfile() }
    val current = profile

    if (current != null && editProfessional) {
        RemoteProfileEditor(
            profile = current,
            account = account,
            done = { editProfessional = false; reloadProfile() },
            cancel = { editProfessional = false },
            openSecurity = { security = true }
        )
        return
    }

    if (current != null && security) {
        RemoteAccountSecurityScreen(
            auth = auth,
            account = account,
            currentEmail = current.email,
            initialPhone = current.mobileNumber,
            done = { security = false; reloadProfile() },
            back = { security = false; reloadProfile() }
        )
        return
    }

    Column(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0xFFF3F6FC))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            color = androidx.compose.ui.graphics.Color(0xFF102A56)
        ) {
            Column(
                Modifier.background(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(
                            androidx.compose.ui.graphics.Color(0xFF102A56),
                            androidx.compose.ui.graphics.Color(0xFF3157D5)
                        )
                    )
                ).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color(0xFFDAE5FF),
                    modifier = Modifier.size(30.dp)
                )
                Text("ACCOUNT SETTINGS", color = androidx.compose.ui.graphics.Color(0xFFDAE5FF), style = MaterialTheme.typography.labelMedium)
                Text(
                    "Manage your account",
                    color = androidx.compose.ui.graphics.Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Text(
                    "Your profile page is for your profile and cover photos only. Manage sensitive account changes securely here.",
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.88f),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        if (loading) CircularProgressIndicator()
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)

        current?.let { p ->
            ElevatedCard(
                Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        color = androidx.compose.ui.graphics.Color(0xFFE8EEFF)
                    ) {
                        Icon(
                            Icons.Filled.Security,
                            contentDescription = null,
                            tint = androidx.compose.ui.graphics.Color(0xFF3157D5),
                            modifier = Modifier.padding(12.dp).size(26.dp)
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Account security", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                        Text("Verified email, mobile number and password changes", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                        Text(p.email, style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF3157D5))
                    }
                    Icon(Icons.Filled.ChevronRight, contentDescription = "Open account security", tint = androidx.compose.ui.graphics.Color(0xFF3157D5))
                }
                Button(
                    onClick = { security = true },
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).height(50.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.Security, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Open Security Center")
                }
            }
        }

        ElevatedCard(
            Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Professional profile", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF102A56))
                Text("Edit your Bio, Services and Skills & Tools. These details appear on your public profile.", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFF65748B))
                Button(
                    onClick = { editProfessional = true },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Edit professional profile")
                }
            }
        }

        OutlinedButton(
            onClick = back,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
        ) { Text("Back to profile") }
    }
}

@Composable fun RemoteProfileEditor(profile:RemoteAccount,account:RemoteAccountRepository,done:()->Unit,cancel:()->Unit,openSecurity:(String)->Unit){
    var name by remember{mutableStateOf(profile.displayName)}
    var bio by remember{mutableStateOf(profile.bio)}
    var capabilities by remember{mutableStateOf(profile.capabilities)}
    var skills by remember{mutableStateOf(profile.skills)}
    val countries=listOf(
        "Afghanistan" to "+93",
        "Albania" to "+355",
        "Algeria" to "+213",
        "American Samoa" to "+1",
        "Andorra" to "+376",
        "Angola" to "+244",
        "Anguilla" to "+1",
        "Antigua and Barbuda" to "+1",
        "Argentina" to "+54",
        "Armenia" to "+374",
        "Aruba" to "+297",
        "Australia" to "+61",
        "Austria" to "+43",
        "Azerbaijan" to "+994",
        "Bahamas" to "+1",
        "Bahrain" to "+973",
        "Bangladesh" to "+880",
        "Barbados" to "+1",
        "Belarus" to "+375",
        "Belgium" to "+32",
        "Belize" to "+501",
        "Benin" to "+229",
        "Bermuda" to "+1",
        "Bhutan" to "+975",
        "Bolivia" to "+591",
        "Bonaire, Sint Eustatius and Saba" to "+599",
        "Bosnia and Herzegovina" to "+387",
        "Botswana" to "+267",
        "Brazil" to "+55",
        "British Indian Ocean Territory" to "+246",
        "British Virgin Islands" to "+1",
        "Brunei" to "+673",
        "Bulgaria" to "+359",
        "Burkina Faso" to "+226",
        "Burundi" to "+257",
        "Cambodia" to "+855",
        "Cameroon" to "+237",
        "Canada" to "+1",
        "Cape Verde" to "+238",
        "Cayman Islands" to "+1",
        "Central African Republic" to "+236",
        "Chad" to "+235",
        "Chile" to "+56",
        "China" to "+86",
        "Christmas Island" to "+61",
        "Cocos (Keeling) Islands" to "+61",
        "Colombia" to "+57",
        "Comoros" to "+269",
        "Congo" to "+242",
        "Cook Islands" to "+682",
        "Costa Rica" to "+506",
        "Côte d’Ivoire" to "+225",
        "Croatia" to "+385",
        "Cuba" to "+53",
        "Curaçao" to "+599",
        "Cyprus" to "+357",
        "Czechia" to "+420",
        "Democratic Republic of the Congo" to "+243",
        "Denmark" to "+45",
        "Djibouti" to "+253",
        "Dominica" to "+1",
        "Dominican Republic" to "+1",
        "Ecuador" to "+593",
        "Egypt" to "+20",
        "El Salvador" to "+503",
        "Equatorial Guinea" to "+240",
        "Eritrea" to "+291",
        "Estonia" to "+372",
        "Eswatini" to "+268",
        "Ethiopia" to "+251",
        "Falkland Islands" to "+500",
        "Faroe Islands" to "+298",
        "Fiji" to "+679",
        "Finland" to "+358",
        "France" to "+33",
        "French Guiana" to "+594",
        "French Polynesia" to "+689",
        "French Southern Territories" to "+262",
        "Gabon" to "+241",
        "Gambia" to "+220",
        "Georgia" to "+995",
        "Germany" to "+49",
        "Ghana" to "+233",
        "Gibraltar" to "+350",
        "Greece" to "+30",
        "Greenland" to "+299",
        "Grenada" to "+1",
        "Guadeloupe" to "+590",
        "Guam" to "+1",
        "Guatemala" to "+502",
        "Guernsey" to "+44",
        "Guinea" to "+224",
        "Guinea-Bissau" to "+245",
        "Guyana" to "+592",
        "Haiti" to "+509",
        "Honduras" to "+504",
        "Hong Kong" to "+852",
        "Hungary" to "+36",
        "Iceland" to "+354",
        "India" to "+91",
        "Indonesia" to "+62",
        "Iran" to "+98",
        "Iraq" to "+964",
        "Ireland" to "+353",
        "Isle of Man" to "+44",
        "Israel" to "+972",
        "Italy" to "+39",
        "Jamaica" to "+1",
        "Japan" to "+81",
        "Jersey" to "+44",
        "Jordan" to "+962",
        "Kazakhstan" to "+7",
        "Kenya" to "+254",
        "Kiribati" to "+686",
        "Kosovo" to "+383",
        "Kuwait" to "+965",
        "Kyrgyzstan" to "+996",
        "Laos" to "+856",
        "Latvia" to "+371",
        "Lebanon" to "+961",
        "Lesotho" to "+266",
        "Liberia" to "+231",
        "Libya" to "+218",
        "Liechtenstein" to "+423",
        "Lithuania" to "+370",
        "Luxembourg" to "+352",
        "Macao" to "+853",
        "Madagascar" to "+261",
        "Malawi" to "+265",
        "Malaysia" to "+60",
        "Maldives" to "+960",
        "Mali" to "+223",
        "Malta" to "+356",
        "Marshall Islands" to "+692",
        "Martinique" to "+596",
        "Mauritania" to "+222",
        "Mauritius" to "+230",
        "Mayotte" to "+262",
        "Mexico" to "+52",
        "Micronesia" to "+691",
        "Moldova" to "+373",
        "Monaco" to "+377",
        "Mongolia" to "+976",
        "Montenegro" to "+382",
        "Montserrat" to "+1",
        "Morocco" to "+212",
        "Mozambique" to "+258",
        "Myanmar" to "+95",
        "Namibia" to "+264",
        "Nauru" to "+674",
        "Nepal" to "+977",
        "Netherlands" to "+31",
        "New Caledonia" to "+687",
        "New Zealand" to "+64",
        "Nicaragua" to "+505",
        "Niger" to "+227",
        "Nigeria" to "+234",
        "Niue" to "+683",
        "Norfolk Island" to "+672",
        "North Korea" to "+850",
        "North Macedonia" to "+389",
        "Northern Mariana Islands" to "+1",
        "Norway" to "+47",
        "Oman" to "+968",
        "Pakistan" to "+92",
        "Palau" to "+680",
        "Palestine" to "+970",
        "Panama" to "+507",
        "Papua New Guinea" to "+675",
        "Paraguay" to "+595",
        "Peru" to "+51",
        "Philippines" to "+63",
        "Pitcairn Islands" to "+64",
        "Poland" to "+48",
        "Portugal" to "+351",
        "Puerto Rico" to "+1",
        "Qatar" to "+974",
        "Réunion" to "+262",
        "Romania" to "+40",
        "Russia" to "+7",
        "Rwanda" to "+250",
        "Saint Barthélemy" to "+590",
        "Saint Helena, Ascension and Tristan da Cunha" to "+290",
        "Saint Kitts and Nevis" to "+1",
        "Saint Lucia" to "+1",
        "Saint Martin" to "+590",
        "Saint Pierre and Miquelon" to "+508",
        "Saint Vincent and the Grenadines" to "+1",
        "Samoa" to "+685",
        "San Marino" to "+378",
        "São Tomé and Príncipe" to "+239",
        "Saudi Arabia" to "+966",
        "Senegal" to "+221",
        "Serbia" to "+381",
        "Seychelles" to "+248",
        "Sierra Leone" to "+232",
        "Singapore" to "+65",
        "Sint Maarten" to "+1",
        "Slovakia" to "+421",
        "Slovenia" to "+386",
        "Solomon Islands" to "+677",
        "Somalia" to "+252",
        "South Africa" to "+27",
        "South Korea" to "+82",
        "South Sudan" to "+211",
        "Spain" to "+34",
        "Sri Lanka" to "+94",
        "Sudan" to "+249",
        "Suriname" to "+597",
        "Svalbard and Jan Mayen" to "+47",
        "Sweden" to "+46",
        "Switzerland" to "+41",
        "Syria" to "+963",
        "Taiwan" to "+886",
        "Tajikistan" to "+992",
        "Tanzania" to "+255",
        "Thailand" to "+66",
        "Timor-Leste" to "+670",
        "Togo" to "+228",
        "Tokelau" to "+690",
        "Tonga" to "+676",
        "Trinidad and Tobago" to "+1",
        "Tunisia" to "+216",
        "Türkiye" to "+90",
        "Turkmenistan" to "+993",
        "Turks and Caicos Islands" to "+1",
        "Tuvalu" to "+688",
        "Uganda" to "+256",
        "Ukraine" to "+380",
        "United Arab Emirates" to "+971",
        "United Kingdom" to "+44",
        "United States" to "+1",
        "United States Virgin Islands" to "+1",
        "Uruguay" to "+598",
        "Uzbekistan" to "+998",
        "Vanuatu" to "+678",
        "Vatican City" to "+39",
        "Venezuela" to "+58",
        "Vietnam" to "+84",
        "Wallis and Futuna" to "+681",
        "Western Sahara" to "+212",
        "Yemen" to "+967",
        "Zambia" to "+260",
        "Zimbabwe" to "+263"
    )
    val existingCountry= countries.filter{profile.mobileNumber.trim().startsWith(it.second)}.maxByOrNull{it.second.length}
    var countryCode by remember(profile.mobileNumber){mutableStateOf(existingCountry?.second ?: "+971")}
    var mobileNumber by remember(profile.mobileNumber){mutableStateOf(if(existingCountry!=null) profile.mobileNumber.trim().removePrefix(existingCountry.second).trim() else profile.mobileNumber.trim().removePrefix("+971").trim())}
    var showCountryPicker by remember{mutableStateOf(false)}
    var countrySearch by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val navy=androidx.compose.ui.graphics.Color(0xFF102A56)
    val blue=androidx.compose.ui.graphics.Color(0xFF3157D5)
    val muted=androidx.compose.ui.graphics.Color(0xFF65748B)
    val valid=Validation.text(name,2,120)&&Validation.text(bio,0,500)&&Validation.text(capabilities,0,2000)&&Validation.text(skills,0,1000)
    if(showCountryPicker){
        AlertDialog(
            onDismissRequest={showCountryPicker=false;countrySearch=""},
            title={
                Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text("Select your country",fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,color=navy,style=MaterialTheme.typography.titleLarge)
                    Text("Search by country name or calling code",color=muted,style=MaterialTheme.typography.bodySmall)
                }
            },
            text={
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                    OutlinedTextField(
                        value=countrySearch,
                        onValueChange={countrySearch=it},
                        label={Text("Search countries")},
                        placeholder={Text("e.g. Bangladesh or +880")},
                        leadingIcon={Icon(Icons.Filled.Search,contentDescription=null,tint=blue)},
                        trailingIcon={if(countrySearch.isNotEmpty()) IconButton(onClick={countrySearch=""}){Icon(Icons.Filled.Close,contentDescription="Clear search")} },
                        singleLine=true,
                        shape=androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        modifier=Modifier.fillMaxWidth()
                    )
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Text("COUNTRY",style=MaterialTheme.typography.labelSmall,color=muted,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                        Text("CODE",style=MaterialTheme.typography.labelSmall,color=muted,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                    val filteredCountries=countries.filter{it.first.contains(countrySearch,true)||it.second.contains(countrySearch)}
                    if(filteredCountries.isEmpty()){
                        Column(Modifier.fillMaxWidth().padding(vertical=24.dp),horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Icon(Icons.Filled.SearchOff,contentDescription=null,tint=muted,modifier=Modifier.size(32.dp))
                            Text("No matching country found",color=muted,style=MaterialTheme.typography.bodyMedium)
                            Text("Try another country name or code.",color=muted,style=MaterialTheme.typography.bodySmall)
                        }
                    }else{
                        LazyColumn(Modifier.heightIn(max=340.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            items(filteredCountries){country->
                                val selected=country.second==countryCode
                                Row(
                                    Modifier.fillMaxWidth()
                                        .then(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)))
                                        .background(if(selected) androidx.compose.ui.graphics.Color(0xFFEAF0FF) else androidx.compose.ui.graphics.Color.Transparent)
                                        .clickable{countryCode=country.second;showCountryPicker=false;countrySearch=""}
                                        .padding(horizontal=12.dp,vertical=13.dp),
                                    horizontalArrangement=Arrangement.SpaceBetween,
                                    verticalAlignment=androidx.compose.ui.Alignment.CenterVertically
                                ){
                                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                        Text(country.first,color=navy,fontWeight=if(selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium)
                                        if(selected) Text("Currently selected",color=blue,style=MaterialTheme.typography.labelSmall)
                                    }
                                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        Text(country.second,color=blue,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                                        if(selected) Icon(Icons.Filled.CheckCircle,contentDescription="Selected",tint=blue,modifier=Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton={TextButton(onClick={showCountryPicker=false;countrySearch=""}){Text("Done",color=blue,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)}},
            shape=androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            containerColor=androidx.compose.ui.graphics.Color.White
        )
    }
    LazyColumn(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF4F7FC)).padding(horizontal=18.dp),
        contentPadding=PaddingValues(top=18.dp,bottom=28.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)
    ){
        item{
            Surface(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(24.dp),color=navy){
                Column(Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(navy,blue))).padding(22.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    Text("ACCOUNT SETTINGS",color=androidx.compose.ui.graphics.Color(0xFFCEDBFF),style=MaterialTheme.typography.labelMedium)
                    Text("Edit your profile",color=androidx.compose.ui.graphics.Color.White,style=MaterialTheme.typography.headlineSmall,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                    Text("Keep your professional information accurate and up to date.",color=androidx.compose.ui.graphics.Color.White.copy(alpha=0.86f),style=MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item{
            ElevatedCard(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),colors=CardDefaults.elevatedCardColors(containerColor=androidx.compose.ui.graphics.Color.White)){
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text("Personal information",style=MaterialTheme.typography.titleMedium,color=navy,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                    OutlinedTextField(name,{name=it},label={Text("Full name")},leadingIcon={Icon(Icons.Filled.Person,contentDescription=null)},singleLine=true,shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(profile.email,{},label={Text("Account email")},leadingIcon={Icon(Icons.Filled.Email,contentDescription=null)},singleLine=true,readOnly=true,shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth())
                    Text("To change your email, use Account security settings.",style=MaterialTheme.typography.bodySmall,color=muted)
                    Text("Mobile number changes are managed in Account Security.",style=MaterialTheme.typography.bodySmall,color=muted)
                }
            }
        }
        item{
            ElevatedCard(Modifier.fillMaxWidth(),shape=androidx.compose.foundation.shape.RoundedCornerShape(20.dp),colors=CardDefaults.elevatedCardColors(containerColor=androidx.compose.ui.graphics.Color.White)){
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text("Professional profile",style=MaterialTheme.typography.titleMedium,color=navy,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
                    OutlinedTextField(bio,{bio=it},label={Text("Professional bio")},placeholder={Text("Introduce yourself and your experience")},minLines=3,maxLines=5,shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(capabilities,{capabilities=it},label={Text("Services you provide")},placeholder={Text("Describe the work you can deliver")},minLines=3,maxLines=5,shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(skills,{skills=it},label={Text("Skills and tools")},placeholder={Text("Separate items with commas")},minLines=2,maxLines=4,shape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth())
                    Text("Account type: ${profile.role.name.lowercase().replaceFirstChar{it.uppercase()}}",style=MaterialTheme.typography.bodySmall,color=muted)
                }
            }
        }
        item{
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            Button(enabled=valid&&!busy,onClick={
                busy=true;error=""
                scope.launch(Dispatchers.IO){
                    runCatching{account.updateProfile(RemoteProfileUpdate(name.trim(),bio.trim(),capabilities.trim(),skills.trim(),null))}
                        .onSuccess{withContext(Dispatchers.Main){done()}}
                        .onFailure{e->withContext(Dispatchers.Main){busy=false;error=e.message?:"Profile update failed."}}
                }
            },modifier=Modifier.fillMaxWidth().height(54.dp),shape=androidx.compose.foundation.shape.RoundedCornerShape(16.dp)){
                if(busy)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp,color=androidx.compose.ui.graphics.Color.White) else Icon(Icons.Filled.CheckCircle,contentDescription=null)
                Spacer(Modifier.width(8.dp));Text(if(busy)"Saving changes…" else "Save profile",fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
            OutlinedButton(onClick=cancel,modifier=Modifier.fillMaxWidth().height(50.dp),shape=androidx.compose.foundation.shape.RoundedCornerShape(16.dp)){Text("Cancel")}
        }
    }
}


@Composable
fun RemoteAccountSecurityScreen(
    auth: com.freelancehub.app.auth.AuthService,
    account: RemoteAccountRepository,
    currentEmail: String,
    initialPhone: String = "",
    done: () -> Unit,
    back: () -> Unit
) {
    val securityCountries=listOf(
        "Afghanistan" to "+93",
        "Albania" to "+355",
        "Algeria" to "+213",
        "American Samoa" to "+1",
        "Andorra" to "+376",
        "Angola" to "+244",
        "Anguilla" to "+1",
        "Antigua and Barbuda" to "+1",
        "Argentina" to "+54",
        "Armenia" to "+374",
        "Aruba" to "+297",
        "Australia" to "+61",
        "Austria" to "+43",
        "Azerbaijan" to "+994",
        "Bahamas" to "+1",
        "Bahrain" to "+973",
        "Bangladesh" to "+880",
        "Barbados" to "+1",
        "Belarus" to "+375",
        "Belgium" to "+32",
        "Belize" to "+501",
        "Benin" to "+229",
        "Bermuda" to "+1",
        "Bhutan" to "+975",
        "Bolivia" to "+591",
        "Bonaire, Sint Eustatius and Saba" to "+599",
        "Bosnia and Herzegovina" to "+387",
        "Botswana" to "+267",
        "Brazil" to "+55",
        "British Indian Ocean Territory" to "+246",
        "British Virgin Islands" to "+1",
        "Brunei" to "+673",
        "Bulgaria" to "+359",
        "Burkina Faso" to "+226",
        "Burundi" to "+257",
        "Cambodia" to "+855",
        "Cameroon" to "+237",
        "Canada" to "+1",
        "Cape Verde" to "+238",
        "Cayman Islands" to "+1",
        "Central African Republic" to "+236",
        "Chad" to "+235",
        "Chile" to "+56",
        "China" to "+86",
        "Christmas Island" to "+61",
        "Cocos (Keeling) Islands" to "+61",
        "Colombia" to "+57",
        "Comoros" to "+269",
        "Congo" to "+242",
        "Cook Islands" to "+682",
        "Costa Rica" to "+506",
        "Côte d’Ivoire" to "+225",
        "Croatia" to "+385",
        "Cuba" to "+53",
        "Curaçao" to "+599",
        "Cyprus" to "+357",
        "Czechia" to "+420",
        "Democratic Republic of the Congo" to "+243",
        "Denmark" to "+45",
        "Djibouti" to "+253",
        "Dominica" to "+1",
        "Dominican Republic" to "+1",
        "Ecuador" to "+593",
        "Egypt" to "+20",
        "El Salvador" to "+503",
        "Equatorial Guinea" to "+240",
        "Eritrea" to "+291",
        "Estonia" to "+372",
        "Eswatini" to "+268",
        "Ethiopia" to "+251",
        "Falkland Islands" to "+500",
        "Faroe Islands" to "+298",
        "Fiji" to "+679",
        "Finland" to "+358",
        "France" to "+33",
        "French Guiana" to "+594",
        "French Polynesia" to "+689",
        "French Southern Territories" to "+262",
        "Gabon" to "+241",
        "Gambia" to "+220",
        "Georgia" to "+995",
        "Germany" to "+49",
        "Ghana" to "+233",
        "Gibraltar" to "+350",
        "Greece" to "+30",
        "Greenland" to "+299",
        "Grenada" to "+1",
        "Guadeloupe" to "+590",
        "Guam" to "+1",
        "Guatemala" to "+502",
        "Guernsey" to "+44",
        "Guinea" to "+224",
        "Guinea-Bissau" to "+245",
        "Guyana" to "+592",
        "Haiti" to "+509",
        "Honduras" to "+504",
        "Hong Kong" to "+852",
        "Hungary" to "+36",
        "Iceland" to "+354",
        "India" to "+91",
        "Indonesia" to "+62",
        "Iran" to "+98",
        "Iraq" to "+964",
        "Ireland" to "+353",
        "Isle of Man" to "+44",
        "Israel" to "+972",
        "Italy" to "+39",
        "Jamaica" to "+1",
        "Japan" to "+81",
        "Jersey" to "+44",
        "Jordan" to "+962",
        "Kazakhstan" to "+7",
        "Kenya" to "+254",
        "Kiribati" to "+686",
        "Kosovo" to "+383",
        "Kuwait" to "+965",
        "Kyrgyzstan" to "+996",
        "Laos" to "+856",
        "Latvia" to "+371",
        "Lebanon" to "+961",
        "Lesotho" to "+266",
        "Liberia" to "+231",
        "Libya" to "+218",
        "Liechtenstein" to "+423",
        "Lithuania" to "+370",
        "Luxembourg" to "+352",
        "Macao" to "+853",
        "Madagascar" to "+261",
        "Malawi" to "+265",
        "Malaysia" to "+60",
        "Maldives" to "+960",
        "Mali" to "+223",
        "Malta" to "+356",
        "Marshall Islands" to "+692",
        "Martinique" to "+596",
        "Mauritania" to "+222",
        "Mauritius" to "+230",
        "Mayotte" to "+262",
        "Mexico" to "+52",
        "Micronesia" to "+691",
        "Moldova" to "+373",
        "Monaco" to "+377",
        "Mongolia" to "+976",
        "Montenegro" to "+382",
        "Montserrat" to "+1",
        "Morocco" to "+212",
        "Mozambique" to "+258",
        "Myanmar" to "+95",
        "Namibia" to "+264",
        "Nauru" to "+674",
        "Nepal" to "+977",
        "Netherlands" to "+31",
        "New Caledonia" to "+687",
        "New Zealand" to "+64",
        "Nicaragua" to "+505",
        "Niger" to "+227",
        "Nigeria" to "+234",
        "Niue" to "+683",
        "Norfolk Island" to "+672",
        "North Korea" to "+850",
        "North Macedonia" to "+389",
        "Northern Mariana Islands" to "+1",
        "Norway" to "+47",
        "Oman" to "+968",
        "Pakistan" to "+92",
        "Palau" to "+680",
        "Palestine" to "+970",
        "Panama" to "+507",
        "Papua New Guinea" to "+675",
        "Paraguay" to "+595",
        "Peru" to "+51",
        "Philippines" to "+63",
        "Pitcairn Islands" to "+64",
        "Poland" to "+48",
        "Portugal" to "+351",
        "Puerto Rico" to "+1",
        "Qatar" to "+974",
        "Réunion" to "+262",
        "Romania" to "+40",
        "Russia" to "+7",
        "Rwanda" to "+250",
        "Saint Barthélemy" to "+590",
        "Saint Helena, Ascension and Tristan da Cunha" to "+290",
        "Saint Kitts and Nevis" to "+1",
        "Saint Lucia" to "+1",
        "Saint Martin" to "+590",
        "Saint Pierre and Miquelon" to "+508",
        "Saint Vincent and the Grenadines" to "+1",
        "Samoa" to "+685",
        "San Marino" to "+378",
        "São Tomé and Príncipe" to "+239",
        "Saudi Arabia" to "+966",
        "Senegal" to "+221",
        "Serbia" to "+381",
        "Seychelles" to "+248",
        "Sierra Leone" to "+232",
        "Singapore" to "+65",
        "Sint Maarten" to "+1",
        "Slovakia" to "+421",
        "Slovenia" to "+386",
        "Solomon Islands" to "+677",
        "Somalia" to "+252",
        "South Africa" to "+27",
        "South Korea" to "+82",
        "South Sudan" to "+211",
        "Spain" to "+34",
        "Sri Lanka" to "+94",
        "Sudan" to "+249",
        "Suriname" to "+597",
        "Svalbard and Jan Mayen" to "+47",
        "Sweden" to "+46",
        "Switzerland" to "+41",
        "Syria" to "+963",
        "Taiwan" to "+886",
        "Tajikistan" to "+992",
        "Tanzania" to "+255",
        "Thailand" to "+66",
        "Timor-Leste" to "+670",
        "Togo" to "+228",
        "Tokelau" to "+690",
        "Tonga" to "+676",
        "Trinidad and Tobago" to "+1",
        "Tunisia" to "+216",
        "Türkiye" to "+90",
        "Turkmenistan" to "+993",
        "Turks and Caicos Islands" to "+1",
        "Tuvalu" to "+688",
        "Uganda" to "+256",
        "Ukraine" to "+380",
        "United Arab Emirates" to "+971",
        "United Kingdom" to "+44",
        "United States" to "+1",
        "United States Virgin Islands" to "+1",
        "Uruguay" to "+598",
        "Uzbekistan" to "+998",
        "Vanuatu" to "+678",
        "Vatican City" to "+39",
        "Venezuela" to "+58",
        "Vietnam" to "+84",
        "Wallis and Futuna" to "+681",
        "Western Sahara" to "+212",
        "Yemen" to "+967",
        "Zambia" to "+260",
        "Zimbabwe" to "+263"
    )

    val initialCountry = securityCountries.filter { initialPhone.startsWith(it.second) }.maxByOrNull { it.second.length }
    var countryCode by remember(initialPhone) { mutableStateOf(initialCountry?.second ?: "+971") }
    var phoneDigits by remember(initialPhone) {
        mutableStateOf(
            if (initialCountry != null) initialPhone.removePrefix(initialCountry.second).filter(Char::isDigit)
            else initialPhone.removePrefix("+971").filter(Char::isDigit)
        )
    }
    var showCountryPicker by remember { mutableStateOf(false) }
    var countrySearch by remember { mutableStateOf("") }
    var method by remember { mutableStateOf(if (initialPhone.isBlank()) "email" else "phone") }
    var target by remember { mutableStateOf(initialPhone) }
    var otp by remember { mutableStateOf("") }
    var currentEmailOtp by remember { mutableStateOf("") }
    var newEmailOtp by remember { mutableStateOf("") }
    var verifying by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val navy = androidx.compose.ui.graphics.Color(0xFF102A56)
    val blue = androidx.compose.ui.graphics.Color(0xFF3157D5)
    val phoneTarget = countryCode + phoneDigits.filter(Char::isDigit)
    if (showCountryPicker) {
        val filteredCountries = securityCountries.filter {
            it.first.contains(countrySearch, true) || it.second.contains(countrySearch)
        }
        AlertDialog(
            onDismissRequest = { showCountryPicker = false; countrySearch = "" },
            title = { Text("Choose country code", color = navy, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = countrySearch,
                        onValueChange = { countrySearch = it },
                        label = { Text("Search country or dial code") },
                        placeholder = { Text("e.g. United Arab Emirates or +971") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(filteredCountries) { country ->
                            TextButton(
                                onClick = {
                                    countryCode = country.second
                                    target = country.second + phoneDigits.filter(Char::isDigit)
                                    showCountryPicker = false
                                    countrySearch = ""
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(country.first, color = navy)
                                    Text(country.second, color = blue, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                }
                            }
                        }
                    }
                    if (filteredCountries.isEmpty()) Text("No matching country found.")
                }
            },
            confirmButton = {
                TextButton(onClick = { showCountryPicker = false; countrySearch = "" }) { Text("Done") }
            },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            containerColor = androidx.compose.ui.graphics.Color.White
        )
    }
    if (verifying) {
        RemoteAccountVerificationScreen(
            method = method,
            currentEmail = currentEmail,
            target = target,
            currentEmailOtp = currentEmailOtp,
            onCurrentEmailOtpChange = { currentEmailOtp = it },
            newEmailOtp = newEmailOtp,
            onNewEmailOtpChange = { newEmailOtp = it },
            otp = otp,
            onOtpChange = { otp = it },
            busy = busy,
            error = error,
            message = message,
            onVerify = {
                busy = true
                error = ""
                message = ""
                val completion: (Result<Unit>) -> Unit = { result ->
                    scope.launch(Dispatchers.Main) {
                        busy = false
                        result.onSuccess {
                            if (method == "phone") {
                                scope.launch(Dispatchers.IO) {
                                    val saved = runCatching { account.syncVerifiedPhoneToProfile() }
                                    withContext(Dispatchers.Main) {
                                        saved.onSuccess {
                                            message = "Mobile number verified and saved to your profile."
                                            done()
                                        }.onFailure { e ->
                                            verifying = false
                                            error = e.message ?: "The verified number could not be saved to the profile."
                                        }
                                    }
                                }
                            } else {
                                message = "Both email confirmations were accepted. Refreshing account details…"
                                done()
                            }
                        }.onFailure { e ->
                            error = e.message ?: "Verification failed."
                        }
                    }
                }
                if (method == "email") {
                    auth.verifyEmailChange(currentEmail, target, currentEmailOtp, newEmailOtp, completion)
                } else {
                    auth.verifyAccountChange("phone_change", target, otp, completion)
                }
            },
            onChangeContact = {
                verifying = false
                otp = ""
                currentEmailOtp = ""
                newEmailOtp = ""
                error = ""
                message = ""
            },
            back = back
        )
        return
    }

    if (method == "password") {
        RemotePasswordChangeScreen(
            auth = auth,
            currentEmail = currentEmail,
            back = {
                method = if (initialPhone.isBlank()) "email" else "phone"
                error = ""
                message = ""
            }
        )
        return
    }

    Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF4F7FC)).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), color = navy) {
            Column(Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(navy, blue))).padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("SECURITY CENTER", color = androidx.compose.ui.graphics.Color(0xFFCEDBFF), style = MaterialTheme.typography.labelMedium)
                Text("Verify account changes", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text("A change is not complete until Supabase verifies the new contact.", color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.86f))
            }
        }
        ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Choose what to change", style = MaterialTheme.typography.titleMedium, color = navy, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = method == "phone", onClick = { method = "phone"; target = ""; otp = ""; currentEmailOtp = ""; newEmailOtp = ""; verifying = false; error = ""; message = "" }, label = { Text("Mobile Number") }, modifier = Modifier.fillMaxWidth())
                    FilterChip(selected = method == "email", onClick = { method = "email"; target = ""; otp = ""; currentEmailOtp = ""; newEmailOtp = ""; verifying = false; error = ""; message = "" }, label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
                    FilterChip(selected = method == "password", onClick = { method = "password"; target = ""; otp = ""; currentEmailOtp = ""; newEmailOtp = ""; verifying = false; error = ""; message = "" }, label = { Text("Password") }, modifier = Modifier.fillMaxWidth())
                }
                if (method != "password") {
                Text(if (method == "email") "Current email: $currentEmail" else "Select a country code, then enter your mobile number.", color = androidx.compose.ui.graphics.Color(0xFF65748B), style = MaterialTheme.typography.bodySmall)
                if (!verifying) {
                    if (method == "email") {
                        OutlinedTextField(value = target, onValueChange = { target = it.trimStart() }, label = { Text("New email address") }, leadingIcon = { Icon(Icons.Filled.Email, contentDescription = null) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            OutlinedButton(onClick = { showCountryPicker = true }, modifier = Modifier.weight(0.85f).height(56.dp)) {
                                Text(countryCode, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                            OutlinedTextField(
                                value = phoneDigits,
                                onValueChange = { phoneDigits = it.filter(Char::isDigit).take(14); target = countryCode + phoneDigits },
                                label = { Text("Mobile number") },
                                leadingIcon = { Icon(Icons.Filled.Phone, contentDescription = null) },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
                                singleLine = true,
                                modifier = Modifier.weight(1.65f)
                            )
                        }
                    }
                    Button(enabled = !busy && (if (method == "email") target.isNotBlank() && target.contains("@") else phoneTarget.matches(Regex("""^\+[1-9][0-9]{7,14}$"""))), onClick = {
                        busy = true; error = ""; message = ""
                        val completion: (Result<Unit>) -> Unit = { result ->
                            scope.launch(Dispatchers.Main) {
                                busy = false
                                result.onSuccess { verifying = true; message = "Verification requested. Check the new contact for the code sent by Supabase." }
                                    .onFailure { e -> error = e.message ?: "Could not request verification." }
                            }
                        }
                        if (method == "email") {
                            auth.requestEmailChange(target, completion)
                        } else {
                            scope.launch(Dispatchers.IO) {
                                val check = runCatching { account.ensureMobileChangeAllowed() }
                                withContext(Dispatchers.Main) {
                                    check.onSuccess {
                                            target = phoneTarget
                                            auth.requestPhoneChange(phoneTarget, completion)
                                        }
                                        .onFailure { e -> busy = false; error = e.message ?: "Mobile number change is not currently allowed." }
                                }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Requesting verification…" else "Next: send verification") }
                } else {
                    if (method == "email") {
                        Text(
                            "For account protection, Supabase sends one code to your current email and another to your new email.",
                            color = androidx.compose.ui.graphics.Color(0xFF65748B)
                        )
                        OutlinedTextField(
                            value = currentEmailOtp,
                            onValueChange = { currentEmailOtp = it.filter(Char::isDigit).take(8) },
                            label = { Text("Code sent to current email") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newEmailOtp,
                            onValueChange = { newEmailOtp = it.filter(Char::isDigit).take(8) },
                            label = { Text("Code sent to new email") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            "Enter the verification code delivered to the new mobile number.",
                            color = androidx.compose.ui.graphics.Color(0xFF65748B)
                        )
                        OutlinedTextField(
                            value = otp,
                            onValueChange = { otp = it.filter(Char::isDigit).take(8) },
                            label = { Text("8-digit SMS code") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        enabled = !busy && (if (method == "email") {
                            currentEmailOtp.length == 8 && newEmailOtp.length == 8
                        } else {
                            otp.length == 8
                        }),
                        onClick = {
                            busy = true
                            error = ""
                            message = ""
                            val completion: (Result<Unit>) -> Unit = { result ->
                                scope.launch(Dispatchers.Main) {
                                    busy = false
                                    result.onSuccess {
                                        if (method == "phone") {
                                            scope.launch(Dispatchers.IO) {
                                                val saved = runCatching { account.syncVerifiedPhoneToProfile() }
                                                withContext(Dispatchers.Main) {
                                                    saved.onSuccess {
                                                        message = "Mobile number verified and saved to your profile."
                                                        done()
                                                    }.onFailure { e ->
                                                        error = e.message ?: "The verified number could not be saved to the profile."
                                                    }
                                                }
                                            }
                                        } else {
                                            message = "Both email confirmations were accepted. Refreshing account details…"
                                            done()
                                        }
                                    }.onFailure { e ->
                                        error = e.message ?: "Verification failed."
                                    }
                                }
                            }
                            if (method == "email") {
                                auth.verifyEmailChange(
                                    currentEmail,
                                    target,
                                    currentEmailOtp,
                                    newEmailOtp,
                                    completion
                                )
                            } else {
                                auth.verifyAccountChange("phone_change", target, otp, completion)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (busy) "Verifying…" else "Verify and save")
                    }
                    TextButton(
                        onClick = {
                            verifying = false
                            otp = ""
                            currentEmailOtp = ""
                            newEmailOtp = ""
                            error = ""
                            message = ""
                        }
                    ) { Text("Change contact") }
                }
                }
            }
        }

        if (message.isNotBlank()) Text(message, color = androidx.compose.ui.graphics.Color(0xFF16764A))
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = back, modifier = Modifier.fillMaxWidth()) { Text("Back to profile") }
    }
}

@Composable
private fun RemoteAccountVerificationScreen(
    method: String,
    currentEmail: String,
    target: String,
    currentEmailOtp: String,
    onCurrentEmailOtpChange: (String) -> Unit,
    newEmailOtp: String,
    onNewEmailOtpChange: (String) -> Unit,
    otp: String,
    onOtpChange: (String) -> Unit,
    busy: Boolean,
    error: String,
    message: String,
    onVerify: () -> Unit,
    onChangeContact: () -> Unit,
    back: () -> Unit
) {
    val navy = androidx.compose.ui.graphics.Color(0xFF102A56)
    val blue = androidx.compose.ui.graphics.Color(0xFF3157D5)
    Column(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0xFFF4F7FC))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            color = navy
        ) {
            Column(
                Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(navy, blue)))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("SECURITY VERIFICATION", color = androidx.compose.ui.graphics.Color(0xFFCEDBFF), style = MaterialTheme.typography.labelMedium)
                Text(
                    if (method == "email") "Confirm both email addresses" else "Verify your new mobile number",
                    color = androidx.compose.ui.graphics.Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Text(
                    if (method == "email") "Current email: $currentEmail\nNew email: $target"
                    else "New mobile number: $target",
                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f)
                )
            }
        }
        ElevatedCard(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (method == "email") {
                    Text(
                        "Supabase sends one code to your current email and another to your new email. Enter both codes to finish the change.",
                        color = androidx.compose.ui.graphics.Color(0xFF65748B),
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = currentEmailOtp,
                        onValueChange = { onCurrentEmailOtpChange(it.filter(Char::isDigit).take(8)) },
                        label = { Text("Code sent to current email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newEmailOtp,
                        onValueChange = { onNewEmailOtpChange(it.filter(Char::isDigit).take(8)) },
                        label = { Text("Code sent to new email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        "Enter the verification code sent to your new mobile number.",
                        color = androidx.compose.ui.graphics.Color(0xFF65748B),
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = otp,
                        onValueChange = { onOtpChange(it.filter(Char::isDigit).take(8)) },
                        label = { Text("8-digit SMS verification code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (message.isNotBlank()) Text(message, color = androidx.compose.ui.graphics.Color(0xFF16764A))
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Button(
                    enabled = !busy && (if (method == "email") currentEmailOtp.length == 8 && newEmailOtp.length == 8 else otp.length == 8),
                    onClick = onVerify,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Verify and save")
                }
                TextButton(onClick = onChangeContact, modifier = Modifier.fillMaxWidth()) {
                    Text("Change contact details")
                }
            }
        }
        OutlinedButton(onClick = back, modifier = Modifier.fillMaxWidth().height(50.dp)) {
            Text("Back to Account Security")
        }
    }
}

@Composable
private fun RemotePasswordChangeScreen(
    auth: com.freelancehub.app.auth.AuthService,
    currentEmail: String,
    back: () -> Unit
) {
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showCurrentPassword by remember { mutableStateOf(false) }
    var showNewPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val navy = androidx.compose.ui.graphics.Color(0xFF102A56)
    val blue = androidx.compose.ui.graphics.Color(0xFF3157D5)

    Column(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color(0xFFF4F7FC))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            color = navy
        ) {
            Column(
                Modifier.background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(navy, blue)))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("PASSWORD SECURITY", color = androidx.compose.ui.graphics.Color(0xFFCEDBFF), style = MaterialTheme.typography.labelMedium)
                Text("Change your password", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text("Confirm your current password before saving a new one.", color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.88f))
            }
        }
        ElevatedCard(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(containerColor = androidx.compose.ui.graphics.Color.White)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = currentPassword, onValueChange = { currentPassword = it },
                    label = { Text("Current password") }, singleLine = true,
                    visualTransformation = if (showCurrentPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton(onClick = { showCurrentPassword = !showCurrentPassword }) { Icon(if (showCurrentPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (showCurrentPassword) "Hide password" else "Show password") }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(currentPassword)) }, enabled = currentPassword.isNotEmpty()) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy current password") }
                    } }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPassword, onValueChange = { newPassword = it },
                    label = { Text("New password (at least 8 characters)") }, singleLine = true,
                    visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton(onClick = { showNewPassword = !showNewPassword }) { Icon(if (showNewPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (showNewPassword) "Hide password" else "Show password") }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(newPassword)) }, enabled = newPassword.isNotEmpty()) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy new password") }
                    } }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPassword, onValueChange = { confirmPassword = it },
                    label = { Text("Confirm new password") }, singleLine = true,
                    visualTransformation = if (showConfirmPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton(onClick = { showConfirmPassword = !showConfirmPassword }) { Icon(if (showConfirmPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = if (showConfirmPassword) "Hide password" else "Show password") }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(confirmPassword)) }, enabled = confirmPassword.isNotEmpty()) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy confirmed password") }
                    } }, modifier = Modifier.fillMaxWidth()
                )
                if (newPassword.isNotEmpty() && confirmPassword.isNotEmpty() && newPassword != confirmPassword) {
                    Text("Passwords do not match.", color = MaterialTheme.colorScheme.error)
                }
                if (message.isNotBlank()) Text(message, color = androidx.compose.ui.graphics.Color(0xFF16764A))
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                Button(
                    enabled = !busy && currentPassword.isNotBlank() && newPassword.length >= 8 && newPassword == confirmPassword,
                    onClick = {
                        busy = true
                        error = ""
                        message = ""
                        auth.authenticate(
                            signup = false,
                            name = "",
                            email = currentEmail,
                            password = currentPassword,
                            role = com.freelancehub.app.data.UserRole.FREELANCER
                        ) { signInResult ->
                            scope.launch(Dispatchers.Main) {
                                signInResult.onSuccess {
                                    auth.updatePassword(currentPassword, newPassword) { updateResult ->
                                        scope.launch(Dispatchers.Main) {
                                            busy = false
                                            updateResult.onSuccess {
                                                message = "Password updated successfully. Please keep it private."
                                                currentPassword = ""
                                                newPassword = ""
                                                confirmPassword = ""
                                            }.onFailure { e ->
                                                error = e.message ?: "Password update failed."
                                            }
                                        }
                                    }
                                }.onFailure { e ->
                                    busy = false
                                    error = e.message ?: "Current password verification failed."
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Verify current password and update")
                }
            }
        }
        OutlinedButton(onClick = back, modifier = Modifier.fillMaxWidth().height(50.dp)) {
            Text("Back to Account Security")
        }
    }
}

@Composable fun LegacyProfileScreen(repo:AppRepository,edit:()->Unit,logout:()->Unit){
    val p=repo.profile();Column(Modifier.fillMaxSize().padding(20.dp)){Text("Profile",style=MaterialTheme.typography.headlineSmall);Text(p.name);Text(p.email);Text("Legacy local profile view disabled for active production flow.");Button(onClick=edit){Text("Open profile")}}
}

@Composable fun LegacyProfileEditor(repo:AppRepository,done:()->Unit){ Text("Legacy profile editor is retained only for historical compatibility.") }



data class FreelancerAnalysis(val readiness:Int,val strengths:List<String>,val gaps:List<String>,val suggestedJobs:List<String>)

@Composable fun FreelancerAnalysisScreen(repo:AppRepository,back:()->Unit){
    val p=repo.profile()
    val analysis=remember(p){analyzeFreelancerProfile(p)}
    LazyColumn(Modifier.fillMaxSize().padding(20.dp)){
        item{
            Text("AI Freelancer Analysis",style=MaterialTheme.typography.headlineSmall)
            Text("Review your declared capabilities, skills and skill levels before applying for jobs.")
            Spacer(Modifier.height(12.dp))
            Text("Profile readiness: ${analysis.readiness}%",style=MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text("Strengths",style=MaterialTheme.typography.titleMedium)
            analysis.strengths.forEach{Text("✓ $it")}
            Spacer(Modifier.height(8.dp))
            Text("Gaps to improve",style=MaterialTheme.typography.titleMedium)
            analysis.gaps.forEach{Text("• $it")}
            Spacer(Modifier.height(8.dp))
            Text("Suggested work categories",style=MaterialTheme.typography.titleMedium)
            analysis.suggestedJobs.forEach{Text("→ $it")}
            Spacer(Modifier.height(12.dp))
            Text("This local analysis is development guidance; it is not a professional assessment or guarantee of hiring/earnings.")
            Spacer(Modifier.height(8.dp));TextButton(onClick=back){Text("Back")}
        }
    }
}

private fun analyzeFreelancerProfile(p:UserProfile):FreelancerAnalysis{
    if(p.role!=UserRole.FREELANCER) return FreelancerAnalysis(0,listOf("Client profile detected"),listOf("Create a separate Freelancer account to run freelancer analysis"),emptyList())
    val skills=parseTokens(p.skills)
    val levels=parseTokens(p.skillLevels)
    val caps=parseTokens(p.capabilities)
    val strengths=mutableListOf<String>()
    val gaps=mutableListOf<String>()
    if(caps.isNotEmpty()) strengths.add("Clear capability statement: ${caps.take(4).joinToString(", ")}") else gaps.add("Describe exactly what work you can deliver")
    if(skills.isNotEmpty()) strengths.add("Declared skills: ${skills.take(6).joinToString(", ")}") else gaps.add("Add at least one marketable skill")
    if(levels.isNotEmpty()) strengths.add("Skill-level information is provided") else gaps.add("Add a level for each major skill (Beginner/Intermediate/Advanced)")
    if(p.portfolioSummary.isNotBlank()) strengths.add("Portfolio summary is available") else gaps.add("Add 1–3 portfolio examples with the result or outcome")
    val missingLevels=skills.filter{skill->levels.none{it.contains(skill.take(5),true)}}
    if(missingLevels.isNotEmpty()) gaps.add("Add levels for: ${missingLevels.take(4).joinToString(", ")}")
    val suggested=linkedMapOf("Web Development" to listOf("website","web","wordpress","html","css","javascript"),"Graphic Design" to listOf("graphic","photoshop","illustrator","canva","logo"),"Digital Marketing" to listOf("marketing","facebook ads","google ads","social media","seo"),"Content Writing" to listOf("writing","content","copywriting"),"Video Editing" to listOf("video","premiere","capcut","after effects"),"Android/App Development" to listOf("android","kotlin","app","mobile"))
    val text=(p.capabilities+" "+p.skills).lowercase()
    val categories=suggested.filterValues{keys->keys.any{text.contains(it)}}.keys.toList().ifEmpty{listOf("Add more specific skills to unlock category suggestions")}
    val readiness=(100-(gaps.size*20)).coerceIn(0,100)
    return FreelancerAnalysis(readiness,strengths.ifEmpty{listOf("No strengths detected yet")},gaps.ifEmpty{listOf("No major profile gaps detected")},categories)
}

private fun parseTokens(value:String):List<String> = value.split(Regex("[,;\\n]" )).map{it.trim().lowercase()}.filter{it.length>=2}.distinct()

data class ProjectAnalysisResult(val completeness:Int,val strengths:List<String>,val gaps:List<String>,val suggestedSkills:List<String>)

@Composable fun ProjectAnalysisScreen(back:()->Unit){var brief by remember{mutableStateOf("")};var budget by remember{mutableStateOf("")};var deadline by remember{mutableStateOf("")};var analysis by remember{mutableStateOf<ProjectAnalysisResult?>(null)};Column(Modifier.fillMaxSize().padding(20.dp)){Text("Project Analysis",style=MaterialTheme.typography.headlineSmall);Text("Turn your idea into a clearer project brief before hiring.");Spacer(Modifier.height(12.dp));OutlinedTextField(brief,{brief=it},label={Text("Project description / requirements")},minLines=5,modifier=Modifier.fillMaxWidth());OutlinedTextField(budget,{budget=it},label={Text("Budget guidance (optional)")},modifier=Modifier.fillMaxWidth());OutlinedTextField(deadline,{deadline=it},label={Text("Deadline (optional)")},modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(10.dp));Button(onClick={analysis=analyzeProject(brief,budget,deadline)},enabled=brief.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Analyze project")};analysis?.let{r->Spacer(Modifier.height(12.dp));Text("Brief completeness: ${r.completeness}%",style=MaterialTheme.typography.titleLarge);if(r.strengths.isNotEmpty()){Text("Detected strengths");r.strengths.forEach{Text("✓ $it")}};if(r.gaps.isNotEmpty()){Text("Needs clarification");r.gaps.forEach{Text("• $it")}};Text("Suggested freelancer skills");r.suggestedSkills.forEach{Text("• $it")}};Spacer(Modifier.height(10.dp));Text("Prototype analysis is deterministic guidance, not a guarantee of cost, timeline or outcome.");TextButton(onClick=back){Text("Back")}}}

private fun analyzeProject(brief:String,budget:String,deadline:String):ProjectAnalysisResult{val gaps=mutableListOf<String>();val strengths=mutableListOf<String>();val lower=brief.lowercase();if(brief.length<80)gaps.add("Requirements are short; add deliverables, acceptance criteria and important constraints.") else strengths.add("Project description contains enough text for an initial analysis.");if(!lower.contains("deadline")&&deadline.isBlank())gaps.add("Define a clear deadline and milestone dates.") else strengths.add("Timeline information is present.");if(!lower.contains("revision"))gaps.add("State the number of revisions included.") else strengths.add("Revision expectations are mentioned.");if(!lower.contains("file")&&!lower.contains("format"))gaps.add("Specify required file formats and delivery method.") else strengths.add("File/format expectations are mentioned.");if(!lower.contains("reference")&&!lower.contains("example"))gaps.add("Add a reference/sample when visual or style expectations matter.");if(budget.isBlank())gaps.add("Add a budget or budget range so freelancers can assess fit.") else strengths.add("Budget guidance is provided.");val completeness=(100-(gaps.size*15)).coerceIn(0,100);return ProjectAnalysisResult(completeness,strengths,gaps,inferSkills(lower))}

private fun inferSkills(text:String):List<String>{val map=linkedMapOf("website" to "Web Development","seo" to "SEO","logo" to "Graphic Design","video" to "Video Editing","social media" to "Social Media","content" to "Content Writing","app" to "Android/App Development","marketing" to "Digital Marketing");return map.filter{ text.contains(it.key) }.values.toList().ifEmpty{listOf("Define the required skill set")}} private fun words(text: String): List<String> {
    return text.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 2 }
}
@Composable fun WorkCheckerScreen(back:()->Unit){var requirements by remember{mutableStateOf("")};var work by remember{mutableStateOf("")};var result by remember{mutableStateOf<WorkCheckResult?>(null)};Column(Modifier.fillMaxSize().padding(20.dp)){Text("AI Work Checker",style=MaterialTheme.typography.headlineSmall);Text("Compare your finished work against the client's requirements before submission.");Spacer(Modifier.height(12.dp));OutlinedTextField(requirements,{requirements=it},label={Text("Client requirements")},minLines=4,modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(8.dp));OutlinedTextField(work,{work=it},label={Text("Paste work summary / deliverables")},minLines=5,modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(10.dp));Button(onClick={result=analyzeWork(requirements,work)},enabled=requirements.isNotBlank()&&work.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Check my work")};result?.let{r->Spacer(Modifier.height(16.dp));Text(if(r.passed)"✓ Ready for client review" else "⚠ Needs improvement",style=MaterialTheme.typography.titleLarge);Text("Requirement match: ${r.score}%");if(r.matched.isNotEmpty()){Text("Matched");r.matched.forEach{Text("✓ $it")}};if(r.missing.isNotEmpty()){Text("Missing / unclear");r.missing.forEach{Text("• $it")}};if(r.suggestions.isNotEmpty()){Text("Suggestions");r.suggestions.forEach{Text("→ $it")}};Text("AI assistance is guidance; final acceptance remains with the client.")};Spacer(Modifier.height(12.dp));TextButton(onClick=back){Text("Back")}}}

private fun analyzeWork(requirements:String,work:String):WorkCheckResult{
    val req=requirements.split(Regex("[,;\n.]" )).map{it.trim()}.filter{it.length>=3}.distinct().take(20)
    val matched=req.filter{requirement->
        val phrase=words(requirement)
        val workWords=words(work)
        requirement.length>=8 && work.contains(requirement,true) || (phrase.isNotEmpty() && phrase.count{workWords.contains(it)} >= maxOf(1,phrase.size/2))
    }
    val missing=req.filterNot{matched.contains(it)}
    val score=if(req.isEmpty())0 else (matched.size*100/req.size)
    val suggestions=missing.map{"Review requirement: $it"}.toMutableList()
    if(score<100) suggestions.add("Use the client's exact deliverable names where possible, then re-check.")
    if(work.length<40) suggestions.add("Add a clearer work/delivery summary so the checker has enough evidence.")
    return WorkCheckResult(score,score>=80&&missing.isEmpty(),matched,missing,suggestions.distinct().take(8))
}


data class JobMatch(val job:Job,val score:Int,val reasons:List<String>)

@Composable fun RemoteJobMatchingScreen(
    marketplace: RemoteMarketplaceRepository,
    account: RemoteAccountRepository,
    back:()->Unit
){
    var profile by remember{mutableStateOf<RemoteAccount?>(null)}
    var jobs by remember{mutableStateOf<List<RemoteJob>>(emptyList())}
    var loading by remember{mutableStateOf(true)}
    var error by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){
        scope.launch(Dispatchers.IO){
            val p=runCatching{account.currentUser()}
            val j=runCatching{marketplace.listJobs(50)}
            withContext(Dispatchers.Main){
                p.onSuccess{profile=it}.onFailure{error=it.message?:"Unable to load profile."}
                j.onSuccess{jobs=it}.onFailure{error=it.message?:"Unable to load jobs."}
                loading=false
            }
        }
    }
    val matches=remember(profile,jobs){if(profile?.role==UserRole.FREELANCER)rankRemoteJobs(profile!!,jobs) else emptyList()}
    LazyColumn(Modifier.fillMaxSize().padding(20.dp)){
        item{
            Text("AI Job Matching",style=MaterialTheme.typography.headlineSmall)
            Text("Matches live marketplace jobs against your server-backed skills and capabilities.")
            Spacer(Modifier.height(12.dp))
            if(loading) CircularProgressIndicator()
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            if(!loading && profile?.role!=UserRole.FREELANCER) Text("Use a Freelancer account to use skill-aware matching.")
            if(!loading && profile?.role==UserRole.FREELANCER && matches.isEmpty()) Text("No direct matches found. Review live jobs manually.")
        }
        items(matches){m->ElevatedCard(Modifier.fillMaxWidth().padding(vertical=6.dp)){Column(Modifier.padding(16.dp)){Text(m.job.title,style=MaterialTheme.typography.titleMedium);Text("Match: ${m.score}%");if(m.job.skills.isNotEmpty())Text("Skills: ${m.job.skills.joinToString(", ")}");m.reasons.forEach{Text("• $it")}}}}
        item{Spacer(Modifier.height(8.dp));Text("Matching is guidance, not a guarantee of hiring or earnings.");TextButton(onClick=back){Text("Back")}}
    }
}

data class RemoteJobMatch(val job:RemoteJob,val score:Int,val reasons:List<String>)

private fun rankRemoteJobs(profile:RemoteAccount, jobs:List<RemoteJob>):List<RemoteJobMatch>{
    val skills=parseTokens(profile.skills)
    val caps=parseTokens(profile.capabilities)
    return jobs.filter{it.status.equals(JobStatus.OPEN,true) && it.ownerId!=profile.id}.map{job->
        val text=(job.title+" "+job.description+" "+job.skills.joinToString(" ")).lowercase()
        val skillHits=skills.filter{token->text.contains(token,true)}
        val capHits=caps.filter{token->token.length>=4 && text.contains(token,true)}
        val base=skillHits.size*18+capHits.size*12
        val score=(base).coerceAtMost(95)
        val reasons=mutableListOf<String>()
        if(skillHits.isNotEmpty())reasons.add("Skill overlap: ${skillHits.take(5).joinToString(", ")}")
        if(capHits.isNotEmpty())reasons.add("Capability overlap: ${capHits.take(3).joinToString(", ")}")
        if(reasons.isEmpty())reasons.add("No direct overlap detected; review requirements manually")
        RemoteJobMatch(job,score,reasons.distinct())
    }.sortedWith(compareByDescending<RemoteJobMatch>{it.score}.thenBy{it.job.title}).take(10)
}

@Composable
fun RemoteFreelancerAnalysisScreen(
    account: RemoteAccountRepository,
    role: UserRole,
    back: () -> Unit,
    editProfile: () -> Unit
) {
    var profile by remember { mutableStateOf<RemoteAccount?>(null) }
    var error by remember { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun analyze() {
        refreshing = true
        error = ""
        scope.launch(Dispatchers.IO) {
            val result = runCatching { account.currentUser() }
            withContext(Dispatchers.Main) {
                result.onSuccess { profile = it }
                    .onFailure { error = it.message ?: "Unable to load profile." }
                refreshing = false
            }
        }
    }

    LaunchedEffect(role) { analyze() }
    val p = profile
    val freelancer = role == UserRole.FREELANCER
    val checks = if (p == null) emptyList() else buildList {
        add("Full name" to (p.displayName.trim().length >= 2))
        add("Profile photo" to !p.photoPath.isNullOrBlank())
        add("Cover photo" to !p.coverPhotoUrl.isNullOrBlank())
        add("About / introduction" to (p.bio.trim().length >= 40))
        add((if (freelancer) "Services you offer" else "Services or project needs") to p.capabilities.isNotBlank())
        add((if (freelancer) "Skills" else "Relevant skills or project area") to p.skills.isNotBlank())
    }
    val completed = checks.count { it.second }
    val score = if (checks.isEmpty()) 0 else completed * 100 / checks.size

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                if (freelancer) "Freelancer Profile Analysis" else "Client Profile Analysis",
                style = MaterialTheme.typography.headlineSmall,
                color = androidx.compose.ui.graphics.Color(0xFF102A56),
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
            Text(
                "A checklist based on your saved profile information. No AI is used.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (error.isNotBlank()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        if (p == null) {
            item {
                if (refreshing) CircularProgressIndicator()
                else Text("Profile information is not available yet.")
            }
        } else {
            item {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(p.displayName.ifBlank { "Your profile" }, style = MaterialTheme.typography.titleLarge)
                        Text(if (freelancer) "Freelancer" else "Client", color = MaterialTheme.colorScheme.primary)
                        Text("$completed of ${checks.size} profile checks completed")
                        LinearProgressIndicator(progress = { score / 100f }, modifier = Modifier.fillMaxWidth())
                        Text("Profile completeness: $score%", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            item { Text("Profile checklist", style = MaterialTheme.typography.titleLarge) }
            items(checks) { check ->
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    color = if (check.second) androidx.compose.ui.graphics.Color(0xFFE8F6EF) else androidx.compose.ui.graphics.Color(0xFFFFF4E5)
                ) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Icon(
                            if (check.second) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = if (check.second) androidx.compose.ui.graphics.Color(0xFF168052) else androidx.compose.ui.graphics.Color(0xFFB66A12)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(check.first, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            Text(if (check.second) "Completed" else "Needs attention", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            item {
                Text(
                    if (checks.all { it.second }) "Your key profile sections are complete. Keep your information accurate and up to date."
                    else "Complete the items marked Needs attention. A clear introduction and relevant details help others understand your profile.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            item {
                Button(onClick = editProfile, modifier = Modifier.fillMaxWidth()) { Text("Edit My Profile") }
                OutlinedButton(onClick = { analyze() }, enabled = !refreshing, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Re-analyze Profile")
                }
                TextButton(onClick = back, modifier = Modifier.fillMaxWidth()) { Text("Back") }
            }
        }
    }
}


@Composable
private fun GlobalGlobeMark(
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color
) {
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val d = size.minDimension
        val c = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
        val r = d * 0.465f
        val ocean = androidx.compose.ui.graphics.Brush.linearGradient(
            colors = listOf(
                androidx.compose.ui.graphics.Color(0xFF62D8FF),
                androidx.compose.ui.graphics.Color(0xFF1675D1),
                androidx.compose.ui.graphics.Color(0xFF082F78)
            ),
            start = androidx.compose.ui.geometry.Offset(d * 0.12f, d * 0.08f),
            end = androidx.compose.ui.geometry.Offset(d * 0.88f, d * 0.92f)
        )
        val land = androidx.compose.ui.graphics.Color(0xFFBDF7E7)
        val edge = androidx.compose.ui.graphics.Color(0xFFDDF8FF)
        val ring = androidx.compose.ui.graphics.drawscope.Stroke(
            width = (d * 0.045f).coerceAtLeast(1f)
        )

        // Blue ocean sphere.
        drawCircle(brush = ocean, radius = r, center = c)

        // Draw simplified, recognizable continent silhouettes inside the sphere.
        fun continent(points: List<Pair<Float, Float>>) {
            val p = androidx.compose.ui.graphics.Path()
            points.forEachIndexed { index, point ->
                val x = c.x + (point.first - 0.5f) * d * 0.88f
                val y = c.y + (point.second - 0.5f) * d * 0.88f
                if (index == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            drawPath(
                path = p,
                color = land,
                style = androidx.compose.ui.graphics.drawscope.Fill
            )
        }

        // North America.
        continent(listOf(
            0.13f to 0.25f, 0.20f to 0.17f, 0.31f to 0.16f, 0.37f to 0.22f,
            0.34f to 0.29f, 0.29f to 0.32f, 0.27f to 0.40f, 0.22f to 0.43f,
            0.18f to 0.36f, 0.14f to 0.34f
        ))
        // South America.
        continent(listOf(
            0.30f to 0.45f, 0.37f to 0.47f, 0.39f to 0.55f, 0.36f to 0.64f,
            0.34f to 0.76f, 0.30f to 0.84f, 0.27f to 0.73f, 0.28f to 0.62f,
            0.25f to 0.53f
        ))
        // Europe and Asia.
        continent(listOf(
            0.43f to 0.25f, 0.49f to 0.20f, 0.57f to 0.21f, 0.62f to 0.17f,
            0.73f to 0.20f, 0.83f to 0.26f, 0.87f to 0.34f, 0.79f to 0.39f,
            0.72f to 0.36f, 0.68f to 0.43f, 0.60f to 0.39f, 0.55f to 0.34f,
            0.49f to 0.36f, 0.45f to 0.32f
        ))
        // Africa.
        continent(listOf(
            0.48f to 0.40f, 0.58f to 0.40f, 0.64f to 0.48f, 0.61f to 0.59f,
            0.56f to 0.71f, 0.51f to 0.68f, 0.47f to 0.57f, 0.45f to 0.47f
        ))
        // Australia and nearby islands.
        continent(listOf(
            0.74f to 0.66f, 0.82f to 0.64f, 0.86f to 0.70f, 0.82f to 0.77f,
            0.75f to 0.76f, 0.71f to 0.71f
        ))

        // Subtle curved latitude/longitude details, kept behind the bright rim.
        val grid = androidx.compose.ui.graphics.Color(0x66D8F7FF)
        drawOval(
            color = grid,
            topLeft = androidx.compose.ui.geometry.Offset(c.x - d * 0.17f, c.y - r),
            size = androidx.compose.ui.geometry.Size(d * 0.34f, r * 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = d * 0.018f)
        )
        drawLine(
            color = grid,
            start = androidx.compose.ui.geometry.Offset(c.x - r * 0.94f, c.y),
            end = androidx.compose.ui.geometry.Offset(c.x + r * 0.94f, c.y),
            strokeWidth = d * 0.018f
        )

        // Crisp outer rim and a small specular highlight.
        drawCircle(
            color = edge,
            radius = r,
            center = c,
            style = ring
        )
        drawArc(
            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f),
            startAngle = 205f,
            sweepAngle = 72f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(c.x - r, c.y - r),
            size = androidx.compose.ui.geometry.Size(r * 2f, r * 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = d * 0.035f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        )
    }
}


private fun parsePresenceInstant(value: String): java.time.Instant? =
    runCatching { java.time.Instant.parse(value) }
        .recoverCatching { java.time.OffsetDateTime.parse(value).toInstant() }
        .recoverCatching { java.time.LocalDateTime.parse(value).toInstant(java.time.ZoneOffset.UTC) }
        .getOrNull()

private fun formatPresenceStatus(presence: RemoteUserPresence?, nowElapsedRealtimeMs: Long): String {
    if (presence == null) return ""
    if (presence.isOnline) return "Online"
    val lastSeen = presence.lastSeenAt ?: return "Offline"
    val serverNow = presence.serverNowAt ?: return "Last seen time unavailable"
    val parsedLastSeen = parsePresenceInstant(lastSeen) ?: return "Last seen time unavailable"
    val parsedServerNow = parsePresenceInstant(serverNow) ?: return "Last seen time unavailable"
    val elapsed = runCatching {
        val serverAgeSeconds = java.time.Duration.between(parsedLastSeen, parsedServerNow).seconds
        val timeSinceFetchSeconds = (nowElapsedRealtimeMs - presence.receivedElapsedRealtimeMs).coerceAtLeast(0L) / 1_000L
        (serverAgeSeconds + timeSinceFetchSeconds).coerceAtLeast(0L)
    }.getOrElse { return "Last seen time unavailable" }
    val minutes = ((elapsed + 59L) / 60L).coerceAtLeast(1L)
    val hours = (elapsed + 3_599L) / 3_600L
    val days = (elapsed + 86_399L) / 86_400L
    return when {
        elapsed < 3_600L -> "Last seen ${minutes} ${if (minutes == 1L) "minute" else "minutes"} ago"
        elapsed < 86_400L -> "Last seen ${hours} ${if (hours == 1L) "hour" else "hours"} ago"
        else -> "Last seen ${days} ${if (days == 1L) "day" else "days"} ago"
    }
}

private fun formatMessageTimeLabel(rawTimestamp: String): String {
    val instant = runCatching { java.time.Instant.parse(rawTimestamp) }
        .recoverCatching { java.time.OffsetDateTime.parse(rawTimestamp).toInstant() }
        .getOrNull() ?: return "Time unavailable"
    val elapsedSeconds = java.time.Duration.between(instant, java.time.Instant.now()).seconds.coerceAtLeast(0L)
    return when {
        elapsedSeconds < 60L -> "Just now"
        elapsedSeconds < 3_600L -> "${elapsedSeconds / 60L} minute${if (elapsedSeconds / 60L == 1L) "" else "s"}"
        elapsedSeconds < 86_400L -> "${elapsedSeconds / 3_600L} hour${if (elapsedSeconds / 3_600L == 1L) "" else "s"}"
        else -> java.time.format.DateTimeFormatter.ofPattern("dd - MM - yyyy", java.util.Locale.US)
            .withZone(java.time.ZoneId.systemDefault()).format(instant)
    }
}
