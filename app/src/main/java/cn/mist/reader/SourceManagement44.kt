package cn.mist.reader

/** Group distinct rules only by exact normalized site host/port; unrelated hosts never merge. */
internal fun sourceDomainKey(p:Provider):String {
    val uri=runCatching{java.net.URI(publicSourceWebsite(p) ?: "")}.getOrNull()
    val name=uri?.host?.lowercase(java.util.Locale.ROOT)
    if(name.isNullOrBlank())return "source:${p.id}"
    val port=uri?.port ?: -1
    return "site:"+name+(if(port>=0 && port!=80 && port!=443)":$port" else "")
}

