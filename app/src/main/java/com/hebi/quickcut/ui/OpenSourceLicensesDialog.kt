package com.hebi.quickcut.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hebi.quickcut.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** License texts ship in the APK and remain readable without a network connection. */
@Composable
internal fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val palette = LocalCutPalette.current
    val context = LocalContext.current
    val repository = "https://github.com/hebi10/quickcut"
    val revision = BuildConfig.SOURCE_COMMIT
    val source = if (revision.isBlank()) null else "$repository/tree/$revision"
    val guide = "$repository/blob/main/docs/BUILD_SOURCES.md"
    var names by remember { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var contents by remember { mutableStateOf("") }
    LaunchedEffect(context) {
        names = withContext(Dispatchers.IO) {
            context.assets.list("licenses").orEmpty()
                .filter { it.endsWith(".txt") || it.endsWith(".md") }
                .sortedWith(compareBy<String> { it != "NOTICE.txt" }.thenBy { it })
        }
    }
    LaunchedEffect(selected) {
        contents = ""
        selected?.let { name ->
            contents = withContext(Dispatchers.IO) {
                context.assets.open("licenses/$name").bufferedReader().use { it.readText() }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { QuickCutDialogHeading(selected ?: "오픈소스 라이선스") },
        text = {
            if (selected == null) {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionContainer {
                        Text(buildString {
                            appendLine("QuickCut ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                            appendLine("이 통합판은 GPLv3에 따라 제공됩니다.")
                            appendLine()
                            if (source != null) {
                                appendLine("이 빌드의 앱 소스")
                                appendLine(source)
                                appendLine("대응 소스 파일명")
                                appendLine("quickcut-corresponding-source-${revision.take(12)}.tar.gz")
                            } else {
                                appendLine("이 빌드에 소스 커밋 정보가 없습니다.")
                            }
                            appendLine()
                            appendLine("빌드별 대응 소스와 빌드 방법")
                            appendLine(guide)
                            append("소스 문의 시 위 버전과 괄호 안의 빌드 번호를 알려 주세요.")
                        })
                    }
                    names.forEach { name ->
                        TextButton(onClick = { selected = name }, shape = CutShape,
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(name)
                        }
                    }
                }
            } else {
                SelectionContainer {
                    val paragraphs = remember(contents) {
                        contents.splitToSequence("\n\n").flatMap { it.chunked(8_000).asSequence() }.toList()
                    }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(paragraphs) { Text(it + "\n") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = CutShape,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("닫기") }
        },
        dismissButton = {
            if (selected != null) {
                TextButton(onClick = { selected = null }, shape = CutShape,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("목록") }
            }
        },
        containerColor = palette.panel,
        shape = CutDialogShape,
    )
}
