package com.michelle.raouf.fetch_jet.presentation.dashboard

data class ModelJobPlan internal constructor(
    val repository: String, val revision: String, val files: List<ModelFile>, val totalBytes: Long
)

data class ModelChoice internal constructor(
    val group: String, val label: String, val files: List<ModelFile>, val bytes: Long?
) {
    val key: String get() = files.first().name
}

private val part = Regex("""(.+)-(\d+)-of-(\d+)(\.[^/]+)""")
private val quant = Regex("""(?:^|[._-])((?:I?Q[0-9]|BF16|F16|F32)[A-Za-z0-9_]*)(?=[.\-]|$)""", RegexOption.IGNORE_CASE)
private val reservedFile = Regex("""con|prn|aux|nul|com[0-9]|lpt[0-9]""", RegexOption.IGNORE_CASE)
private val revisionPattern = Regex("[0-9a-f]{40}")

private fun checkedBytes(files: List<ModelFile>): Long? {
    var sum = 0L
    for (file in files) {
        val n = file.bytes ?: return null
        if (n < 0 || n > Long.MAX_VALUE - sum) return null
        sum += n
    }
    return sum
}

private fun groupFor(name: String): String {
    val base = name.substringAfterLast('/')
    val format = when (val ext = base.substringAfterLast('.').lowercase()) {
        "gguf", "safetensors", "bin", "onnx", "h5", "msgpack", "ot", "pt", "pth" -> ext.uppercase()
        "json", "txt", "model" -> return "Config / tokenizer"
        else -> return "Other"
    }
    val q = quant.find(base)?.groupValues?.get(1)?.uppercase()
    return if (q == null) format else "$format · $q"
}

class ModelPicker private constructor(
    val repository: String, val revision: String, val choices: List<ModelChoice>,
    private val selected: Set<String>, val reviewing: Boolean, val confirmed: Boolean
) {
    fun labels(locale: String): ModelLabels = modelLabels(locale)
    val scope = "$repository@$revision"
    val downloadScope = if (reviewing) "$scope#${kotlin.random.Random.nextLong()}" else scope
    fun isSelected(key: String) = key in selected
    val selectedFiles = choices.filter { it.key in selected }.flatMap { it.files }
    val totalBytes = checkedBytes(selectedFiles)
    val plan = if (selectedFiles.isNotEmpty() && totalBytes != null)
        ModelJobPlan(repository, revision, selectedFiles, totalBytes) else null
    val visibleChoices get() = if (reviewing) choices.filter { isSelected(it.key) } else choices
    val summary: String get() = "${selectedFiles.size} · ${totalBytes?.let { "$it B" } ?: "?"}"

    fun change(expectedScope: String, key: String): ModelPicker {
        if (scope != expectedScope) return this
        fun next(keys: Set<String>, review: Boolean = false, done: Boolean = false) =
            ModelPicker(repository, revision, choices, keys, review, done)
        return when {
            key == ":review" && !reviewing && plan != null -> next(selected, true)
            key == ":confirm" && reviewing && plan != null -> next(selected, true, true)
            key == ":edit" && reviewing -> next(selected)
            reviewing || choices.none { it.key == key && it.bytes != null } -> this
            key in selected -> next(selected - key)
            else -> next(selected + key)
        }
    }

    companion object {
        internal fun create(repository: String, revision: String, files: List<ModelFile>): ModelPicker? {
            if (!revisionPattern.matches(revision) || files.size !in 1..2048 ||
                publicModelId("https://huggingface.co/$repository") != repository) return null
            // Fail closed for names that cannot be mapped portably without normalization.
            val paths = mutableSetOf<String>()
            for (file in files) {
                val name = file.name
                if (name.length !in 1..512 || name.any { it !in ' '..'~' || it in "\\:*?\"<>|%#~" } ||
                    name.split('/').any { it.isBlank() || it.length > 255 || it != it.trim() || it.endsWith('.') ||
                        reservedFile.matches(it.substringBefore('.').trimEnd()) } || !paths.add(name.lowercase())) return null
            }
            for (path in paths) {
                var slash = path.indexOf('/')
                while (slash >= 0) {
                    if (path.substring(0, slash) in paths) return null
                    slash = path.indexOf('/', slash + 1)
                }
            }
            val choices = mutableListOf<ModelChoice>()
            val sets = linkedMapOf<Pair<String, String>, MutableMap<Int, ModelFile>>()
            val totals = mutableMapOf<Pair<String, String>, Int>()
            for (file in files) {
                val m = part.matchEntire(file.name)
                if (m == null) {
                    if (file.name.substringAfterLast('/').contains("-of-", true) &&
                        Regex("-[0-9]+-of-", RegexOption.IGNORE_CASE).containsMatchIn(file.name)) return null
                    choices += ModelChoice(groupFor(file.name), file.name, listOf(file), file.bytes)
                    continue
                }
                val (prefix, number, count, suffix) = m.destructured
                val i = number.toIntOrNull() ?: return null
                val n = count.toIntOrNull() ?: return null
                val id = prefix to suffix
                if (n !in 1..files.size || i !in 1..n || number.length != count.length ||
                    totals.getOrPut(id) { n } != n || sets.getOrPut(id) { mutableMapOf() }.put(i, file) != null) return null
            }
            for ((id, indexed) in sets) {
                val count = totals.getValue(id)
                if (indexed.size != count) return null
                val members = (1..count).map { indexed.getValue(it) }
                val name = id.first + id.second
                choices += ModelChoice(groupFor(name), "$name × $count", members, checkedBytes(members))
            }
            val sorted = choices.sortedWith(compareBy({ it.group == "Other" }, { it.group }, { it.label }))
            return ModelPicker(repository, revision, sorted, emptySet(), false, false)
        }
    }
}
