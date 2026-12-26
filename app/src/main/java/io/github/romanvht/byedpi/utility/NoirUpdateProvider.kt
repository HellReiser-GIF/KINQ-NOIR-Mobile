package io.github.romanvht.byedpi.utility

import androidx.core.content.FileProvider

/** Dedicated non-exported provider, scoped to only the updater cache directory. */
class NoirUpdateProvider : FileProvider()
