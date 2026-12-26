package com.music.nightingale.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.nightingale.R
import kotlinx.coroutines.delay

private const val DISCLAIMER_READ_SECONDS = 5

/**
 * Mandatory, non-bypassable legal disclaimer & copyright compliance gate shown
 * on first launch (and whenever [com.music.nightingale.data.settings.AppSettings.LEGAL_DISCLAIMER_VERSION]
 * is bumped).
 *
 * - Consumes all pointer events so the underlying app cannot be reached.
 * - Pressing system Back invokes [onDecline] (closing the app) rather than dismissing.
 * - Requires both a short reading countdown and an explicit checkbox confirmation
 *   before enabling the Accept button.
 */
@Composable
fun LegalDisclaimerDialog(
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var secondsLeft by rememberSaveable { mutableIntStateOf(DISCLAIMER_READ_SECONDS) }
    var acknowledged by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1_000L)
            secondsLeft -= 1
        }
    }

    BackHandler(enabled = true) {
        onDecline()
    }

    val canAccept = secondsLeft <= 0 && acknowledged
    val surfaceColor = Color(0xFF14151A)
    val cardBorderColor = Color.White.copy(alpha = 0.12f)
    val accentColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xEB090A0D))
            .pointerInput(Unit) { detectTapGestures { /* Swallow taps outside card */ } }
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .border(1.dp, cardBorderColor, RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            color = surfaceColor,
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 22.dp),
            ) {
                Text(
                    text = stringResource(R.string.legal_disclaimer_title),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.legal_disclaimer_subtitle),
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.10f))
                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_distribution_notice_title),
                        body = stringResource(R.string.legal_disclaimer_distribution_notice_body),
                        highlighted = true,
                    )
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_clause_1_title),
                        body = stringResource(R.string.legal_disclaimer_clause_1_body),
                    )
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_clause_2_title),
                        body = stringResource(R.string.legal_disclaimer_clause_2_body),
                    )
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_clause_3_title),
                        body = stringResource(R.string.legal_disclaimer_clause_3_body),
                    )
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_clause_4_title),
                        body = stringResource(R.string.legal_disclaimer_clause_4_body),
                    )
                    DisclaimerClause(
                        title = stringResource(R.string.legal_disclaimer_clause_5_title),
                        body = stringResource(R.string.legal_disclaimer_clause_5_body),
                    )
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.10f))
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { acknowledged = !acknowledged }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = acknowledged,
                        onCheckedChange = { acknowledged = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = accentColor,
                            uncheckedColor = Color.White.copy(alpha = 0.6f),
                            checkmarkColor = Color.White,
                        ),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.legal_disclaimer_checkbox),
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onDecline,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White.copy(alpha = 0.85f),
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.legal_disclaimer_decline),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Button(
                        onClick = onAccept,
                        enabled = canAccept,
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accentColor,
                            contentColor = Color.White,
                            disabledContainerColor = Color.White.copy(alpha = 0.12f),
                            disabledContentColor = Color.White.copy(alpha = 0.45f),
                        ),
                    ) {
                        Text(
                            text = if (secondsLeft > 0) {
                                stringResource(R.string.legal_disclaimer_accept_countdown, secondsLeft)
                            } else {
                                stringResource(R.string.legal_disclaimer_accept)
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DisclaimerClause(
    title: String,
    body: String,
    highlighted: Boolean = false,
) {
    val bgColor = if (highlighted) Color(0xFFE53935).copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f)
    val borderMod = if (highlighted) {
        Modifier.border(1.dp, Color(0xFFFF5252).copy(alpha = 0.72f), RoundedCornerShape(12.dp))
    } else {
        Modifier
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .then(borderMod)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = title,
            color = if (highlighted) Color(0xFFFF6B6B) else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            color = if (highlighted) Color(0xFFFFCDD2) else Color.White.copy(alpha = 0.78f),
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}
