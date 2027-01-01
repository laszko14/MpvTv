package `is`.xyz.mpv.tv

/**
 * The order that the user has given to the channels of a list. There is only one for all of its groups:
 * a group shows its channels in the order that they have among all channels.
 */
internal object TvOrder {
    /**
     * @param channels as they come from the provider
     * @param order keys of channels, can lack some or have more of them
     * @return the same channels, new ones come after the one that they follow at the provider
     */
    fun arrange(channels: List<TvChannel>, order: List<String>): List<TvChannel> {
        if (order.isEmpty())
            return channels
        val byKey = channels.associateBy { it.key }
        val known = order.mapNotNull { byKey[it] }.distinct()
        val knownKeys = known.mapTo(HashSet()) { it.key }
        val followers = HashMap<String?, MutableList<TvChannel>>()
        var last: String? = null
        for (channel in channels) {
            if (channel.key in knownKeys)
                last = channel.key
            else
                followers.getOrPut(last) { mutableListOf() }.add(channel)
        }
        return followers[null].orEmpty() + known.flatMap { listOf(it) + followers[it.key].orEmpty() }
    }

    /**
     * @param order new keys of channels
     * @param old can have channels that this device doesn't show, those of groups that were only chosen elsewhere
     * @return the new order with them, each comes after the one that it followed
     */
    fun addMissing(order: List<String>, old: List<String>): List<String> {
        val known = order.toHashSet()
        val followers = HashMap<String?, MutableList<String>>()
        var last: String? = null
        for (key in old) {
            if (key in known)
                last = key
            else
                followers.getOrPut(last) { mutableListOf() }.add(key)
        }
        return followers[null].orEmpty() + order.flatMap { listOf(it) + followers[it].orEmpty() }
    }

    /**
     * Applies a new order of some channels to all of them.
     * @param part takes the places that its members have in [all] now
     */
    fun merge(all: List<String>, part: List<String>): List<String> {
        val places = all.toSet().intersect(part.toSet())
        val next = part.filter { it in places }.iterator()
        return all.map { if (it in places) next.next() else it }
    }
}
