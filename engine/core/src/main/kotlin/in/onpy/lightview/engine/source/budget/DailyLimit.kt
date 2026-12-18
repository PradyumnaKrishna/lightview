// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.budget

enum class DailyLimit(val bytes: Long?) {
    OneGb(1_000_000_000),
    FiveGb(5_000_000_000),
    TenGb(10_000_000_000),
    NotSet(null),
}
