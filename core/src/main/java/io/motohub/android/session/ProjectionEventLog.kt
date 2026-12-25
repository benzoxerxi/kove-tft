// SPDX-License-Identifier: AGPL-3.0-only
// Local stand-in for MOTO-HUB's ProjectionEventLog so the ported AAP handshake compiles unchanged.
package io.motohub.android.session

import io.motohub.android.aa.AaLog

object ProjectionEventLog {
    fun record(tag: String, message: String) {
        AaLog.i("[$tag] $message")
    }
}
