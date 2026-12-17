package com.cocoaprime.moment.state

/** A single ordered menu for both windows; disabled and inactive controls do not register. */
class MenuNavigator(private val model: MomentViewModel) {
    class Control(val page: Page, val key: String, val order: Int, val select: () -> Unit, val activate: () -> Unit)
    private val controls = mutableListOf<Control>()

    // The header is always composed. Library rows exist in the navigation order even
    // between lazy layout passes. A hidden row has to be revealed before activation.
    class Catalogue(val visible: (Int) -> Boolean, val reveal: () -> Unit)
    private var catalogue: Catalogue? = null

    internal class Grid(val page: Page, val columns: Int, val rows: Int, val home: Boolean, val activate: () -> Unit) {
        // Read when the corresponding selection changes. A second move within the
        // new page must not redirect an in-flight transition.
        var movement: GridStep? = null
        var pageMovement: GridStep? = null
    }
    private val cursor = GridCursor()
    internal var grid: Grid? = null
        set(value) {
            field = value
            cursor.reset()
        }

    internal fun step(step: GridStep) {
        val layout = grid?.takeIf { it.page == model.page && model.gridEnabled } ?: return
        if (layout.home != model.atHome) return
        val rows = if (layout.home) emptyList() else model.menuRows()
        val index = if (layout.home) model.homeIndex else model.gridKey?.let(model::rowIndex) ?: run {
            rows.firstOrNull()?.takeIf { it != "local" }?.let(model::selectResult)
            return
        }
        val count = if (layout.home) model.platforms.size else rows.size
        val next = cursor.move(index, count, layout.columns, layout.rows, step)
        if (next == index) return
        val size = layout.columns * layout.rows
        layout.movement = step
        if (index / size != next / size) layout.pageMovement = step
        if (layout.home) model.highlightPlatform(next) else model.selectResult(rows[next])
    }

    internal fun switchPlatform(delta: Int) {
        if (!model.gridEnabled) return
        cursor.reset()
        grid?.apply {
            movement = if (delta < 0) GridStep.LEFT else GridStep.RIGHT
            pageMovement = movement
        }
        model.switchPlatform(delta)
    }

    internal fun touch(key: String) {
        if (model.atHome || !model.gridEnabled || model.rowIndex(key) == null) return
        cursor.reset()
        grid?.movement = null
        if (key == model.gridKey) activate() else model.selectResult(key)
    }

    private var listPage: Page? = null
    fun attach(list: Catalogue) {
        catalogue = list
        listPage = model.page
    }
    fun detach(list: Catalogue) { if (catalogue === list) catalogue = null }

    private fun libraryIndex(key: String): Int? {
        if (catalogue == null || model.page != listPage) return null
        val rows = model.menuRows()
        if (key == "details" && rows.isNotEmpty()) return rows.size
        return model.rowIndex(key)
    }

    fun register(control: Control) { controls.add(control) }
    fun unregister(control: Control) { controls.remove(control) }

    /** Called after the active window has registered its currently enabled controls. */
    fun reconcileFocus() {
        val available = controls.filter { it.page == model.page }
        if (available.isEmpty() || libraryIndex(model.focusedControl()) != null ||
            available.any { it.key == model.focusedControl() }) return
        if (libraryIndex(model.defaultControl()) != null) {
            model.focusControl(model.defaultControl())
            return
        }
        val fallback = available.find { it.key == model.defaultControl() } ?: available.minBy { it.order }
        model.focusControl(fallback.key)
    }

    fun move(delta: Int) {
        val available = controls.filter { it.page == model.page }.sortedBy { it.order }
        if (available.isEmpty()) return
        val key = model.focusedControl()
        val index = available.indexOfFirst { it.key == key }
        val row = libraryIndex(key)
        val rows = model.menuRows()
        if (model.page == listPage && catalogue != null && rows.isNotEmpty() &&
            (row != null || (index == available.lastIndex && delta > 0))) {
            val target = (row ?: -1) + delta
            when {
                target < 0 -> model.focusControl(available.last().key)
                target >= rows.size -> model.focusControl("details")
                else -> model.selectResult(rows[target])
            }
            catalogue?.reveal?.invoke()
            return
        }
        val next = if (index < 0) {
            if (delta > 0) available.first() else available.last()
        } else available[(index + delta).coerceIn(0, available.lastIndex)]
        next.select()
        if (model.focusedControl() != next.key) model.focusControl(next.key)
    }

    fun activate() {
        if (model.sheet == null && grid?.page == model.page) {
            if (model.gridEnabled && grid?.home == model.atHome) grid?.activate?.invoke()
            return
        }
        val index = libraryIndex(model.focusedControl())
        if (index != null) {
            val list = catalogue ?: return
            if (!list.visible(index)) list.reveal() else model.confirm()
            return
        }
        controls.firstOrNull { it.page == model.page && it.key == model.focusedControl() }?.activate?.invoke()
    }
}
