package com.livebilingual.app

import android.app.Application
import com.livebilingual.app.core.PreferencesStore
import com.livebilingual.app.storage.SessionStorage

class StudioApplication : Application() {
    val preferences by lazy { PreferencesStore(this) }

    // Activity and capture service must lock the same index while saving edits.
    val sessions by lazy {
        SessionStorage(filesDir) { preferences.allocateNextSessionNumber() }
    }
}
