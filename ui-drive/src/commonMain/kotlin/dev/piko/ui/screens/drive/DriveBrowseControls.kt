package dev.piko.ui.screens.drive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.piko.shared.data.GalleryOrder
import dev.piko.shared.i18n.tr
import dev.piko.shared.state.DriveBrowseOptions
import dev.piko.shared.state.GallerySession
import dev.piko.ui.components.PikoDropdownMenu

@Composable
internal fun DriveBrowseControls(options: DriveBrowseOptions, canScope: Boolean, gallery: GallerySession?) {
    val settings = options.settings ?: return
    if (!canScope && gallery == null) return
    val configured = tr("按我的设置", "My settings", "設定どおり", "내 설정 적용", "依我的設定")
    val all = tr("全部文件夹", "All folders", "すべてのフォルダー", "모든 폴더", "全部資料夾")
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (canScope) BrowseMenu(if (options.showAll) all else configured) { dismiss ->
            DropdownMenuItem(
                text = { Text(configured) },
                modifier = Modifier.semantics { selected = !options.showAll },
                onClick = {
                    dismiss()
                    options.changeFolderScope(false)
                },
            )
            DropdownMenuItem(
                text = { Text(all) },
                modifier = Modifier.semantics { selected = options.showAll },
                onClick = {
                    dismiss()
                    options.changeFolderScope(true)
                },
            )
        }
        if (gallery != null) BrowseMenu(galleryOrderLabel(settings.order)) { dismiss ->
            GalleryOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = {
                        val colors = MaterialTheme.colorScheme
                        Text(galleryOrderLabel(order), color = if (settings.order == order) colors.primary else colors.onSurface)
                    },
                    modifier = Modifier.semantics { selected = settings.order == order },
                    onClick = {
                        dismiss()
                        options.setOrder(order)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(tr("按日期分组", "Group by date", "日付でグループ化", "날짜별로 그룹화", "依日期分組")) },
                trailingIcon = { Checkbox(settings.groupByDate, onCheckedChange = null) },
                onClick = {
                    dismiss()
                    options.setDateGrouping(!settings.groupByDate)
                },
            )
        }
    }
    if (gallery?.timeOrderPending == true) {
        Text(
            tr("正在准备按时间排序", "Preparing time order", "日時順を準備中", "시간순 정렬 준비 중", "正在準備依時間排序"),
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    } else if (gallery?.timeOrderReady == true) {
        TextButton(onClick = gallery::refresh, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(tr("应用时间排序", "Apply time order", "日時順を適用", "시간순 정렬 적용", "套用時間排序"))
        }
    }
}

@Composable
private fun BrowseMenu(label: String, items: @Composable (() -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(label) }
        PikoDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            items { expanded = false }
        }
    }
}

private fun galleryOrderLabel(order: GalleryOrder): String = when (order) {
    GalleryOrder.SPREAD -> tr("分散浏览", "Mixed order", "分散表示", "분산 탐색", "分散瀏覽")
    GalleryOrder.NEWEST -> tr("最近存入优先", "Newest in drive", "新しく保存した順", "최근 저장순", "最近存入優先")
    GalleryOrder.OLDEST -> tr("最早存入优先", "Oldest in drive", "古く保存した順", "오래된 저장순", "最早存入優先")
}
