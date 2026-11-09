package com.example.app.data

import com.example.app.model.VideoFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class VideoSourceRepositoryTest {
    @Test fun switchingJoinsPreviousReaderAndStopReleasesNextReader() = runBlocking<Unit> {
        withTimeout(5000) {
            val networkStarted = CompletableDeferred<Unit>()
            val networkClosed = CompletableDeferred<Unit>()
            val localStarted = CompletableDeferred<Unit>()
            val localClosed = CompletableDeferred<Unit>()
            val network = object : FrameSource {
                override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                    networkStarted.complete(Unit)
                    try { awaitCancellation() } finally { networkClosed.complete(Unit) }
                }
            }
            val local = object : FrameSource {
                override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                    assertTrue(networkClosed.isCompleted)
                    localStarted.complete(Unit)
                    try { awaitCancellation() } finally { localClosed.complete(Unit) }
                }
            }
            val repository = VideoSourceRepository(network, local)
            val job = launch { repository.collectFrames {} }
            try {
                networkStarted.await()
                repository.select(VideoSource.Asset("s1_video.mp4"))
                localStarted.await()
                repository.stop()
                localClosed.await()
                repository.status.first { it == ReceptionStatus.Idle }
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test fun failureDoesNotPreventSelectingAnotherSource() = runBlocking<Unit> {
        withTimeout(5000) {
            val localStarted = CompletableDeferred<Unit>()
            val repository = VideoSourceRepository(
                object : FrameSource {
                    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                        throw IOException("Server unavailable")
                    }
                },
                object : FrameSource {
                    override suspend fun read(source: VideoSource, onFrame: suspend (VideoFrame) -> Unit) {
                        localStarted.complete(Unit)
                    }
                }
            )
            val job = launch { repository.collectFrames {} }
            try {
                repository.status.first { it is ReceptionStatus.Failed }
                repository.select(VideoSource.Asset("s2_video.mp4"))
                localStarted.await()
                repository.status.first { it is ReceptionStatus.Completed }
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}
