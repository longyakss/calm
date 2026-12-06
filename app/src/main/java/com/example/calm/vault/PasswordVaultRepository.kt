package com.example.calm.vault

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 密码库条目 */
data class VaultEntry(
    val id: String,
    val domain: String,     // 站点域名/URL
    val username: String,
    val password: String,
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * 密码库仓库（纯本地）
 * - calm_vault.enc：Keystore AES-256-GCM 加密的条目文件（随机 IV + 密文）
 * - 主密码：仅存加盐 PBKDF2 哈希用于解锁校验
 * - 导出 .calmbackup：导出密码独立加密（magic + salt + iv + cipher）
 */
object PasswordVaultRepository {

    const val BACKUP_MAGIC = "CALMVBK1"
    const val BACKUP_EXTENSION = "calmbackup"

    private const val PREFS = "calm_vault_prefs"
    private const val FILE_NAME = "calm_vault.enc"

    /** 解锁状态（由 UI 在锁屏/切后台时重置为 false） */
    var unlocked by mutableStateOf(false)

    // ================= 主密码尝试限制（定版清单 #10 · L1） =================
    // 设计：连续失败计数 + 递增锁定期。第 5/10/20 次失败后分别冻结 1s/5s/30s，
    // 冻结期内 verifyMasterPassword 直接拒绝、不比对哈希（避免在线暴力破解）。
    // 成功（含 changeMasterPassword 走 verify）即清零。计数与冻结时间戳存本地 prefs。

    private const val KEY_FAIL_COUNT = "master_fail_count"
    private const val KEY_LOCK_UNTIL = "master_lock_until_ms"

    /** 当前连续失败次数（供 UI 提示）。 */
    fun masterFailCount(context: Context): Int = prefs(context).getInt(KEY_FAIL_COUNT, 0)

    /** 距下次允许尝试还需等待的秒数（0 = 未冻结）。 */
    fun masterLockRemainingSeconds(context: Context): Long {
        val until = prefs(context).getLong(KEY_LOCK_UNTIL, 0L)
        return MasterLockPolicy.remainingSeconds(until - System.currentTimeMillis())
    }

    /** 冻结期内是否被拒绝（不清计数，只判断）。 */
    fun isMasterLocked(context: Context): Boolean =
        prefs(context).getLong(KEY_LOCK_UNTIL, 0L) > System.currentTimeMillis()

    private fun onMasterFail(context: Context) {
        val p = prefs(context)
        val count = p.getInt(KEY_FAIL_COUNT, 0) + 1
        val lockMs = MasterLockPolicy.failLockMillis(count)
        val editor = p.edit().putInt(KEY_FAIL_COUNT, count)
        if (lockMs > 0) editor.putLong(KEY_LOCK_UNTIL, System.currentTimeMillis() + lockMs)
        editor.apply()
    }

    private fun onMasterSuccess(context: Context) {
        prefs(context).edit()
            .putInt(KEY_FAIL_COUNT, 0)
            .putLong(KEY_LOCK_UNTIL, 0L)
            .apply()
    }

    private fun vaultFile(context: Context) = File(context.filesDir, FILE_NAME)
    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ================= 初始化与解锁 =================

    fun isInitialized(context: Context): Boolean =
        prefs(context).contains("master_salt") && vaultFile(context).exists()

    fun setupMasterPassword(context: Context, password: String) {
        val salt = VaultCryptoManager.newSalt()
        prefs(context).edit()
            .putString("master_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("master_hash", Base64.encodeToString(VaultCryptoManager.pbkdf2(password, salt), Base64.NO_WRAP))
            .putBoolean("biometric", false)
            .apply()
        saveEntries(context, emptyList())
        unlocked = false
    }

    fun verifyMasterPassword(context: Context, password: String): Boolean = runCatching {
        // 冻结期内直接拒绝，不比对哈希（L1：防暴力破解）
        if (isMasterLocked(context)) return false
        val salt = Base64.decode(prefs(context).getString("master_salt", "") ?: "", Base64.NO_WRAP)
        val stored = Base64.decode(prefs(context).getString("master_hash", "") ?: "", Base64.NO_WRAP)
        val ok = VaultCryptoManager.constantTimeEquals(VaultCryptoManager.pbkdf2(password, salt), stored)
        if (ok) onMasterSuccess(context) else onMasterFail(context)
        ok
    }.getOrDefault(false)

    /** 修改主密码（本地文件由 Keystore 加密，仅更新校验哈希） */
    fun changeMasterPassword(context: Context, oldPassword: String, newPassword: String): Boolean {
        if (!verifyMasterPassword(context, oldPassword)) return false
        val salt = VaultCryptoManager.newSalt()
        prefs(context).edit()
            .putString("master_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("master_hash", Base64.encodeToString(VaultCryptoManager.pbkdf2(newPassword, salt), Base64.NO_WRAP))
            .apply()
        return true
    }

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("biometric", enabled).apply()
    }

    fun isBiometricEnabled(context: Context): Boolean =
        prefs(context).getBoolean("biometric", false)

    // ================= 条目 CRUD =================

    fun loadEntries(context: Context): List<VaultEntry> = runCatching {
        val file = vaultFile(context)
        if (!file.exists()) return emptyList()
        decodeJson(VaultCryptoManager.decrypt(file.readBytes()))
    }.getOrDefault(emptyList())

    fun saveEntries(context: Context, entries: List<VaultEntry>) {
        vaultFile(context).writeBytes(VaultCryptoManager.encrypt(encodeJson(entries)))
    }

    fun addEntry(context: Context, entry: VaultEntry) {
        val list = loadEntries(context).filterNot {
            it.domain.equals(entry.domain, true) && it.username == entry.username
        }
        saveEntries(context, list + entry)
    }

    fun removeEntry(context: Context, id: String) {
        saveEntries(context, loadEntries(context).filterNot { it.id == id })
    }

    /** 按域名匹配条目（模糊：host 互含，忽略 www） */
    fun matchEntries(context: Context, domain: String): List<VaultEntry> {
        if (domain.isBlank()) return emptyList()
        val host = domain.removePrefix("https://").removePrefix("http://")
            .substringBefore('/').removePrefix("www.").lowercase()
        return loadEntries(context).filter { entry ->
            val core = entry.domain.removePrefix("https://").removePrefix("http://")
                .substringBefore('/').removePrefix("www.").lowercase()
            core.isNotEmpty() && (host.contains(core) || core.contains(host))
        }
    }

    // ================= 导出 / 导入 =================

    /** 导出为 .calmbackup（导出密码独立加密）：magic + salt(16) + iv(12) + cipher */
    fun exportVault(context: Context, exportPassword: String, destFile: File): Boolean = runCatching {
        val salt = VaultCryptoManager.newSalt()
        val key = VaultCryptoManager.deriveExportKey(exportPassword, salt)
        val payload = VaultCryptoManager.encryptWithKey(key, encodeJson(loadEntries(context)))
        val iv = payload.copyOfRange(0, VaultCryptoManager.IV_SIZE)
        val cipher = payload.copyOfRange(VaultCryptoManager.IV_SIZE, payload.size)
        destFile.parentFile?.mkdirs()
        destFile.writeBytes(BACKUP_MAGIC.toByteArray(Charsets.US_ASCII) + salt + iv + cipher)
        true
    }.getOrDefault(false)

    /** 导入 .calmbackup；overwrite=true 覆盖当前库，否则按「域名+用户名」去重合并。返回合并后条目，失败返回 null */
    fun importVault(context: Context, backupFile: File, overwrite: Boolean, password: String): List<VaultEntry>? = runCatching {
        val bytes = backupFile.readBytes()
        val magic = BACKUP_MAGIC.toByteArray(Charsets.US_ASCII)
        if (bytes.size < magic.size + VaultCryptoManager.SALT_SIZE + VaultCryptoManager.IV_SIZE + 16) return null
        if (!bytes.copyOfRange(0, magic.size).contentEquals(magic)) return null
        var off = magic.size
        val salt = bytes.copyOfRange(off, off + VaultCryptoManager.SALT_SIZE); off += VaultCryptoManager.SALT_SIZE
        val iv = bytes.copyOfRange(off, off + VaultCryptoManager.IV_SIZE); off += VaultCryptoManager.IV_SIZE
        val key = VaultCryptoManager.deriveExportKey(password, salt)
        val plain = VaultCryptoManager.decryptWithKey(key, iv + bytes.copyOfRange(off, bytes.size))
        val imported = decodeJson(plain)

        val current = if (overwrite) emptyList() else loadEntries(context)
        val merged = current + imported.filter { imp ->
            current.none { it.domain.equals(imp.domain, true) && it.username == imp.username }
        }
        saveEntries(context, merged)
        merged
    }.getOrNull()

    // ================= JSON 编解码 =================

    private fun encodeJson(entries: List<VaultEntry>): ByteArray {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("domain", e.domain)
                    .put("username", e.username)
                    .put("password", e.password)
                    .put("note", e.note)
                    .put("updatedAt", e.updatedAt)
            )
        }
        return array.toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodeJson(bytes: ByteArray): List<VaultEntry> {
        val array = JSONArray(String(bytes, Charsets.UTF_8))
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            VaultEntry(
                id = o.optString("id", UUID.randomUUID().toString()),
                domain = o.optString("domain"),
                username = o.optString("username"),
                password = o.optString("password"),
                note = o.optString("note"),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }
}
