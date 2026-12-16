package app.vitune.android.ui.screens.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import app.vitune.android.Database
import app.vitune.android.LocalCredentialManager
import app.vitune.android.R
import app.vitune.android.models.PipedSession
import app.vitune.android.transaction
import app.vitune.android.ui.components.themed.CircularProgressIndicator
import app.vitune.android.ui.components.themed.ConfirmationDialog
import app.vitune.android.ui.components.themed.ConfirmationDialogBody
import app.vitune.android.ui.components.themed.DefaultDialog
import app.vitune.android.ui.components.themed.DialogTextButton
import app.vitune.android.ui.components.themed.IconButton
import app.vitune.android.ui.components.themed.SecureTextField
import app.vitune.android.ui.components.themed.TextField
import app.vitune.android.ui.screens.Route
import app.vitune.android.utils.center
import app.vitune.android.utils.get
import app.vitune.android.utils.semiBold
import app.vitune.android.utils.upsert
import app.vitune.compose.persist.persistList
import app.vitune.core.ui.LocalAppearance
import app.vitune.providers.piped.Piped
import app.vitune.providers.piped.models.Instance
import app.vitune.providers.utils.ensureActive
import io.ktor.http.Url
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

@Route
@Composable
fun SyncSettings(
    credentialManager: CredentialManager = LocalCredentialManager.current
) {
    val coroutineScope = rememberCoroutineScope()

    val (colorPalette, typography) = LocalAppearance.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    val pipedSessions by Database.pipedSessions().collectAsState(initial = listOf())

    var googleEmail by rememberSaveable { mutableStateOf<String?>(null) }
    var googleIdToken by remember { mutableStateOf<String?>(null) }
    var googleLoading by remember { mutableStateOf(false) }
    var googleError by remember { mutableStateOf<String?>(null) }
    var youtubeLoading by remember { mutableStateOf(false) }
    var youtubeStatus by remember { mutableStateOf<String?>(null) }
    var youtubePlaylists by remember { mutableStateOf<List<String>>(emptyList()) }

    suspend fun fetchYouTubePlaylists(accessToken: String) {
        youtubeLoading = true
        youtubeStatus = "Loading your YouTube playlists..."
        runCatching {
            withContext(Dispatchers.IO) {
                val connection = URL("https://youtube.googleapis.com/youtube/v3/playlists?part=snippet,contentDetails&mine=true&maxResults=50")
                    .openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.setRequestProperty("Authorization", "Bearer $accessToken")
                    connection.setRequestProperty("Accept", "application/json")
                    val responseCode = connection.responseCode
                    val responseStream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
                    val responseBody = responseStream.bufferedReader().use { it.readText() }
                    check(responseCode in 200..299) { "YouTube API error $responseCode: $responseBody" }
                    val items = JSONObject(responseBody).optJSONArray("items")
                    buildList {
                        if (items != null) {
                            for (index in 0 until items.length()) {
                                val item = items.getJSONObject(index)
                                val snippet = item.optJSONObject("snippet")
                                val details = item.optJSONObject("contentDetails")
                                val title = snippet?.optString("title")?.takeIf { it.isNotBlank() } ?: "Untitled playlist"
                                val count = details?.optInt("itemCount", 0) ?: 0
                                add("$title — $count videos")
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
        }.onSuccess { playlists ->
            youtubePlaylists = playlists
            youtubeStatus = if (playlists.isEmpty()) "No YouTube playlists found." else "Loaded ${playlists.size} playlists."
        }.onFailure { error ->
            youtubeStatus = error.localizedMessage ?: "Could not load YouTube playlists."
        }
        youtubeLoading = false
    }

    val youtubeAuthorizationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            runCatching {
                Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data)
            }.onSuccess { authorization ->
                val accessToken = authorization.accessToken
                if (accessToken.isNullOrBlank()) {
                    youtubeStatus = "Google did not return a YouTube access token."
                    youtubeLoading = false
                } else {
                    coroutineScope.launch { fetchYouTubePlaylists(accessToken) }
                }
            }.onFailure { error ->
                youtubeStatus = error.localizedMessage ?: "YouTube permission failed."
            }
        } else {
            youtubeStatus = "YouTube permission was cancelled."
        }
        youtubeLoading = false
    }

    var linkingPiped by remember { mutableStateOf(false) }
    if (linkingPiped) DefaultDialog(
        onDismiss = { linkingPiped = false },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        var isLoading by rememberSaveable { mutableStateOf(false) }
        var hasError by rememberSaveable { mutableStateOf(false) }
        var successful by remember { mutableStateOf(false) }

        when {
            successful -> BasicText(
                text = stringResource(R.string.piped_session_created_successfully),
                style = typography.xs.semiBold.center,
                modifier = Modifier.padding(all = 24.dp)
            )

            hasError -> ConfirmationDialogBody(
                text = stringResource(R.string.error_piped_link),
                onDismiss = { },
                onCancel = { linkingPiped = false },
                onConfirm = { hasError = false }
            )

            isLoading -> CircularProgressIndicator(modifier = Modifier.padding(all = 8.dp))

            else -> Box(modifier = Modifier.fillMaxWidth()) {
                var backgroundLoading by rememberSaveable { mutableStateOf(false) }
                if (backgroundLoading) CircularProgressIndicator(modifier = Modifier.align(Alignment.TopEnd))

                Column(modifier = Modifier.fillMaxWidth()) {
                    var instances by persistList<Instance>(tag = "settings/sync/piped/instances")
                    var loadingInstances by rememberSaveable { mutableStateOf(true) }
                    var selectedInstance: Int? by rememberSaveable { mutableStateOf(null) }
                    var username by rememberSaveable { mutableStateOf("") }
                    var password by rememberSaveable { mutableStateOf("") }
                    var canSelect by rememberSaveable { mutableStateOf(false) }
                    var instancesUnavailable by rememberSaveable { mutableStateOf(false) }
                    var customInstance: String? by rememberSaveable { mutableStateOf(null) }

                    LaunchedEffect(Unit) {
                        Piped.getInstances()?.getOrNull()?.let {
                            selectedInstance = null
                            instances = it.toImmutableList()
                            canSelect = true
                        } ?: run { instancesUnavailable = true }
                        loadingInstances = false

                        backgroundLoading = true
                        runCatching {
                            credentialManager.get(context)?.let {
                                username = it.id
                                password = it.password
                            }
                        }.ensureActive()
                        backgroundLoading = false
                    }

                    BasicText(
                        text = stringResource(R.string.piped),
                        style = typography.m.semiBold
                    )

                    if (customInstance == null) ValueSelectorSettingsEntry(
                        title = stringResource(R.string.instance),
                        selectedValue = selectedInstance,
                        values = instances.indices.toImmutableList(),
                        onValueSelect = { selectedInstance = it },
                        valueText = { idx ->
                            idx?.let { instances.getOrNull(it)?.name }
                                ?: if (instancesUnavailable) stringResource(R.string.error_piped_instances_unavailable)
                                else stringResource(R.string.click_to_select)
                        },
                        isEnabled = !instancesUnavailable && canSelect,
                        usePadding = false,
                        trailingContent = if (loadingInstances) {
                            { CircularProgressIndicator() }
                        } else null
                    )
                    SwitchSettingsEntry(
                        title = stringResource(R.string.custom_instance),
                        text = null,
                        isChecked = customInstance != null,
                        onCheckedChange = {
                            customInstance = if (customInstance == null) "" else null
                        },
                        usePadding = false
                    )
                    customInstance?.let { instance ->
                        Spacer(modifier = Modifier.height(8.dp))
                        TextField(
                            initialText = instance,
                            onValueChange = { customInstance = it },
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            hintText = stringResource(R.string.base_api_url)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    TextField(
                        initialText = username,
                        onValueChange = { username = it },
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        hintText = stringResource(R.string.username)
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    SecureTextField(
                        initialText = password,
                        onValueChange = { password = it },
                        hintText = stringResource(R.string.password),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    DialogTextButton(
                        text = stringResource(R.string.login),
                        primary = true,
                        enabled = (customInstance?.isNotBlank() == true || selectedInstance != null) &&
                            username.isNotBlank() && password.isNotBlank(),
                        onClick = {
                            @Suppress("Wrapping") // thank you ktlint
                            (customInstance?.let {
                                runCatching {
                                    Url(it)
                                }.getOrNull() ?: runCatching {
                                    Url("https://$it")
                                }.getOrNull()
                            } ?: selectedInstance?.let { instances[it].apiBaseUrl })?.let { url ->
                                coroutineScope.launch {
                                    isLoading = true
                                    val session = Piped.login(
                                        apiBaseUrl = url,
                                        username = username,
                                        password = password
                                    )?.getOrNull()
                                    isLoading = false
                                    if (session == null) {
                                        hasError = true
                                        return@launch
                                    }

                                    transaction {
                                        Database.insert(
                                            PipedSession(
                                                apiBaseUrl = session.apiBaseUrl,
                                                username = username,
                                                token = session.token
                                            )
                                        )
                                    }

                                    successful = true

                                    runCatching {
                                        credentialManager.upsert(
                                            context = context,
                                            username = username,
                                            password = password
                                        )
                                    }.ensureActive()

                                    linkingPiped = false
                                }
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }
        }
    }

    var deletingPipedSession: Int? by rememberSaveable { mutableStateOf(null) }
    if (deletingPipedSession != null) ConfirmationDialog(
        text = stringResource(R.string.confirm_delete_piped_session),
        onDismiss = {
            deletingPipedSession = null
        },
        onConfirm = {
            deletingPipedSession?.let {
                transaction { Database.delete(pipedSessions[it]) }
            }
        }
    )

    SettingsCategoryScreen(title = stringResource(R.string.sync)) {
        SettingsDescription(text = stringResource(R.string.sync_description))

        SettingsGroup(title = "Google account") {
            SettingsEntry(
                title = if (googleEmail == null) "Connect Google account" else "Google account connected",
                text = googleError ?: googleEmail ?: "Sign in to connect your Google account",
                isEnabled = !googleLoading,
                onClick = {
                    if (googleEmail == null) {
                        coroutineScope.launch {
                            googleLoading = true
                            googleError = null
                            runCatching {
                                val webClientId = "906554201639-gj8pc90dao4sl94n1sup2tcdga2dujgn.apps.googleusercontent.com"
                                suspend fun signInWithGoogleButton() =
                                    credentialManager.getCredential(
                                        context = context,
                                        request = GetCredentialRequest.Builder()
                                            .addCredentialOption(
                                                GetSignInWithGoogleOption.Builder(
                                                    serverClientId = webClientId
                                                ).build()
                                            )
                                            .build()
                                    )

                                val option = GetGoogleIdOption.Builder()
                                    .setFilterByAuthorizedAccounts(false)
                                    .setServerClientId(webClientId)
                                    .setAutoSelectEnabled(false)
                                    .build()
                                val request = GetCredentialRequest.Builder()
                                    .addCredentialOption(option)
                                    .build()
                                val result = try {
                                    credentialManager.getCredential(context = context, request = request)
                                } catch (noCredential: NoCredentialException) {
                                    signInWithGoogleButton()
                                } catch (reauthFailed: GetCredentialCancellationException) {
                                    if (reauthFailed.message?.contains("Account reauth failed", ignoreCase = true) != true) {
                                        throw reauthFailed
                                    }
                                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                                    signInWithGoogleButton()
                                }
                                val credential = result.credential
                                check(
                                    credential is CustomCredential &&
                                        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                                ) { "Google did not return a supported sign-in credential." }
                                val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                                googleEmail = googleCredential.id
                                googleIdToken = googleCredential.idToken
                            }.onFailure {
                                googleError = it.localizedMessage ?: "Google sign-in failed. Please try again."
                            }
                            googleLoading = false
                        }
                    } else {
                        coroutineScope.launch {
                            runCatching {
                                credentialManager.clearCredentialState(ClearCredentialStateRequest())
                            }
                            googleEmail = null
                            googleIdToken = null
                            googleError = null
                        }
                    }
                },
                trailingContent = if (googleLoading) {
                    { CircularProgressIndicator() }
                } else null
            )
            SettingsDescription(
                text = if (googleEmail == null)
                    "Google sign-in verifies your account. Connect first, then grant separate YouTube playlist permission."
                else
                    "Signed in for this app session. YouTube access is requested only when you choose to load playlists."
            )
            SettingsEntry(
                title = "Authorize YouTube playlists",
                text = youtubeStatus ?: "Request read-only access to your YouTube playlists.",
                isEnabled = googleEmail != null && !youtubeLoading,
                onClick = {
                    youtubeLoading = true
                    youtubeStatus = "Requesting YouTube permission..."
                    val request = AuthorizationRequest.builder()
                        .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/youtube.readonly")))
                        .build()
                    Identity.getAuthorizationClient(context)
                        .authorize(request)
                        .addOnSuccessListener { authorization ->
                            if (authorization.hasResolution()) {
                                val pendingIntent = authorization.pendingIntent
                                if (pendingIntent != null) {
                                    youtubeAuthorizationLauncher.launch(
                                        IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                    )
                                } else {
                                    youtubeLoading = false
                                    youtubeStatus = "Google did not provide a permission screen."
                                }
                            } else {
                                val accessToken = authorization.accessToken
                                if (accessToken.isNullOrBlank()) {
                                    youtubeStatus = "Google did not return a YouTube access token."
                                    youtubeLoading = false
                                } else {
                                    coroutineScope.launch { fetchYouTubePlaylists(accessToken) }
                                }
                            }
                        }
                        .addOnFailureListener { error ->
                            youtubeLoading = false
                            youtubeStatus = error.localizedMessage ?: "YouTube authorization failed."
                        }
                },
                trailingContent = if (youtubeLoading) {
                    { CircularProgressIndicator() }
                } else null
            )
            youtubePlaylists.forEach { playlist ->
                SettingsDescription(text = playlist)
            }
        }

        SettingsGroup(title = stringResource(R.string.piped)) {
            SettingsEntry(
                title = stringResource(R.string.add_account),
                text = stringResource(R.string.add_account_description),
                onClick = { linkingPiped = true }
            )
            SettingsEntry(
                title = stringResource(R.string.learn_more),
                text = stringResource(R.string.learn_more_description),
                onClick = { uriHandler.openUri("https://github.com/TeamPiped/Piped/blob/master/README.md") }
            )
        }
        SettingsGroup(title = stringResource(R.string.piped_sessions)) {
            if (pipedSessions.isEmpty()) {
                SettingsGroupSpacer()

                BasicText(
                    text = stringResource(R.string.no_items_found),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    style = typography.s.semiBold.center
                )
            } else pipedSessions.fastForEachIndexed { i, session ->
                SettingsEntry(
                    title = session.username,
                    text = session.apiBaseUrl.toString(),
                    onClick = { },
                    trailingContent = {
                        IconButton(
                            onClick = { deletingPipedSession = i },
                            icon = R.drawable.delete,
                            color = colorPalette.text
                        )
                    }
                )
            }
        }
    }
}
