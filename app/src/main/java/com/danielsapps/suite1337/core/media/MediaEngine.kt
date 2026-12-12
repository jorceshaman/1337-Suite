package com.danielsapps.suite1337.core.media

import kotlinx.coroutines.flow.Flow

interface MediaEngine {
    fun execute(job: MediaJob): Flow<MediaProgress>
}
