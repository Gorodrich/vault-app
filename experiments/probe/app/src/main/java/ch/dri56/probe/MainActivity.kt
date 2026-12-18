package ch.dri56.probe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import ch.dri56.probe.ui.theme.ProbeTheme
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Notifier.ensureChannel(this)
        setContent {
            ProbeTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    ProbeScreen(Modifier.padding(innerPadding))
                }
            }
        }
    }
}

private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun ProbeScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }       // 増やすと表示を読み直す
    var token by remember { mutableStateOf("（取得中）") }

    LaunchedEffect(Unit) {
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token = it }
            .addOnFailureListener { token = "取得できない: $it" }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(10_000); tick++ }
    }

    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    // tick が変わるたびに読み直す
    val state = remember(tick) { DeviceState.read(context) }
    val ignoringBattery = remember(tick) {
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }
    val lines = remember(tick) { ProbeLog.tail(context, 40) }
    val perms = remember(tick) {
        listOf(
            "通知" to Manifest.permission.POST_NOTIFICATIONS,
            "位置（正確）" to Manifest.permission.ACCESS_FINE_LOCATION,
            "位置（常に許可）" to Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            "身体活動" to Manifest.permission.ACTIVITY_RECOGNITION,
        ).map { (label, p) -> label to granted(context, p) }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Vault連携アプリ 試験", style = MaterialTheme.typography.titleLarge) }

        item {
            Text("状態", style = MaterialTheme.typography.titleMedium)
            perms.forEach { (label, ok) -> Text("${if (ok) "✅" else "❌"} $label") }
            Text("${if (ignoringBattery) "✅" else "❌"} 電池の最適化の対象外")
            Text("段: ${ProbeLog.bucketName(state.bucket)}　電池: ${state.battery}%　通信: ${state.network}")
        }

        item {
            Text("手順", style = MaterialTheme.typography.titleMedium)
            Button(onClick = {
                askPermissions.launch(
                    arrayOf(
                        Manifest.permission.POST_NOTIFICATIONS,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACTIVITY_RECOGNITION,
                    )
                )
            }, modifier = Modifier.fillMaxWidth()) { Text("1. 通知・位置・身体活動を許可") }

            // Android 11 以上は「常に許可」をダイアログで選べず、設定画面で選ぶ（公式: permissions/background）
            Button(onClick = {
                askPermissions.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            }, modifier = Modifier.fillMaxWidth()) { Text("2. 位置を「常に許可」にする") }

            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }, modifier = Modifier.fillMaxWidth()) { Text("3. 電池の最適化の設定を開く") }

            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                )
            }, modifier = Modifier.fillMaxWidth()) { Text("4. アプリの設定を開く（自動起動・バッテリーセーバー）") }

            Button(onClick = {
                Recording.start(context)
                ProbeLog.write(context, "start")
                tick++
            }, modifier = Modifier.fillMaxWidth()) { Text("5. 記録を始める") }
        }

        item {
            Text("FCM のトークン（送信スクリプトに入れる）", style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(token, fontSize = 11.sp) }
            OutlinedButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("fcm token", token))
            }) { Text("トークンをコピー") }
        }

        item {
            Text("記録", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { shareLog(context) }) { Text("CSV を共有") }
            HorizontalDivider()
        }
        items(lines) { Text(it, fontSize = 11.sp) }
    }
}

private fun shareLog(context: Context) {
    val file = ProbeLog.file(context)
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "試験の記録"))
}
