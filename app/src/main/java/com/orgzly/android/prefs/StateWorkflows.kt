package com.orgzly.android.prefs

import com.orgzly.org.OrgStatesWorkflow

/** One Org workflow per non-empty line, in declaration order. */
class StateWorkflows(value: String?) : AbstractList<OrgStatesWorkflow>() {
    private val workflows = value.orEmpty().trim { it <= ' ' }
        .split('\n')
        .filter { it.isNotEmpty() }
        .map(::OrgStatesWorkflow)

    override val size: Int get() = workflows.size

    override fun get(index: Int): OrgStatesWorkflow = workflows[index]

    // The first keyword in each set is also the default when switching a note's state.
    fun todoKeywords(): Set<String> = flatMapTo(linkedSetOf()) { it.todoKeywords }

    fun doneKeywords(): Set<String> = flatMapTo(linkedSetOf()) { it.doneKeywords }

    override fun toString(): String = workflows.joinToString("\n")
}
