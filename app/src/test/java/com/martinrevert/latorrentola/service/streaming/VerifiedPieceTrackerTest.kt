package com.martinrevert.latorrentola.service.streaming

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.BitSet

class VerifiedPieceTrackerTest {

    @Test
    fun `isPieceVerified returns true only when piece is marked`() {
        val tracker = VerifiedPieceTracker(totalPieces = 100)

        assertThat(tracker.isPieceVerified(0)).isFalse()
        assertThat(tracker.isPieceVerified(50)).isFalse()

        tracker.markPieceVerified(50)

        assertThat(tracker.isPieceVerified(0)).isFalse()
        assertThat(tracker.isPieceVerified(50)).isTrue()
    }

    @Test
    fun `isRangeVerified correctly maps byte range to piece indices`() {
        // pieceLength = 1MB (1,048,576 bytes), fileOffset = 0
        val pieceLen = 1024 * 1024
        val tracker = VerifiedPieceTracker(totalPieces = 10)

        // Range covering piece 0 only: 0 to 500,000
        assertThat(tracker.isRangeVerified(0L, 500_000L, 0L, pieceLen)).isFalse()
        tracker.markPieceVerified(0)
        assertThat(tracker.isRangeVerified(0L, 500_000L, 0L, pieceLen)).isTrue()

        // Range spanning piece 0 and piece 1: 500,000 to 1,500,000
        assertThat(tracker.isRangeVerified(500_000L, 1_500_000L, 0L, pieceLen)).isFalse()
        tracker.markPieceVerified(1)
        assertThat(tracker.isRangeVerified(500_000L, 1_500_000L, 0L, pieceLen)).isTrue()
    }

    @Test
    fun `isRangeVerified respects fileOffset when mapped within multi-file torrent`() {
        // fileOffset is 2.5MB into the torrent, pieceLength = 1MB
        val pieceLen = 1024 * 1024
        val fileOffset = 2_500_000L // sits in piece 2 (2MB-3MB)
        val tracker = VerifiedPieceTracker(totalPieces = 10)

        // Byte 0 of this file is in piece 2
        tracker.markPieceVerified(2)
        assertThat(tracker.isRangeVerified(0L, 100_000L, fileOffset, pieceLen)).isTrue()

        // Byte 700,000 of this file is at offset 3,200,000 (piece 3)
        assertThat(tracker.isRangeVerified(0L, 700_000L, fileOffset, pieceLen)).isFalse()
        tracker.markPieceVerified(3)
        assertThat(tracker.isRangeVerified(0L, 700_000L, fileOffset, pieceLen)).isTrue()
    }

    @Test
    fun `awaitRange immediately returns true if already verified`() {
        val tracker = VerifiedPieceTracker(totalPieces = 5)
        tracker.markPieceVerified(0)

        val success = tracker.awaitRange(0L, 100L, 0L, 1024, 1000L)
        assertThat(success).isTrue()
    }

    @Test
    fun `awaitRange times out if pieces are never marked`() {
        val tracker = VerifiedPieceTracker(totalPieces = 5)

        val startTime = System.currentTimeMillis()
        val success = tracker.awaitRange(0L, 100L, 0L, 1024, 100L)
        val elapsed = System.currentTimeMillis() - startTime

        assertThat(success).isFalse()
        assertThat(elapsed).isAtLeast(90L)
    }

    @Test
    fun `awaitRange unblocks as soon as needed piece is marked verified on another thread`() = runBlocking {
        val tracker = VerifiedPieceTracker(totalPieces = 10)
        val pieceLen = 1024

        var awaitResult = false
        val job = launch(Dispatchers.IO) {
            awaitResult = tracker.awaitRange(0L, 500L, 0L, pieceLen, 2000L)
        }

        delay(100)
        tracker.markPieceVerified(0)

        job.join()
        assertThat(awaitResult).isTrue()
    }

    @Test
    fun `setAllVerified immediately verifies all ranges`() {
        val tracker = VerifiedPieceTracker(totalPieces = 20)
        tracker.setAllVerified()

        assertThat(tracker.isAllVerified).isTrue()
        assertThat(tracker.isRangeVerified(0L, 10_000_000L, 0L, 1024)).isTrue()
        assertThat(tracker.awaitRange(0L, 10_000_000L, 0L, 1024, 500L)).isTrue()
        assertThat(tracker.isPieceVerified(15)).isTrue()
    }

    @Test
    fun `markPiecesVerified with BitSet updates multiple pieces`() {
        val tracker = VerifiedPieceTracker(totalPieces = 10)
        val bitSet = BitSet()
        bitSet.set(1)
        bitSet.set(3)
        bitSet.set(5)

        tracker.markPiecesVerified(bitSet)

        assertThat(tracker.isPieceVerified(1)).isTrue()
        assertThat(tracker.isPieceVerified(2)).isFalse()
        assertThat(tracker.isPieceVerified(3)).isTrue()
        assertThat(tracker.isPieceVerified(5)).isTrue()
        assertThat(tracker.verifiedPieceCount()).isEqualTo(3)
    }

    @Test
    fun `markPiecesVerified with Collection updates multiple pieces`() {
        val tracker = VerifiedPieceTracker(totalPieces = 10)
        tracker.markPiecesVerified(listOf(2, 4, 6))

        assertThat(tracker.isPieceVerified(2)).isTrue()
        assertThat(tracker.isPieceVerified(3)).isFalse()
        assertThat(tracker.isPieceVerified(4)).isTrue()
        assertThat(tracker.isPieceVerified(6)).isTrue()
        assertThat(tracker.verifiedPieceCount()).isEqualTo(3)
    }

    @Test
    fun `getUnverifiedPieces returns only unverified piece indices`() {
        val tracker = VerifiedPieceTracker(totalPieces = 10)
        tracker.markPiecesVerified(listOf(0, 1, 2, 5))

        val unverified = tracker.getUnverifiedPieces(0, 5)
        assertThat(unverified).containsExactly(3, 4).inOrder()
    }

    @Test
    fun `fallbackChecker correctly verifies and caches missing pieces`() {
        val tracker = VerifiedPieceTracker(totalPieces = 10)
        val verifiedByLibtorrent = setOf(1, 2)

        val verified = tracker.isRangeVerified(1024L, 2048L, 0L, 1024) { p ->
            p in verifiedByLibtorrent
        }
        assertThat(verified).isTrue()
        assertThat(tracker.isPieceVerified(1)).isTrue()
        assertThat(tracker.isPieceVerified(2)).isTrue()
    }

    @Test
    fun `contiguousVerifiedEndByte stops at first missing piece and ignores scattered rarest-first pieces`() {
        val pieceLen = 1_000_000
        val fileLen = 10_000_000L
        val tracker = VerifiedPieceTracker(totalPieces = 10, fileOffset = 0L, pieceLength = pieceLen)
        // Pieces 0..3 contiguous, gap at 4, scattered rarest-first pieces at 7, 8, 9
        tracker.markPiecesVerified(listOf(0, 1, 2, 3, 7, 8, 9))

        val contiguousEnd = tracker.contiguousVerifiedEndByte(
            fromByteInFile = 1_500_000L, // inside piece 1
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 9
        )

        assertThat(contiguousEnd).isEqualTo(4_000_000L)
    }

    @Test
    fun `contiguousVerifiedEndByte respects multi-file fileOffset and mid-file seek`() {
        val pieceLen = 1_000_000
        val fileOffset = 500_000L
        val fileLen = 4_000_000L // spans absolute bytes 500_000..4_499_999 (pieces 0..4)
        val tracker = VerifiedPieceTracker(totalPieces = 6, fileOffset = fileOffset, pieceLength = pieceLen)

        // Pieces 0, 1, 2 verified; piece 3 missing; piece 4 verified
        tracker.markPiecesVerified(listOf(0, 1, 2, 4))

        val endFromStart = tracker.contiguousVerifiedEndByte(
            fromByteInFile = 0L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 4
        )
        // Piece 3 starts at absolute 3_000_000 -> 2_500_000 into this file
        assertThat(endFromStart).isEqualTo(2_500_000L)

        // Seeking into unverified piece 3 returns fromByteInFile (0 bytes contiguous ahead)
        val endAtMissing = tracker.contiguousVerifiedEndByte(
            fromByteInFile = 2_700_000L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 4
        )
        assertThat(endAtMissing).isEqualTo(2_700_000L)

        // Seeking into verified piece 4 reaches EOF
        val endAtTail = tracker.contiguousVerifiedEndByte(
            fromByteInFile = 3_600_000L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 4
        )
        assertThat(endAtTail).isEqualTo(fileLen)
    }

    @Test
    fun `contiguousVerifiedEndByte returns full fileLength when all verified`() {
        val tracker = VerifiedPieceTracker(totalPieces = 5, fileOffset = 0L, pieceLength = 1_000_000)
        tracker.setAllVerified()

        val end = tracker.contiguousVerifiedEndByte(
            fromByteInFile = 123_456L,
            fileLength = 4_500_000L,
            firstPiece = 0,
            lastPiece = 4
        )
        assertThat(end).isEqualTo(4_500_000L)
    }

    @Test
    fun `verifiedByteRanges merges adjacent pieces and preserves scattered rarest-first and tail runs`() {
        val pieceLen = 1_000_000
        val fileLen = 10_000_000L
        val tracker = VerifiedPieceTracker(totalPieces = 10, fileOffset = 0L, pieceLength = pieceLen)

        assertThat(tracker.verifiedByteRanges(fileLen, firstPiece = 0, lastPiece = 9)).isEmpty()

        // Contiguous head (0..2), scattered middle (5, 6), and tail (9)
        tracker.markPiecesVerified(listOf(0, 1, 2, 5, 6, 9))

        val ranges = tracker.verifiedByteRanges(fileLen, firstPiece = 0, lastPiece = 9)
        assertThat(ranges).containsExactly(
            VerifiedByteRange(0L, 3_000_000L),
            VerifiedByteRange(5_000_000L, 7_000_000L),
            VerifiedByteRange(9_000_000L, 10_000_000L)
        ).inOrder()
    }

    @Test
    fun `verifiedByteRanges respects multi-file fileOffset and clamps to fileLength`() {
        val pieceLen = 1_000_000
        val fileOffset = 500_000L
        val fileLen = 4_000_000L // spans absolute bytes 500_000..4_499_999 (pieces 0..4)
        val tracker = VerifiedPieceTracker(totalPieces = 6, fileOffset = fileOffset, pieceLength = pieceLen)

        // Pieces 0, 1 verified; 2 missing; 3, 4 verified; piece 5 belongs to next file
        tracker.markPiecesVerified(listOf(0, 1, 3, 4, 5))

        val ranges = tracker.verifiedByteRanges(fileLen, firstPiece = 0, lastPiece = 4)
        assertThat(ranges).containsExactly(
            VerifiedByteRange(0L, 1_500_000L),
            VerifiedByteRange(2_500_000L, 4_000_000L)
        ).inOrder()
    }

    @Test
    fun `verifiedByteRanges returns full file span when all verified`() {
        val tracker = VerifiedPieceTracker(totalPieces = 5, fileOffset = 0L, pieceLength = 1_000_000)
        tracker.setAllVerified()

        val ranges = tracker.verifiedByteRanges(4_500_000L, firstPiece = 0, lastPiece = 4)
        assertThat(ranges).containsExactly(VerifiedByteRange(0L, 4_500_000L))
    }

    @Test
    fun `snapshotProgress captures contiguous frontier and verified ranges atomically and omits ranges when complete`() {
        val pieceLen = 1_000_000
        val fileLen = 6_000_000L
        val tracker = VerifiedPieceTracker(totalPieces = 8, fileOffset = 0L, pieceLength = pieceLen)
        tracker.markPiecesVerified(listOf(0, 1, 4, 5))

        val partial = tracker.snapshotProgress(
            fromByteInFile = 500_000L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 5
        )
        assertThat(partial.isAllVerified).isFalse()
        assertThat(partial.contiguousVerifiedEndByte).isEqualTo(2_000_000L)
        assertThat(partial.verifiedByteRanges).containsExactly(
            VerifiedByteRange(0L, 2_000_000L),
            VerifiedByteRange(4_000_000L, 6_000_000L)
        ).inOrder()

        // When target file pieces are all verified (even if sibling files in torrent are not),
        // contiguousEnd reaches EOF and verifiedByteRanges is omitted.
        tracker.markPiecesVerified(listOf(2, 3))
        val targetFileComplete = tracker.snapshotProgress(
            fromByteInFile = 500_000L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 5
        )
        assertThat(targetFileComplete.isAllVerified).isFalse()
        assertThat(targetFileComplete.contiguousVerifiedEndByte).isEqualTo(fileLen)
        assertThat(targetFileComplete.verifiedByteRanges).isEmpty()

        tracker.setAllVerified()
        val allComplete = tracker.snapshotProgress(
            fromByteInFile = 500_000L,
            fileLength = fileLen,
            firstPiece = 0,
            lastPiece = 5
        )
        assertThat(allComplete.isAllVerified).isTrue()
        assertThat(allComplete.contiguousVerifiedEndByte).isEqualTo(fileLen)
        assertThat(allComplete.verifiedByteRanges).isEmpty()
    }
}
