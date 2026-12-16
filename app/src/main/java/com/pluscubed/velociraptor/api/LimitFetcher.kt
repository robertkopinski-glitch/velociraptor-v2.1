
package com.pluscubed.velociraptor.api

import android.content.Context
import android.location.Location

class LimitFetcher(context: Context) {

    private val offlineLimitProvider =
        OfflineLimitProvider(context)

    private var lastResponse: LimitResponse? = null

    fun close() {
        offlineLimitProvider.close()
    }

    suspend fun getSpeedLimit(
        location: Location
    ): LimitResponse {

        val response = offlineLimitProvider
            .getSpeedLimit(location, lastResponse)
            .firstOrNull()
            ?: LimitResponse()

        lastResponse = response

        return response
    }
}
