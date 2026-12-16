
package com.pluscubed.velociraptor.api

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import com.pluscubed.velociraptor.utils.PrefUtils
import org.json.JSONArray
import java.io.File
import kotlin.math.*

class OfflineLimitProvider(
    private val context: Context
) : LimitProvider {

    private var database: SQLiteDatabase? = null
    private var closed = false

    @Synchronized
    fun close() {
        closed = true
        database?.close()
        database = null
    }

    private data class Candidate(
        val name: String,
        val coords: List<Coord>,
        val limit: Int,
        val source: String,
        val score: Double
    )

    private fun openDatabase(): SQLiteDatabase {
        check(!closed) { "Offline provider closed" }
        database?.let {
            if (it.isOpen) return it
        }

        val file = File(context.filesDir, "speedlimits.db")

        check(file.exists()) {
            "Offline database missing: ${file.absolutePath}"
        }

        return SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).also {
            database = it
        }
    }

    @Synchronized
    override fun getSpeedLimit(
        location: Location,
        lastResponse: LimitResponse?,
        origin: Int
    ): List<LimitResponse> {

        val response = try {
            lookup(location)
        } catch (e: Exception) {
            LimitResponse(error = e)
        }

        return listOf(
            response.copy(
                timestamp = System.currentTimeMillis()
            ).initDebugInfo(
                PrefUtils.isDebuggingEnabled(context)
            )
        )
    }

    private fun lookup(location: Location): LimitResponse {
        val db = openDatabase()
        val lat = location.latitude
        val lon = location.longitude
        val radius = 30.0

        val sy = 111195.0
        val sx = sy * cos(Math.toRadians(lat))

        val bearing = if (
            location.hasBearing() &&
            location.hasSpeed() &&
            location.speed >= 2.0f
        ) {
            location.bearing.toDouble()
        } else {
            null
        }

        val candidates = mutableListOf<Candidate>()

        val sql = """
            SELECT s.name, s.road, s.geometry, s.direction,
                   s.forward_limit, s.backward_limit,
                   s.forward_source, s.backward_source
            FROM spatial r
            JOIN segments s ON s.id = r.id
            WHERE r.min_lon <= ?
              AND r.max_lon >= ?
              AND r.min_lat <= ?
              AND r.max_lat >= ?
        """.trimIndent()

        val args = arrayOf(
            (lon + radius / sx).toString(),
            (lon - radius / sx).toString(),
            (lat + radius / sy).toString(),
            (lat - radius / sy).toString()
        )

        db.rawQuery(sql, args).use { cursor ->

            val geometryIndex =
                cursor.getColumnIndexOrThrow("geometry")
            val nameIndex =
                cursor.getColumnIndexOrThrow("name")
            val roadIndex =
                cursor.getColumnIndexOrThrow("road")
            val directionIndex =
                cursor.getColumnIndexOrThrow("direction")
            val forwardIndex =
                cursor.getColumnIndexOrThrow("forward_limit")
            val backwardIndex =
                cursor.getColumnIndexOrThrow("backward_limit")
            val forwardSourceIndex =
                cursor.getColumnIndexOrThrow("forward_source")
            val backwardSourceIndex =
                cursor.getColumnIndexOrThrow("backward_source")

            while (cursor.moveToNext()) {

                val geometry = JSONArray(
                    cursor.getString(geometryIndex)
                )

                val coords = ArrayList<Coord>()

                for (i in 0 until geometry.length()) {
                    val point = geometry.getJSONArray(i)
                    coords.add(
                        Coord(
                            point.getDouble(1),
                            point.getDouble(0)
                        )
                    )
                }

                var bestDistance = Double.POSITIVE_INFINITY
                var bestHeading = 0.0

                for (i in 0 until coords.size - 1) {

                    val a = coords[i]
                    val b = coords[i + 1]

                    val x = (a.lon - lon) * sx
                    val y = (a.lat - lat) * sy

                    val dx = (b.lon - a.lon) * sx
                    val dy = (b.lat - a.lat) * sy

                    val q = dx * dx + dy * dy
                    if (q == 0.0) continue

                    val t = (
                        -(x * dx + y * dy) / q
                    ).coerceIn(0.0, 1.0)

                    val distance = hypot(
                        x + t * dx,
                        y + t * dy
                    )

                    if (distance < bestDistance) {
                        bestDistance = distance
                        bestHeading = (
                            Math.toDegrees(atan2(dx, dy)) +
                            360.0
                        ) % 360.0
                    }
                }

                if (bestDistance > radius) continue

                val delta = bearing?.let {
                    abs(
                        (it - bestHeading + 540.0) %
                        360.0 - 180.0
                    )
                }

                val forward = delta?.let { it <= 90.0 }

                val angle = delta?.let {
                    min(it, 180.0 - it)
                } ?: 0.0

                if (angle > 65.0) continue

                val direction = cursor.getInt(directionIndex)

                if (forward != null && direction != 0) {
                    val travelDirection =
                        if (forward) 1 else -1

                    if (travelDirection != direction) continue
                }

                val fLimit = if (cursor.isNull(forwardIndex)) {
                    -1
                } else {
                    cursor.getInt(forwardIndex)
                }

                val bLimit = if (cursor.isNull(backwardIndex)) {
                    -1
                } else {
                    cursor.getInt(backwardIndex)
                }

                val fSource =
                    cursor.getString(forwardSourceIndex) ?: ""
                val bSource =
                    cursor.getString(backwardSourceIndex) ?: ""

                val limit = when (forward) {
                    true -> fLimit
                    false -> bLimit
                    null -> if (fLimit == bLimit) fLimit else -1
                }

                val source = when (forward) {
                    true -> fSource
                    false -> bSource
                    null -> if (fSource == bSource) fSource else ""
                }

                val name = cursor.getString(nameIndex)
                    ?.takeIf { it.isNotBlank() }
                    ?: cursor.getString(roadIndex)
                    ?: ""

                candidates.add(
                    Candidate(
                        name = name,
                        coords = coords,
                        limit = limit,
                        source = source,
                        score = bestDistance + angle * 0.25
                    )
                )
            }
        }

        val sorted = candidates.sortedBy { it.score }

        val best = sorted.firstOrNull()
            ?: return LimitResponse(
                debugInfo = "Offline: no matching road"
            )

        val ambiguous = sorted.drop(1).any {
            it.score - best.score < 5.0 &&
            it.limit != best.limit
        }

        if (ambiguous) {
            return LimitResponse(
                debugInfo = "Offline: ambiguous road match"
            )
        }

        return LimitResponse(
            speedLimit = best.limit,
            roadName = best.name,
            coords = best.coords,
            origin = when {
                best.limit <= 0 ->
                    LimitResponse.ORIGIN_INVALID
                best.source == "default" ||
                    best.source.startsWith("KRESZ_") ||
                    best.source.startsWith("ESTIMATE_") ||
                    best.source.isBlank() ->
                    LimitResponse.ORIGIN_OFFLINE_DEFAULT
                else ->
                    LimitResponse.ORIGIN_OFFLINE_EXPLICIT
            },
            debugInfo = "Offline source: ${best.source}"
        )
    }
}
