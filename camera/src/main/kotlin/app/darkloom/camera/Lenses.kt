package app.darkloom.camera

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One camera as Android lists it. Phones often list the same glass twice: the whole sensor, and only its middle. */
data class Sensor(
    val id: String,
    val focalMm: Float,
    val aperture: Float,
    val widthMm: Float,
    val heightMm: Float,
    /** The most pixels it can deliver, in its full-resolution mode if it has one. */
    val pixels: Long,
    /** In dioptres (1 / metres). 0 means the focus is fixed. */
    val closestFocus: Float,
    val isSteadied: Boolean,
    /** Whether focus distances are real distances. On some phones they are only steps. */
    val measuresFocus: Boolean = true,
) {
    /** What the focal length would be on 35 mm film, which makes lenses comparable. */
    val equivalentMm get() = focalMm * FILM_DIAGONAL_MM / hypot(widthMm, heightMm)
}

/** One physical lens. Everything about it comes from the phone, so nothing is assumed about the model. */
data class Lens(
    /** Every camera that looks through this glass. */
    val ids: Set<String>,
    /** The one of them that shows the whole view. */
    val mainId: String,
    /** The zoom at which this lens shows its whole view. 1 is the phone's standard view. */
    val zoom: Float,
    val equivalentMm: Int,
    val aperture: Float,
    val megapixels: Int,
    val closestFocus: Float,
    val isSteadied: Boolean,
    /** Whether focus distances are real distances. On some phones they are only steps. */
    val measuresFocus: Boolean = true,
) {
    val name get() = when {
        zoom < 0.8f -> "Ultra-wide"
        zoom < 1.3f -> "Main"
        else -> "Telephoto"
    }

    val label get() = "$name, $equivalentMm mm, f/%.1f, $megapixels MP".format(aperture)
}

/** The lenses behind one camera, widest first. [standard] is the view the phone calls 1x. */
fun lensesOf(sensors: List<Sensor>, standard: Sensor): List<Lens> =
    sensors.groupBy { it.focalMm to it.aperture }.values.map { same ->
        val whole = same.minBy { it.equivalentMm }
        Lens(
            ids = same.map { it.id }.toSet(),
            mainId = whole.id,
            zoom = whole.equivalentMm / standard.equivalentMm,
            equivalentMm = whole.equivalentMm.roundToInt(),
            aperture = whole.aperture,
            megapixels = (same.maxOf { it.pixels } / 1e6).roundToInt(),
            closestFocus = whole.closestFocus,
            isSteadied = same.any { it.isSteadied },
            measuresFocus = whole.measuresFocus,
        )
    }.sortedBy { it.zoom }

/**
 * Zoom steps to offer as buttons: the widest view, 1x, each telephoto lens, and round steps between.
 * A telephoto step is a whole number at or just past the lens's own view, so that the lens is in use there.
 */
fun zoomSteps(min: Float, max: Float, lenses: List<Lens> = emptyList()): List<Float> {
    val telephoto = lenses.filter { it.zoom >= 1.3f }.map { ceil(it.zoom * 0.97f) }
    val round = if (telephoto.isEmpty()) listOf(2f, 5f, 10f) else listOf(2f, 10f)
    val between = round.filter { step -> telephoto.none { maxOf(it, step) / minOf(it, step) < 1.4f } }
    return buildList {
        if (min < 0.95f) add(min)
        add(1f)
        addAll((telephoto + between).distinct().sorted().filter { it <= max })
    }
}

/** Whether zooming from one ratio to another may make [current] hand over to another lens. */
fun mayChangeLens(from: Float, to: Float, current: Lens, lenses: List<Lens>): Boolean {
    val place = lenses.indexOf(current)
    val longer = lenses.getOrNull(place + 1)
    return if (to >= from) longer != null && to * 1.15f >= longer.zoom else place > 0 && to * 0.87f < current.zoom
}

/** The lens to open for a RAW photo at this zoom. It has to show at least that view, because RAW cannot be enlarged. */
fun lensAt(zoom: Float, lenses: List<Lens>): Lens? = lenses.lastOrNull { it.zoom <= zoom * 1.02f } ?: lenses.firstOrNull()

private const val FILM_DIAGONAL_MM = 43.27f
