package com.wledmapper.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LinearScale
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wledmapper.app.R
import com.wledmapper.app.data.regions.ProjectSummary
import com.wledmapper.app.domain.regions.PathPoint
import com.wledmapper.app.domain.regions.Region
import com.wledmapper.app.domain.regions.RegionOrder
import com.wledmapper.app.domain.regions.RegionProject
import com.wledmapper.app.ui.AppTab
import com.wledmapper.app.ui.MainViewModel
import com.wledmapper.app.ui.RegionTool
import com.wledmapper.app.ui.RegionsState
import com.wledmapper.app.ui.RegionsViewModel
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private enum class ToolInfo(
    val tool: RegionTool,
    val icon: ImageVector,
    @StringRes val label: Int,
    @StringRes val hint: Int,
) {
    Brush(RegionTool.BRUSH, Icons.Filled.Brush, R.string.tool_brush, R.string.tool_brush_hint),
    Lasso(RegionTool.LASSO, Icons.Filled.Gesture, R.string.tool_lasso, R.string.tool_lasso_hint),
    Eraser(RegionTool.ERASER, Icons.Filled.AutoFixNormal, R.string.tool_eraser, R.string.tool_eraser_hint),
    Tap(RegionTool.TAP, Icons.Filled.TouchApp, R.string.tool_tap, R.string.tool_tap_hint),
    Strip(RegionTool.STRIP, Icons.Filled.LinearScale, R.string.tool_strip, R.string.tool_strip_hint),
    Line(RegionTool.LINE, Icons.Filled.Timeline, R.string.tool_line, R.string.tool_line_hint),
}

@StringRes
private fun orderLabel(order: RegionOrder): Int = when (order) {
    RegionOrder.BOTTOM_UP -> R.string.order_bottom_up
    RegionOrder.LEFT_RIGHT -> R.string.order_left_right
    RegionOrder.CENTER_OUT -> R.string.order_center_out
    RegionOrder.LINE -> R.string.order_line
    RegionOrder.STRIP -> R.string.order_strip
}

/** Region editor: list of the saved projects, or the opened project. */
@Composable
fun RegionsScreen(
    main: MainViewModel,
    viewModel: RegionsViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val project = state.project
    if (project == null) {
        ProjectList(main, viewModel, state.projects, modifier)
    } else {
        BackHandler { viewModel.closeProject() }
        Editor(main, viewModel, state, project, modifier)
    }
}

// --------------------------------------------------------------------------------- Project list

@Composable
private fun ProjectList(
    main: MainViewModel,
    viewModel: RegionsViewModel,
    projects: List<ProjectSummary>,
    modifier: Modifier = Modifier,
) {
    val scan by main.scan.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }
    val projectName = stringResource(R.string.regions_default_project, projects.size + 1)
    val regionName = stringResource(R.string.regions_default_region, 1)
    // Not the default locale: the language of the app may differ from the system.
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale) }
    val canCreate = scan.detectedCount > 0 && !scan.active

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.regions_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.regions_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { viewModel.createProject(scan, projectName, regionName) },
            enabled = canCreate,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Add, null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.regions_new))
        }
        if (!canCreate) {
            Text(stringResource(R.string.regions_need_scan), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { main.selectTab(AppTab.SCAN) }) { Text(stringResource(R.string.grid_go_to_scan)) }
        }
        projects.forEach { item ->
            Card(onClick = { viewModel.openProject(item.id) }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            dateFormat.format(Date(item.modifiedAt)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { deleting = item }) {
                        Icon(Icons.Filled.Delete, stringResource(R.string.action_delete))
                    }
                }
            }
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.regions_delete_project, item.name)) },
            text = { Text(stringResource(R.string.regions_delete_project_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteProject(item.id)
                    deleting = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

// --------------------------------------------------------------------------------- Editor

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(
    main: MainViewModel,
    viewModel: RegionsViewModel,
    state: RegionsState,
    project: RegionProject,
    modifier: Modifier = Modifier,
) {
    val scan by main.scan.collectAsStateWithLifecycle()
    var transform by remember(project.id) { mutableStateOf(ViewTransform()) }
    var magnified by remember(project.id) { mutableStateOf<List<Int>?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val photo = remember(state.photo) { state.photo?.asImageBitmap() }
    val visiblePhoto = photo.takeIf { state.showPhoto }

    val actions = remember(viewModel) {
        object : RegionCanvasActions {
            override fun beginStroke() = viewModel.beginStroke()
            override fun paint(leds: List<Int>) = viewModel.paint(leds)
            override fun endStroke() = viewModel.endStroke()
            override fun cancelStroke() = viewModel.cancelStroke()
            override fun drawLine(line: List<PathPoint>) = viewModel.setLine(line)
            override fun tapLeds(leds: List<Int>) {
                when {
                    viewModel.state.value.tool == RegionTool.STRIP -> viewModel.assignAlongStrip(leds.first())
                    leds.size == 1 -> viewModel.toggleLed(leds.first())
                    else -> magnified = leds
                }
            }
        }
    }

    val header = @Composable {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = viewModel::closeProject) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.regions_back))
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = stringResource(R.string.regions_rename)) { renaming = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Filled.Edit, null, Modifier.size(16.dp))
            }
            if (scan.points == project.points) {
                IconButton(onClick = { viewModel.useScanPhoto(main) }) {
                    Icon(Icons.Filled.PhotoCamera, stringResource(R.string.regions_photo_update))
                }
            }
            if (photo != null) {
                IconButton(onClick = { viewModel.setShowPhoto(!state.showPhoto) }) {
                    Icon(
                        if (state.showPhoto) Icons.Filled.HideImage else Icons.Filled.Image,
                        stringResource(if (state.showPhoto) R.string.regions_photo_hide else R.string.regions_photo_show),
                    )
                }
            }
            IconButton(onClick = { transform = ViewTransform() }, enabled = transform.scale > 1f) {
                Icon(Icons.Filled.ZoomOutMap, stringResource(R.string.regions_zoom_reset))
            }
            IconButton(onClick = viewModel::undo, enabled = state.canUndo) {
                Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.regions_undo))
            }
        }
    }
    val canvas = @Composable { canvasModifier: Modifier ->
        RegionCanvas(
            project = project,
            photo = visiblePhoto,
            selectedRegionId = state.selectedRegionId,
            tool = state.tool,
            brushDp = state.brushDp,
            transform = transform,
            onTransform = { transform = it },
            actions = actions,
            modifier = canvasModifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
        )
    }

    BoxWithConstraints(modifier) {
        if (maxWidth >= WIDE_LAYOUT_MIN_WIDTH) {
            Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    modifier = Modifier
                        .width(132.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                ) {
                    ToolInfo.entries.forEach { ToolChip(it, state.tool, viewModel, Modifier.fillMaxWidth()) }
                    ToolOptions(state, viewModel)
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    header()
                    canvas(Modifier.fillMaxWidth().weight(1f))
                }
                Column(
                    modifier = Modifier
                        .width(300.dp)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { RegionPanel(main, viewModel, state, project) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header()
                canvas(Modifier.fillMaxWidth().weight(1.3f).padding(horizontal = 8.dp))
                // Wraps instead of scrolling, so that no tool is hidden.
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) { ToolInfo.entries.forEach { ToolChip(it, state.tool, viewModel) } }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ToolOptions(state, viewModel)
                    RegionPanel(main, viewModel, state, project)
                }
            }
        }
    }

    magnified?.let { leds ->
        AlertDialog(
            onDismissRequest = { magnified = null },
            title = {
                Text(
                    stringResource(R.string.regions_magnifier, state.selectedRegion?.name.orEmpty()),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                LedMagnifier(
                    project = project,
                    photo = visiblePhoto,
                    selectedRegionId = state.selectedRegionId,
                    leds = leds,
                    onToggle = viewModel::toggleLed,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black),
                )
            },
            confirmButton = {
                TextButton(onClick = { magnified = null }) { Text(stringResource(R.string.action_close)) }
            },
        )
    }
    if (renaming) {
        NameDialog(
            title = stringResource(R.string.regions_rename),
            initialName = project.name,
            onDismiss = { renaming = false },
            onConfirm = { name, _ -> viewModel.renameProject(name) },
        )
    }
}

@Composable
private fun ToolChip(info: ToolInfo, current: RegionTool, viewModel: RegionsViewModel, modifier: Modifier = Modifier) {
    FilterChip(
        selected = info.tool == current,
        onClick = { viewModel.setTool(info.tool) },
        label = { Text(stringResource(info.label)) },
        leadingIcon = { Icon(info.icon, null, Modifier.size(18.dp)) },
        modifier = modifier,
    )
}

@Composable
private fun ToolOptions(state: RegionsState, viewModel: RegionsViewModel) {
    Column {
        Text(
            stringResource(ToolInfo.entries.first { it.tool == state.tool }.hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (state.tool) {
            RegionTool.BRUSH, RegionTool.ERASER -> LabeledSlider(
                label = stringResource(R.string.regions_brush_size),
                valueText = state.brushDp.roundToInt().toString(),
                value = state.brushDp,
                range = RegionsViewModel.MIN_BRUSH_DP..RegionsViewModel.MAX_BRUSH_DP,
                steps = 0,
                onChange = viewModel::setBrush,
            )
            RegionTool.STRIP -> LabeledSlider(
                label = stringResource(R.string.regions_neighbors),
                valueText = state.stripNeighbors.toString(),
                value = state.stripNeighbors.toFloat(),
                range = 1f..25f,
                steps = 23,
                onChange = { viewModel.setStripNeighbors(it.roundToInt()) },
            )
            else -> Unit
        }
    }
}

/** Regions, order of the selected region and sending. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegionPanel(main: MainViewModel, viewModel: RegionsViewModel, state: RegionsState, project: RegionProject) {
    val setup by main.setup.collectAsStateWithLifecycle()
    val uploading by main.uploading.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Region?>(null) }
    val newName = stringResource(R.string.regions_default_region, (project.regions.maxOfOrNull { it.id } ?: 0) + 1)

    Text(stringResource(R.string.regions_list), style = MaterialTheme.typography.titleMedium)
    project.regions.forEach { region ->
        RegionRow(
            region = region,
            ledCount = project.assignment.count { it == region.id },
            selected = region.id == state.selectedRegionId,
            onSelect = { viewModel.selectRegion(region.id) },
            onEdit = { editing = region },
        )
    }
    OutlinedButton(onClick = { viewModel.addRegion(newName) }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.regions_add))
    }
    if (project.unassignedCount > 0) {
        Text(
            pluralStringResource(R.plurals.regions_unassigned, project.unassignedCount, project.unassignedCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    state.selectedRegion?.let { region ->
        Text(stringResource(R.string.regions_order, region.name), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RegionOrder.entries.forEach { order ->
                FilterChip(
                    selected = region.order == order,
                    onClick = { viewModel.setOrder(order) },
                    label = { Text(stringResource(orderLabel(order))) },
                )
            }
        }
        SwitchRow(
            title = stringResource(R.string.regions_reverse),
            subtitle = stringResource(R.string.regions_order_hint),
            checked = region.reversed,
            onChange = viewModel::setReversed,
        )
    }

    SwitchRow(
        title = stringResource(R.string.regions_boot),
        subtitle = stringResource(R.string.regions_boot_hint),
        checked = state.loadAtBoot,
        onChange = viewModel::setLoadAtBoot,
    )
    Button(
        onClick = { viewModel.send(main) },
        enabled = setup.connected && !uploading,
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        if (uploading) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.Filled.CloudUpload, null)
        }
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (uploading) R.string.regions_sending else R.string.regions_send))
    }
    if (!setup.connected) {
        Text(stringResource(R.string.msg_connect_first), style = MaterialTheme.typography.bodySmall)
    }
    Text(
        stringResource(R.string.regions_send_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    editing?.let { region ->
        NameDialog(
            title = stringResource(R.string.regions_edit, region.name),
            initialName = region.name,
            initialColor = region.color,
            onDismiss = { editing = null },
            onConfirm = { name, color -> viewModel.updateRegion(region.id, name, color ?: region.color) },
            onDelete = { viewModel.removeRegion(region.id) },
        )
    }
}

@Composable
private fun RegionRow(region: Region, ledCount: Int, selected: Boolean, onSelect: () -> Unit, onEdit: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), shape) else Modifier)
            .clickable(onClick = onSelect)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(displayColor(region.color)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(region.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(pluralStringResource(R.plurals.regions_led_count, ledCount, ledCount), style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Filled.Edit, stringResource(R.string.regions_edit, region.name))
        }
    }
}

/** Dialog for a name and, if [initialColor] is given, a color. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NameDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String, Int?) -> Unit,
    initialColor: Int? = null,
    onDelete: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initialName) }
    var color by remember { mutableStateOf(initialColor) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.regions_name)) },
                    singleLine = true,
                )
                if (color != null) {
                    Text(stringResource(R.string.regions_color), style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RegionsViewModel.PALETTE.forEach { option ->
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(displayColor(option))
                                    .border(
                                        if (option == color) 4.dp else 1.dp,
                                        if (option == color) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        CircleShape,
                                    )
                                    .clickable { color = option },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(name, color)
                    onDismiss()
                },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = {
                        onDelete()
                        onDismiss()
                    }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}

private val WIDE_LAYOUT_MIN_WIDTH = 720.dp
