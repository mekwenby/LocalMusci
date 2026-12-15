package com.mek.carmusic

import android.content.Context
import android.net.Uri
import android.os.Bundle

/** Test-only control bridge; repository and player reads always use real SAF grants. */
object TestFixtures {
    @Synchronized
    fun call(context: Context, method: String, arg: String? = null): Bundle? {
        return context.contentResolver.call(Uri.parse("content://${TestFixtureControlProvider.AUTHORITY}"), method, arg, null)
    }
}
