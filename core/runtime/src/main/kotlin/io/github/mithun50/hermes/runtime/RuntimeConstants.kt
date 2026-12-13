package io.github.mithun50.hermes.runtime

object RuntimeConstants {
    /** OpenAI-compatible API server inside `hermes gateway run`. */
    const val API_PORT = 8642

    /** The gateway's private listener: `/api/ws` JSON-RPC + dashboard REST. Pinned via `gateway.api_port`. */
    const val GATEWAY_PORT = 9119

    const val HEALTH_URL = "http://127.0.0.1:$API_PORT/health"
    const val GATEWAY_BASE_URL = "http://127.0.0.1:$GATEWAY_PORT"

    const val SERVICE_GATEWAY = "gateway"

    val USER_AGENT = "HermesForAndroid/${BuildConfig.LIBRARY_PACKAGE_NAME}"

    fun manifestUrl(arch: String) = BuildConfig.MANIFEST_URL.replace("{arch}", arch)

    /** Headroom on top of the layers' unpacked size: archive copy + Hermes data growth. */
    const val FREE_SPACE_MARGIN = 300L * 1024 * 1024
}
