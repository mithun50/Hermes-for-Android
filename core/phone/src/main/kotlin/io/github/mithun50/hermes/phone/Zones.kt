package io.github.mithun50.hermes.phone

/**
 * Android still reports some pre-2000s zone names (e.g. "Asia/Calcutta"); Debian's tzdata and
 * Python's zoneinfo only know the current ones unless tzdata-legacy is installed. Send canonical.
 */
object Zones {
    private val LEGACY = mapOf(
        "Asia/Calcutta" to "Asia/Kolkata",
        "Asia/Katmandu" to "Asia/Kathmandu",
        "Asia/Saigon" to "Asia/Ho_Chi_Minh",
        "Asia/Rangoon" to "Asia/Yangon",
        "Asia/Dacca" to "Asia/Dhaka",
        "Asia/Thimbu" to "Asia/Thimphu",
        "Asia/Ulan_Bator" to "Asia/Ulaanbaatar",
        "Asia/Macao" to "Asia/Macau",
        "Asia/Chongqing" to "Asia/Shanghai",
        "Asia/Chungking" to "Asia/Shanghai",
        "Asia/Harbin" to "Asia/Shanghai",
        "Asia/Tel_Aviv" to "Asia/Jerusalem",
        "Asia/Istanbul" to "Europe/Istanbul",
        "Europe/Kiev" to "Europe/Kyiv",
        "America/Buenos_Aires" to "America/Argentina/Buenos_Aires",
        "America/Indianapolis" to "America/Indiana/Indianapolis",
        "America/Louisville" to "America/Kentucky/Louisville",
        "America/Godthab" to "America/Nuuk",
        "Atlantic/Faeroe" to "Atlantic/Faroe",
        "Pacific/Truk" to "Pacific/Chuuk",
        "Pacific/Ponape" to "Pacific/Pohnpei",
        "Africa/Asmera" to "Africa/Asmara",
        "Australia/ACT" to "Australia/Sydney",
        "Australia/NSW" to "Australia/Sydney",
        "US/Eastern" to "America/New_York",
        "US/Central" to "America/Chicago",
        "US/Mountain" to "America/Denver",
        "US/Pacific" to "America/Los_Angeles",
    )

    fun canonical(id: String): String = LEGACY[id] ?: id

    fun device(): String = canonical(java.util.TimeZone.getDefault().id)
}
