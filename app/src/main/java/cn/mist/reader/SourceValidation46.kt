package cn.mist.reader

/** In-app actor state, accessed only by Library's Main coroutine. Rules are
 * snapshots, so a source edited/deleted mid-request can't publish stale proof. */
internal data class SourceValidationTask(val provider:Provider,val word:String,val manual:Boolean)

internal class SourceValidationQueue {
    private val waiting=LinkedHashMap<String,SourceValidationTask>()
    private val active=LinkedHashMap<String,SourceValidationTask>()
    val hasWaiting get()=waiting.isNotEmpty()

    /** Same ID/rules enter only once during a batch. A manual explicit keyword
     * can upgrade a still-waiting automatic task, never restart a running one. */
    fun enqueue(items:List<Provider>,word:String,manual:Boolean,
                current:(Provider)->Boolean):Pair<Int,Int> {
        var added=0
        var upgraded=0
        for(p in items.distinctBy{it.id}) {
            if(!current(p)||p.id in active)continue
            val old=waiting[p.id]
            if(old==null) {
                waiting[p.id]=SourceValidationTask(p,word,manual);added++
            }else if(manual&&!old.manual) {
                waiting[p.id]=SourceValidationTask(p,word,true);upgraded++
            }
        }
        return added to upgraded
    }

    fun take():SourceValidationTask? {
        val entry=waiting.entries.firstOrNull() ?: return null
        val task=entry.value
        waiting.remove(entry.key)
        active[entry.key]=task
        return task
    }

    fun finish(task:SourceValidationTask) { if(active[task.provider.id]===task)active.remove(task.provider.id) }

    /** Drop pending obsolete items and signal exactly the active ones to cancel. */
    fun prune(current:(Provider)->Boolean):Pair<Int,Set<String>> {
        val count=waiting.size
        waiting.entries.removeAll{!current(it.value.provider)}
        return count-waiting.size to active.filterValues{!current(it.provider)}.keys.toSet()
    }

    fun clear(){waiting.clear();active.clear()}
}

/** Automatic checks are attached to successful addition only, not startup,
 * ordinary edits, enable/disable, or a re-import of an existing local identity. */
internal fun newlyAddedSources(before:List<Provider>,after:List<Provider>):List<Provider> {
    val oldIds=before.mapTo(hashSetOf()){it.id}
    return after.filter{it.id !in oldIds && it.active && it.canEnable}
}
