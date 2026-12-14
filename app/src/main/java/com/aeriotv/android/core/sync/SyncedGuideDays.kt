package com.aeriotv.android.core.sync

import com.aeriotv.android.core.data.db.entity.GUIDE_DAYS_ALL
import com.aeriotv.android.core.data.db.entity.sanitizeGuideDays

/** The Guide Days a restored playlist gets: the synced value, else this device's own. */
internal fun syncedGuideDays(remote: Int?, local: Int?): Int =
    remote?.let(::sanitizeGuideDays) ?: local ?: GUIDE_DAYS_ALL
