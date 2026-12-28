package cn.mist.reader

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shared by link-confirmation UI, search result matching and tests. Never issues HTTP. */
internal fun canonicalFavoriteUrl(raw:String):String? {
    val text=raw.trim()
    if(text.contains("{{")||text.contains("%7b%7b",true))return null
    val checked=publicSourceWebsite(Provider(mapOf("bookSourceUrl" to text)))?:return null
    return checked.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString()
}

internal fun sameFavoriteOrigin(provider:Provider,address:String):Boolean{
    val source=publicSourceWebsite(provider)?.toHttpUrlOrNull()?:return false
    val target=canonicalFavoriteUrl(address)?.toHttpUrlOrNull()?:return false
    return source.scheme==target.scheme&&source.host==target.host&&source.port==target.port
}
