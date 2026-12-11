@file:OptIn(ExperimentalMaterial3Api::class)

package com.umicorp.autolotto720.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.AddCard
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.umicorp.autolotto720.R
import com.umicorp.autolotto720.data.AutoRunRecord
import com.umicorp.autolotto720.data.WinningNumbers720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.ui.appViewModel
import com.umicorp.autolotto720.ui.theme.CountdownNumberStyle
import com.umicorp.autolotto720.ui.theme.LgAmber
import com.umicorp.autolotto720.ui.theme.LgGold
import com.umicorp.autolotto720.ui.theme.LgGreen
import com.umicorp.autolotto720.ui.theme.LgMuted
import com.umicorp.autolotto720.ui.theme.LgTeal
import com.umicorp.autolotto720.ui.theme.MotionSpecs
import com.umicorp.autolotto720.ui.util.formatNumber
import com.umicorp.autolotto720.ui.util.formatPurchaseSchedule
import com.umicorp.autolotto720.ui.util.launchActivitySafely
import com.umicorp.autolotto720.ui.util.localizedJoLabel
import com.umicorp.autolotto720.ui.vm.HomeViewModel
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 홈 화면 — Lucky Gloss (Material 3 Expressive) 리디자인.
 * 상태·콜백·문자열 리소스는 원본 1:1: 추첨 카운트다운(리퀴드 히어로) · 지난 회차 당첨번호(광택 공,
 * 스태거 팝인) · 예치금 잔액(틸 컬러 드렌치) · 자동구매 상태(그린 톤얼) · 네이비 CTA.
 */
@Composable
fun HomeScreen(modifier: Modifier = Modifier, onNavigateToNumbers: () -> Unit) {
    val vm: HomeViewModel = appViewModel()
    val isLoggedIn by vm.isLoggedIn.collectAsState()
    val autoLoginFailed by vm.autoLoginFailed.collectAsState()
    val hydrationFailed by vm.hydrationFailed.collectAsState()
    val balance by vm.balance.collectAsState()
    val autoEnabled by vm.autoEnabled.collectAsState()
    val day by vm.autoPurchaseDay.collectAsState()
    val hour by vm.autoPurchaseHour.collectAsState()
    val minute by vm.autoPurchaseMinute.collectAsState()
    val alertEnabled by vm.balanceAlertEnabled.collectAsState()
    val threshold by vm.balanceAlertThreshold.collectAsState()
    val winning by vm.winning.collectAsState()
    val loadingNumbers by vm.loadingNumbers.collectAsState()
    val notificationsOn = rememberNotificationsEnabled()
    var lastAutoRun by remember { mutableStateOf<AutoRunRecord?>(null) }
    LifecycleResumeEffect(Unit) {
        lastAutoRun = vm.lastAutoRun()
        onPauseOrDispose { }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(stringResource(R.string.appTitle), fontWeight = FontWeight.ExtraBold) },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.Transparent),
                actions = {
                    // 제3 상태(amber): 자격증명은 있는데 자동 로그인 실패 or 설정 로드 실패 —
                    // 조용한 '로그인 풀림'과 구분해 탭으로 즉시 복구(645 사용자 제보 대응 포트).
                    val connectIssue = hydrationFailed || (!isLoggedIn && autoLoginFailed)
                    Icon(
                        imageVector = if (isLoggedIn) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = stringResource(
                            // connectIssue 우선 — 로그인 성공+설정 로드 실패도 amber로 표시해야
                            // 탭 타깃(재시도)과 시각 상태가 일치한다.
                            when {
                                connectIssue -> R.string.statusConnectRetry
                                isLoggedIn -> R.string.statusLoggedIn
                                else -> R.string.statusLoginRequired
                            },
                        ),
                        tint = when {
                            connectIssue -> LgAmber
                            isLoggedIn -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .then(if (connectIssue) Modifier.clickable { vm.retryConnect() } else Modifier),
                    )
                },
            )
        },
    ) { inner ->
        PullToRefreshBox(
            isRefreshing = loadingNumbers,
            onRefresh = { vm.refreshAll() },
            modifier = Modifier.padding(inner),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .creamPageBackground()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                CountdownHero(vm.currentRound)
                Spacer(Modifier.height(24.dp))
                WinningNumbers(winning, loadingNumbers)
                Spacer(Modifier.height(24.dp))
                BalanceCard(balance, alertEnabled, threshold)
                Spacer(Modifier.height(16.dp))
                AutoStatusCard(autoEnabled, day, hour, minute)
                if (autoEnabled && !notificationsOn) {
                    Spacer(Modifier.height(12.dp))
                    NotificationOffWarning()
                }
                lastAutoRun?.let {
                    Spacer(Modifier.height(16.dp))
                    LastAutoRunCard(it)
                }
                Spacer(Modifier.height(20.dp))
                CtaButton(onClick = onNavigateToNumbers) {
                    Text(
                        stringResource(R.string.buttonSetupNumbers),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun CountdownHero(round: Int) {
    // 목요일 19:05 추첨(KST 고정) 까지 남은 시간 — Round720.getDrawDate가 회차→추첨일(항상 목요일) 단일소스.
    var now by remember { mutableStateOf(ZonedDateTime.now(Round720.KST)) }
    LaunchedEffect(Unit) {
        while (true) {
            now = ZonedDateTime.now(Round720.KST)
            delay(1000)
        }
    }
    val draw = Round720.getDrawDate(round).atTime(19, 5).atZone(Round720.KST)
    val left = Duration.between(now, draw).let { if (it.isNegative) Duration.ZERO else it }
    val days = left.toDays()
    val hours = left.toHours() % 24
    val mins = left.toMinutes() % 60
    val secs = left.seconds % 60

    GradientBlobHero(title = stringResource(R.string.countdownTitle, round)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            CountdownUnit(days.toString(), stringResource(R.string.countdownDays))
            CountdownUnit(hours.toString(), stringResource(R.string.countdownHours))
            CountdownUnit(mins.toString(), stringResource(R.string.countdownMinutes))
            CountdownUnit(
                secs.toString().padStart(2, '0'),
                stringResource(R.string.countdownSeconds),
                animated = true,
            )
        }
    }
}

/** 히어로 카운트다운 숫자 슬롯. [animated]=true(초)면 틱마다 AnimatedContent 슬라이드-페이드. */
@Composable
private fun CountdownUnit(value: String, label: String, animated: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (animated) {
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    (slideInVertically(MotionSpecs.emphasized()) { it / 2 } + fadeIn(MotionSpecs.emphasized()))
                        .togetherWith(
                            slideOutVertically(MotionSpecs.emphasized()) { -it / 2 } +
                                fadeOut(MotionSpecs.emphasized()),
                        )
                },
                label = "secondsTick",
            ) { v ->
                Text(v, color = Color.White, style = CountdownNumberStyle)
            }
        } else {
            Text(value, color = Color.White, style = CountdownNumberStyle)
        }
        Text(
            label,
            color = Color.White.copy(alpha = 0.8f),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun WinningNumbers(winning: WinningNumbers720?, loading: Boolean) {
    Column {
        SectionHeader(
            // 이모지는 R.string에 이미 포함(🏆 …) — 코드에서 덧붙이면 중복 표시
            text = if (winning != null) stringResource(R.string.winningNumbersWithRound, winning.round)
            else stringResource(R.string.winningNumbersPrevious),
        )
        Spacer(Modifier.height(8.dp))
        SectionCard {
            // 로딩→당첨번호→에러 전환을 부드럽게(표준 Crossfade — 1.4.0엔 Expressive 컴포넌트 미수록).
            val phase = if (loading) 0 else if (winning != null) 1 else 2
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Crossfade(targetState = phase, label = "winningNumbers") { p ->
                    when (p) {
                        0 -> CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                        1 -> winning?.let { w ->
                            // 720은 볼 그리드가 아니라 조+6자리 표기 — 1등 번호 + 보너스(조 무관) 두 줄.
                            // 645처럼 볼을 하나씩 스태거 팝인(JoNumberDisplay ballPopKey) — 행 통짜 팝인 대체.
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                JoNumberDisplay(
                                    joLabel = localizedJoLabel(w.jo),
                                    number = w.number,
                                    ballPopKey = w.round,
                                )
                                JoNumberDisplay(
                                    joLabel = stringResource(R.string.rankBonus),
                                    number = w.bonusNumber,
                                    accent = LgGold,
                                    ballPopKey = w.round,
                                )
                            }
                        }
                        else -> Text(
                            stringResource(R.string.winningNumbersLoadError),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

/** [balance] null = 조회 실패·미로그인(모름). 0으로 위장하지 않고 "₩—"로 표시한다. */
@Composable
private fun BalanceCard(balance: Int?, alertEnabled: Boolean, threshold: Int) {
    val context = LocalContext.current
    val isLow = alertEnabled && balance != null && balance <= threshold && balance > 0
    ColorDrenchedCard(accent = if (isLow) LgAmber else LgTeal) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlossyIconTile(
                icon = Icons.Rounded.AccountBalanceWallet,
                tint = LgGold,
                size = 44.dp,
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    stringResource(R.string.balanceTitle),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.85f),
                )
                Text(
                    if (balance == null) "₩—" else "₩${formatNumber(balance)}",
                    style = MaterialTheme.typography.headlineMedium,
                    // ponytail: Black(900)은 ₩ 폴백 글리프가 합성볼드로 겹쳐 그려짐(취소선처럼 보임) — Bold로 회피
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        }
        if (isLow) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    context.launchActivitySafely(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.dhlottery.co.kr/mypage/mndpChrg")),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f)),
            ) {
                Icon(Icons.Rounded.AddCard, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chargeNow), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AutoStatusCard(autoEnabled: Boolean, day: Int, hour: Int, minute: Int) {
    val subtitle = if (autoEnabled) stringResource(
        R.string.autoPurchaseSchedule,
        formatPurchaseSchedule(day, hour, minute),
    ) else stringResource(R.string.enableInSettings)
    val accent = if (autoEnabled) LgGreen else LgMuted
    TonalCard(accent = accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlossyIconTile(
                icon = if (autoEnabled) Icons.Rounded.Autorenew else Icons.Rounded.PauseCircleOutline,
                tint = accent,
                size = 44.dp,
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text(
                    if (autoEnabled) stringResource(R.string.autoPurchaseEnabled)
                    else stringResource(R.string.autoPurchaseDisabled),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val RUN_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@Composable
private fun LastAutoRunCard(record: AutoRunRecord) {
    Column {
        SectionHeader(stringResource(R.string.lastAutoRunTitle))
        Spacer(Modifier.height(8.dp))
        SectionCard {
            Text(
                Instant.ofEpochMilli(record.at).atZone(Round720.KST).format(RUN_TIME_FMT),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Text(record.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(record.body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
