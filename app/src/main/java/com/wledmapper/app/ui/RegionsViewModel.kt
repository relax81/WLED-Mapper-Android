package com.wledmapper.app.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wledmapper.app.R
import com.wledmapper.app.data.regions.ProjectSummary
import com.wledmapper.app.data.regions.RegionProjectStore
import com.wledmapper.app.data.wled.WledRegions
import com.wledmapper.app.data.wled.WledRepository
import com.wledmapper.app.domain.regions.PathPoint
import com.wledmapper.app.domain.regions.Region
import com.wledmapper.app.domain.regions.RegionMapper
import com.wledmapper.app.domain.regions.RegionOrder
import com.wledmapper.app.domain.regions.RegionProject
import com.wledmapper.app.domain.regions.RegionTarget
import com.wledmapper.app.text.UiText
import com.wledmapper.app.text.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class RegionTool { BRUSH, LASSO, ERASER, TAP, STRIP, LINE }

data class RegionsState(
    val projects: List<ProjectSummary> = emptyList(),
    val project: RegionProject? = null,
    val photo: Bitmap? = null,
    val showPhoto: Boolean = true,
    val selectedRegionId: Int? = null,
    val tool: RegionTool = RegionTool.BRUSH,
    val brushDp: Float = 24f,
    /** Strip mode: how many neighbors to each side are selected together with the tapped LED. */
    val stripNeighbors: Int = 3,
    val canUndo: Boolean = false,
    val loadAtBoot: Boolean = false,
) {
    val selectedRegion: Region? get() = project?.region(selectedRegionId)
}

/** State and actions of the region editor. Every change is saved right away. */
class RegionsViewModel(application: Application) : AndroidViewModel(application) {

    private val store = RegionProjectStore(application)
    private val regions = WledRegions(WledRepository())

    private val _state = MutableStateFlow(RegionsState())
    val state: StateFlow<RegionsState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<RegionProject>()

    /** Project before the current brush stroke; a stroke is one undo step. */
    private var strokeStart: RegionProject? = null

    init {
        refreshProjects()
    }

    // ------------------------------------------------------------------------------- Projects

    private fun refreshProjects() {
        viewModelScope.launch {
            val projects = store.list()
            _state.update { it.copy(projects = projects) }
        }
    }

    /** New project from the last scan. [names] are the translated default names for project and region. */
    fun createProject(scan: ScanState, projectName: String, regionName: String) {
        if (scan.detectedCount == 0) return
        val project = RegionProject(
            id = UUID.randomUUID().toString(),
            name = projectName,
            ledCount = scan.points.size,
            points = scan.points,
            aspectRatio = scan.aspectRatio.takeIf { it > 0f } ?: 1f,
            regions = listOf(Region(id = 1, name = regionName, color = PALETTE.first())),
            modifiedAt = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            store.save(project)
            store.useScanPhoto(project.id)
            show(project, store.loadPhoto(project.id))
        }
    }

    fun openProject(id: String) {
        viewModelScope.launch {
            val project = store.load(id) ?: return@launch
            show(project, store.loadPhoto(id))
        }
    }

    private fun show(project: RegionProject, photo: Bitmap?) {
        undoStack.clear()
        strokeStart = null
        _state.update {
            it.copy(
                project = project,
                photo = photo,
                selectedRegionId = project.regions.firstOrNull()?.id,
                tool = RegionTool.BRUSH,
                canUndo = false,
            )
        }
    }

    fun closeProject() {
        undoStack.clear()
        strokeStart = null
        _state.update { it.copy(project = null, photo = null, selectedRegionId = null, canUndo = false) }
        refreshProjects()
    }

    fun deleteProject(id: String) {
        viewModelScope.launch {
            store.delete(id)
            val projects = store.list()
            _state.update { it.copy(projects = projects) }
        }
    }

    fun renameProject(name: String) {
        if (name.isNotBlank()) edit { it.copy(name = name.trim()) }
    }

    /** Replaces the photo by the one of the last scan (e.g. after taking it again). */
    fun useScanPhoto(main: MainViewModel) {
        val id = _state.value.project?.id ?: return
        viewModelScope.launch {
            if (!store.useScanPhoto(id)) {
                main.showMessage(uiText(R.string.regions_msg_no_photo))
                return@launch
            }
            val photo = store.loadPhoto(id)
            _state.update { if (it.project?.id == id) it.copy(photo = photo) else it }
        }
    }

    // ------------------------------------------------------------------------------- Editing

    private fun edit(change: (RegionProject) -> RegionProject) {
        val before = _state.value.project ?: return
        val after = change(before)
        if (after == before) return
        _state.update { it.copy(project = after) }
        commit(before)
    }

    private fun commit(before: RegionProject) {
        undoStack.addLast(before)
        if (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        _state.update { it.copy(canUndo = true) }
        save()
    }

    private fun save() {
        val project = _state.value.project?.copy(modifiedAt = System.currentTimeMillis()) ?: return
        viewModelScope.launch { store.save(project) }
    }

    fun undo() {
        val previous = undoStack.removeLastOrNull() ?: return
        _state.update { st ->
            st.copy(
                // Where the project was sent to is not part of the editing history.
                project = previous.copy(targets = st.project?.targets.orEmpty()),
                canUndo = undoStack.isNotEmpty(),
                selectedRegionId = st.selectedRegionId.takeIf { previous.region(it) != null }
                    ?: previous.regions.firstOrNull()?.id,
            )
        }
        save()
    }

    fun beginStroke() {
        strokeStart = _state.value.project
    }

    fun endStroke() {
        val before = strokeStart ?: return
        strokeStart = null
        if (_state.value.project != before) commit(before)
    }

    /** A second finger came down: the stroke was meant as zoom gesture. */
    fun cancelStroke() {
        val before = strokeStart ?: return
        strokeStart = null
        _state.update { it.copy(project = before) }
    }

    /** Assigns LEDs during a stroke; the eraser removes them from any region. */
    fun paint(leds: Collection<Int>) {
        val st = _state.value
        val target = if (st.tool == RegionTool.ERASER) RegionProject.UNASSIGNED else st.selectedRegionId ?: return
        _state.update { it.copy(project = it.project?.assign(leds, target)) }
    }

    /** Single LED: into the selected region, or out of it if it already belongs there. */
    fun toggleLed(led: Int) {
        val selected = _state.value.selectedRegionId ?: return
        edit {
            it.assign(listOf(led), if (it.assignment.getOrNull(led) == selected) RegionProject.UNASSIGNED else selected)
        }
    }

    /** Strip mode: LED plus its neighbors on the strip, including those without a position. */
    fun assignAlongStrip(led: Int) {
        val selected = _state.value.selectedRegionId ?: return
        val n = _state.value.stripNeighbors
        edit { it.assign((led - n..led + n).toList(), selected) }
    }

    fun setLine(line: List<PathPoint>) {
        val selected = _state.value.selectedRegionId ?: return
        if (line.size < 2) return
        edit { p -> p.updateRegion(selected) { it.copy(order = RegionOrder.LINE, line = line) } }
    }

    fun addRegion(name: String) {
        val project = _state.value.project ?: return
        val id = (project.regions.maxOfOrNull { it.id } ?: 0) + 1
        val used = project.regions.map { it.color }
        val color = PALETTE.firstOrNull { it !in used } ?: PALETTE[id % PALETTE.size]
        edit { it.copy(regions = it.regions + Region(id, name, color)) }
        _state.update { it.copy(selectedRegionId = id) }
    }

    fun updateRegion(id: Int, name: String, color: Int) {
        edit { p -> p.updateRegion(id) { it.copy(name = name.trim().ifEmpty { it.name }, color = color) } }
    }

    fun removeRegion(id: Int) {
        edit { it.removeRegion(id) }
        _state.update { st ->
            if (st.selectedRegionId == id) st.copy(selectedRegionId = st.project?.regions?.firstOrNull()?.id) else st
        }
    }

    fun setOrder(order: RegionOrder) {
        val selected = _state.value.selectedRegionId ?: return
        edit { p -> p.updateRegion(selected) { it.copy(order = order) } }
        // Without a line this order has no effect yet, so let the user draw one right away.
        if (order == RegionOrder.LINE && _state.value.selectedRegion?.line.isNullOrEmpty()) setTool(RegionTool.LINE)
    }

    fun setReversed(reversed: Boolean) {
        val selected = _state.value.selectedRegionId ?: return
        edit { p -> p.updateRegion(selected) { it.copy(reversed = reversed) } }
    }

    fun selectRegion(id: Int) = _state.update { it.copy(selectedRegionId = id) }

    fun setTool(tool: RegionTool) = _state.update { it.copy(tool = tool) }

    fun setBrush(dp: Float) = _state.update { it.copy(brushDp = dp.coerceIn(MIN_BRUSH_DP, MAX_BRUSH_DP)) }

    fun setStripNeighbors(count: Int) = _state.update { it.copy(stripNeighbors = count.coerceIn(1, 25)) }

    fun setShowPhoto(show: Boolean) = _state.update { it.copy(showPhoto = show) }

    fun setLoadAtBoot(enabled: Boolean) = _state.update { it.copy(loadAtBoot = enabled) }

    // ------------------------------------------------------------------------------- WLED

    fun send(main: MainViewModel) {
        val project = _state.value.project ?: return
        val setup = main.setup.value
        val problem: UiText? = when {
            !setup.connected -> uiText(R.string.msg_not_connected)
            setup.ledCount != project.ledCount ->
                uiText(R.string.regions_msg_led_count, project.ledCount, setup.ledCount)
            project.ledCount > setup.maxMapCells ->
                uiText(R.string.regions_msg_too_many_leds, project.ledCount, setup.maxMapCells)
            project.assignment.all { it == RegionProject.UNASSIGNED } -> uiText(R.string.regions_msg_empty)
            else -> null
        }
        if (problem != null) {
            main.showMessage(problem)
            return
        }
        val loadAtBoot = _state.value.loadAtBoot
        val controller = setup.mac.ifEmpty { setup.host }
        main.runUpload {
            val layout = withContext(Dispatchers.Default) { RegionMapper.layout(project) }
            val target = regions.send(
                host = setup.host,
                mac = controller,
                ledCount = project.ledCount,
                maxSegments = setup.maxSegments,
                layout = layout,
                projectName = project.name,
                previous = project.targets.firstOrNull { it.mac == controller },
                loadAtBoot = loadAtBoot,
                onUploaded = { rememberTarget(project.id, it) },
            )
            uiText(R.string.regions_msg_sent, layout.segments.size, target.presetId, target.name, target.ledMapSlot)
        }
    }

    /** The project may have been edited or closed while it was being sent. */
    private suspend fun rememberTarget(projectId: String, target: RegionTarget) {
        fun RegionProject.withTarget() = copy(targets = targets.filterNot { it.mac == target.mac } + target)
        if (_state.value.project?.id == projectId) {
            _state.update { it.copy(project = it.project?.withTarget()) }
            strokeStart = strokeStart?.withTarget()
            save()
        } else {
            store.load(projectId)?.let { store.save(it.withTarget()) }
        }
    }

    companion object {
        private const val MAX_UNDO = 50

        /** Radius of the brush. */
        const val MIN_BRUSH_DP = 4f
        const val MAX_BRUSH_DP = 120f

        /** 0xRRGGBB, strong colors that LEDs reproduce well. */
        val PALETTE = listOf(
            0x00C830, 0xFFC800, 0x8B3A00, 0xFF0000, 0x0050FF, 0xFF6400,
            0x00D0FF, 0xC800FF, 0xFF0080, 0xFFFFFF, 0xFFB060, 0x80FF00,
        )
    }
}
