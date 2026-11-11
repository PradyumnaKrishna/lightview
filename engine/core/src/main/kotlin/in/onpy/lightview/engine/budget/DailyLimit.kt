// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.budget

enum class DailyLimit(val bytes: Long?) {
    OneGb(1_000_000_000),
    FiveGb(5_000_000_000),
    TenGb(10_000_000_000),
    NotSet(null),
    ;

    companion object {
        /**
         * The option for a limit of [bytes] stored before these options were the only ones
         * (10, 25 or 50 GB, or any custom size): the largest option not above it, so data
         * use never grows past what the user allowed; a limit under 1 GB becomes 1 GB,
         * the smallest there is. Not positive is refused.
         */
        fun nearest(bytes: Long): DailyLimit {
            require(bytes > 0) { "A stored limit is positive: $bytes" }
            return entries.lastOrNull { it.bytes != null && it.bytes <= bytes } ?: OneGb
        }
    }
}
