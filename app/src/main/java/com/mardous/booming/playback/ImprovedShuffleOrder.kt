package com.mardous.booming.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random

@UnstableApi
@OptIn(ExperimentalAtomicApi::class)
class ImprovedShuffleOrder private constructor(
    shuffledInput: IntArray,
    private val random: Random
) : ShuffleOrder {

    // A restored order can be corrupt (duplicates, out-of-range
    // values, a length from an older queue): indexing
    // indexInShuffled with such a value crashed in init. Anything
    // that is not an exact permutation of 0 until size falls back
    // to the identity order of the same length; the length check
    // against the timeline still happens when it is applied.
    private val shuffled: IntArray = sanitize(shuffledInput)

    private val indexInShuffled = IntArray(shuffled.size)

    private val _playerIndex = AtomicInt(C.INDEX_UNSET)
    var playerIndex: Int
        get() = _playerIndex.load()
        set(value) { _playerIndex.exchange(value) }

    private constructor(shuffled: IntArray, seed: Long) :
            this(shuffled.copyOf(), Random(seed))

    private constructor(firstIndex: Int, length: Int, random: Random) :
            this(calculateListWithFirstIndex(calculateShuffledList(0, length, random), firstIndex), random)

    private constructor(playerIndex: Int, firstIndex: Int, length: Int, random: Random) :
            this(firstIndex, length, random) { this.playerIndex = playerIndex }

    constructor(firstIndex: Int, length: Int, randomSeed: Long) :
            this(firstIndex, length, Random(randomSeed))

    init {
        for (i in shuffled.indices) {
            indexInShuffled[shuffled[i]] = i
        }
    }

    override fun getLength(): Int {
        return shuffled.size
    }

    override fun getNextIndex(index: Int): Int {
        if (index !in shuffled.indices) return C.INDEX_UNSET
        val shuffledIndex = indexInShuffled[index] + 1
        return if (shuffledIndex < shuffled.size) shuffled[shuffledIndex] else C.INDEX_UNSET
    }

    override fun getPreviousIndex(index: Int): Int {
        if (index !in shuffled.indices) return C.INDEX_UNSET
        val shuffledIndex = indexInShuffled[index] - 1
        return if (shuffledIndex >= 0) shuffled[shuffledIndex] else C.INDEX_UNSET
    }

    override fun getLastIndex(): Int {
        return if (shuffled.isNotEmpty()) shuffled[shuffled.size - 1] else C.INDEX_UNSET
    }

    override fun getFirstIndex(): Int {
        return if (shuffled.isNotEmpty()) shuffled[0] else C.INDEX_UNSET
    }

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        if (insertionCount <= 0) return this
        // Clamp instead of indexing indexInShuffled out of range
        // when the caller's index is past the end of this order.
        val insertionIndex = insertionIndex.coerceIn(0, shuffled.size)
        if (length == 0 && insertionCount > 0) {
            var startIndex = _playerIndex.exchange(C.INDEX_UNSET)
            if (startIndex == C.INDEX_UNSET) {
                startIndex = random.nextInt(insertionCount)
            }
            return ImprovedShuffleOrder(startIndex, insertionCount, Random(random.nextLong()))
        }
        val newShuffled = IntArray(shuffled.size + insertionCount)
        val pivot: Int =
            if (insertionIndex < shuffled.size) {
                indexInShuffled[insertionIndex]
            } else {
                indexInShuffled.size
            }
        for (i in shuffled.indices) {
            var currentIndex = shuffled[i]
            if (currentIndex > insertionIndex) {
                currentIndex += insertionCount
            }

            if (i <= pivot) {
                newShuffled[i] = currentIndex
            } else {
                newShuffled[i + insertionCount] = currentIndex
            }
        }
        if (insertionIndex < shuffled.size) {
            for (i in 0 until insertionCount) {
                newShuffled[pivot + i + 1] = insertionIndex + i + 1
            }
        } else {
            for (i in 0 until insertionCount) {
                newShuffled[pivot + i] = insertionIndex + i
            }
        }
        return ImprovedShuffleOrder(newShuffled, Random(random.nextLong()))
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        val indexFrom = indexFrom.coerceIn(0, shuffled.size)
        val indexToExclusive = indexToExclusive.coerceIn(indexFrom, shuffled.size)
        val numberOfElementsToRemove = indexToExclusive - indexFrom
        if (numberOfElementsToRemove <= 0) return this
        if (numberOfElementsToRemove == shuffled.size) {
            return ImprovedShuffleOrder(playerIndex, 0, 0, Random(random.nextLong()))
        }
        val newShuffled = IntArray(shuffled.size - numberOfElementsToRemove)
        var foundElementsCount = 0
        for (i in shuffled.indices) {
            if (shuffled[i] in indexFrom until indexToExclusive) {
                foundElementsCount++
            } else {
                newShuffled[i - foundElementsCount] =
                    if (shuffled[i] >= indexFrom) shuffled[i] - numberOfElementsToRemove
                    else shuffled[i]
            }
        }
        return ImprovedShuffleOrder(newShuffled, Random(random.nextLong()))
    }

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int): ShuffleOrder {
        if (length == 0 || (indexToExclusive - indexFrom) <= 0 ||
            indexFrom !in shuffled.indices || newIndexFrom !in shuffled.indices
        )
            return this

        // TODO could this logic be improved?
        val newShuffled = shuffled.toMutableList()
        newShuffled.remove(indexFrom)
        newShuffled.replaceAll { if (it > indexFrom) it - 1 else it }
        newShuffled.replaceAll { if (it >= newIndexFrom) it + 1 else it }
        newShuffled.add(indexInShuffled[newIndexFrom], newIndexFrom)
        return ImprovedShuffleOrder(newShuffled.toIntArray(), random)
    }

    override fun cloneAndClear(): ShuffleOrder {
        return cloneAndRemove(0, shuffled.size)
    }

    @Serializable
    class SerializedOrder(
        @SerialName("data")
        val data: IntArray?,
        @SerialName("seed")
        val seed: Long
    ) {

        override fun toString(): String {
            return Json.encodeToString(this)
        }

        fun toShuffleOrder(
            firstIndex: Int = C.INDEX_UNSET,
            length: Int = C.LENGTH_UNSET
        ): ImprovedShuffleOrder {
            if (data == null) {
                if (firstIndex == C.INDEX_UNSET || length == C.INDEX_UNSET) {
                    throw IllegalArgumentException("Missing required firstIndex and/or length param")
                }
                return ImprovedShuffleOrder(firstIndex, length, Random(seed))
            } else if (length != C.LENGTH_UNSET && data.size != length) {
                // Saved order from a different-sized queue: applying
                // it would be rejected (or crash) at the player.
                // Rebuild a fresh order of the right length instead.
                Log.w(TAG, "Discarding shuffle order length=${data.size}, expected=$length")
                return ImprovedShuffleOrder(
                    firstIndex.coerceIn(0, maxOf(length - 1, 0)),
                    length,
                    Random(seed)
                )
            } else {
                return ImprovedShuffleOrder(data, seed)
            }
        }

        companion object {
            fun serializedFromOrder(order: ImprovedShuffleOrder): SerializedOrder {
                return SerializedOrder(order.shuffled, order.random.nextLong())
            }

            fun serializedFromJson(content: String): SerializedOrder {
                return Json.decodeFromString<SerializedOrder>(content)
            }
        }
    }

    companion object {
        private const val TAG = "ImprovedShuffleOrder"

        private fun sanitize(shuffled: IntArray): IntArray {
            val seen = BooleanArray(shuffled.size)
            for (value in shuffled) {
                if (value !in shuffled.indices || seen[value]) {
                    Log.w(TAG, "Discarding invalid shuffle order of length=${shuffled.size}")
                    return IntArray(shuffled.size) { it }
                }
                seen[value] = true
            }
            return shuffled.copyOf()
        }

        private fun calculateShuffledList(offset: Int, length: Int, random: Random): IntArray {
            val shuffled = IntArray(length)
            var swapIndex: Int
            for (i in shuffled.indices) {
                swapIndex = random.nextInt(i + 1)
                shuffled[i] = shuffled[swapIndex]
                shuffled[swapIndex] = offset + i
            }
            return shuffled
        }

        /** An unusable [firstIndex] leaves the order unrotated rather than throwing. */
        private fun calculateListWithFirstIndex(shuffled: IntArray, firstIndex: Int): IntArray {
            val fi = shuffled.indexOf(firstIndex)
            if (fi < 0 && shuffled.isNotEmpty()) {
                Log.w(TAG, "Ignored out-of-range firstIndex=$firstIndex (length=${shuffled.size})")
            }
            if (fi <= 0) return shuffled
            val rotated = IntArray(shuffled.size)
            shuffled.copyInto(rotated, 0, fi)
            shuffled.copyInto(rotated, shuffled.size - fi, 0, fi)
            return rotated
        }
    }
}
