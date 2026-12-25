package com.martinrevert.latorrentola.service.streaming

import java.util.BitSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe, non-blocking in-memory tracker for verified torrent pieces.
 * Eliminates synchronous JNI calls during media streaming reads.
 */
class VerifiedPieceTracker(
    val totalPieces: Int = 0,
    val fileOffset: Long = 0L,
    val pieceLength: Int = 0
) {
    private val lock = ReentrantLock()
    private val pieceCondition = lock.newCondition()
    private val verifiedBitSet = BitSet(maxOf(0, totalPieces))

    @Volatile
    var isAllVerified: Boolean = false
        private set

    fun markPieceVerified(pieceIndex: Int) {
        if (isAllVerified) return
        lock.withLock {
            if (pieceIndex in 0 until totalPieces) {
                verifiedBitSet.set(pieceIndex)
            }
            pieceCondition.signalAll()
        }
    }

    fun markPiecesVerified(pieces: Collection<Int>) {
        if (isAllVerified || pieces.isEmpty()) return
        lock.withLock {
            for (p in pieces) {
                if (p in 0 until totalPieces) {
                    verifiedBitSet.set(p)
                }
            }
            pieceCondition.signalAll()
        }
    }

    fun markPiecesVerified(bitSet: BitSet) {
        if (isAllVerified) return
        lock.withLock {
            verifiedBitSet.or(bitSet)
            pieceCondition.signalAll()
        }
    }

    fun markPiecesVerified(pieces: BooleanArray) {
        if (isAllVerified) return
        lock.withLock {
            for (i in pieces.indices) {
                if (i < totalPieces && pieces[i]) {
                    verifiedBitSet.set(i)
                }
            }
            pieceCondition.signalAll()
        }
    }

    fun getUnverifiedPieces(from: Int, to: Int): List<Int> {
        if (isAllVerified || totalPieces <= 0) return emptyList()
        val start = from.coerceIn(0, totalPieces - 1)
        val end = to.coerceIn(start, totalPieces - 1)
        return lock.withLock {
            val result = mutableListOf<Int>()
            var nextClear = verifiedBitSet.nextClearBit(start)
            while (nextClear in start..end) {
                result.add(nextClear)
                nextClear = verifiedBitSet.nextClearBit(nextClear + 1)
            }
            result
        }
    }

    fun setAllVerified() {
        lock.withLock {
            isAllVerified = true
            if (totalPieces > 0) {
                verifiedBitSet.set(0, totalPieces)
            }
            pieceCondition.signalAll()
        }
    }

    fun isPieceVerified(pieceIndex: Int): Boolean {
        if (isAllVerified) return true
        if (pieceIndex !in 0 until totalPieces) return false
        return lock.withLock { verifiedBitSet.get(pieceIndex) }
    }

    fun isRangeVerified(startByte: Long, endByte: Long, fallbackChecker: ((Int) -> Boolean)? = null): Boolean {
        return isRangeVerified(startByte, endByte, fileOffset, pieceLength, fallbackChecker)
    }

    fun awaitRange(startByte: Long, endByte: Long, timeoutMs: Long, fallbackChecker: ((Int) -> Boolean)? = null): Boolean {
        return awaitRange(startByte, endByte, fileOffset, pieceLength, timeoutMs, fallbackChecker)
    }

    fun isRangeVerified(
        startByte: Long,
        endByte: Long,
        fileOffset: Long,
        pieceLength: Int,
        fallbackChecker: ((Int) -> Boolean)? = null
    ): Boolean {
        if (isAllVerified) return true
        if (pieceLength <= 0 || startByte < 0 || endByte < startByte || totalPieces <= 0) return false
        val maxPiece = totalPieces - 1
        val firstPiece = ((fileOffset + startByte) / pieceLength).toInt().coerceIn(0, maxPiece)
        val lastPiece = ((fileOffset + endByte) / pieceLength).toInt().coerceIn(0, maxPiece)

        val unverified = mutableListOf<Int>()
        lock.withLock {
            for (p in firstPiece..lastPiece) {
                if (p !in 0 until totalPieces) return false
                if (!verifiedBitSet.get(p)) {
                    unverified.add(p)
                }
            }
        }
        if (unverified.isEmpty()) return true
        if (fallbackChecker == null) return false

        // Check fallback OUTSIDE lock.withLock to prevent deadlock with sessionLock!
        val newlyVerified = mutableListOf<Int>()
        for (p in unverified) {
            if (fallbackChecker.invoke(p)) {
                newlyVerified.add(p)
            } else {
                return false
            }
        }
        if (newlyVerified.isNotEmpty()) {
            markPiecesVerified(newlyVerified)
        }
        return true
    }

    fun awaitRange(
        startByte: Long,
        endByte: Long,
        fileOffset: Long,
        pieceLength: Int,
        timeoutMs: Long,
        fallbackChecker: ((Int) -> Boolean)? = null
    ): Boolean {
        if (isAllVerified) return true
        if (isRangeVerified(startByte, endByte, fileOffset, pieceLength, fallbackChecker)) return true
        if (totalPieces <= 0) return false

        val maxPiece = totalPieces - 1
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        while (true) {
            if (isAllVerified) return true
            val firstPiece = ((fileOffset + startByte) / pieceLength).toInt().coerceIn(0, maxPiece)
            val lastPiece = ((fileOffset + endByte) / pieceLength).toInt().coerceIn(0, maxPiece)

            val missing = mutableListOf<Int>()
            lock.withLock {
                for (p in firstPiece..lastPiece) {
                    if (p !in 0 until totalPieces) return false
                    if (!verifiedBitSet.get(p)) {
                        missing.add(p)
                    }
                }
            }
            if (missing.isEmpty()) return true

            // Check fallback OUTSIDE lock.withLock to prevent deadlock with sessionLock!
            if (fallbackChecker != null) {
                val found = mutableListOf<Int>()
                var allFound = true
                for (p in missing) {
                    if (fallbackChecker.invoke(p)) {
                        found.add(p)
                    } else {
                        allFound = false
                    }
                }
                if (found.isNotEmpty()) {
                    markPiecesVerified(found)
                }
                if (allFound) return true
            }

            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0) {
                return false
            }

            lock.withLock {
                // Re-verify with lock held before waiting to eliminate race condition
                var stillMissing = false
                for (p in firstPiece..lastPiece) {
                    if (p in 0 until totalPieces && !verifiedBitSet.get(p)) {
                        stillMissing = true
                        break
                    }
                }
                if (!stillMissing) return true

                try {
                    pieceCondition.awaitNanos(remainingNanos)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
    }

    /**
     * Returns the highest byte offset (exclusive, in `[0L..fileLength]`) within the target media file
     * that is contiguously verified starting from [fromByteInFile].
     *
     * Runs in O(1) amortized time using [BitSet.nextClearBit] without any JNI calls.
     */
    fun contiguousVerifiedEndByte(
        fromByteInFile: Long,
        fileLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        fileOffset: Long = this.fileOffset,
        pieceLength: Int = this.pieceLength
    ): Long {
        if (fileLength <= 0L) return 0L
        if (isAllVerified) return fileLength
        if (pieceLength <= 0 || totalPieces <= 0) return 0L

        return lock.withLock {
            if (isAllVerified) return@withLock fileLength
            contiguousVerifiedEndByteLocked(
                fromByteInFile = fromByteInFile,
                fileLength = fileLength,
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                fileOffset = fileOffset,
                pieceLength = pieceLength
            )
        }
    }

    /**
     * Returns all verified contiguous byte runs `[startByte, endByte)` within the target media file,
     * including non-contiguous rarest-first pieces and verified tail pieces.
     *
     * Runs in O(number of verified runs) using [BitSet.nextSetBit] / [BitSet.nextClearBit] without JNI calls.
     */
    fun verifiedByteRanges(
        fileLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        fileOffset: Long = this.fileOffset,
        pieceLength: Int = this.pieceLength
    ): List<VerifiedByteRange> {
        if (fileLength <= 0L) return emptyList()
        if (isAllVerified) return listOf(VerifiedByteRange(0L, fileLength))
        if (pieceLength <= 0 || totalPieces <= 0) return emptyList()

        return lock.withLock {
            if (isAllVerified) return@withLock listOf(VerifiedByteRange(0L, fileLength))
            verifiedByteRangesLocked(
                fileLength = fileLength,
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                fileOffset = fileOffset,
                pieceLength = pieceLength
            )
        }
    }

    /**
     * Atomically captures [isAllVerified], [contiguousVerifiedEndByte], and [verifiedByteRanges]
     * under a single lock acquisition so callers never observe inconsistent completion states.
     * Omits [verifiedByteRanges] when the torrent is fully verified or when the target file is
     * already contiguously verified through EOF.
     */
    fun snapshotProgress(
        fromByteInFile: Long,
        fileLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        fileOffset: Long = this.fileOffset,
        pieceLength: Int = this.pieceLength
    ): VerifiedProgressSnapshot {
        if (fileLength <= 0L) {
            return VerifiedProgressSnapshot(
                contiguousVerifiedEndByte = 0L,
                isAllVerified = isAllVerified,
                verifiedByteRanges = emptyList()
            )
        }
        return lock.withLock {
            if (isAllVerified) {
                return@withLock VerifiedProgressSnapshot(
                    contiguousVerifiedEndByte = fileLength,
                    isAllVerified = true,
                    verifiedByteRanges = emptyList()
                )
            }
            if (pieceLength <= 0 || totalPieces <= 0) {
                return@withLock VerifiedProgressSnapshot(
                    contiguousVerifiedEndByte = 0L,
                    isAllVerified = false,
                    verifiedByteRanges = emptyList()
                )
            }
            val contiguousEnd = contiguousVerifiedEndByteLocked(
                fromByteInFile = fromByteInFile,
                fileLength = fileLength,
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                fileOffset = fileOffset,
                pieceLength = pieceLength
            )
            val ranges = if (contiguousEnd >= fileLength) {
                emptyList()
            } else {
                verifiedByteRangesLocked(
                    fileLength = fileLength,
                    firstPiece = firstPiece,
                    lastPiece = lastPiece,
                    fileOffset = fileOffset,
                    pieceLength = pieceLength
                )
            }
            VerifiedProgressSnapshot(
                contiguousVerifiedEndByte = contiguousEnd,
                isAllVerified = false,
                verifiedByteRanges = ranges
            )
        }
    }

    private fun contiguousVerifiedEndByteLocked(
        fromByteInFile: Long,
        fileLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        fileOffset: Long,
        pieceLength: Int
    ): Long {
        val safeFrom = fromByteInFile.coerceIn(0L, fileLength)
        if (safeFrom >= fileLength) return fileLength

        val safeFirst = firstPiece.coerceIn(0, totalPieces - 1)
        val safeLast = lastPiece.coerceIn(safeFirst, totalPieces - 1)
        val startPiece = ((fileOffset + safeFrom) / pieceLength).toInt().coerceIn(safeFirst, safeLast)

        val firstMissingPiece = verifiedBitSet.nextClearBit(startPiece)

        if (firstMissingPiece > safeLast) {
            return fileLength
        }
        if (firstMissingPiece <= startPiece) {
            return safeFrom
        }
        val contiguousEndAbsolute = firstMissingPiece.toLong() * pieceLength.toLong()
        return (contiguousEndAbsolute - fileOffset).coerceIn(safeFrom, fileLength)
    }

    private fun verifiedByteRangesLocked(
        fileLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        fileOffset: Long,
        pieceLength: Int
    ): List<VerifiedByteRange> {
        val safeFirst = firstPiece.coerceIn(0, totalPieces - 1)
        val safeLast = lastPiece.coerceIn(safeFirst, totalPieces - 1)
        val pieceLenLong = pieceLength.toLong()

        val result = mutableListOf<VerifiedByteRange>()
        var piece = verifiedBitSet.nextSetBit(safeFirst)
        while (piece in safeFirst..safeLast) {
            val nextClear = verifiedBitSet.nextClearBit(piece + 1)
            val runEndExclusive = if (nextClear < 0) safeLast + 1 else minOf(nextClear, safeLast + 1)
            val startByte = (piece.toLong() * pieceLenLong - fileOffset).coerceIn(0L, fileLength)
            val endByte = (runEndExclusive.toLong() * pieceLenLong - fileOffset).coerceIn(startByte, fileLength)
            if (endByte > startByte) {
                result.add(VerifiedByteRange(startByte = startByte, endByte = endByte))
            }
            if (runEndExclusive > safeLast) break
            piece = verifiedBitSet.nextSetBit(runEndExclusive)
        }
        return result
    }

    fun verifiedPieceCount(): Int {
        if (isAllVerified) return totalPieces
        return lock.withLock { verifiedBitSet.cardinality() }
    }

    fun reset() {
        lock.withLock {
            isAllVerified = false
            verifiedBitSet.clear()
            pieceCondition.signalAll()
        }
    }
}

/**
 * Half-open byte range `[startByte, endByte)` within a target media file representing
 * one or more adjacent hash-verified torrent pieces.
 */
data class VerifiedByteRange(
    val startByte: Long,
    val endByte: Long
)

/**
 * Atomic point-in-time snapshot of verified piece progress within a target media file.
 */
data class VerifiedProgressSnapshot(
    val contiguousVerifiedEndByte: Long,
    val isAllVerified: Boolean,
    val verifiedByteRanges: List<VerifiedByteRange>
)
