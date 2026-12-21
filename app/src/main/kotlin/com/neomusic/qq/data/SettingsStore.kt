package com.neomusic.qq.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.neomusic.qq.data.qq.Profile
import com.neomusic.qq.data.qq.QQCredential
import com.neomusic.qq.data.qq.Quality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.preferences: DataStore<Preferences> by preferencesDataStore("neomusic_settings")

/**
 * 登录凭据单独放在 EncryptedSharedPreferences（AES256-GCM，主密钥在 Android Keystore 内），
 * 普通偏好放 DataStore。清理在线缓存或退出登录不会触碰本地音乐。
 *
 * 两个曾经让「重启就掉登录」的坑：
 * 1. 写入用 apply()，进程紧接着被杀时可能根本没落盘 → 改成 commit()。
 * 2. 加密存储在部分机型/Keystore 异常时创建会抛异常，之前没有兜底 → 现在退回普通
 *    SharedPreferences，并把原因记在 [lastError] 里显示在自检面板上。
 */
class CredentialStore(context: Context) {
    private val appContext = context.applicationContext

    /** 加密存储不可用时的原因；正常时为 null。 */
    var lastError: String? = null
        private set

    private val encrypted: SharedPreferences? = try {
        EncryptedSharedPreferences.create(
            "neomusic_credentials",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            appContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (error: Throwable) {
        lastError = "加密存储不可用，已退回普通存储：${error.javaClass.simpleName}"
        null
    }

    private val plain: SharedPreferences by lazy {
        appContext.getSharedPreferences("neomusic_credentials_plain", Context.MODE_PRIVATE)
    }

    private fun store(): SharedPreferences = encrypted ?: plain

    fun read(): QQCredential? = runCatching {
        val prefs = store()
        val uin = prefs.getString(KEY_UIN, null) ?: return null
        val key = prefs.getString(KEY_MUSIC_KEY, null) ?: return null
        val cookie = prefs.getString(KEY_COOKIE, null) ?: return null
        val euin = prefs.getString(KEY_ENCRYPT_UIN, null).orEmpty()
        QQCredential(uin, key, cookie, euin).takeIf { it.isValid }
    }.getOrNull()

    fun save(credential: QQCredential) {
        // commit() 是同步写：登录后立刻被系统杀掉也不会丢。
        store().edit()
            .putString(KEY_UIN, credential.uin)
            .putString(KEY_MUSIC_KEY, credential.musicKey)
            .putString(KEY_COOKIE, credential.cookie)
            .putString(KEY_ENCRYPT_UIN, credential.encryptUin)
            .commit()
    }

    fun clear() {
        store().edit().clear().commit()
    }

    /**
     * 账号资料（昵称 / 头像）单独持久化。
     *
     * 只存票据不存资料，重启后 `profile` 是 null，界面就会退回占位头像 ——
     * 看起来和掉登录一模一样。这里把资料一起落盘，冷启动先渲染缓存再后台刷新。
     */
    fun readProfile(): Profile? = runCatching {
        val prefs = store()
        val nickname = prefs.getString(KEY_NICK, null) ?: return null
        Profile(
            userID = prefs.getLong(KEY_USER_ID, 0L),
            nickname = nickname,
            avatar = prefs.getString(KEY_AVATAR, null),
        )
    }.getOrNull()

    fun saveProfile(profile: Profile) {
        store().edit()
            .putString(KEY_NICK, profile.nickname)
            .putLong(KEY_USER_ID, profile.userID)
            .putString(KEY_AVATAR, profile.avatar)
            .commit()
    }

    fun clearProfile() {
        store().edit().remove(KEY_NICK).remove(KEY_USER_ID).remove(KEY_AVATAR).commit()
    }

    private companion object {
        const val KEY_UIN = "uin"
        const val KEY_MUSIC_KEY = "music_key"
        const val KEY_COOKIE = "cookie"
        const val KEY_ENCRYPT_UIN = "encrypt_uin"
        const val KEY_NICK = "nickname"
        const val KEY_USER_ID = "user_id"
        const val KEY_AVATAR = "avatar"
    }
}

class SettingsStore(private val context: Context) {
    private val qualityKey = stringPreferencesKey("quality")

    /** 歌曲缓存上限（MB）：0 表示关闭。 */
    private val cacheLimitKey = androidx.datastore.preferences.core.intPreferencesKey("cache_limit_mb")

    val cacheLimitMb: Flow<Int> = context.preferences.data.map { it[cacheLimitKey] ?: 0 }

    suspend fun setCacheLimitMb(value: Int) {
        context.preferences.edit { it[cacheLimitKey] = value }
    }

    // 高级歌词效果（对齐 Lyricify Mobile 的 AdvancedLyricsEffect 一组设置）
    private val advLyricsKey = androidx.datastore.preferences.core.booleanPreferencesKey("adv_lyrics")
    private val blurKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_blur")
    private val blurScaleKey = androidx.datastore.preferences.core.floatPreferencesKey("lyric_blur_scale")
    private val lighterKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_lighter")
    private val hdrKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_hdr")
    private val pullKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_pull")
    private val glowKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_glow")
    private val shineKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_shine")
    private val nativeScrollKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_native_scroll")
    private val preferSyllableKey = androidx.datastore.preferences.core.booleanPreferencesKey("lyric_prefer_syllable")

    val advLyrics: Flow<Boolean> = context.preferences.data.map { it[advLyricsKey] ?: false }
    val lyricBlur: Flow<Boolean> = context.preferences.data.map { it[blurKey] ?: true }
    val lyricBlurScale: Flow<Float> = context.preferences.data.map { it[blurScaleKey] ?: 1.0f }
    val lyricLighter: Flow<Boolean> = context.preferences.data.map { it[lighterKey] ?: true }
    val lyricHdr: Flow<Boolean> = context.preferences.data.map { it[hdrKey] ?: false }
    val lyricPull: Flow<Boolean> = context.preferences.data.map { it[pullKey] ?: true }
    val lyricGlow: Flow<Boolean> = context.preferences.data.map { it[glowKey] ?: true }
    val lyricShine: Flow<Boolean> = context.preferences.data.map { it[shineKey] ?: true }
    val lyricNativeScroll: Flow<Boolean> = context.preferences.data.map { it[nativeScrollKey] ?: true }
    val lyricPreferSyllable: Flow<Boolean> = context.preferences.data.map { it[preferSyllableKey] ?: true }

    suspend fun setAdvLyrics(v: Boolean) { context.preferences.edit { it[advLyricsKey] = v } }
    suspend fun setLyricBlur(v: Boolean) { context.preferences.edit { it[blurKey] = v } }
    suspend fun setLyricBlurScale(v: Float) { context.preferences.edit { it[blurScaleKey] = v } }
    suspend fun setLyricLighter(v: Boolean) { context.preferences.edit { it[lighterKey] = v } }
    suspend fun setLyricHdr(v: Boolean) { context.preferences.edit { it[hdrKey] = v } }
    suspend fun setLyricPull(v: Boolean) { context.preferences.edit { it[pullKey] = v } }
    suspend fun setLyricGlow(v: Boolean) { context.preferences.edit { it[glowKey] = v } }
    suspend fun setLyricShine(v: Boolean) { context.preferences.edit { it[shineKey] = v } }
    suspend fun setLyricNativeScroll(v: Boolean) { context.preferences.edit { it[nativeScrollKey] = v } }
    suspend fun setLyricPreferSyllable(v: Boolean) { context.preferences.edit { it[preferSyllableKey] = v } }
    /** 播放/暂停的淡入淡出开关。 */
    private val fadeKey = androidx.datastore.preferences.core.booleanPreferencesKey("fade_enabled")

    val fadeEnabled: Flow<Boolean> = context.preferences.data.map { it[fadeKey] ?: true }

    suspend fun setFadeEnabled(value: Boolean) {
        context.preferences.edit { it[fadeKey] = value }
    }

    val quality: Flow<Quality> = context.preferences.data.map { values ->
        values[qualityKey]?.let { name -> runCatching { Quality.valueOf(name) }.getOrNull() } ?: Quality.HIGH
    }

    suspend fun qualityOnce(): Quality = quality.first()

    suspend fun setQuality(value: Quality) {
        context.preferences.edit { values -> values[qualityKey] = value.name }
    }

    /** 歌词背景档位只存名字，枚举留在 ui 层，避免 data 反向依赖 ui。 */
    private val ambientKey = stringPreferencesKey("ambient_style")

    val ambientName: Flow<String?> = context.preferences.data.map { it[ambientKey] }

    suspend fun ambientNameOnce(): String? = ambientName.first()

    suspend fun setAmbientName(name: String) {
        context.preferences.edit { values -> values[ambientKey] = name }
    }
}
