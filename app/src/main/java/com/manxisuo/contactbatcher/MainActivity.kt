package com.manxisuo.contactbatcher

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ContactEntry(val name: String, val phone: String, val sourceLine: Int)
data class ParseResult(
    val valid: List<ContactEntry>,
    val invalid: List<Pair<Int, String>>,
    val duplicates: Int
)
data class ExistingContact(val displayName: String, val number: String)

private fun phoneKey(number: String): String =
    PhoneNumberUtils.normalizeNumber(number).filter { it.isDigit() }

private fun readExistingPhoneKeys(resolver: ContentResolver): Map<String, ExistingContact> {
    val result = mutableMapOf<String, ExistingContact>()
    val projection = arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME)
    resolver.query(Phone.CONTENT_URI, projection, null, null, null)?.use { cursor ->
        val numberColumn = cursor.getColumnIndexOrThrow(Phone.NUMBER)
        val nameColumn = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
        while (cursor.moveToNext()) {
            val number = cursor.getString(numberColumn).orEmpty()
            val name = cursor.getString(nameColumn).orEmpty()
            val key = phoneKey(number)
            if (key.length >= 5 && key !in result) {
                result[key] = ExistingContact(name, number)
            }
        }
    }
    return result
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                ContactBatcherScreen(
                    onInsert = ::insertContacts,
                    hasPermissions = {
                        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
                            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
                    },
                    onScanExisting = { readExistingPhoneKeys(contentResolver) }
                )
            }
        }
    }

    private fun insertContacts(entries: List<ContactEntry>): Int {
        var inserted = 0
        entries.chunked(100).forEach { chunk ->
            val operations = ArrayList<ContentProviderOperation>(chunk.size * 3)
            chunk.forEach { contact ->
                val rawContactIndex = operations.size
                operations += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .build()
                operations += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIndex)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.name)
                    .build()
                operations += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactIndex)
                    .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, contact.phone)
                    .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                    .build()
            }
            contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
            inserted += chunk.size
        }
        return inserted
    }
}

@Composable
private fun ContactBatcherScreen(
    onInsert: (List<ContactEntry>) -> Int,
    hasPermissions: () -> Boolean,
    onScanExisting: () -> Map<String, ExistingContact>
) {
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resultMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var existingContacts by remember { mutableStateOf<Map<String, ExistingContact>>(emptyMap()) }
    var scanCompleted by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val parsed = remember(input) { parseContacts(input) }

    val existingMatches = remember(parsed.valid, existingContacts, scanCompleted) {
        if (!scanCompleted) emptyMap()
        else parsed.valid.mapNotNull { entry ->
            existingContacts[phoneKey(entry.phone)]?.let { entry.phone to it }
        }.toMap()
    }
    val newEntries = remember(parsed.valid, existingMatches) {
        parsed.valid.filterNot { it.phone in existingMatches }
    }

    fun scanInBackground() {
        scope.launch {
            busy = true
            try {
                existingContacts = withContext(Dispatchers.IO) { onScanExisting() }
                scanCompleted = true
                resultMessage = "扫描完成：发现 ${existingContacts.size} 个不同电话号码。"
                errorMessage = null
            } catch (e: Exception) {
                errorMessage = "扫描通讯录失败：${e.localizedMessage ?: "未知错误"}"
            } finally {
                busy = false
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.READ_CONTACTS] == true &&
            grants[Manifest.permission.WRITE_CONTACTS] == true
        ) {
            scanInBackground()
        } else {
            errorMessage = "需要读取和写入通讯录权限，才能检查重复号码并导入。"
        }
    }

    fun requestScan() {
        if (hasPermissions()) scanInBackground()
        else permissionLauncher.launch(
            arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("批量添加联系人", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "粘贴联系人名单，每行一条。格式：姓名 电话号码",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = input,
                onValueChange = {
                    input = it
                    resultMessage = null
                    errorMessage = null
                },
                modifier = Modifier.fillMaxWidth().height(210.dp),
                label = { Text("联系人列表") },
                placeholder = { Text("张三 13800138000\n李四 13900139000\n王五 13600136000") },
                minLines = 7,
                maxLines = 10
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    input = ""
                    resultMessage = null
                    errorMessage = null
                }) { Text("清空") }
                Text(
                    "有效 ${parsed.valid.size} 条 · 格式错误 ${parsed.invalid.size} 条 · 输入重复 ${parsed.duplicates} 条",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { requestScan() }, enabled = !busy) {
                    Text(if (scanCompleted) "重新扫描通讯录" else "扫描现有通讯录")
                }
                Text(
                    if (scanCompleted) "已扫描 ${existingContacts.size} 个号码" else "尚未扫描",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            if (parsed.valid.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("导入预览", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (scanCompleted) "将新增 ${newEntries.size} 条，跳过已存在 ${existingMatches.size} 条"
                            else "先扫描现有通讯录，自动排除已存在的号码",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LazyColumn(
                            modifier = Modifier.height((parsed.valid.size.coerceAtMost(5) * 42).dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(parsed.valid.take(5)) { entry ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(entry.name, fontWeight = FontWeight.Medium)
                                    Text(entry.phone, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (parsed.valid.size > 5) {
                            Text("另有 ${parsed.valid.size - 5} 位联系人…", style = MaterialTheme.typography.bodySmall)
                        }
                        existingMatches.entries.take(3).forEach { (number, contact) ->
                            Text(
                                "跳过：${contact.displayName.ifBlank { "已有联系人" }} · $number",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (existingMatches.size > 3) {
                            Text("另有 ${existingMatches.size - 3} 个号码已存在", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            if (parsed.invalid.isNotEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("以下行无法识别", fontWeight = FontWeight.SemiBold)
                        parsed.invalid.take(5).forEach { (line, content) ->
                            Text("第 $line 行：${content.ifBlank { "空内容" }}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (parsed.invalid.size > 5) {
                            Text("还有 ${parsed.invalid.size - 5} 行未显示", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            Button(
                onClick = {
                    if (!scanCompleted) requestScan()
                    else scope.launch {
                        busy = true
                        resultMessage = null
                        try {
                            // Refresh immediately before writing to reduce duplicate-import races.
                            existingContacts = withContext(Dispatchers.IO) { onScanExisting() }
                            val latestNew = parsed.valid.filterNot {
                                existingContacts.containsKey(phoneKey(it.phone))
                            }
                            if (latestNew.isEmpty()) {
                                resultMessage = "没有需要新增的联系人：输入号码均已存在。"
                            } else {
                                val count = withContext(Dispatchers.IO) { onInsert(latestNew) }
                                resultMessage = "成功加入 $count 位联系人，跳过 ${parsed.valid.size - count} 个已存在号码。"
                                input = ""
                            }
                        } catch (e: Exception) {
                            errorMessage = "导入失败：${e.localizedMessage ?: "未知错误"}"
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = parsed.valid.isNotEmpty() && !busy
            ) {
                Text(
                    when {
                        busy -> "正在处理…"
                        !scanCompleted -> "先扫描通讯录"
                        else -> "批量加入通讯录（新增 ${newEntries.size}）"
                    }
                )
            }

            resultMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
            errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(4.dp))
            Text(
                "说明：扫描现有通讯录并按规范化后的电话号码去重；已存在的号码会跳过，不会覆盖或删除已有联系人。导入前请核对名单。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun parseContacts(text: String): ParseResult {
    val valid = mutableListOf<ContactEntry>()
    val invalid = mutableListOf<Pair<Int, String>>()
    val seen = mutableSetOf<String>()
    var duplicates = 0

    text.lines().forEachIndexed { index, raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEachIndexed
        val parts = line.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.size < 2) {
            invalid += (index + 1) to raw
            return@forEachIndexed
        }

        val phone = parts.last()
        val digits = phone.filter { it.isDigit() }
        val validPhone = phone.matches(Regex("^\\+?[0-9().\\-\\s]{5,25}$")) && digits.length in 5..20
        if (!validPhone) {
            invalid += (index + 1) to raw
            return@forEachIndexed
        }

        if (!seen.add(phoneKey(phone))) {
            duplicates++
            return@forEachIndexed
        }
        valid += ContactEntry(parts.dropLast(1).joinToString(" "), phone, index + 1)
    }
    return ParseResult(valid, invalid, duplicates)
}
