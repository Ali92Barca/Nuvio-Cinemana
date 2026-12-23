package com.nuvio.app.features.bingers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.android.IosUrlCodec
import com.nuvio.android.cinemana.CinemanaClient
import com.nuvio.android.cinemana.CinemanaTmdbMatcher
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.userId
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.NSLock
import org.json.JSONArray
import org.json.JSONObject
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

// iOS counterpart of BingersPlatform.android + BingersSettings.android.
// Same queue/flush/matching logic; storage is the Keychain (the whole
// per-profile JSON, session cookie included, as one generic-password item
// keyed by the same owner:profile hash Android uses) instead of
// AES-GCM-encrypted SharedPreferences. The HTTP client is dedicated and
// does not follow redirects, so the magic-link Set-Cookie reaches us and
// session cookies are only ever sent back to api.bingers.app explicitly.

internal data class BingersUiState(
    val linked: Boolean = false,
    val enabled: Boolean = false,
    val pending: Int = 0,
    val unmatched: Int = 0,
    val busy: Boolean = false,
    val message: String = "غير مرتبط",
)

actual object BingersPlatform {
    private val mutex = Mutex()
    private val removed = mutableSetOf<String>()
    private val removedLock = NSLock()

    private fun isRemoved(key: String): Boolean {
        removedLock.lock()
        try {
            return key in removed
        } finally {
            removedLock.unlock()
        }
    }

    private fun markRemoved(key: String, removedProfile: Boolean) {
        removedLock.lock()
        try {
            if (removedProfile) removed.add(key) else removed.remove(key)
        } finally {
            removedLock.unlock()
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val state = MutableStateFlow(BingersUiState())

    // Dedicated client: no redirect following (the login response carries
    // the session cookie), no shared cookie jar usage by us — cookies are
    // attached explicitly per request by BingersClient. Never log requests:
    // magic tokens and cookies must not leak.
    private val http = HttpClient(Darwin) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 15_000
            requestTimeoutMillis = 20_000
        }
    }

    private val client = BingersClient { method, url, headers, body ->
        val response = if (method == "POST") {
            http.post(url) {
                headers.forEach { (name, value) -> header(name, value) }
                contentType(ContentType.Application.Json)
                setBody(body.orEmpty())
            }
        } else {
            http.get(url) {
                headers.forEach { (name, value) -> header(name, value) }
            }
        }
        BingersResponse(
            status = response.status.value,
            body = response.body<String>(),
            cookies = response.headers.getAll("Set-Cookie").orEmpty(),
        )
    }

    internal fun profileKey(profile: Int = ProfileRepository.activeProfileId): String? {
        val owner = AuthRepository.state.value.userId?.takeIf { it.isNotBlank() } ?: return null
        return sha256Hex("$owner:$profile")
    }

    private fun load(key: String): JSONObject {
        val raw = keychainLoad(key) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw BingersFailure(401, "تعذر قراءة جلسة Bingers المحفوظة؛ أعد ربط الحساب")
        }
    }

    private fun save(key: String, data: JSONObject) {
        if (isRemoved(key)) throw BingersFailure(401, "تم حذف هذا الملف الشخصي")
        check(keychainSave(key, data.toString())) { "تعذر حفظ مزامنة Bingers" }
    }

    private fun publish(key: String, data: JSONObject, message: String, busy: Boolean = false) {
        data.put("lastMessage", message)
        if (!busy && data.optString("cookie").isNotBlank()) runCatching { save(key, data) }
        if (profileKey() == key) {
            state.value = BingersUiState(
                linked = data.optString("cookie").isNotBlank(),
                enabled = data.optBoolean("enabled"),
                pending = data.optJSONArray("queue")?.length() ?: 0,
                unmatched = data.optJSONArray("failed")?.length() ?: 0,
                busy = busy,
                message = message,
            )
        }
    }

    internal fun refresh() {
        val key = profileKey() ?: return
        scope.launch {
            mutex.withLock {
                try {
                    val data = load(key)
                    publish(
                        key, data,
                        if (data.optString("cookie").isBlank()) {
                            "غير مرتبط"
                        } else {
                            data.optString("lastMessage")
                                .ifBlank { "مرتبط • المزامنة عند اكتمال 80٪ من المشاهدة" }
                        },
                    )
                } catch (error: BingersFailure) {
                    state.value = BingersUiState(message = error.reason)
                }
            }
        }
    }

    internal fun link(magicLink: String) {
        val key = profileKey() ?: return
        scope.launch {
            mutex.withLock {
                state.value = state.value.copy(busy = true, message = "جاري ربط الحساب…")
                try {
                    val session = client.login(magicLink)
                    val old = runCatching { load(key) }.getOrElse { JSONObject() }
                    val data = if (old.optString("account") == session.userId) old else JSONObject()
                    data.put("account", session.userId)
                        .put("cookie", session.cookie)
                        .put("enabled", false)
                    markRemoved(key, false)
                    save(key, data)
                    publish(
                        key, data,
                        "تم الربط؛ فعّل مزامنة المشاهدات. صلاحية الحساب المجاني تُعرف عند أول مزامنة فعلية",
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    publish(
                        key,
                        runCatching { load(key) }.getOrElse { JSONObject() },
                        (error as? BingersFailure)?.reason ?: "تعذر الربط؛ اطلب رابط دخول جديداً",
                    )
                }
            }
        }
    }

    internal fun setEnabled(enabled: Boolean) {
        val key = profileKey() ?: return
        scope.launch {
            mutex.withLock {
                try {
                    val data = load(key)
                    data.put("enabled", enabled && data.optString("cookie").isNotBlank())
                    save(key, data)
                    publish(key, data, if (enabled) "مزامنة المشاهدات مفعلة عند 80٪" else "المزامنة متوقفة")
                } catch (error: Exception) {
                    showError(key, error)
                }
            }
        }
    }

    internal fun disconnect() {
        val key = profileKey() ?: return
        scope.launch {
            mutex.withLock {
                keychainDelete(key)
                if (profileKey() == key) {
                    state.value = BingersUiState(
                        message = "تم فصل الحساب وحذف الجلسة والمزامنات المحلية المعلقة",
                    )
                }
            }
        }
    }

    actual fun removeProfile(profileId: Int) {
        val key = profileKey(profileId) ?: return
        markRemoved(key, true)
        keychainDelete(key)
    }

    actual fun onScrobble(
        profileId: Int,
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
    ) {
        if (!BingersClient.completed(action.wireValue, event.progressPercent)) return
        val key = profileKey(profileId) ?: return
        scope.launch {
            mutex.withLock {
                try {
                    val data = load(key)
                    if (!data.optBoolean("enabled") || data.optString("cookie").isBlank()) {
                        return@withLock
                    }
                    val media = event.media
                    if (media.kind != TrackingMediaKind.MOVIE && media.episode == null) {
                        return@withLock
                    }
                    val id = media.stableKey +
                        ":${media.episode?.season}:${media.episode?.number}"
                    val queue = data.optJSONArray("queue") ?: JSONArray()
                    if ((0 until queue.length()).any {
                            queue.optJSONObject(it)?.optString("key") == id
                        }
                    ) {
                        flush(key, data)
                        return@withLock
                    }
                    if (queue.length() >= 100) {
                        throw BingersFailure(429, "قائمة Bingers ممتلئة؛ أعد محاولة المزامنات المعلقة")
                    }
                    val item = JSONObject()
                        .put("key", id)
                        .put("title", media.title)
                        .put("year", media.year)
                        .put("tmdb", media.ids.tmdb)
                        .put("imdb", media.ids.imdb)
                        .put("season", media.episode?.season)
                        .put("episode", media.episode?.number)
                        .put("catalogId", media.catalog?.contentId)
                        .put("videoId", media.catalog?.videoId)
                    queue.put(item)
                    data.put("queue", queue)
                    save(key, data)
                    flush(key, data)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    showError(key, error)
                }
            }
        }
    }

    internal fun retry() {
        val key = profileKey() ?: return
        scope.launch {
            mutex.withLock {
                try {
                    val data = load(key)
                    if (!data.optBoolean("enabled")) {
                        publish(key, data, "فعّل المزامنة أولاً")
                        return@withLock
                    }
                    if (client.session(data.optString("cookie")) != data.optString("account")) {
                        throw BingersFailure(401, "تغيّر حساب Bingers؛ أعد الربط")
                    }
                    val failed = data.optJSONArray("failed") ?: JSONArray()
                    val queue = data.optJSONArray("queue") ?: JSONArray()
                    for (i in 0 until failed.length()) {
                        failed.optJSONObject(i)?.let { queue.put(it) }
                    }
                    data.put("queue", queue).put("failed", JSONArray())
                    save(key, data)
                    flush(key, data)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    showError(key, error)
                }
            }
        }
    }

    private suspend fun flush(key: String, data: JSONObject) {
        val queue = data.optJSONArray("queue") ?: JSONArray()
        publish(key, data, "جاري مزامنة المشاهدات…", true)
        while (queue.length() > 0 && profileKey() == key && data.optBoolean("enabled")) {
            val item = queue.optJSONObject(0) ?: break
            try {
                var batch = item.optString("batch")
                if (batch.isBlank()) {
                    var tmdb = BingersClient.tmdbId(item.optString("catalogId"))
                        ?: item.optString("tmdb").toLongOrNull()
                    val titles = mutableListOf(
                        item.optString("title").takeUnless { it == "null" }.orEmpty(),
                    )
                    var year = item.optString("year").toIntOrNull()
                    var imdb = item.optString("imdb").takeIf { it.matches(Regex("tt[0-9]+")) }
                    val episode = item.optString("episode").toIntOrNull()
                    val settings = TmdbSettingsRepository.snapshot()
                    if (tmdb == null && imdb == null) {
                        val cinemanaId = listOf(
                            item.optString("catalogId"),
                            item.optString("videoId"),
                        ).firstNotNullOfOrNull {
                            Regex("^cinemana(?:-series)?:([0-9]+)").find(it)?.groupValues?.get(1)
                        }
                        if (cinemanaId != null) {
                            try {
                                val info = CinemanaClient(transport = ::httpGetText).info(cinemanaId)
                                titles.addAll(
                                    listOf("en_title", "ar_title", "other_title")
                                        .map { info.optString(it) }
                                        .filter { it.isNotBlank() && it != "null" },
                                )
                                year = year ?: info.optString("year").take(4).toIntOrNull()
                                if (episode == null) {
                                    imdb = Regex("tt[0-9]+")
                                        .find(info.optString("imdbUrlRef"))?.value
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // known title may still resolve
                            }
                        }
                        if (imdb == null && settings.enabled) {
                            val matched = CinemanaTmdbMatcher(
                                settings.apiKey,
                                settings.language,
                                ::httpGetText,
                            ).match(titles, year, episode != null)
                            tmdb = matched?.tmdbId?.toLong()
                            if (matched != null) {
                                year = matched.year
                                titles.add(matched.title)
                            }
                        }
                    }
                    if (tmdb != null && settings.enabled) {
                        try {
                            val kind = if (episode == null) "movie" else "tv"
                            val details = JSONObject(
                                httpGetText(
                                    "https://api.themoviedb.org/3/$kind/$tmdb" +
                                        "?api_key=${IosUrlCodec.encode(settings.apiKey)}&language=en-US",
                                ),
                            )
                            titles.addAll(
                                0,
                                listOf(
                                    details.optString(if (episode == null) "title" else "name"),
                                    details.optString(
                                        if (episode == null) "original_title" else "original_name",
                                    ),
                                ),
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // retain known IDs and original title
                        }
                    }
                    publish(key, data, "جاري مطابقة عنوان الحلقة في كاتلوغ Bingers…", true)
                    val entity = client.resolve(
                        BingersMedia(
                            titles, year, tmdb, imdb,
                            item.optString("season").toIntOrNull(), episode,
                        ),
                    )
                    publish(key, data, "جاري قراءة سجل المشاهدة من Bingers…", true)
                    batch = client.prepare(entity, data.optString("cookie")).orEmpty()
                    if (batch.isNotBlank()) {
                        item.put("batch", batch)
                        save(key, data)
                    }
                }
                if (isRemoved(key) || profileKey() != key) return
                if (batch.isNotBlank()) {
                    publish(key, data, "جاري إرسال المشاهدة إلى Bingers…", true)
                    client.push(data.optString("cookie"), batch)
                }
                queue.remove(0)
                data.put("queue", queue)
                save(key, data)
            } catch (error: BingersFailure) {
                if (error.status != 422) throw error
                val failed = data.optJSONArray("failed") ?: JSONArray()
                if (failed.length() >= 100) {
                    throw BingersFailure(429, "قائمة العناوين غير المطابقة ممتلئة؛ أعد المحاولة لاحقاً")
                }
                item.put("failure", error.reason)
                failed.put(item)
                queue.remove(0)
                data.put("queue", queue).put("failed", failed)
                save(key, data)
            }
        }
        val failedCount = data.optJSONArray("failed")?.length() ?: 0
        publish(
            key, data,
            when {
                failedCount > 0 ->
                    "$failedCount عنوان لم تتم مطابقته: " +
                        data.optJSONArray("failed")?.optJSONObject(0)
                            ?.optString("failure").orEmpty()
                queue.length() == 0 -> "تمت مزامنة المشاهدات بنجاح"
                else -> "المشاهدات محفوظة لإعادة المحاولة"
            },
        )
    }

    private fun showError(key: String, error: Exception) {
        val data = runCatching { load(key) }.getOrElse { JSONObject() }
        if (error is BingersFailure &&
            (error.status in listOf(401, 402, 403) || error.reason.contains("اشتراك"))
        ) {
            data.put("enabled", false)
            runCatching { save(key, data) }
        }
        val stage = state.value.takeIf { profileKey() == key && it.busy }?.message
        val reason = (error as? BingersFailure)?.reason
            ?: "تعذرت المزامنة؛ المشاهدة محفوظة لإعادة المحاولة"
        publish(key, data, listOfNotNull(stage, reason).joinToString(" • "))
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun sha256Hex(value: String): String {
        val input = value.encodeToByteArray().ifEmpty { byteArrayOf(0) }
        val output = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
        CC_SHA256(input.refTo(0), input.size.toUInt(), output.refTo(0))
        return output.joinToString(separator = "") { byte ->
            byte.toString(16).padStart(2, '0')
        }
    }

    // Keychain storage, following AnimeTrackingAuthStorage.ios: one generic
    // password item per profile key under a dedicated service.
    private const val KEYCHAIN_SERVICE = "com.nuvio.media.bingers"

    @OptIn(ExperimentalForeignApi::class)
    private fun keychainLoad(account: String): String? = withKeychainQuery(account) { query ->
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            if (status == errSecItemNotFound || status != errSecSuccess) return@memScoped null
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val length = CFDataGetLength(data).toInt()
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(length) { index -> bytes[index].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun keychainSave(account: String, value: String): Boolean {
        keychainDelete(account)
        return withKeychainQuery(account) { query ->
            val bytes = value.encodeToByteArray().toUByteArray()
            val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong())
                ?: return@withKeychainQuery false
            try {
                CFDictionarySetValue(query, kSecValueData, data)
                SecItemAdd(query, null) == errSecSuccess
            } finally {
                CFRelease(data)
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun keychainDelete(account: String) {
        withKeychainQuery(account) { query -> SecItemDelete(query) }
    }

    @OptIn(ExperimentalForeignApi::class)
    private inline fun <T> withKeychainQuery(
        account: String,
        block: (CFMutableDictionaryRef) -> T,
    ): T {
        val service = CFStringCreateWithCString(null, KEYCHAIN_SERVICE, kCFStringEncodingUTF8)!!
        val accountRef = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)!!
        val query = CFDictionaryCreateMutable(null, 0L, null, null)!!
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, service)
            CFDictionarySetValue(query, kSecAttrAccount, accountRef)
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(accountRef)
            CFRelease(service)
        }
    }
}

@Composable
actual fun BingersSettingsContent(isTablet: Boolean) {
    val profile by ProfileRepository.state.collectAsStateWithLifecycle()
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val key = remember(profile, auth) { BingersPlatform.profileKey() }
    val state by BingersPlatform.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    var link by remember(key) { mutableStateOf("") }
    var relink by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) { BingersPlatform.refresh() }
    Card(
        Modifier.fillMaxWidth()
            .padding(horizontal = if (isTablet) 24.dp else 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Bingers • تجريبي", style = MaterialTheme.typography.titleLarge)
            Text("يسجّل الفيلم أو الحلقة كمشاهَدة عند اكتمال 80٪، دون تكرار عدد المشاهدات. لا يرسل تقدّم التشغيل المباشر.")
            Text(state.message, style = MaterialTheme.typography.bodyMedium)
            if (key == null) Text("اختر ملف مستخدم في نوفيو أولاً")
            if (state.linked) {
                Row(Modifier.fillMaxWidth()) {
                    Text("مزامنة المشاهدات تلقائياً", Modifier.weight(1f))
                    Switch(
                        checked = state.enabled,
                        enabled = !state.busy,
                        onCheckedChange = BingersPlatform::setEnabled,
                    )
                }
                Text("بانتظار الإرسال: ${state.pending} • تعذرت مطابقتها: ${state.unmatched}")
                TextButton(
                    onClick = BingersPlatform::retry,
                    enabled = !state.busy && state.enabled,
                ) { Text("فحص الجلسة وإعادة محاولة المزامنة") }
                Row {
                    TextButton(onClick = { relink = true }, enabled = !state.busy) {
                        Text("إعادة الربط")
                    }
                    TextButton(
                        onClick = { BingersPlatform.disconnect(); relink = false },
                        enabled = !state.busy,
                    ) { Text("فصل الحساب") }
                }
            }
            if (!state.linked || relink) {
                Text("افتح صفحة Bingers، اطلب رابط الدخول، وانسخ الرابط من الإيميل بدون فتحه. الصقه هنا داخل التطبيق فقط.")
                TextButton(
                    onClick = { uri.openUri("https://bingers.app/mobile-signin") },
                    enabled = !state.busy,
                ) { Text("فتح تسجيل دخول Bingers") }
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("رابط الدخول من الإيميل") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val value = link
                        link = ""
                        relink = false
                        BingersPlatform.link(value)
                    },
                    enabled = key != null && link.isNotBlank() && !state.busy,
                ) { Text("ربط الحساب") }
                Text("إمكانية المزامنة بحساب مجاني تحتاج تجربة فعلية. إذا طلب Bingers اشتراكاً، يتوقف الإرسال وتظهر الرسالة.")
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}
