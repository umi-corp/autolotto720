@file:OptIn(ExperimentalMaterial3Api::class)

package com.umicorp.autolotto720.ui.screen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.AddCard
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MonetizationOn
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.umicorp.autolotto720.BuildConfig
import com.umicorp.autolotto720.R
import com.umicorp.autolotto720.attemptAmount
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.limitWarning
import com.umicorp.autolotto720.scheduler.ExactAlarmPermission
import com.umicorp.autolotto720.ui.appViewModel
import com.umicorp.autolotto720.ui.theme.LgAmber
import com.umicorp.autolotto720.ui.theme.LgCtaNavyEnd
import com.umicorp.autolotto720.ui.theme.LgGold
import com.umicorp.autolotto720.ui.theme.LgGreen
import com.umicorp.autolotto720.ui.theme.LgInk
import com.umicorp.autolotto720.ui.theme.LgTeal
import com.umicorp.autolotto720.ui.theme.LgTealInk
import com.umicorp.autolotto720.ui.theme.MotionSpecs
import com.umicorp.autolotto720.ui.util.canAskNotificationPermission
import com.umicorp.autolotto720.ui.util.formatNumber
import com.umicorp.autolotto720.ui.util.launchActivitySafely
import com.umicorp.autolotto720.ui.util.formatPurchaseSchedule
import com.umicorp.autolotto720.ui.util.localizedDayNames
import com.umicorp.autolotto720.ui.util.openAppNotificationSettings
import com.umicorp.autolotto720.ui.util.shouldOpenSettingsAfterDenial
import com.umicorp.autolotto720.ui.vm.SettingsViewModel
import com.umicorp.autolotto720.ui.vm.SettingsViewModel.LoginState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 설정 화면 (원본 settings_screen.dart 1:1).
 *
 * 섹션: 계정(로그인/로그아웃·잔액) · 자동구매(on/off·요일·시각·배터리최적화) · 알림(구매/결과/잔액부족·권한) ·
 * 앱정보(버전·언어·오픈소스·초기화) · 후원. 모든 영속 쓰기와 알람 스케줄은 [SettingsViewModel]→AppContainer가
 * 단일 출처로 처리(플로우+SecureStore 양방향). 화면은 상태 구독 + 액션 호출 + 다이얼로그/스낵바만 담당.
 *
 * 룩은 Lucky Gloss(M3 Expressive): 크림 배경 + 프로스트 [SectionCard] + [GlossyIconTile] 캔디 아이콘 +
 * ui.theme Lg* 토큰. 시그니처 모션 = 자동구매/잔액알림 토글 시 종속 행 animateContentSize 스프링 확장.
 * 권한 섹션(POST_NOTIFICATIONS·정확알람)은 원본엔 없지만 네이티브 백그라운드
 * 신뢰성을 위해 추가(DESIGN §11에서 Slice 5 UI로 보류했던 런타임 권한 유도).
 */
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    chargeHistoryRequest: Int = 0,
    budgetFocusRequest: Int = 0,
    onNavigateToNumbers: () -> Unit,
) {
    val vm: SettingsViewModel = appViewModel()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val isLoggedIn by vm.isLoggedIn.collectAsState()
    val balance by vm.balance.collectAsState()
    val loggedInUserId by vm.loggedInUserId.collectAsState()
    val autoEnabled by vm.autoEnabled.collectAsState()
    val day by vm.autoPurchaseDay.collectAsState()
    val hour by vm.autoPurchaseHour.collectAsState()
    val minute by vm.autoPurchaseMinute.collectAsState()
    val alertEnabled by vm.balanceAlertEnabled.collectAsState()
    val threshold by vm.balanceAlertThreshold.collectAsState()
    val dailyBudget by vm.dailyBudget.collectAsState()
    val weeklyBudget by vm.weeklyBudget.collectAsState()
    val numberConfig by vm.numberConfig.collectAsState()
    val language by vm.language.collectAsState()
    val loginState by vm.loginState.collectAsState()
    val supportDot by vm.supportDot.collectAsState()
    val charge by vm.charge.collectAsState()

    LifecycleResumeEffect(visible) {
        if (visible) vm.refreshCharge()
        onPauseOrDispose { }
    }

    // 알림 토글(원본 _purchaseNoti/_resultNoti) — 화면-로컬, 비영속(원본과 동일하게 표시용).
    var purchaseNoti by remember { mutableStateOf(true) }
    var resultNoti by remember { mutableStateOf(true) }

    // 다이얼로그 토글.
    var showLogin by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showThreshold by remember { mutableStateOf(false) }
    var showDailyBudget by remember { mutableStateOf(false) }
    var showWeeklyBudget by remember { mutableStateOf(false) }
    var showDebugPurchase by remember { mutableStateOf(false) }  // DEBUG 전용 실구매 확인
    var debugBusy by remember { mutableStateOf(false) }

    val accountChangedNote = stringResource(R.string.chargeSnackAccountChanged)
    val logoutDone = stringResource(R.string.snackbarLogoutSuccess)
    val logoutChargeWiped = stringResource(R.string.chargeSnackLogout)

    // 로그인 결과 → 스낵바(원본 _login의 try/catch 스낵바). consume 후 Idle 복귀.
    LaunchedEffect(loginState) {
        val msg = when (loginState) {
            is LoginState.Success -> context.getString(R.string.snackbarLoginSuccess) +
                if ((loginState as LoginState.Success).chargeWiped) "\n" + accountChangedNote else ""
            LoginState.InvalidCredentials -> "❌ " + context.getString(R.string.errorInvalidCredentials)
            LoginState.Error -> "❌ " + context.getString(R.string.snackbarLoginFailed)
            else -> null
        }
        if (msg != null) {
            // show 먼저, consume 나중 — consume이 loginState(=LaunchedEffect 키)를 바꿔 스낵바 코루틴을 취소하지 않도록.
            snackbar.showSnackbar(msg)
            vm.consumeLoginState()
        }
    }

    fun toast(resId: Int) = scope.launch { snackbar.showSnackbar(context.getString(resId)) }

    val scrollState = rememberScrollState()
    var budgetSectionTop by remember { mutableIntStateOf(0) }
    val pulseAlpha = remember { Animatable(0f) }
    val shownNow by rememberUpdatedState(visible)
    val numbersTotal = attemptAmount(numberConfig)
    val budgetWarning = limitWarning(numbersTotal, dailyBudget, weeklyBudget)
    LaunchedEffect(budgetFocusRequest) {
        if (budgetFocusRequest == 0) return@LaunchedEffect
        snapshotFlow { shownNow }.first { it }
        scrollState.animateScrollTo(budgetSectionTop)
        pulseAlpha.animateTo(1f, tween(300))
        pulseAlpha.animateTo(0f, tween(700))
    }
    val pulseColor = warningContainer()
    fun Modifier.budgetPulse(on: Boolean) = if (!on) this else drawBehind { drawRect(pulseColor.copy(alpha = pulseAlpha.value)) }

    Scaffold(
        modifier = modifier.creamPageBackground(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            CenterAlignedTopAppBar(
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent),
                title = {
                    Text(
                        stringResource(R.string.settingsTitle),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(scrollState)
                .padding(20.dp),
        ) {
            // ===== 계정 =====
            // 섹션 이모지는 R.string에 이미 포함 — 코드에서 덧붙이면 중복 표시
            SettingsSection(stringResource(R.string.sectionAccount)) {
                ListItem(
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.Person, LgCtaNavyEnd) },
                    headlineContent = { Text(stringResource(R.string.dhLotteryAccount), fontWeight = FontWeight.Bold) },
                    supportingContent = {
                        Text(
                            if (isLoggedIn) loggedInUserId ?: stringResource(R.string.statusLoggedIn)
                            else stringResource(R.string.statusLoginRequired),
                        )
                    },
                    trailingContent = {
                        TextButton(onClick = {
                            if (isLoggedIn) {
                                scope.launch {
                                    val chargeWiped = vm.logout()
                                    snackbar.showSnackbar(if (chargeWiped) logoutChargeWiped else logoutDone)
                                }
                            } else {
                                showLogin = true
                            }
                        }) {
                            Text(stringResource(if (isLoggedIn) R.string.buttonLogout else R.string.buttonLogin))
                        }
                    },
                )
                HorizontalDivider()
                ListItem(
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.AccountBalanceWallet, LgTeal) },
                    headlineContent = { Text(stringResource(R.string.balanceTitle), fontWeight = FontWeight.Bold) },
                    supportingContent = {
                        Text(
                            "₩" + (balance?.let { formatNumber(it) } ?: "—"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    trailingContent = {
                        if (isLoggedIn) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalIconButton(onClick = { vm.refreshBalance() }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cdRefresh), tint = MaterialTheme.colorScheme.primary)
                                }
                                FilledIconButton(
                                    onClick = { openUrl(context, URL_CHARGE) },
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = LgTealInk, contentColor = Color.White),
                                ) {
                                    Icon(Icons.Rounded.AddCard, contentDescription = stringResource(R.string.chargeNow))
                                }
                            }
                        }
                    },
                )
                HorizontalDivider()
                AutoChargeRows(
                    vm = vm,
                    isLoggedIn = isLoggedIn,
                    autoEnabled = autoEnabled,
                    historyRequest = chargeHistoryRequest,
                    onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                )
            }
            Spacer(Modifier.height(24.dp))

            // ===== 자동 구매 =====
            SettingsSection(stringResource(R.string.sectionAutoPurchase)) {
                SwitchRow(
                    title = stringResource(R.string.settingEnableAutoPurchase),
                    subtitle = if (!isLoggedIn) {
                        { Text(stringResource(R.string.hintLoginRequired), color = MaterialTheme.colorScheme.error) }
                    } else null,
                    checked = autoEnabled,
                    enabled = isLoggedIn,
                    onChange = { v ->
                        vm.setAutoEnabled(v)
                        // 원본 _checkBatteryOptimization: 활성화 시 배터리 최적화 제외 유도(미제외일 때만).
                        if (v && !isIgnoringBatteryOptimizations(context)) requestIgnoreBatteryOptimizations(context)
                    },
                )
                NotificationOffWarning(autoEnabled, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                if (autoEnabled) {
                    HorizontalDivider()
                    AutoGamesRow(config = numberConfig, onClick = onNavigateToNumbers)
                    HorizontalDivider()
                    // 구매 요일(원본 DropdownButton<int>). day: 1=월 .. 7=일.
                    val dayNames = localizedDayNames()
                    ListItem(
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.CalendarToday, LgGreen) },
                        headlineContent = { Text(stringResource(R.string.settingPurchaseDay), fontWeight = FontWeight.Bold) },
                        trailingContent = {
                            InlineDropdown(
                                selected = day,
                                options = (1..7).toList(),
                                label = { stringResource(R.string.dayFormat, dayNames[it - 1]) },
                                onSelect = { d -> if (!vm.setPurchaseDay(d)) toast(R.string.errorInvalidPurchaseTime) },
                            )
                        },
                    )
                    HorizontalDivider()
                    // 구매 시간(원본 showTimePicker).
                    ListItem(
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.AccessTime, LgCtaNavyEnd) },
                        headlineContent = { Text(stringResource(R.string.settingPurchaseTime), fontWeight = FontWeight.Bold) },
                        trailingContent = {
                            TextButton(onClick = { showTimePicker = true }) {
                                Text(
                                    "%02d:%02d".format(hour, minute),
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        },
                    )
                    // 설정 불가 안내: 판매 정지 창(목 17:00~22:00)은 저장이 하드 블록됨. 저장 게이트와 같은
                    // 판정([SettingsViewModel.isValidPurchaseTime]=Round720.isScheduleBlocked)에 위임해 드리프트 방지. 레거시 저장값 안내용.
                    if (!SettingsViewModel.isValidPurchaseTime(day, hour, minute)) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.WarningAmber, null, tint = LgAmber, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.warningSalesClosedAfter),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider()
                    // 배터리 최적화 제외(원본 _requestBatteryOptimization).
                    ListItem(
                        modifier = Modifier.clickable {
                            if (isIgnoringBatteryOptimizations(context)) toast(R.string.snackbarBatteryAlreadyExcluded)
                            else requestIgnoreBatteryOptimizations(context)
                        },
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.BatterySaver, LgAmber) },
                        headlineContent = { Text(stringResource(R.string.settingBatteryOptimization), fontWeight = FontWeight.Bold) },
                        supportingContent = { Text(stringResource(R.string.hintBatteryOptimization)) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))

            // ===== 예산 한도 (즉시·예약 구매 공통 지출 가드) =====
            Spacer(Modifier.onPlaced { budgetSectionTop = it.positionInParent().y.roundToInt() })
            SettingsSection(stringResource(R.string.sectionBudget)) {
                ListItem(
                    modifier = Modifier.budgetPulse(budgetWarning?.overDaily == true).clickable { showDailyBudget = true },
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.AccountBalanceWallet, LgGreen) },
                    headlineContent = { Text(stringResource(R.string.budgetDailyLabel), fontWeight = FontWeight.Bold) },
                    trailingContent = { LimitAmount(dailyBudget, short = budgetWarning?.overDaily == true, warningTag = TAG_DAILY_LIMIT_WARNING) },
                )
                HorizontalDivider()
                ListItem(
                    modifier = Modifier.budgetPulse(budgetWarning?.overRound == true).clickable { showWeeklyBudget = true },
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.AccountBalanceWallet, LgAmber) },
                    headlineContent = { Text(stringResource(R.string.budgetWeeklyLabel), fontWeight = FontWeight.Bold) },
                    trailingContent = { LimitAmount(weeklyBudget, short = budgetWarning?.overRound == true, warningTag = TAG_ROUND_LIMIT_WARNING) },
                )
                HorizontalDivider()
                BudgetLimitNote(total = numbersTotal, overLimit = budgetWarning != null, onNavigateToNumbers = onNavigateToNumbers)
            }
            Spacer(Modifier.height(24.dp))

            // ===== 알림 =====
            SettingsSection(stringResource(R.string.sectionNotifications)) {
                SwitchRow(
                    title = stringResource(R.string.settingPurchaseNoti),
                    subtitle = { Text(formatPurchaseSchedule(day, hour, minute)) },
                    checked = purchaseNoti,
                    onChange = { purchaseNoti = it },
                )
                HorizontalDivider()
                SwitchRow(
                    title = stringResource(R.string.settingResultNoti),
                    subtitle = { Text(stringResource(R.string.notificationResultTime)) },
                    checked = resultNoti,
                    onChange = { resultNoti = it },
                )
                HorizontalDivider()
                // 잔액 부족 알림(원본 _buildBalanceAlertSection).
                SwitchRow(
                    title = stringResource(R.string.balanceAlertTitle),
                    subtitle = { Text(stringResource(R.string.balanceAlertDesc)) },
                    checked = alertEnabled,
                    onChange = { vm.setBalanceAlertEnabled(it) },
                )
                if (alertEnabled) {
                    HorizontalDivider()
                    val presets = listOf(5000, 10000, 20000)
                    ListItem(
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.MonetizationOn, LgAmber) },
                        headlineContent = { Text(stringResource(R.string.balanceThreshold), fontWeight = FontWeight.Bold) },
                        trailingContent = {
                            InlineDropdown(
                                selected = if (threshold in presets) threshold else -1,
                                options = presets + -1,
                                label = {
                                    when {
                                        it != -1 -> "₩${formatNumber(it)}"
                                        threshold in presets -> stringResource(R.string.thresholdCustom)
                                        else -> "₩${formatNumber(threshold)}"
                                    }
                                },
                                onSelect = { v -> if (v == -1) showThreshold = true else vm.setBalanceAlertThreshold(v) },
                            )
                        },
                    )
                }
                HorizontalDivider()
                // 권한 상태 + 유도(POST_NOTIFICATIONS / 정확 알람).
                PermissionRows()
            }
            Spacer(Modifier.height(24.dp))

            // ===== 앱 정보 =====
            SettingsSection(stringResource(R.string.sectionAppInfo)) {
                ListItem(
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.Info, LgTeal) },
                    headlineContent = { Text(stringResource(R.string.settingVersion), fontWeight = FontWeight.Bold) },
                    supportingContent = { Text(BuildConfig.VERSION_NAME) }, // 단일 소스: build.gradle.kts versionName
                )
                HorizontalDivider()
                ListItem(
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.Language, LgTealInk) },
                    headlineContent = { Text(stringResource(R.string.settingLanguage), fontWeight = FontWeight.Bold) },
                    supportingContent = { Text(languageLabel(language)) },
                    trailingContent = {
                        InlineDropdown(
                            selected = language,
                            options = listOf("system", "ko", "en", "ja"),
                            label = { languageLabel(it) },
                            onSelect = { vm.setLanguage(it) },
                        )
                    },
                )
                HorizontalDivider()
                ListItem(
                    modifier = Modifier.clickable { openUrl(context, URL_OPENSOURCE) },
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.Code, LgInk) },
                    headlineContent = { Text(stringResource(R.string.settingOpenSource), fontWeight = FontWeight.Bold) },
                    supportingContent = { Text("github.com/umi-corp/autolotto720") },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                HorizontalDivider()
                ListItem(
                    modifier = Modifier.clickable {
                        scope.launch { runCatching { vm.prepareSupportBoard() }.onSuccess { openInCustomTab(context, it) } }
                    },
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.SupportAgent, LgTeal) },
                    headlineContent = { Text(stringResource(R.string.settingSupport), fontWeight = FontWeight.Bold) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (supportDot) {
                                val desc = stringResource(R.string.supportNewReply)
                                Badge(Modifier.semantics { contentDescription = desc })
                                Spacer(Modifier.width(8.dp))
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                )
                HorizontalDivider()
                ListItem(
                    modifier = Modifier.clickable { showReset = true },
                    colors = transparentListColors(),
                    leadingContent = { SettingIcon(Icons.Rounded.DeleteOutline, MaterialTheme.colorScheme.error) },
                    headlineContent = {
                        Text(stringResource(R.string.settingResetData), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    },
                )
            }
            Spacer(Modifier.height(24.dp))

            // ===== 후원 =====
            SettingsSection(stringResource(R.string.sectionDonation)) {
                ListItem(
                    modifier = Modifier.clickable { openUrl(context, URL_DONATION) },
                    colors = transparentListColors(),
                    leadingContent = { Text("☕", style = MaterialTheme.typography.headlineSmall) },
                    headlineContent = { Text(stringResource(R.string.donationTitle), fontWeight = FontWeight.Bold) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
            }
            // ===== [DEBUG 전용] 실구매 계약 검증 =====
            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(24.dp))
                SettingsSection("🧪 개발자 테스트") {
                    ListItem(
                        modifier = Modifier.clickable(enabled = isLoggedIn && !debugBusy) { showDebugPurchase = true },
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.ConfirmationNumber, LgAmber) },
                        headlineContent = { Text("설정대로 테스트 구매 (실결제)", fontWeight = FontWeight.Bold) },
                        supportingContent = {
                            Text(
                                if (!isLoggedIn) "로그인 후 사용 가능"
                                else if (debugBusy) "구매 진행 중…"
                                else "감독 하 실구매 — 번호 탭 설정대로(없으면 반자동 1매)",
                            )
                        },
                    )
                    ListItem(
                        modifier = Modifier.clickable {
                            vm.debugResetRound { result -> scope.launch { snackbar.showSnackbar(result) } }
                        },
                        colors = transparentListColors(),
                        leadingContent = { SettingIcon(Icons.Rounded.Refresh, LgAmber) },
                        headlineContent = { Text("회차기록 리셋 (예약 재테스트)", fontWeight = FontWeight.Bold) },
                        supportingContent = { Text("멱등 가드 해제 — 다음 예약 워커가 이번 회차를 실구매") },
                    )
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    // ===== 다이얼로그 =====
    if (showDebugPurchase) {
        AlertDialog(
            onDismissRequest = { showDebugPurchase = false },
            title = { Text("테스트 구매 확인", fontWeight = FontWeight.Bold) },
            text = { Text("번호 탭 설정대로 실제 구매합니다(설정 없으면 반자동 1매). 예치금에서 게임당 ₩1,000이 차감되며 되돌릴 수 없습니다. 진행할까요?") },
            confirmButton = {
                TextButton(onClick = {
                    showDebugPurchase = false
                    debugBusy = true
                    vm.debugTestPurchase { result ->
                        debugBusy = false
                        scope.launch { snackbar.showSnackbar(result) }
                    }
                }) { Text("구매", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { showDebugPurchase = false }) { Text("취소") } },
        )
    }
    if (showLogin) {
        LoginDialog(
            onDismiss = { showLogin = false },
            onLogin = { id, pw -> vm.login(id, pw) },
        )
    }
    if (showReset) {
        ResetDialog(
            chargeNote = charge.everUsed,
            onDismiss = { showReset = false },
            onConfirm = { vm.resetAll(); showReset = false },
        )
    }
    if (showTimePicker) {
        TimePickerDialog(
            initialHour = hour,
            initialMinute = minute,
            onDismiss = { showTimePicker = false },
            onConfirm = { h, m ->
                showTimePicker = false
                if (!vm.setPurchaseTime(h, m)) toast(R.string.errorPurchaseTimeRestriction)
            },
        )
    }
    if (showThreshold) {
        ThresholdDialog(
            initial = threshold,
            onDismiss = { showThreshold = false },
            onConfirm = { v -> vm.setBalanceAlertThreshold(v); showThreshold = false },
        )
    }
    if (showDailyBudget) {
        BudgetDialog(
            title = stringResource(R.string.budgetDailyLabel),
            initial = dailyBudget,
            numbersTotal = numbersTotal,
            onDismiss = { showDailyBudget = false },
            onConfirm = { v -> vm.setDailyBudget(v); showDailyBudget = false },
        )
    }
    if (showWeeklyBudget) {
        BudgetDialog(
            title = stringResource(R.string.budgetWeeklyLabel),
            initial = weeklyBudget,
            numbersTotal = numbersTotal,
            onDismiss = { showWeeklyBudget = false },
            onConfirm = { v -> vm.setWeeklyBudget(v); showWeeklyBudget = false },
        )
    }
}

/**
 * Lucky Gloss 섹션: 이모지+볼드 [SectionHeader] + 프로스트 [SectionCard](여러 ListItem 묶음).
 * 시그니처 모션: 내부 Column에 animateContentSize — 자동구매 on/off·잔액알림 on/off 시
 * 종속 행들이 스프링으로 펼쳐지고 접힌다.
 */
@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    SectionHeader(title, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
    SectionCard(contentPadding = PaddingValues(vertical = 4.dp)) {
        Column(Modifier.animateContentSize(animationSpec = MotionSpecs.gentle())) { content() }
    }
}

/** 자동 구매 행의 번호 탭 설정 요약 — 세트 모드는 세트 수, 슬롯 모드는 게임 수. */
@Composable
internal fun AutoGamesRow(config: NumberConfig720, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        colors = transparentListColors(),
        leadingContent = { SettingIcon(Icons.Rounded.ConfirmationNumber, LgGold) },
        headlineContent = {
            Text(
                if (config.setMode) stringResource(R.string.setsConfigured, config.setCount)
                else stringResource(R.string.gamesConfigured, config.gameCount),
                fontWeight = FontWeight.Bold,
            )
        },
        supportingContent = {
            Text(
                if (config.gameCount > 0) stringResource(R.string.hintChangeInNumberTab)
                else stringResource(R.string.hintSetupGamesInNumberTab),
            )
        },
        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    )
}

internal const val TAG_DAILY_LIMIT_WARNING = "dailyLimitWarning"
internal const val TAG_ROUND_LIMIT_WARNING = "roundLimitWarning"

/** 한도 행 금액 — 번호 탭 합계보다 작은 한도([short])는 ⚠와 경고색. */
@Composable
private fun LimitAmount(won: Int, short: Boolean, warningTag: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (short) {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = warningInk(), modifier = Modifier.testTag(warningTag).size(18.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text("₩${formatNumber(won)}", fontWeight = FontWeight.SemiBold, color = if (short) warningInk() else Color.Unspecified)
    }
}

/**
 * 예산 한도 섹션 맨 아래 설명 — 한도의 뜻과 번호 탭에 저장된 회차당 합계(없으면 번호 탭 안내), 번호 탭 버튼.
 * 합계가 한도를 넘으면([overLimit]) 합계 줄이 경고 카드가 된다. 설명과 합계 줄은 화면 읽기에서 한 덩어리다.
 */
@Composable
internal fun BudgetLimitNote(total: Int, overLimit: Boolean, onNavigateToNumbers: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(
            stringResource(R.string.budgetLimitNote),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        SentenceWithTrailingButton(
            sentence = {
                if (overLimit) {
                    WarningCard(stringResource(R.string.budgetCurrentOverLimit, formatNumber(total)))
                } else {
                    Text(
                        if (total == 0) stringResource(R.string.budgetCurrentSettingEmpty)
                        else stringResource(R.string.budgetCurrentSetting, formatNumber(total)),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            button = { NumbersTabButton(onNavigateToNumbers) },
        )
    }
}

/** 문장 오른쪽에 버튼을 두고, 한 줄에 함께 들어가지 않으면 버튼을 문장 아래 오른쪽으로 내린다. 문장 폭은 버튼 때문에 줄지 않는다. */
@Composable
private fun SentenceWithTrailingButton(sentence: @Composable () -> Unit, button: @Composable () -> Unit) {
    Layout(contents = listOf(sentence, button)) { (sentenceMeasurables, buttonMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val text = sentenceMeasurables.single().measure(loose)
        val action = buttonMeasurables.single().measure(loose)
        val width = constraints.maxWidth
        val inline = text.width + action.width <= width
        val height = if (inline) maxOf(text.height, action.height) else text.height + action.height
        layout(width, height) {
            if (inline) {
                text.place(0, (height - text.height) / 2)
                action.place(width - action.width, (height - action.height) / 2)
            } else {
                text.place(0, 0)
                action.place(width - action.width, text.height)
            }
        }
    }
}

/** 번호 탭으로 가는 글자 버튼 — 화면 읽기 이름은 이동 문장(cdGoToNumbersTab). */
@Composable
private fun NumbersTabButton(onClick: () -> Unit) {
    val name = stringResource(R.string.cdGoToNumbersTab)
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = name },
        contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
    ) {
        Text(stringResource(R.string.buttonNumbersTab), fontWeight = FontWeight.Bold)
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}

/** ListItem 컨테이너 투명 — 부모 카드색이 비치게(섹션 묶음 룩). */
@Composable
internal fun transparentListColors() = ListItemDefaults.colors(containerColor = Color.Transparent)

/** 광택 그라디언트 아이콘 타일(Lucky Gloss) — 행별 [tint]로 캔디 컬러 구분. */
@Composable
internal fun SettingIcon(icon: ImageVector, tint: Color = LgTeal) = GlossyIconTile(icon = icon, tint = tint)

/** 스위치 행(원본 SwitchListTile) — 행 전체 탭으로도 토글. */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    ListItem(
        modifier = if (enabled) Modifier.clickable { onChange(!checked) } else Modifier,
        colors = transparentListColors(),
        headlineContent = { Text(title, fontWeight = FontWeight.Bold) },
        supportingContent = subtitle,
        trailingContent = {
            Switch(checked = checked, onCheckedChange = if (enabled) onChange else null, enabled = enabled)
        },
    )
}

/** 인라인 드롭다운(원본 trailing DropdownButton). 트리거 = 라벨+▾, 항목은 DropdownMenu. */
@Composable
internal fun <T> InlineDropdown(
    selected: T,
    options: List<T>,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(label(selected), fontWeight = FontWeight.SemiBold)
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(label(opt)) },
                    onClick = { expanded = false; onSelect(opt) },
                )
            }
        }
    }
}

/**
 * 권한 상태 + 유도(원본엔 없음 — 네이티브 백그라운드 신뢰성).
 * 알림 권한(POST_NOTIFICATIONS, API33+) · 정확 알람(SCHEDULE_EXACT_ALARM, API31+).
 * 상태는 시스템 설정 다녀온 뒤 onResume에서 재조회.
 */
@Composable
private fun PermissionRows() {
    val context = LocalContext.current
    val exactGranted = rememberOnResume { ExactAlarmPermission.canScheduleExactAlarms(context) }

    val notifGranted = rememberNotificationsEnabled()
    val activity = LocalActivity.current
    fun rationale() = activity != null &&
        ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
    var rationaleBefore by remember { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (shouldOpenSettingsAfterDenial(granted, rationaleBefore, rationale())) openAppNotificationSettings(context)
    }

    PermissionRow(
        icon = Icons.Rounded.NotificationsActive,
        title = stringResource(R.string.permissionNotification),
        desc = stringResource(R.string.permissionNotificationDesc),
        granted = notifGranted,
        onRequest = {
            val permissionGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (canAskNotificationPermission(Build.VERSION.SDK_INT, permissionGranted)) {
                rationaleBefore = rationale()
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openAppNotificationSettings(context)
            }
        },
    )
    HorizontalDivider()
    PermissionRow(
        icon = Icons.Rounded.Alarm,
        title = stringResource(R.string.permissionExactAlarm),
        desc = stringResource(R.string.permissionExactAlarmDesc),
        granted = exactGranted,
        onRequest = { context.launchActivitySafely(ExactAlarmPermission.requestIntent(context)) },
    )
}

@Composable
private fun PermissionRow(icon: ImageVector, title: String, desc: String, granted: Boolean, onRequest: () -> Unit) {
    ListItem(
        colors = transparentListColors(),
        leadingContent = { SettingIcon(icon) },
        headlineContent = { Text(title, fontWeight = FontWeight.Bold) },
        supportingContent = { Text(desc) },
        trailingContent = {
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.permissionGranted), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Button(onClick = onRequest) { Text(stringResource(R.string.buttonGrant)) }
            }
        },
    )
}

@Composable
private fun LoginDialog(onDismiss: () -> Unit, onLogin: (String, String) -> Unit) {
    var id by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialogLoginTitle)) },
        text = {
            Column {
                OutlinedTextField(
                    value = id,
                    onValueChange = { id = it },
                    label = { Text(stringResource(R.string.inputUserId)) },
                    leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text(stringResource(R.string.inputPassword)) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { showPw = !showPw }) {
                            Icon(
                                if (showPw) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(
                                    if (showPw) R.string.cdHidePassword else R.string.cdShowPassword,
                                ),
                            )
                        }
                    },
                    visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = id.isNotBlank() && pw.isNotBlank(),
                onClick = { onLogin(id.trim(), pw.trim()); onDismiss() },
            ) { Text(stringResource(R.string.buttonLogin)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.buttonCancel)) } },
    )
}

@Composable
private fun ResetDialog(chargeNote: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val message = stringResource(R.string.dialogResetMessage)
    val note = stringResource(R.string.chargeResetNote)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialogResetTitle)) },
        text = { Text(if (chargeNote) message + "\n" + note else message) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.buttonReset2), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.buttonCancel)) } },
    )
}

@Composable
private fun ThresholdDialog(initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var text by remember { mutableStateOf(initial.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.thresholdInputTitle)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.thresholdInputHint)) },
                prefix = { Text("₩ ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val v = text.toIntOrNull()
                if (v != null && v > 0) onConfirm(v) else onDismiss()
            }) { Text(stringResource(R.string.buttonConfirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.buttonCancel)) } },
    )
}

/** 예산 한도 입력 — 1,000원 단위·1,000~150,000 범위. 확정 시 [coerceBudget]로 반올림·클램프. */
@Composable
private fun BudgetDialog(title: String, initial: Int, numbersTotal: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var text by remember { mutableStateOf(initial.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.thresholdInputHint)) },
                prefix = { Text("₩ ") },
                supportingText = { Text(stringResource(R.string.budgetDialogNumbersTotal, formatNumber(numbersTotal))) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val v = text.toIntOrNull()
                if (v != null) onConfirm(coerceBudget(v)) else onDismiss()
            }) { Text(stringResource(R.string.buttonConfirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.buttonCancel)) } },
    )
}

/** 예산 입력 정규화(순수) — 1,000~150,000 클램프 후 1,000 단위 반올림. 클램프를 먼저 해 초대형 입력의 won+500 오버플로를 막는다(경계: 1499→1000, 1500→2000, 150000 유지). */
private fun coerceBudget(won: Int): Int = (won.coerceIn(1000, 150000) + 500) / 1000 * 1000

/** M3 시간 선택 다이얼로그(원본 showTimePicker, 24시간제). */
@Composable
private fun TimePickerDialog(initialHour: Int, initialMinute: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = initialHour, initialMinute = initialMinute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onConfirm(state.hour, state.minute) }) { Text(stringResource(R.string.buttonConfirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.buttonCancel)) } },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = state) } },
    )
}

/** 언어 코드 → 표시 라벨(원본 _buildLanguageTile). */
@Composable
private fun languageLabel(code: String): String = when (code) {
    "ko" -> stringResource(R.string.languageKo)
    "en" -> stringResource(R.string.languageEn)
    "ja" -> stringResource(R.string.languageJa)
    else -> stringResource(R.string.languageSystem)
}

// ===== 플랫폼 헬퍼(원본 url_launcher / battery MethodChannel 대응) =====

internal fun openUrl(context: Context, url: String) =
    context.launchActivitySafely(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

// Custom Tabs 미지원 브라우저는 같은 인텐트를 일반 ACTION_VIEW로 연다.
private fun openInCustomTab(context: Context, url: String) =
    context.launchActivitySafely(CustomTabsIntent.Builder().setShareState(CustomTabsIntent.SHARE_STATE_OFF).build().intent.setData(Uri.parse(url)))

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java)
    return pm?.isIgnoringBatteryOptimizations(context.packageName) == true
}

// ponytail: ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS는 Play 정책 경고(BatteryLife) 대상이나 원본 동작과 1:1.
@SuppressLint("BatteryLife")
private fun requestIgnoreBatteryOptimizations(context: Context) {
    context.launchActivitySafely(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
    )
}

internal const val URL_CHARGE = "https://www.dhlottery.co.kr/mypage/mndpChrg"
private const val URL_OPENSOURCE = "https://github.com/umi-corp/autolotto720"
private const val URL_DONATION = "https://buymeacoffee.com/umicorp"
