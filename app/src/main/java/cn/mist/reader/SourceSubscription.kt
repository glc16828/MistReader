package cn.mist.reader

import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Private, device-local metadata. No source data or subscription URL is exported or sent
 * to a separate service, and no network requests are triggered by loading this data. */
data class SourceSubscriptionMember(
    val remoteId: String,
    val localId: String,
    val sourceName: String,
    val website: String,
    val present: Boolean = true,
)

data class SourceSubscription(
    val url: String,
    val members: List<SourceSubscriptionMember>,
    val refreshedAt: Long = 0L,
    val added: Int = 0,
    val updated: Int = 0,
    val disappeared: Int = 0,
    val skippedDeleted: Int = 0,
) {
    val host: String get() = url.toHttpUrlOrNull()?.host.orEmpty()
    val received: Int get() = members.count { it.present }
}

internal const val MAX_SOURCE_SUBSCRIPTIONS = 100
internal const val MAX_SUBSCRIPTION_MEMBERS = 20_000

/** Never store signed, credential-bearing or opaque query URLs. Explicit import may use
 * other safe public addresses, but persistent subscriptions require an ordinary URL.
 * DNS/redirect verification is still performed by Network.bytes when user refreshes. */
internal fun safeSubscriptionAddress(raw: String): String? {
    val public = publicSourceWebsite(Provider(mapOf("bookSourceUrl" to raw.trim()))) ?: return null
    val url = public.toHttpUrlOrNull() ?: return null
    if (url.fragment != null) return null
    val publicKeys = setOf("id", "page", "format", "v", "version", "type", "lang")
    if (url.queryParameterNames.any { key ->
            key.lowercase() !in publicKeys || url.queryParameterValues(key).any { value ->
                value == null || !value.matches(Regex("[A-Za-z0-9._-]{1,32}"))
            }
        }) return null
    return url.toString()
}

internal data class SubscriptionPlan(val providers: List<Provider>, val subscription: SourceSubscription)

/** Match existing local records by exact identity; a changed search template may match
 * an old remote record only if name + website is unique in both snapshots.
 * No automatic deletions. A previously deleted local member stays deleted on refresh;
 * explicit reimport may restore it. Keep absent records as tombstones for future refreshes.
 * New sites use their own id and are validated by the normal durable provider commit. */
internal fun planSubscriptionUpdate(
    existing: List<Provider>,
    incoming: List<Provider>,
    url: String,
    previous: SourceSubscription?,
    allowRestoreDeleted: Boolean = false,
    now: Long = System.currentTimeMillis(),
): SubscriptionPlan {
    require(safeSubscriptionAddress(url) == url) { "订阅地址无效" }
    val fresh = incoming.filterNot(::isRetiredPlugin).distinctBy { it.remoteIdentity }
    require(fresh.isNotEmpty() && fresh.size <= MAX_SUBSCRIPTION_MEMBERS &&
        fresh.all { it.remoteIdentity.length in 1..16384 }) { "订阅图源数量无效" }
    val before = previous?.members.orEmpty()
    val previousByRemote = before.associateBy { it.remoteId }
    val previousBySite = before.groupBy { it.sourceName to it.website }
    val incomingBySite = fresh.groupBy { it.name to it.host }
    val byLocal = existing.associateBy { it.id }.toMutableMap()
    val oldByRemote = existing.groupBy { it.remoteIdentity }
    val matched = mutableSetOf<String>()
    val current = mutableListOf<SourceSubscriptionMember>()
    var added = 0
    var updated = 0
    var skipped = 0
    for (source in fresh) {
        val identity = source.remoteIdentity
        val site = source.name to source.host
        val exactMember=previousByRemote[identity] ?: previousBySite[site]?.filter{
            byLocal[it.localId]?.remoteIdentity==identity
        }?.singleOrNull()
        val oldMember = (exactMember ?: previousBySite[site]?.singleOrNull()
            ?.takeIf { incomingBySite[site]?.size == 1 && it.remoteId !in matched &&
                !isRetiredPlugin(source) &&
                !it.remoteId.startsWith("${it.sourceName}|${it.website}|mistplugin:") &&
                (!allowRestoreDeleted || byLocal[it.localId]==null) })
        val previousLocal = oldMember?.let { byLocal[it.localId] }
        val exact = byLocal[identity]?.takeIf{it.remoteIdentity==identity} ?: oldByRemote[identity]?.firstOrNull()
        // If another local source already uses the new exact rules, do not overwrite two identities.
        val old = exact ?: previousLocal
        if (oldMember != null) matched.add(oldMember.remoteId)
        if (oldMember != null && old == null && !allowRestoreDeleted) {
            // The source was locally removed. Do not re-add merely because upstream still contains it.
            skipped++
            current += oldMember.copy(remoteId = identity, present = true)
            continue
        }
        val localId = old?.id ?: oldMember?.localId?.takeIf { source.validStableSourceId(it) && byLocal[it]==null } ?: allocateSourceLocalId(source,byLocal)
        val next = if(old!=null&&sameEffectiveSourceRules(old.rules,source.rules))old else retainLocalSourcePresentation(source,old).copy(
            active = old?.active ?: true,
            stableId = localId.takeIf { source.validStableSourceId(it) },
        )
        // A changed rule cannot silently overwrite an unrelated extant source with a different identity.
        if (old == null) added++ else if (old.rules != next.rules) updated++
        byLocal[next.id] = next
        current += SourceSubscriptionMember(identity, next.id, source.name, source.host)
    }
    val historical = before.filterNot { it.remoteId in matched }.map { it.copy(present = false) }
    val members = (current + historical).distinctBy { it.remoteId }
    require(members.size <= MAX_SUBSCRIPTION_MEMBERS) { "订阅记录过多，请手动移除后重新导入" }
    return SubscriptionPlan(
        byLocal.values.toList(), SourceSubscription(url, members, now, added, updated, historical.size, skipped),
    )
}

/** Decode private persisted state defensively; older installs have no such file.
 * Refuse malformed records rather than forgetting deletion history and resurrecting sources. */
internal fun validatedSubscriptions(text: String): List<SourceSubscription> {
    val root = JsonParser.parseString(text)
    require(root.isJsonArray && root.asJsonArray.size() <= MAX_SOURCE_SUBSCRIPTIONS)
    return root.asJsonArray.map { node ->
        require(node.isJsonObject)
        val obj = node.asJsonObject
        val url = obj.get("url")?.asString.orEmpty()
        require(safeSubscriptionAddress(url) == url)
        val entries = obj.getAsJsonArray("members")
        require(entries.size() <= MAX_SUBSCRIPTION_MEMBERS)
        val members = entries.map { entry ->
            val member = entry.asJsonObject
            val name = member.get("sourceName").asString
            val website = member.get("website").asString
            val remote = member.get("remoteId").asString
            val local = member.get("localId").asString
            val prefix = "$name|$website|"
            require(name.isNotBlank() && remote.length in 1..16384 && local.length in 1..16384 &&
                remote.startsWith(prefix) && local.startsWith(prefix))
            SourceSubscriptionMember(remote, local, name, website, member.get("present")?.asBoolean != false)
        }
        require(members.map { it.remoteId }.distinct().size == members.size)
        fun count(key: String): Int = obj.get(key)?.asInt?.coerceIn(0, MAX_SUBSCRIPTION_MEMBERS) ?: 0
        SourceSubscription(url, members, obj.get("refreshedAt")?.asLong?.coerceAtLeast(0L) ?: 0L,
            count("added"), count("updated"), count("disappeared"), count("skippedDeleted"))
    }.also { require(it.map { item -> item.url }.distinct().size == it.size) }
}
