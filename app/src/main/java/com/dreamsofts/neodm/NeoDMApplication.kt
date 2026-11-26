package com.dreamsofts.neodm

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * NeoDM application class. Hilt wiring only — no modules, no bindings yet
 * (there is nothing to bind in the scaffold; bindings arrive with the
 * first real classes in Phase 1).
 */
@HiltAndroidApp
class NeoDMApplication : Application()
