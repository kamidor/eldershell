package dev.eldershell.app.ui

import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.eldershell.app.R
import dev.eldershell.app.admin.AdminSnapshot
import dev.eldershell.app.admin.TelegramSetupCause
import dev.eldershell.app.admin.TelegramStatusKind
import dev.eldershell.app.admin.TelegramTestOutcome
import dev.eldershell.app.admin.TelegramWaitCause
import dev.eldershell.app.admin.showsTelegramStatus
import dev.eldershell.app.admin.telegramSetupCause
import dev.eldershell.app.admin.telegramStatus
import dev.eldershell.app.admin.telegramWaitCause
import dev.eldershell.app.diag.EventRing
import dev.eldershell.app.report.telegram.CredentialsStatus
import dev.eldershell.app.report.telegram.TelegramCredentials
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.ui.theme.BadRed
import java.time.ZoneId

/**
 * The "Reports" section: the switch of the automatic Telegram reports, the bot's credentials (masked; tapping opens
 * [TelegramCredentialsDialog]), the target's status and "Send test message" with its last outcome ([testOutcome]).
 * [changeFailed]: the last save ([TelegramChange.SAVE]) or removal ([TelegramChange.REMOVE]) of the credentials did
 * not work; null: it worked or there was none. Only the admin area shows it. While there is no update source the
 * update section leaves out "Only over Wi-Fi" ([OnlyWifiRow], [onOnlyWifi]); it is shown here then.
 */
@Composable
fun ReportSection(
    snap: AdminSnapshot,
    testOutcome: TelegramTestOutcome?,
    changeFailed: TelegramChange?,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEditCredentials: () -> Unit,
    onTest: () -> Unit,
    onOnlyWifi: (Boolean) -> Unit,
) {
    val on = snap.settings.telegramReportsEnabled
    val credentials = snap.telegram.credentials
    SectionHeader(stringResource(R.string.admin_section_reports))
    SwitchRow(
        headline = stringResource(R.string.admin_config_telegram_reports),
        checked = on,
        supporting = stringResource(R.string.admin_telegram_hint) + "\n" +
            switchWithDefault(on, DeviceSettings.DEFAULTS.telegramReportsEnabled),
        enabled = enabled,
        onToggle = { onToggle(!on) },
        modifier = Modifier.testTag("telegram:switch"),
    )
    if (snap.updateSource == null) OnlyWifiRow(snap.settings, enabled, onOnlyWifi)
    ValueRow(
        headline = stringResource(R.string.admin_telegram_bot),
        value = credentialsText(credentials),
        enabled = enabled,
        onClick = onEditCredentials,
        modifier = Modifier.testTag("telegram:bot"),
    )
    if (changeFailed != null) {
        Text(
            text = stringResource(
                when (changeFailed) {
                    TelegramChange.SAVE -> R.string.admin_telegram_change_failed
                    TelegramChange.REMOVE -> R.string.admin_telegram_remove_failed
                },
            ),
            color = BadRed,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("telegram:changeFailed"),
        )
    }
    if (showsTelegramStatus(snap)) {
        val status = telegramStatus(snap)
        StatusRow(
            headline = stringResource(R.string.admin_telegram_status),
            indicator = status.indicator,
            detail = statusText(status.kind, status.reason, status.at),
            modifier = Modifier.testTag("telegram:status"),
        )
    }
    NavigationRow(
        headline = stringResource(R.string.admin_telegram_test),
        icon = Icons.AutoMirrored.Filled.Send,
        enabled = enabled && credentials is CredentialsStatus.Configured,
        onClick = onTest,
        supporting = stringResource(R.string.admin_telegram_test_hint),
        modifier = Modifier.testTag("telegram:test"),
    )
    if (testOutcome != null) {
        Text(
            text = testOutcomeText(testOutcome),
            color = if (testOutcome == TelegramTestOutcome.Sent) MaterialTheme.colorScheme.onSurface else BadRed,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("telegram:testOutcome"),
        )
    }
}

/** A change of the credentials in the admin area. */
enum class TelegramChange { SAVE, REMOVE }

@Composable
private fun credentialsText(credentials: CredentialsStatus): String = when (credentials) {
    is CredentialsStatus.Configured ->
        stringResource(R.string.admin_telegram_bot_configured, credentials.maskedToken, credentials.maskedChatId)
    CredentialsStatus.NotConfigured -> stringResource(R.string.admin_telegram_bot_not_set_up)
    CredentialsStatus.Locked -> stringResource(R.string.admin_telegram_bot_locked)
    CredentialsStatus.Unreadable -> stringResource(R.string.admin_telegram_bot_unreadable)
    CredentialsStatus.Malformed -> stringResource(R.string.admin_telegram_bot_malformed)
}

@Composable
private fun statusText(kind: TelegramStatusKind, reason: String, at: Long): String = when (kind) {
    TelegramStatusKind.OFF -> stringResource(R.string.admin_telegram_status_off)
    TelegramStatusKind.NOT_SET_UP -> stringResource(R.string.admin_telegram_status_not_set_up)
    TelegramStatusKind.SETUP_NEEDED -> stringResource(R.string.admin_telegram_status_setup_needed, causeText(reason))
    TelegramStatusKind.REJECTIONS -> stringResource(R.string.admin_telegram_status_rejected, reason)
    TelegramStatusKind.FAILED -> stringResource(R.string.admin_telegram_status_failed, timeText(at), reason)
    TelegramStatusKind.WAITING -> stringResource(R.string.admin_telegram_status_waiting, waitText(reason))
    TelegramStatusKind.CREDENTIALS_UNREADABLE -> stringResource(R.string.admin_telegram_status_credentials_unreadable)
    TelegramStatusKind.STATE_UNREADABLE -> stringResource(R.string.admin_telegram_status_unreadable)
    TelegramStatusKind.READY -> stringResource(R.string.admin_telegram_status_ready)
    TelegramStatusKind.SENT -> stringResource(R.string.admin_telegram_status_sent, timeText(at))
}

/** "Bot token invalid or revoked (http_401)"; an id without a plain cause stands alone. */
@Composable
private fun causeText(id: String): String {
    val plain = when (telegramSetupCause(id)) {
        TelegramSetupCause.TOKEN_INVALID -> R.string.admin_telegram_cause_token_invalid
        TelegramSetupCause.BOT_BLOCKED -> R.string.admin_telegram_cause_bot_blocked
        TelegramSetupCause.TOKEN_NOT_FOUND -> R.string.admin_telegram_cause_token_not_found
        TelegramSetupCause.CHAT_NOT_FOUND -> R.string.admin_telegram_cause_chat_not_found
        TelegramSetupCause.CHAT_MIGRATED -> R.string.admin_telegram_cause_chat_migrated
        TelegramSetupCause.NOT_CONFIGURED -> R.string.admin_telegram_cause_not_configured
        TelegramSetupCause.CREDENTIALS_MALFORMED -> R.string.admin_telegram_cause_malformed
        TelegramSetupCause.OTHER -> return id
    }
    return stringResource(R.string.admin_telegram_cause, stringResource(plain), id)
}

/** "an unmetered connection needed", "no network", "locked"; an id without a plain cause stands alone. */
@Composable
private fun waitText(id: String): String = when (telegramWaitCause(id)) {
    TelegramWaitCause.NEEDS_UNMETERED -> stringResource(R.string.admin_telegram_wait_no_wifi)
    TelegramWaitCause.NO_NETWORK -> stringResource(R.string.admin_telegram_wait_no_network)
    TelegramWaitCause.LOCKED -> stringResource(R.string.admin_telegram_wait_locked)
    TelegramWaitCause.OTHER -> id
}

@Composable
private fun testOutcomeText(outcome: TelegramTestOutcome): String = when (outcome) {
    TelegramTestOutcome.Sent -> stringResource(R.string.admin_telegram_test_sent)
    is TelegramTestOutcome.NotNow -> stringResource(R.string.admin_telegram_test_not_now, waitText(outcome.reason))
    is TelegramTestOutcome.SetupNeeded ->
        stringResource(R.string.admin_telegram_test_failed_setup, causeText(outcome.reason))
    is TelegramTestOutcome.Failed -> outcome.waitSeconds?.let {
        stringResource(R.string.admin_telegram_test_failed_wait, outcome.reason, it)
    } ?: stringResource(R.string.admin_telegram_test_failed, outcome.reason)
}

/** A wall time as the rest of the admin area shows it; "?" if there is none. */
@Composable
private fun timeText(millis: Long): String = if (millis <= 0) {
    "?"
} else {
    EventRing.formatWallLocalized(millis, ZoneId.systemDefault(), textLocale(), systemIs24Hour())
}

/**
 * The first clipboard item's plain text ([android.content.ClipData.Item.getText]), or null. Never `coerceToText`: that
 * may open another app's content provider on the main thread. Text longer than [maxLength] (beyond any valid value)
 * is null without being copied. The clipboard is left as it is. Never throws.
 */
private fun clipboardText(context: Context, maxLength: Int): String? = try {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
    val text = if (clip == null || clip.itemCount == 0) null else clip.getItemAt(0).text
    text?.takeIf { it.length <= maxLength }?.toString()
} catch (t: Throwable) {
    null
}

/**
 * The text a credential field takes: [input] if, without surrounding whitespace (as the validators trim it), it is
 * at most [maxLength] characters long (the longest valid value, [TelegramCredentials.TOKEN_MAX_LENGTH],
 * [TelegramCredentials.CHAT_ID_MAX_LENGTH]) and in all at most [CREDENTIAL_INPUT_SLACK] more; else null and the field
 * keeps what it had. The same bound for typing, the keyboard's paste and "Paste"; the value is stored trimmed.
 */
internal fun boundedCredentialInput(input: String, maxLength: Int): String? =
    input.takeIf { it.length <= maxLength + CREDENTIAL_INPUT_SLACK && it.trim().length <= maxLength }

/** Surrounding whitespace a credential field takes beyond the longest valid value (the raw input's safety limit). */
internal const val CREDENTIAL_INPUT_SLACK = 256

/**
 * Keeps the credentials dialog out of Android's autofill: its window's views, the Compose view of the dialog
 * included, are not important for autofill (`IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` on the parent of the
 * dialog's Compose view: that view itself always answers "important"), so an autofill request's structure leaves the
 * fields out. Compose's own notifications of focus and value changes to the platform autofill manager are not
 * filtered by this; the fields themselves stop the value changes ([CredentialAutofillOff]). Never throws; if it fails,
 * the dialog works as before.
 */
@Composable
private fun ExcludeFromAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        try {
            (view.parent as? View)?.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        } catch (t: Throwable) {
            Log.w(TAG, "credentials dialog: autofill exclusion not set (${t.javaClass.simpleName})")
        }
        onDispose { }
    }
}

/**
 * Asks the keyboard not to learn from what is typed in [content]'s text fields (`IME_FLAG_NO_PERSONALIZED_LEARNING`,
 * Android's incognito request; a keyboard may ignore it). Compose's keyboard options offer no such flag, so the
 * request to start the keyboard is wrapped. Never throws out of the wrapper: a failure leaves the flag unset.
 */
@OptIn(ExperimentalComposeUiApi::class) // InterceptPlatformTextInput: the only way to add an IME flag in Compose.
@Composable
private fun NoPersonalizedLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            val modified = PlatformTextInputMethodRequest { outAttributes ->
                request.createInputConnection(outAttributes).also {
                    try {
                        outAttributes.imeOptions =
                            outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    } catch (t: Throwable) {
                        Log.w(TAG, "credentials dialog: IME flag not set (${t.javaClass.simpleName})")
                    }
                }
            }
            nextHandler.startInputMethod(modified)
        },
        content = content,
    )
}

private const val TAG = "ElderShellAdmin"

/**
 * Enters the bot token and the chat id. Both fields start empty: the stored token is never shown. What is typed is
 * kept only in this dialog's state (plain [remember], never in a saved-instance bundle) and dropped when it closes.
 * The format is checked as it is typed ([TelegramCredentials.validateToken], [TelegramCredentials.validateChatId]);
 * Save is only possible with both valid. [removable]: credentials are stored (or broken ones), Remove is offered.
 */
@Composable
fun TelegramCredentialsDialog(
    removable: Boolean,
    onSave: (token: String, chatId: String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var token by remember { mutableStateOf("") }
    var chatId by remember { mutableStateOf("") }
    val tokenValid = TelegramCredentials.validateToken(token) != null
    val chatValid = TelegramCredentials.validateChatId(chatId) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_telegram_bot)) },
        text = {
            ExcludeFromAutofill()
            NoPersonalizedLearning {
                CredentialFields(
                    removable = removable,
                    token = token,
                    onToken = { token = it },
                    tokenValid = tokenValid,
                    chatId = chatId,
                    onChatId = { chatId = it },
                    chatValid = chatValid,
                    onRemove = onRemove,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(token, chatId) },
                enabled = tokenValid && chatValid,
                modifier = Modifier.testTag("telegram:save"),
            ) {
                Text(stringResource(R.string.admin_setting_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("telegram:cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
        // No screenshots of the dialog and no picture of it in the recent apps, whatever the activity allows.
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag("telegram:dialog"),
    )
}

/** The texts, both fields and Remove of [TelegramCredentialsDialog]. */
@Composable
private fun CredentialFields(
    removable: Boolean,
    token: String,
    onToken: (String) -> Unit,
    tokenValid: Boolean,
    chatId: String,
    onChatId: (String) -> Unit,
    chatValid: Boolean,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.verticalScroll(rememberScrollState()),
    ) {
        Text(
            stringResource(R.string.admin_telegram_privacy),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("telegram:privacy"),
        )
        if (removable) {
            Text(
                stringResource(R.string.admin_telegram_replace_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CredentialField(
            value = token,
            onValueChange = {
                boundedCredentialInput(it, TelegramCredentials.TOKEN_MAX_LENGTH)?.let(onToken)
            },
            label = stringResource(R.string.admin_telegram_token),
            error = if (token.isNotBlank() && !tokenValid) {
                stringResource(R.string.admin_telegram_token_invalid)
            } else {
                null
            },
            hidden = true,
            onPaste = {
                clipboardText(context, TelegramCredentials.TOKEN_MAX_LENGTH + CREDENTIAL_INPUT_SLACK)?.trim()
                    ?.let { boundedCredentialInput(it, TelegramCredentials.TOKEN_MAX_LENGTH) }?.let(onToken)
            },
            tag = "telegram:token",
        )
        CredentialField(
            value = chatId,
            onValueChange = {
                boundedCredentialInput(it, TelegramCredentials.CHAT_ID_MAX_LENGTH)?.let(onChatId)
            },
            label = stringResource(R.string.admin_telegram_chat),
            error = if (chatId.isNotBlank() && !chatValid) {
                stringResource(R.string.admin_telegram_chat_invalid)
            } else {
                null
            },
            hidden = false,
            onPaste = {
                clipboardText(context, TelegramCredentials.CHAT_ID_MAX_LENGTH + CREDENTIAL_INPUT_SLACK)?.trim()
                    ?.let { boundedCredentialInput(it, TelegramCredentials.CHAT_ID_MAX_LENGTH) }?.let(onChatId)
            },
            tag = "telegram:chat",
        )
        if (removable) {
            TextButton(onClick = onRemove, modifier = Modifier.testTag("telegram:remove")) {
                Text(stringResource(R.string.admin_telegram_remove), color = BadRed)
            }
        }
    }
}

/**
 * Keeps a credential field's value out of Compose's autofill traffic, as far as this Compose version (ui 1.13.1)
 * allows. Set outside the text field's own semantics, so these win on the field's node (the outer modifier is
 * applied last); the text field's other semantics (its text, the password mark of the token, the text actions)
 * stay as they are.
 * - `contentDataType = None` (the text field sets `Text`): Compose sends neither value changes of the field (its raw
 *   text) nor focus on it to the platform autofill manager.
 * - `isSensitiveData`: the node is marked sensitive in an autofill structure (as the token already is by its password
 *   mark): Android strips its text and value from a fill request to an autofill service (as documented for
 *   `ViewStructure.setDataIsSensitive`). Side effect: its accessibility node and events are given only to services
 *   that are accessibility tools (TalkBack is one).
 * Not covered: Compose still puts the node into an autofill structure Android asks the dialog's view for, with the
 * displayed text as its value (dots for the token, the digits of the chat id); that is left to [ExcludeFromAutofill] (the dialog's views are not important for autofill)
 * and to Android's stripping of sensitive data, which does not apply to a save request. Nothing here can keep the node
 * out of that structure without dropping the text field's semantics. Not tested with a real autofill service.
 */
private val CredentialAutofillOff: SemanticsPropertyReceiver.() -> Unit = {
    contentDataType = ContentDataType.None
    isSensitiveData = true
}

/**
 * One field of [TelegramCredentialsDialog] with its "Paste" button; [hidden]: shown as dots (the token). Not a
 * SecureTextField, which replaces the deprecated transformation: the length check and the autofill block rely on this one.
 */
@Suppress("DEPRECATION")
@Composable
private fun CredentialField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    error: String?,
    hidden: Boolean,
    onPaste: () -> Unit,
    tag: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { { Text(it) } },
            visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = if (hidden) KeyboardType.Password else KeyboardType.Ascii,
            ),
            modifier = Modifier.weight(1f).testTag(tag).semantics(properties = CredentialAutofillOff),
        )
        TextButton(onClick = onPaste, modifier = Modifier.testTag("$tag:paste")) {
            Text(stringResource(R.string.admin_telegram_paste))
        }
    }
}

/**
 * "Send test message" while "Only over Wi-Fi" holds traffic back on a metered network: confirming allows this one
 * message over it. As [CheckOverMobileDataDialog].
 */
@Composable
fun TestMessageOverMobileDataDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.admin_telegram_test_mobile_data_title)) },
        text = {
            Text(
                stringResource(R.string.admin_telegram_test_mobile_data_text),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirmTestMobileData")) {
                Text(stringResource(R.string.admin_telegram_test_mobile_data_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("cancelTestMobileData")) {
                Text(stringResource(R.string.cancel))
            }
        },
        modifier = Modifier.testTag("testMobileDataDialog"),
    )
}
