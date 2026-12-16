package com.skyradar.wear.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import com.skyradar.wear.Link
import com.skyradar.wear.RadarState
import com.skyradar.wear.RouteInfo
import com.skyradar.wear.TrackSnapshot
import com.skyradar.wear.Units
import com.skyradar.wear.data.AirportDb
import com.skyradar.wear.geo.LatLon
import com.skyradar.wear.geo.deadReckon
import com.skyradar.wear.geo.rangeBearing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Screen positions of the contacts drawn in the last frame, for tap hit-testing. */
class HitList {
    private var xs = FloatArray(128)
    private var ys = FloatArray(128)
    private var ids = arrayOfNulls<String>(128)
    private var n = 0

    fun reset() {
        n = 0
    }

    fun add(x: Float, y: Float, id: String) {
        if (n == xs.size) {
            xs = xs.copyOf(n * 2)
            ys = ys.copyOf(n * 2)
            ids = ids.copyOf(n * 2)
        }
        xs[n] = x
        ys[n] = y
        ids[n] = id
        n++
    }

    fun nearest(x: Float, y: Float, maxDist: Float): String? {
        var best: String? = null
        var bestD = maxDist * maxDist
        for (i in 0 until n) {
            val dx = xs[i] - x
            val dy = ys[i] - y
            val d = dx * dx + dy * dy
            if (d <= bestD) {
                bestD = d
                best = ids[i]
            }
        }
        return best
    }
}

/**
 * Draws a PPI (plan position indicator) scope, north up, with android.graphics so the
 * 60 fps loop allocates almost nothing.
 *
 * Geometry scales with the screen ([u] = 1 px on a 466 px watch). All text uses one size,
 * [tSize] in px, which the caller derives from sp so it follows the system font scale.
 */
class RadarPainter {

    private val green = 0xFF3CFF6E.toInt()
    private val amber = 0xFFFFB627.toInt()
    private val red = 0xFFFF4545.toInt()
    private val white = 0xFFE6FFEC.toInt()
    /** Map overlay (airports): a different hue so it never reads as a contact. */
    private val cyan = 0xFF5FD7E8.toInt()
    /** Ground stations (tower / site-monitor beacons): visible, but clearly not aircraft. */
    private val magenta = 0xFFE36BFF.toInt()

    // airports within range, projected; recomputed only when centre, range or layout change
    private var apDb: AirportDb? = null
    private var apCenter: LatLon? = null
    private var apRangeKey = -1
    private var apScopeR = -1f
    private var apN = 0
    private var apX = FloatArray(64)
    private var apY = FloatArray(64)
    private var apIdx = IntArray(64)
    private val apRects = ArrayList<RectF>()
    private var apRectsUsed = 0

    private val mono: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = mono }
    private val scopePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val scopeClip = Path()
    private val glyph = Path()
    private val bracket = FloatArray(16)
    private val rb = DoubleArray(2)
    private val pos = DoubleArray(2)
    private val labelRects = ArrayList<RectF>()
    private var labelsUsed = 0
    private val tmpRect = RectF()
    private var dash: DashPathEffect? = null
    private val detailLines = ArrayList<String>(10)
    private val detailColors = ArrayList<Int>(10)

    // layout, recomputed when the canvas size or text size changes
    private var lastW = -1f
    private var lastH = -1f
    private var lastT = -1f
    private var cx = 0f
    private var cy = 0f
    private var outerR = 0f
    private var scopeR = 0f
    private var labelR = 0f
    private var u = 1f
    /** Expanded view and settings menu text (from sp). */
    private var tSize = 12f
    /** Aircraft tag text. */
    private var tagSize = 20.7f
    private val tickSin = FloatArray(72)
    private val tickCos = FloatArray(72)

    private var hudTopY = 0f
    private var hudBottomY = 0f
    private val hudTopRect = RectF()
    private val hudBottomRect = RectF()

    /**
     * When each contact became eligible to be shown on this scope (elapsedRealtime). A contact
     * only appears once the beam sweeps over it after that moment. Cleared whenever the picture
     * restarts (first frame, back from background, range or unit change), so the scope repaints
     * contact by contact under the beam, never all at once.
     */
    private val eligibleSince = HashMap<String, Long>()
    private var lastFrameNow = 0L
    private var lastRangeKey = -1
    private var lastTracks: List<TrackSnapshot>? = null
    private var rangeChangedAt = Long.MIN_VALUE / 2

    /** Tap target around the range readout. */
    val rangeHitRect = RectF()

    // settings menu
    private val menuRows = Array(MENU_ROWS) { RectF() }
    private val menuDone = RectF()
    private var menuTitleY = 0f
    private val segRect = RectF()
    private var startedAt = -1L

    // ground clutter: fixed returns near the antenna that the beam lights up
    private val clutterCount = 80
    private val clutterR = FloatArray(clutterCount)
    private val clutterA = FloatArray(clutterCount)
    private val clutterW = FloatArray(clutterCount)

    private val clockFormat = SimpleDateFormat("HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private var clockSecond = -1L
    private var clockText = ""
    private var ringLabelKey = -1
    private val ringLabels = arrayOf("", "", "")

    init {
        val rnd = Random(7)
        for (i in 0 until clutterCount) {
            clutterR[i] = min(0.28f, abs(rnd.nextGaussian().toFloat()) * 0.09f + 0.01f)
            clutterA[i] = rnd.nextFloat() * 360f
            clutterW[i] = 0.3f + 0.7f * rnd.nextFloat()
        }
    }

    private fun layout(w: Float, h: Float, t: Float) {
        lastW = w
        lastH = h
        lastT = t
        tSize = t
        cx = w / 2f
        cy = h / 2f
        outerR = min(w, h) / 2f
        u = outerR / 233f
        // Bezel band: tick marks plus one line of bearing labels.
        scopeR = outerR - 34f * u
        labelR = scopeR + 22f * u
        tagSize = TAG_SIZE_U * u

        scopePaint.shader = RadialGradient(
            cx, cy, scopeR,
            intArrayOf(0xFF072A12.toInt(), 0xFF03170A.toInt(), 0xFF010804.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        // Bright at the leading edge (position 1.0), fading over the trailing ~70 degrees.
        sweepPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(withAlpha(green, 0), withAlpha(green, 0), withAlpha(green, 22), withAlpha(green, 110)),
            floatArrayOf(0f, 0.80f, 0.93f, 1f),
        )
        scopeClip.reset()
        scopeClip.addCircle(cx, cy, scopeR, Path.Direction.CW)
        dash = DashPathEffect(floatArrayOf(3f * u, 5f * u), 0f)
        for (i in 0 until 72) {
            val a = Math.toRadians(i * 5.0)
            tickSin[i] = sin(a).toFloat()
            tickCos[i] = cos(a).toFloat()
        }

        hudTopY = cy - scopeR * 0.80f
        hudBottomY = cy + scopeR * 0.74f
        rangeHitRect.set(cx - 70f * u, hudTopY - 30f * u, cx + 70f * u, hudTopY + 24f * u)
        hudTopRect.set(cx - 68f * u, hudTopY - 16f * u, cx + 68f * u, hudTopY + 24f * u)
        hudBottomRect.set(cx - 50f * u, hudBottomY - 15f * u, cx + 50f * u, hudBottomY + 24f * u)

        val rowW = scopeR * 1.5f
        val rowH = 1.55f * t
        val step = 1.75f * t
        for (i in 0 until MENU_ROWS) {
            val yc = cy + (i - (MENU_ROWS - 1) / 2f) * step
            menuRows[i].set(cx - rowW / 2f, yc - rowH / 2f, cx + rowW / 2f, yc + rowH / 2f)
        }
        menuTitleY = menuRows[0].top - 0.55f * t
        val doneTop = menuRows[MENU_ROWS - 1].bottom + 0.6f * t
        menuDone.set(cx - 2.2f * t, doneTop, cx + 2.2f * t, doneTop + 1.5f * t)
    }

    /** Which settings-menu control is at (x, y): a MENU_* constant. */
    fun menuHit(x: Float, y: Float): Int {
        for (i in 0 until MENU_ROWS) if (menuRows[i].contains(x, y)) return i
        return if (menuDone.contains(x, y)) MENU_DONE else MENU_OUTSIDE
    }

    fun draw(
        c: Canvas,
        w: Float,
        h: Float,
        s: RadarState,
        now: Long,
        frameMs: Long,
        wallNow: Long,
        hits: HitList,
        textPx: Float,
        showDetails: Boolean,
        showHoldHint: Boolean,
        /** Where real north is on screen (clockwise degrees from the top), or NaN for no marker. */
        northOnScreenDeg: Float = Float.NaN,
    ) {
        if (w != lastW || h != lastH || textPx != lastT) layout(w, h, textPx)
        updateEligibility(s, now)
        hits.reset()
        // Data blocks must not cover the HUD readouts.
        labelsUsed = 0
        claimLabelSpace(hudTopRect)
        claimLabelSpace(hudBottomRect)

        c.drawColor(Color.BLACK)
        c.drawCircle(cx, cy, scopeR, scopePaint)

        val sweepDeg = (frameMs % SWEEP_MS).toFloat() / SWEEP_MS * 360f

        drawGrid(c, s)
        drawBezel(c)
        drawAirports(c, s)
        drawClutter(c, sweepDeg)
        drawSweep(c, sweepDeg)

        var count = 0
        var hostiles = 0
        var selected: TrackSnapshot? = null
        var selX = 0f
        var selY = 0f
        val center = s.center
        if (center != null) {
            c.save()
            c.clipPath(scopeClip)
            for (t in s.tracks) {
                if (!drawTarget(c, t, s, center, now, frameMs, sweepDeg, hits)) continue
                if (!t.ac.isGroundStation) count++
                if (t.ac.military) hostiles++
                if (t.ac.hex == s.selectedHex) {
                    selected = t
                    selX = lastX
                    selY = lastY
                }
            }
            c.restore()
        }

        drawOwnship(c)
        if (!northOnScreenDeg.isNaN()) drawNorthMarker(c, northOnScreenDeg)
        drawHud(c, s, count, hostiles, now, wallNow, frameMs, showHoldHint)
        if (s.menuOpen) {
            drawMenu(c, s)
        } else if (showDetails && center != null) {
            // The selected contact may be momentarily off-scope (unpainted); show its data anyway.
            val t = selected ?: s.selected
            if (t != null) drawDetails(c, t, s, center, now, if (selected != null) selX else Float.NaN, selY)
        }
    }

    // ---------------------------------------------------------------- static scope furniture

    private fun drawGrid(c: Canvas, s: RadarState) {
        line.pathEffect = null
        line.strokeWidth = 1f * u
        line.color = withAlpha(green, 55)
        c.drawLine(cx, cy - scopeR, cx, cy + scopeR, line)
        c.drawLine(cx - scopeR, cy, cx + scopeR, cy, line)
        line.color = withAlpha(green, 24)
        val d = scopeR * 0.7071f
        c.drawLine(cx - d, cy - d, cx + d, cy + d, line)
        c.drawLine(cx - d, cy + d, cx + d, cy - d, line)

        for (i in 1..4) {
            val outer = i == 4
            line.color = withAlpha(green, if (outer) 170 else 70)
            line.strokeWidth = (if (outer) 1.8f else 1f) * u
            c.drawCircle(cx, cy, scopeR * i / 4f, line)
        }

        if (ringLabelKey != s.rangeKey) {
            ringLabelKey = s.rangeKey
            for (i in 1..3) ringLabels[i - 1] = fmtRange(s.rangeValue * i / 4f)
        }
        text.textAlign = Paint.Align.LEFT
        text.textSize = 8.5f * u
        text.color = withAlpha(green, 120)
        for (i in 1..3) c.drawText(ringLabels[i - 1], cx + scopeR * i / 4f + 2f * u, cy - 3f * u, text)
    }

    private fun drawBezel(c: Canvas) {
        val r0 = scopeR + 3f * u
        for (i in 0 until 72) {
            val deg = i * 5
            val major = deg % 30 == 0
            val len = when {
                major -> 9f
                deg % 10 == 0 -> 6f
                else -> 3f
            } * u
            line.strokeWidth = (if (major) 1.6f else 1f) * u
            line.color = withAlpha(green, if (major) 200 else 110)
            val sx = tickSin[i]
            val sy = -tickCos[i]
            c.drawLine(cx + sx * r0, cy + sy * r0, cx + sx * (r0 + len), cy + sy * (r0 + len), line)
        }
        text.textAlign = Paint.Align.CENTER
        text.textSize = 11f * u
        for (k in 0 until 12) {
            val i = k * 6
            val cardinal = k % 3 == 0
            text.color = if (cardinal) green else withAlpha(green, 150)
            c.drawText(BEZEL_LABELS[k], cx + tickSin[i] * labelR, cy - tickCos[i] * labelR + text.textSize * 0.36f, text)
        }
    }

    /** Airports as a static map layer: ring + IATA code, large airports first and bigger. */
    private fun drawAirports(c: Canvas, s: RadarState) {
        val db = s.airports ?: return
        val center = s.center ?: return
        if (db !== apDb || center != apCenter || s.rangeKey != apRangeKey || scopeR != apScopeR) {
            apDb = db
            apCenter = center
            apRangeKey = s.rangeKey
            apScopeR = scopeR
            projectAirports(db, center, s.rangeNm)
        }
        if (apN == 0) return

        c.save()
        c.clipPath(scopeClip)
        // Labels avoid each other and the HUD; aircraft tags may overlap them.
        apRectsUsed = 0
        claimAirportSpace(hudTopRect)
        claimAirportSpace(hudBottomRect)
        text.textAlign = Paint.Align.LEFT
        text.textSize = AIRPORT_LABEL_U * u
        line.pathEffect = null
        for (k in 0 until apN) {
            val i = apIdx[k]
            val x = apX[k]
            val y = apY[k]
            val large = db.large[i]
            val r = (if (large) 5f else 3.8f) * u
            line.color = withAlpha(cyan, if (large) 210 else 150)
            line.strokeWidth = 1.3f * u
            c.drawCircle(x, y, r, line)
            fill.color = withAlpha(cyan, if (large) 210 else 150)
            c.drawCircle(x, y, 1.1f * u, fill)

            val label = db.code[i]
            val lx = x + r + 2f * u
            val ly = y + 0.36f * text.textSize
            tmpRect.set(lx, ly - 0.8f * text.textSize, lx + text.measureText(label), ly + 0.2f * text.textSize)
            if (claimAirportSpace(tmpRect)) {
                text.color = withAlpha(cyan, if (large) 200 else 140)
                c.drawText(label, lx, ly, text)
            }
        }
        c.restore()
    }

    private fun projectAirports(db: AirportDb, center: LatLon, rangeNm: Double) {
        apN = 0
        val pxPerNm = scopeR / rangeNm
        for (i in 0 until db.size) {
            // Cheap latitude prefilter before the great-circle maths (1 deg lat = 60 NM).
            if (abs(db.lat[i] - center.lat) * 60.0 > rangeNm) continue
            rangeBearing(center.lat, center.lon, db.lat[i], db.lon[i], pos)
            if (pos[0] > rangeNm) continue
            if (apN == apX.size) {
                apX = apX.copyOf(apN * 2)
                apY = apY.copyOf(apN * 2)
                apIdx = apIdx.copyOf(apN * 2)
            }
            val b = Math.toRadians(pos[1])
            apX[apN] = cx + (sin(b) * pos[0] * pxPerNm).toFloat()
            apY[apN] = cy - (cos(b) * pos[0] * pxPerNm).toFloat()
            apIdx[apN] = i
            apN++
        }
    }

    private fun claimAirportSpace(r: RectF): Boolean {
        for (i in 0 until apRectsUsed) if (RectF.intersects(apRects[i], r)) return false
        if (apRectsUsed == apRects.size) apRects.add(RectF())
        apRects[apRectsUsed++].set(r)
        return true
    }

    private fun drawClutter(c: Canvas, sweepDeg: Float) {
        for (i in 0 until clutterCount) {
            val since = behindBeam(sweepDeg, clutterA[i])
            val k = exp(-since / 700f)
            if (k < 0.04f) continue
            fill.color = withAlpha(green, (k * 120f * clutterW[i]).toInt())
            val a = Math.toRadians(clutterA[i].toDouble())
            val r = clutterR[i] * scopeR
            c.drawCircle(cx + (sin(a) * r).toFloat(), cy - (cos(a) * r).toFloat(), 1.2f * u, fill)
        }
    }

    private fun drawSweep(c: Canvas, sweepDeg: Float) {
        c.save()
        // SweepGradient's 0 is at 3 o'clock; rotate so its leading edge sits on the beam.
        c.rotate(sweepDeg - 90f, cx, cy)
        c.drawCircle(cx, cy, scopeR, sweepPaint)
        c.restore()

        val a = Math.toRadians(sweepDeg.toDouble())
        val ex = cx + (sin(a) * scopeR).toFloat()
        val ey = cy - (cos(a) * scopeR).toFloat()
        line.pathEffect = null
        line.color = withAlpha(green, 50)
        line.strokeWidth = 6f * u
        c.drawLine(cx, cy, ex, ey, line)
        line.color = withAlpha(green, 235)
        line.strokeWidth = 1.6f * u
        c.drawLine(cx, cy, ex, ey, line)
    }

    /**
     * White marker on the bezel pointing at real north, from the device compass: the scope is
     * drawn north-up, so this shows how to turn it to match the world around you.
     */
    private fun drawNorthMarker(c: Canvas, screenDeg: Float) {
        val a = Math.toRadians(screenDeg.toDouble())
        val dx = sin(a).toFloat()
        val dy = -cos(a).toFloat()
        val px = -dy // perpendicular, for the triangle's base
        val py = dx
        val tipR = scopeR - 3f * u
        val baseR = scopeR + 15f * u
        val half = 8f * u
        glyph.reset()
        glyph.moveTo(cx + dx * tipR, cy + dy * tipR)
        glyph.lineTo(cx + dx * baseR + px * half, cy + dy * baseR + py * half)
        glyph.lineTo(cx + dx * baseR - px * half, cy + dy * baseR - py * half)
        glyph.close()
        // Dark outline so it stays visible over the green ticks and labels.
        line.pathEffect = null
        line.color = 0xCC000000.toInt()
        line.strokeWidth = 3f * u
        c.drawPath(glyph, line)
        fill.color = Color.WHITE
        c.drawPath(glyph, fill)

        text.textAlign = Paint.Align.CENTER
        text.textSize = 13f * u
        text.color = Color.WHITE
        val lr = scopeR - 15f * u
        c.drawText("N", cx + dx * lr, cy + dy * lr + 0.36f * text.textSize, text)
    }

    private fun drawOwnship(c: Canvas) {
        line.pathEffect = null
        line.color = green
        line.strokeWidth = 1.4f * u
        val k = 5f * u
        c.drawLine(cx - k, cy, cx + k, cy, line)
        c.drawLine(cx, cy - k, cx, cy + k, line)
        c.drawCircle(cx, cy, 2.5f * u, line)
    }

    // ---------------------------------------------------------------- contacts

    private var lastX = 0f
    private var lastY = 0f

    /** Draws one contact. Returns false if it isn't on the scope this frame; else its position is in lastX/lastY. */
    private fun drawTarget(
        c: Canvas,
        t: TrackSnapshot,
        s: RadarState,
        center: LatLon,
        now: Long,
        frameMs: Long,
        sweepDeg: Float,
        hits: HitList,
    ): Boolean {
        val a = t.ac
        if (now - t.fetchedAt > STALE_MS) return false
        val range = s.rangeNm

        // Where is it now, and how long ago did the beam pass over that bearing?
        project(t, now, center)
        if (rb[0] > range * 1.02) {
            // Off the scope: if it comes back in, it has to be painted again first.
            eligibleSince.remove(a.hex)
            return false
        }
        val since = behindBeam(sweepDeg, rb[1].toFloat())
        val paintedAt = now - since.toLong()
        // Nothing shows until the beam has swept over it since it became visible.
        val eligible = eligibleSince.getOrPut(a.hex) { now }
        if (paintedAt < eligible) return false

        // Plot it where it was when painted, like a phosphor that holds the last return.
        project(t, paintedAt, center)
        val pxPerNm = scopeR / range
        val b = Math.toRadians(rb[1])
        val x = cx + (sin(b) * rb[0] * pxPerNm).toFloat()
        val y = cy - (cos(b) * rb[0] * pxPerNm).toFloat()

        val k = 0.30f + 0.70f * exp(-since / 1500f)
        val alpha = (k * 255f).toInt()
        val base = colorFor(t)
        val isSelected = a.hex == s.selectedHex
        val station = a.isGroundStation

        // history trail (stations don't move)
        val h = if (station) emptyList() else t.history
        for (i in h.indices) {
            rangeBearing(center.lat, center.lon, h[i].lat, h[i].lon, pos)
            val hb = Math.toRadians(pos[1])
            val hx = cx + (sin(hb) * pos[0] * pxPerNm).toFloat()
            val hy = cy - (cos(hb) * pos[0] * pxPerNm).toFloat()
            fill.color = withAlpha(base, (alpha * (0.12f + 0.45f * (i + 1) / h.size)).toInt())
            c.drawCircle(hx, hy, 1.4f * u, fill)
        }

        // velocity leader: where it will be in one minute
        val gs = a.groundSpeedKt
        val trk = a.trackDeg
        if (!station && !a.onGround && gs != null && trk != null && gs > 30.0) {
            val len = (gs / 60.0 * pxPerNm).toFloat().coerceIn(5f * u, 44f * u)
            val tr = Math.toRadians(trk)
            line.pathEffect = null
            line.color = withAlpha(base, (alpha * 0.85f).toInt())
            line.strokeWidth = 1.2f * u
            c.drawLine(x, y, x + (sin(tr) * len).toFloat(), y - (cos(tr) * len).toFloat(), line)
        }

        // phosphor bloom, brightest right after the beam passes
        fill.color = withAlpha(base, (k * k * 70f).toInt())
        c.drawCircle(x, y, (5f + 5f * k) * u, fill)

        fill.color = withAlpha(base, alpha)
        when {
            station -> {
                // Hollow triangle: a fixed emitter, not a contact symbol.
                val d = 5f * u
                glyph.reset()
                glyph.moveTo(x, y - d)
                glyph.lineTo(x + d, y + d * 0.8f)
                glyph.lineTo(x - d, y + d * 0.8f)
                glyph.close()
                line.pathEffect = null
                line.color = withAlpha(base, max(alpha, 170))
                line.strokeWidth = 1.5f * u
                c.drawPath(glyph, line)
            }
            a.military -> {
                // Hostile: diamond (NATO-style), in red.
                val d = 4.5f * u
                glyph.reset()
                glyph.moveTo(x, y - d)
                glyph.lineTo(x + d, y)
                glyph.lineTo(x, y + d)
                glyph.lineTo(x - d, y)
                glyph.close()
                c.drawPath(glyph, fill)
            }
            a.onGround -> {
                fill.color = withAlpha(base, (alpha * 0.6f).toInt())
                c.drawCircle(x, y, 1.8f * u, fill)
            }
            else -> {
                val d = 2.4f * u
                c.drawRect(x - d, y - d, x + d, y + d, fill)
            }
        }
        if (a.military) {
            // Red beacon: a ring that keeps pulsing outward from the contact, at full strength
            // even while the blip itself fades between sweeps.
            val phase = (frameMs % BEACON_MS).toFloat() / BEACON_MS
            line.pathEffect = null
            line.color = withAlpha(red, ((1f - phase) * 230f).toInt())
            line.strokeWidth = 1.6f * u
            c.drawCircle(x, y, (5f + 17f * phase) * u, line)
        }
        if (a.emergency && (frameMs / 350) % 2 == 0L) {
            line.color = amber
            line.strokeWidth = 1.5f * u
            c.drawCircle(x, y, 9f * u, line)
        }

        if (isSelected) drawLock(c, x, y)

        // data block: callsign over altitude (stations: callsign only)
        if (isSelected || (s.showLabels && (station || !a.onGround))) {
            text.textAlign = Paint.Align.LEFT
            text.textSize = tagSize
            val lx = x + 7f * u
            val ly = y - 0.15f * tagSize
            val altText = if (station) "" else if (s.altMeters) t.altLabelM else t.altLabelFt
            val tw = max(text.measureText(a.callsign), text.measureText(altText))
            val bottom = if (station) ly + 0.25f * tagSize else ly + 1.3f * tagSize
            tmpRect.set(lx, ly - 0.85f * tagSize, lx + tw, bottom)
            if (isSelected || claimLabelSpace(tmpRect)) {
                text.color = withAlpha(if (isSelected) white else base, max(alpha, 150))
                c.drawText(a.callsign, lx, ly, text)
                if (altText.isNotEmpty()) {
                    text.color = withAlpha(base, max((alpha * 0.85f).toInt(), 120))
                    c.drawText(altText, lx, ly + 1.05f * tagSize, text)
                }
            }
        }

        hits.add(x, y, a.hex)
        lastX = x
        lastY = y
        return true
    }

    private fun drawLock(c: Canvas, x: Float, y: Float) {
        line.color = withAlpha(white, 110)
        line.strokeWidth = 1f * u
        line.pathEffect = dash
        c.drawLine(cx, cy, x, y, line)
        line.pathEffect = null

        val b = 9f * u
        val k = 4f * u
        val v = bracket
        // four L-shaped corners
        v[0] = x - b; v[1] = y - b; v[2] = x - b + k; v[3] = y - b
        v[4] = x - b; v[5] = y - b; v[6] = x - b; v[7] = y - b + k
        v[8] = x + b; v[9] = y + b; v[10] = x + b - k; v[11] = y + b
        v[12] = x + b; v[13] = y + b; v[14] = x + b; v[15] = y + b - k
        line.color = white
        line.strokeWidth = 1.5f * u
        c.drawLines(v, line)
        v[0] = x + b; v[1] = y - b; v[2] = x + b - k; v[3] = y - b
        v[4] = x + b; v[5] = y - b; v[6] = x + b; v[7] = y - b + k
        v[8] = x - b; v[9] = y + b; v[10] = x - b + k; v[11] = y + b
        v[12] = x - b; v[13] = y + b; v[14] = x - b; v[15] = y + b - k
        c.drawLines(v, line)
    }

    private fun updateEligibility(s: RadarState, now: Long) {
        val key = s.rangeKey
        if (key != lastRangeKey && lastRangeKey != -1) rangeChangedAt = now
        // A gap between frames means the screen was off or the app was in the background.
        if (now - lastFrameNow > 1_000L || key != lastRangeKey) eligibleSince.clear()
        lastFrameNow = now
        lastRangeKey = key
        if (s.tracks !== lastTracks) {
            lastTracks = s.tracks
            if (eligibleSince.isNotEmpty()) {
                val live = HashSet<String>(s.tracks.size * 2)
                for (t in s.tracks) live += t.ac.hex
                eligibleSince.keys.retainAll(live)
            }
        }
    }

    private fun claimLabelSpace(r: RectF): Boolean {
        for (i in 0 until labelsUsed) if (RectF.intersects(labelRects[i], r)) return false
        if (labelsUsed == labelRects.size) labelRects.add(RectF())
        labelRects[labelsUsed++].set(r)
        return true
    }

    /** Range/bearing from the scope centre to the track's dead-reckoned position at [at], into [rb]. */
    private fun project(t: TrackSnapshot, at: Long, center: LatLon) {
        val a = t.ac
        var lat = a.lat
        var lon = a.lon
        val gs = a.groundSpeedKt
        val trk = a.trackDeg
        if (!a.onGround && gs != null && trk != null && gs > 0.0) {
            val age = ((at - t.fetchedAt) / 1000.0 + a.positionAgeSec).coerceIn(0.0, MAX_EXTRAPOLATE_S)
            deadReckon(lat, lon, gs, trk, age, pos)
            lat = pos[0]
            lon = pos[1]
        }
        rangeBearing(center.lat, center.lon, lat, lon, rb)
    }

    private fun colorFor(t: TrackSnapshot): Int = when {
        t.ac.isGroundStation -> magenta
        t.ac.emergency -> amber
        t.ac.military -> red
        else -> green
    }

    // ---------------------------------------------------------------- HUD

    private fun drawHud(
        c: Canvas,
        s: RadarState,
        count: Int,
        hostiles: Int,
        now: Long,
        wallNow: Long,
        frameMs: Long,
        showHoldHint: Boolean,
    ) {
        text.textAlign = Paint.Align.CENTER

        val ry = hudTopY
        val rangeText = "RNG ${s.rangeValue}${s.rangeUnit}"
        // HUD readouts are 1.6x the first build's sizes.
        if (now - rangeChangedAt < RANGE_FLASH_MS) {
            // Just zoomed: boxed, bright readout so the new range reads at a glance.
            text.textSize = 20.8f * u
            text.color = white
            val half = text.measureText(rangeText) / 2f + 6f * u
            tmpRect.set(cx - half, ry - 19f * u, cx + half, ry + 5f * u)
            fill.color = 0xCC000000.toInt()
            c.drawRect(tmpRect, fill)
            line.pathEffect = null
            line.color = green
            line.strokeWidth = 1.2f * u
            c.drawRect(tmpRect, line)
        } else {
            text.textSize = 19.2f * u
            text.color = green
        }
        c.drawText(rangeText, cx, ry, text)
        text.textSize = 15.2f * u
        val tgt = String.format(Locale.US, "TGT %02d", count)
        if (hostiles > 0) {
            // "TGT 12  HOS 01": hostile (military) count in red next to the target count.
            val hos = String.format(Locale.US, "  HOS %02d", hostiles)
            val w1 = text.measureText(tgt)
            val x0 = cx - (w1 + text.measureText(hos)) / 2f
            text.textAlign = Paint.Align.LEFT
            text.color = withAlpha(green, 170)
            c.drawText(tgt, x0, ry + 19.2f * u, text)
            text.color = red
            c.drawText(hos, x0 + w1, ry + 19.2f * u, text)
            text.textAlign = Paint.Align.CENTER
        } else {
            text.color = withAlpha(green, 170)
            c.drawText(tgt, cx, ry + 19.2f * u, text)
        }

        val blinkOn = (frameMs / 500) % 2 == 0L
        val by = hudBottomY
        text.textSize = 16f * u
        when (s.link) {
            Link.LIVE -> {
                text.color = green
                c.drawText("● LIVE", cx, by, text) // the feed's name is under the settings panel
            }
            Link.LOST -> {
                text.color = if (blinkOn) red else withAlpha(red, 90)
                c.drawText("NO LINK", cx, by, text)
            }
            Link.STANDBY -> {
                text.color = amber
                c.drawText("STBY", cx, by, text)
            }
        }
        val sec = wallNow / 1000
        if (sec != clockSecond) {
            clockSecond = sec
            clockText = clockFormat.format(Date(wallNow))
        }
        text.textSize = 15.2f * u
        text.color = withAlpha(green, 150)
        c.drawText(clockText, cx, by + 19.2f * u, text)

        if (startedAt < 0) startedAt = now
        if (showHoldHint && now - startedAt < HINT_MS && !s.menuOpen) {
            text.textSize = 9f * u
            text.color = withAlpha(amber, 220)
            c.drawText("HOLD FOR SETTINGS", cx, by - 20f * u, text)
        }

        if (s.center == null) {
            text.textSize = 12f * u
            if (s.locationDenied) {
                text.color = red
                c.drawText("LOCATION", cx, cy - 18f * u, text)
                c.drawText("PERMISSION OFF", cx, cy + 30f * u, text)
            } else {
                text.color = if (blinkOn) amber else withAlpha(amber, 80)
                c.drawText("ACQUIRING", cx, cy - 18f * u, text)
                c.drawText("POSITION", cx, cy + 30f * u, text)
            }
        }
    }

    // ---------------------------------------------------------------- expanded view

    /** Full-screen data page for the selected contact, over the dimmed scope. */
    private fun drawDetails(c: Canvas, t: TrackSnapshot, s: RadarState, center: LatLon, now: Long, tx: Float, ty: Float) {
        val a = t.ac
        project(t, now, center)
        val dist = rb[0]
        val brg = rb[1]
        val base = colorFor(t)
        val dim = withAlpha(base, 185)

        fill.color = 0xD6000000.toInt()
        c.drawCircle(cx, cy, outerR, fill)
        if (!tx.isNaN()) drawLock(c, tx, ty) // keep the target marked under the page

        detailLines.clear()
        detailColors.clear()
        fun add(str: String, color: Int) {
            detailLines += str
            detailColors += color
        }

        add(listOfNotNull(a.callsign, a.typeCode).joinToString("  "), white)

        if (a.isGroundStation) {
            add("GROUND STATION", base)
            add("NOT AN AIRCRAFT", dim)
            add("${Units.distance(dist, s.distKm)} BRG ${Units.degrees(brg)}", base)
            if (a.squawk != null) add("SQK ${a.squawk}", dim)
            drawDetailLines(c)
            return
        }

        val route = s.routeFor(a)
        if (route is RouteInfo.Found) {
            val o = route.route.origin
            val d = route.route.destination
            // The route database only knows the callsign: flag routes that don't fit the position.
            val fits = Units.routeFits(route.route, a)
            add("${o?.code ?: "???"} → ${d?.code ?: "???"}" + if (fits) "" else " ?", if (fits) base else amber)
            if (o?.city != null || d?.city != null) {
                add("${o?.city ?: "?"} → ${d?.city ?: "?"}".uppercase(Locale.US), if (fits) dim else withAlpha(amber, 185))
            }
            if (!fits) add("UNVERIFIED ROUTE", amber)
        } else {
            add(Units.routeLine(route, 40), dim)
        }
        val airline = (route as? RouteInfo.Found)?.route?.airline
        val ident = listOfNotNull(airline ?: a.typeDesc, a.registration).joinToString(" ")
        if (ident.isNotEmpty()) add(ident.uppercase(Locale.US), dim)

        add(("ALT " + Units.altitude(a, s.altMeters) + " " + Units.verticalRate(a.verticalRateFpm, s.altMeters)).trim(), base)
        val trk = a.trackDeg?.let { " TRK ${Units.degrees(it)}" } ?: ""
        add("GS ${Units.speed(a.groundSpeedKt, s.speedKmh)}$trk", base)
        add("${Units.distance(dist, s.distKm)} BRG ${Units.degrees(brg)}", base)
        val flags = buildString {
            append("SQK ").append(a.squawk ?: "----")
            if (a.military) append(" MIL")
            if (a.emergency) append(" EMRG")
        }
        add(flags, if (a.emergency) amber else dim)
        drawDetailLines(c)
    }

    /** Centres [detailLines] on the screen, clipping each line to the round screen's width at its height. */
    private fun drawDetailLines(c: Canvas) {
        text.textAlign = Paint.Align.CENTER
        text.textSize = tSize
        val lh = 1.22f * tSize
        var y = cy - detailLines.size * lh / 2f + 0.8f * tSize
        val edge = outerR - 8f * u
        for (i in detailLines.indices) {
            val farthest = max(abs(y - 0.8f * tSize - cy), abs(y + 0.2f * tSize - cy))
            val avail = 2f * sqrt(max(0f, edge * edge - farthest * farthest))
            val str = detailLines[i]
            val n = text.breakText(str, true, avail, null)
            text.color = detailColors[i]
            c.drawText(str, 0, n, cx, y, text)
            y += lh
        }
    }

    // ---------------------------------------------------------------- settings menu

    private fun drawMenu(c: Canvas, s: RadarState) {
        // The scope keeps sweeping, dimmed, behind the menu.
        fill.color = 0xD8000000.toInt()
        c.drawCircle(cx, cy, outerR, fill)

        text.textAlign = Paint.Align.CENTER
        text.textSize = tSize
        text.color = green
        c.drawText("SETTINGS", cx, menuTitleY, text)

        drawMenuRow(c, MENU_ALTITUDE, "ALTITUDE", "FT", "M", if (s.altMeters) 1 else 0)
        drawMenuRow(c, MENU_SPEED, "SPEED", "KT", "KM/H", if (s.speedKmh) 1 else 0)
        drawMenuRow(c, MENU_DISTANCE, "DISTANCE", "NM", "KM", if (s.distKm) 1 else 0)
        drawMenuRow(c, MENU_LABELS, "LABELS", "ON", "OFF", if (s.showLabels) 0 else 1)
        drawMenuRow(c, MENU_NORTH, "NORTH", "OFF", "ON", if (s.showNorth) 1 else 0)

        fill.color = green
        c.drawRoundRect(menuDone, 4f * u, 4f * u, fill)
        text.textAlign = Paint.Align.CENTER
        text.color = Color.BLACK
        c.drawText("DONE", cx, menuDone.centerY() + 0.36f * tSize, text)

        // Which live feed answered last (adsb.lol, or the adsb.fi fallback).
        text.textSize = 0.8f * tSize
        text.color = withAlpha(green, 150)
        val source = when (s.link) {
            Link.LIVE -> "SOURCE ${s.source ?: "-"}"
            Link.LOST -> "SOURCE: NO LINK"
            Link.STANDBY -> "SOURCE: CONNECTING"
        }
        c.drawText(source, cx, menuDone.bottom + 1.1f * tSize, text)
    }

    private fun drawMenuRow(c: Canvas, i: Int, label: String, optA: String, optB: String, selected: Int) {
        val r = menuRows[i]
        fill.color = 0xFF04140A.toInt()
        c.drawRoundRect(r, 4f * u, 4f * u, fill)
        line.pathEffect = null
        line.strokeWidth = 1f * u
        line.color = withAlpha(green, 130)
        c.drawRoundRect(r, 4f * u, 4f * u, line)

        text.textAlign = Paint.Align.LEFT
        text.textSize = tSize
        text.color = green
        c.drawText(label, r.left + 0.35f * tSize, r.centerY() + 0.36f * tSize, text)

        // Two-way switch, right-aligned: the active option is filled.
        text.textAlign = Paint.Align.CENTER
        val pad = 0.3f * tSize
        val segH = r.height() - 0.35f * tSize
        val top = r.centerY() - segH / 2f
        val wB = text.measureText(optB) + pad * 2
        val wA = text.measureText(optA) + pad * 2
        var right = r.right - 0.25f * tSize
        drawSegment(c, right - wB, top, right, top + segH, optB, selected == 1)
        right -= wB + 3f * u
        drawSegment(c, right - wA, top, right, top + segH, optA, selected == 0)
    }

    private fun drawSegment(c: Canvas, l: Float, t: Float, r: Float, b: Float, label: String, on: Boolean) {
        segRect.set(l, t, r, b)
        if (on) {
            fill.color = green
            c.drawRoundRect(segRect, 3f * u, 3f * u, fill)
            text.color = Color.BLACK
        } else {
            line.color = withAlpha(green, 90)
            c.drawRoundRect(segRect, 3f * u, 3f * u, line)
            text.color = withAlpha(green, 150)
        }
        c.drawText(label, segRect.centerX(), segRect.centerY() + 0.36f * tSize, text)
    }

    // ---------------------------------------------------------------- helpers

    /** Milliseconds since the beam last crossed [bearingDeg]. */
    private fun behindBeam(sweepDeg: Float, bearingDeg: Float): Float {
        var d = (sweepDeg - bearingDeg) % 360f
        if (d < 0f) d += 360f
        return d / 360f * SWEEP_MS
    }

    private fun fmtRange(v: Float): String =
        if (abs(v - Math.round(v)) < 0.01f) Math.round(v).toString() else String.format(Locale.US, "%.1f", v)

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    companion object {
        const val SWEEP_MS = 4_000L
        private const val RANGE_FLASH_MS = 1_200L
        private const val BEACON_MS = 1_400L
        private const val HINT_MS = 6_000L
        private const val STALE_MS = 45_000L
        private const val MAX_EXTRAPOLATE_S = 45.0

        /** Aircraft tags, px at 466 px: 2x the earlier 10.35, then 20% smaller. */
        private const val TAG_SIZE_U = 16.56f
        private const val AIRPORT_LABEL_U = 13f

        private const val MENU_ROWS = 5
        const val MENU_ALTITUDE = 0
        const val MENU_SPEED = 1
        const val MENU_DISTANCE = 2
        const val MENU_LABELS = 3
        const val MENU_NORTH = 4
        const val MENU_DONE = 5
        const val MENU_OUTSIDE = -1

        private val BEZEL_LABELS = arrayOf("N", "030", "060", "E", "120", "150", "S", "210", "240", "W", "300", "330")
    }
}
